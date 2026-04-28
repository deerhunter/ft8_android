package gridfox.android

import android.content.Context
import com.sdrtouch.core.SdrTcpArguments
import com.sdrtouch.core.devices.SdrDevice
import com.sdrtouch.rtlsdr.driver.RtlSdrDeviceProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.atomic.AtomicBoolean

class RtlSdrStreamClient(context: Context) {
    interface Session {
        fun stop()
    }

    private val appContext = context.applicationContext
    private val provider = RtlSdrDeviceProvider()

    fun connect(
        band: BandProfile,
        onSourceHeadline: (String) -> Unit,
        onAudioStatus: (String) -> Unit,
        onWaterfallStatus: (String) -> Unit,
        onAudioFrame: (FloatArray) -> Unit,
        onSignalLevel: (Float) -> Unit,
        onFailure: (String) -> Unit,
    ): Session {
        if (!provider.loadNativeLibraries()) {
            onFailure("RTL-SDR native driver failed to load")
            return NoopSession
        }

        val device = provider.listDevices(appContext, false).firstOrNull()
        if (device == null) {
            onFailure("No compatible RTL-SDR USB dongle was detected")
            return NoopSession
        }

        val port = findFreeTcpPort()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val stopping = AtomicBoolean(false)
        val sessionState = LiveSessionState(device = device)

        onSourceHeadline("${device.name} | ${band.label} | ${band.frequencyLabel()}")
        onAudioStatus(
            if (needsDirectSampling(band)) {
                "Opening RTL-SDR USB (HF direct sampling)..."
            } else {
                "Opening RTL-SDR USB..."
            },
        )
        onWaterfallStatus("Preparing local IQ stream...")

        device.addOnStatusListener(
            object : SdrDevice.OnStatusListener {
                override fun onOpen(sdrDevice: SdrDevice) {
                    scope.launch {
                        runCatching {
                            openSocketLoop(
                                band = band,
                                port = port,
                                sessionState = sessionState,
                                onAudioStatus = onAudioStatus,
                                onWaterfallStatus = onWaterfallStatus,
                                onAudioFrame = onAudioFrame,
                                onSignalLevel = onSignalLevel,
                            )
                        }.onFailure { error ->
                            if (!stopping.get()) {
                                onFailure(error.message ?: "RTL-SDR socket session failed")
                            }
                        }
                    }
                }

                override fun onClosed(e: Throwable?) {
                    if (stopping.get()) {
                        return
                    }
                    e?.let {
                        onFailure(it.message ?: "RTL-SDR session stopped")
                        return
                    }
                    onAudioStatus("RTL-SDR stopped")
                    onWaterfallStatus("RTL-SDR stopped")
                }
            },
        )

        val args = SdrTcpArguments.fromString(
            "-a 127.0.0.1 -p $port -s $RTL_INPUT_SAMPLE_RATE -f ${band.ft8DialFrequencyHz} -g 0 -P 0 -T 0",
        )
        device.openAsync(args)

        return object : Session {
            override fun stop() {
                if (!stopping.compareAndSet(false, true)) return
                sessionState.closeQuietly()
                device.close()
                scope.cancel()
            }
        }
    }

    private suspend fun openSocketLoop(
        band: BandProfile,
        port: Int,
        sessionState: LiveSessionState,
        onAudioStatus: (String) -> Unit,
        onWaterfallStatus: (String) -> Unit,
        onAudioFrame: (FloatArray) -> Unit,
        onSignalLevel: (Float) -> Unit,
    ) {
        val socket = Socket()
        sessionState.socket = socket
        socket.tcpNoDelay = true
        connectWithRetry(socket, port)
        socket.soTimeout = 0

        val input = socket.getInputStream()
        val output = socket.getOutputStream()
        sessionState.output = output

        readFully(input, ByteArray(12))
        configureDriver(output, band)

        onAudioStatus(
            if (needsDirectSampling(band)) {
                "RTL-SDR active | HF direct sampling"
            } else {
                "RTL-SDR active | Quadrature sampling"
            },
        )
        onWaterfallStatus("Audio-derived waterfall from local IQ stream")

        val demodulator = RtlSdrIqDemodulator(onAudioFrame = onAudioFrame, onSignalLevel = onSignalLevel)
        val buffer = ByteArray(16 * 1024)
        while (true) {
            val read = input.read(buffer)
            if (read <= 0) break
            demodulator.pushInterleavedUnsignedIq(buffer, read)
        }
        demodulator.flush()
    }

    private suspend fun connectWithRetry(socket: Socket, port: Int) {
        var lastError: Throwable? = null
        repeat(40) { attempt ->
            runCatching {
                socket.connect(InetSocketAddress("127.0.0.1", port), 500)
            }.onSuccess {
                return
            }.onFailure { error ->
                lastError = error
                if (attempt < 39) {
                    delay(100L)
                }
            }
        }
        throw IllegalStateException(
            lastError?.message ?: "RTL-SDR local socket did not become ready",
            lastError,
        )
    }

    private fun configureDriver(output: OutputStream, band: BandProfile) {
        val directSampling = if (needsDirectSampling(band)) 2 else 0
        writeCommand(output, command = 0x09, parameter = directSampling)
        writeCommand(output, command = 0x01, parameter = band.ft8DialFrequencyHz.toInt())
        writeCommand(output, command = 0x02, parameter = RTL_INPUT_SAMPLE_RATE)
        writeCommand(output, command = 0x03, parameter = 0)
        writeCommand(output, command = 0x08, parameter = 0)
    }

    private fun needsDirectSampling(band: BandProfile): Boolean {
        return band.ft8DialFrequencyHz < 24_000_000L
    }

    private fun writeCommand(output: OutputStream, command: Int, parameter: Int) {
        val packet = ByteBuffer.allocate(5)
            .order(ByteOrder.BIG_ENDIAN)
            .put(command.toByte())
            .putInt(parameter)
            .array()
        output.write(packet)
        output.flush()
    }

    private fun readFully(input: InputStream, buffer: ByteArray) {
        var offset = 0
        while (offset < buffer.size) {
            val read = input.read(buffer, offset, buffer.size - offset)
            if (read <= 0) throw EOFException("RTL-SDR control socket closed during handshake")
            offset += read
        }
    }

    private fun findFreeTcpPort(): Int {
        ServerSocket(0).use { socket ->
            return socket.localPort
        }
    }

    private data class LiveSessionState(
        val device: SdrDevice,
        var socket: Socket? = null,
        var output: OutputStream? = null,
    ) {
        fun closeQuietly() {
            runCatching { writeExit() }
            runCatching { output?.close() }
            runCatching { socket?.close() }
        }

        private fun writeExit() {
            val exitPacket = ByteBuffer.allocate(5)
                .order(ByteOrder.BIG_ENDIAN)
                .put(0x7e.toByte())
                .putInt(0)
                .array()
            output?.write(exitPacket)
            output?.flush()
        }
    }

    private object NoopSession : Session {
        override fun stop() = Unit
    }
}
