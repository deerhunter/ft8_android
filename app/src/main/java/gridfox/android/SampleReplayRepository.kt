package gridfox.android

import android.app.Application
import java.io.BufferedInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

data class SampleReplaySlot(
    val id: String,
    val label: String,
    val sampleRate: Int,
    val samples: FloatArray,
)

class SampleReplayRepository(private val application: Application) {
    private val descriptors = listOf(
        "websdr_test10.wav" to "WebSDR Sample 10",
        "websdr_test11.wav" to "WebSDR Sample 11",
        "191111_110130.wav" to "20m Busy Sample",
    )

    fun loadSlots(): List<SampleReplaySlot> {
        return descriptors.map { (fileName, label) ->
            application.assets.open("ft8_samples/$fileName").use { input ->
                val buffered = BufferedInputStream(input)
                val header = ByteArray(44)
                val headerCount = buffered.read(header)
                require(headerCount >= 44) { "Invalid WAV header for $fileName" }
                require(String(header.copyOfRange(0, 4)) == "RIFF" && String(header.copyOfRange(8, 12)) == "WAVE") {
                    "Unsupported WAV asset: $fileName"
                }
                val channels = ByteBuffer.wrap(header, 22, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                val sampleRate = ByteBuffer.wrap(header, 24, 4).order(ByteOrder.LITTLE_ENDIAN).int
                val bitsPerSample = ByteBuffer.wrap(header, 34, 2).order(ByteOrder.LITTLE_ENDIAN).short.toInt()
                require(channels == 1 && bitsPerSample == 16) { "Only mono 16-bit PCM WAV is supported" }

                val audioBytes = buffered.readBytes()
                val sampleCount = audioBytes.size / 2
                val samples = FloatArray(sampleCount)
                var offset = 0
                repeat(sampleCount) { index ->
                    val low = audioBytes[offset].toInt() and 0xFF
                    val high = audioBytes[offset + 1].toInt()
                    samples[index] = ((high shl 8) or low).toShort() / 32768f
                    offset += 2
                }
                SampleReplaySlot(
                    id = fileName.substringBefore('.'),
                    label = label,
                    sampleRate = sampleRate,
                    samples = samples,
                )
            }
        }
    }
}
