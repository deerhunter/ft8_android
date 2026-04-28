package gridfox.android

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import java.net.URI
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.TimeUnit
import kotlin.math.absoluteValue

class KiwiStreamClient {
    interface Session {
        fun stop()
    }

    fun connect(
        station: KiwiStation,
        band: BandProfile,
        onSourceHeadline: (String) -> Unit,
        onAudioStatus: (String) -> Unit,
        onWaterfallStatus: (String) -> Unit,
        onAudioFrame: (FloatArray) -> Unit,
        onWaterfallRow: (FloatArray) -> Unit,
        onSignalLevel: (Float) -> Unit,
        onFailure: (String) -> Unit,
    ): Session {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val client = OkHttpClient.Builder()
            .readTimeout(0, TimeUnit.MILLISECONDS)
            .connectTimeout(10, TimeUnit.SECONDS)
            .build()

        val frequencyKHz = band.ft8DialFrequencyHz / 1000.0
        val stopping = AtomicBoolean(false)
        onSourceHeadline("${station.name} | ${band.label} | ${formatFreq(frequencyKHz)} kHz")
        onAudioStatus("Connecting audio...")
        onWaterfallStatus("Connecting waterfall...")

        val audioRequest = Request.Builder().url(buildKiwiWebSocketUrl(station.url, "SND")).build()
        val waterfallRequest = Request.Builder().url(buildKiwiWebSocketUrl(station.url, "W/F")).build()

        var audioSocket: WebSocket? = null
        var waterfallSocket: WebSocket? = null

        val audioListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                audioSocket = webSocket
                onAudioStatus("Audio connected")
                sendKiwiAudioInit(webSocket)
                sendKiwiAudioTuning(webSocket, frequencyKHz)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.size < 4) return
                when (String(data.copyOfRange(0, 3), Charsets.US_ASCII)) {
                    "MSG" -> handleKiwiMessage(data)?.let(onFailure)
                    "SND" -> {
                        val frame = decodeKiwiAudio(data)
                        if (frame.isNotEmpty()) {
                            onAudioFrame(frame)
                            onSignalLevel(frameRms(frame))
                        }
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!stopping.get()) onAudioStatus("Audio closed")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!stopping.get()) onFailure(t.message ?: "Audio connection failed")
            }
        }

        val waterfallListener = object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                waterfallSocket = webSocket
                onWaterfallStatus("Waterfall connected")
                sendKiwiWaterfallInit(webSocket)
                sendKiwiWaterfallTuning(webSocket, frequencyKHz)
            }

            override fun onMessage(webSocket: WebSocket, bytes: ByteString) {
                val data = bytes.toByteArray()
                if (data.size < 4) return
                when (String(data.copyOfRange(0, 3), Charsets.US_ASCII)) {
                    "MSG" -> handleKiwiMessage(data)?.let(onWaterfallStatus)
                    "W/F" -> {
                        val row = decodeKiwiWaterfall(data, 128)
                        if (row.isNotEmpty()) onWaterfallRow(row)
                    }
                }
            }

            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                if (!stopping.get()) onWaterfallStatus("Waterfall closed")
            }

            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                if (!stopping.get()) onWaterfallStatus(t.message ?: "Waterfall connection failed")
            }
        }

        audioSocket = client.newWebSocket(audioRequest, audioListener)
        waterfallSocket = client.newWebSocket(waterfallRequest, waterfallListener)

        scope.launch {
            while (true) {
                delay(1_000L)
                audioSocket?.send("SET keepalive")
                waterfallSocket?.send("SET keepalive")
            }
        }

        return object : Session {
            override fun stop() {
                stopping.set(true)
                audioSocket?.cancel()
                waterfallSocket?.cancel()
                scope.cancel()
                client.dispatcher.executorService.shutdown()
                client.connectionPool.evictAll()
            }
        }
    }

    private fun sendKiwiAudioInit(webSocket: WebSocket) {
        webSocket.send("SET auth t=kiwi p=")
        webSocket.send("SET ident_user=GridFox")
        webSocket.send("SET compression=0")
        webSocket.send("SET AR OK in=12000 out=12000")
        webSocket.send("SET agc=1 hang=0 thresh=-100 slope=6 decay=1000 manGain=50")
        webSocket.send("SET squelch=0 max=0")
        webSocket.send("SET genattn=0")
        webSocket.send("SET gen=0 mix=-1")
        webSocket.send("SET keepalive")
    }

    private fun sendKiwiAudioTuning(webSocket: WebSocket, frequencyKHz: Double) {
        webSocket.send("SET mod=usb low_cut=300 high_cut=3000 freq=${formatFreq(frequencyKHz)}")
    }

    private fun sendKiwiWaterfallInit(webSocket: WebSocket) {
        webSocket.send("SET auth t=kiwi p=")
        webSocket.send("SET ident_user=GridFox")
        webSocket.send("SET maxdb=-10 mindb=-110")
        webSocket.send("SET wf_comp=0")
        webSocket.send("SET wf_speed=4")
        webSocket.send("SET interp=13")
        webSocket.send("SET keepalive")
    }

    private fun sendKiwiWaterfallTuning(webSocket: WebSocket, frequencyKHz: Double) {
        webSocket.send("SET zoom=10 cf=${formatFreq(frequencyKHz)}")
    }

    private fun handleKiwiMessage(data: ByteArray): String? {
        val payload = data.copyOfRange(4, data.size).toString(Charsets.UTF_8)
        return when {
            payload.contains("too_busy") -> "Receiver is busy"
            payload.contains("badp=1") -> "KiwiSDR rejected the connection"
            payload.contains("down=1") -> "KiwiSDR is down"
            else -> null
        }
    }

    private fun decodeKiwiAudio(data: ByteArray): FloatArray {
        if (data.size <= 16) return FloatArray(0)
        val audio = data.copyOfRange(16, data.size)
        val sampleCount = audio.size / 2
        val frame = FloatArray(sampleCount)
        var offset = 0
        repeat(sampleCount) { index ->
            val high = audio[offset].toInt()
            val low = audio[offset + 1].toInt() and 0xFF
            val sample = ((high shl 8) or low).toShort() / 32768f
            frame[index] = sample
            offset += 2
        }
        return frame
    }

    private fun decodeKiwiWaterfall(data: ByteArray, targetBins: Int): FloatArray {
        if (data.size <= 12) return FloatArray(0)
        val raw = data.copyOfRange(12, data.size)
        if (raw.isEmpty()) return FloatArray(0)
        val intensity = FloatArray(raw.size) { index ->
            (1f - ((raw[index].toInt() and 0xFF) / 255f)).coerceIn(0f, 1f)
        }
        return downsample(intensity, targetBins)
    }

    private fun downsample(values: FloatArray, targetBins: Int): FloatArray {
        if (values.isEmpty()) return FloatArray(0)
        if (values.size == targetBins) return values
        val output = FloatArray(targetBins)
        for (index in 0 until targetBins) {
            val start = (index * values.size) / targetBins
            val end = (((index + 1) * values.size) / targetBins).coerceAtLeast(start + 1)
            var maxValue = 0f
            for (sampleIndex in start until end.coerceAtMost(values.size)) {
                if (values[sampleIndex] > maxValue) maxValue = values[sampleIndex]
            }
            output[index] = maxValue
        }
        return output
    }

    private fun buildKiwiWebSocketUrl(baseUrl: String, streamName: String): String {
        val uri = URI(baseUrl)
        val scheme = if (uri.scheme.equals("https", ignoreCase = true)) "wss" else "ws"
        val host = uri.host ?: error("Invalid KiwiSDR URL")
        val portPart = if (uri.port != -1) ":${uri.port}" else ""
        val pathPrefix = uri.path.trimEnd('/').takeIf { it.isNotBlank() } ?: ""
        val sessionId = (System.currentTimeMillis() / 1000L % 100000000L).absoluteValue
        return "$scheme://$host$portPart$pathPrefix/$sessionId/$streamName"
    }

    private fun formatFreq(valueKHz: Double): String {
        return String.format(Locale.US, "%.3f", valueKHz)
    }

    private fun frameRms(frame: FloatArray): Float {
        if (frame.isEmpty()) return 0f
        var sum = 0.0
        for (sample in frame) {
            sum += sample * sample
        }
        return kotlin.math.sqrt(sum / frame.size).toFloat().coerceIn(0f, 1f)
    }
}
