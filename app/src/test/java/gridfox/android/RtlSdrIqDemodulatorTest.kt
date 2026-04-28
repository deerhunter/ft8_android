package gridfox.android

import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

class RtlSdrIqDemodulatorTest {
    @Test
    fun positiveUsbTonePassesAndMirroredToneIsSuppressed() {
        val positiveAudio = demodulateTone(frequencyHz = 1_000.0, negativeSideband = false)
        val mirroredAudio = demodulateTone(frequencyHz = 1_000.0, negativeSideband = true)

        val positiveRms = rms(positiveAudio)
        val mirroredRms = rms(mirroredAudio)
        val positiveTone = goertzelMagnitude(positiveAudio, RTL_AUDIO_SAMPLE_RATE, 1_000.0)
        val mirroredTone = goertzelMagnitude(mirroredAudio, RTL_AUDIO_SAMPLE_RATE, 1_000.0)

        assertTrue("Expected a usable USB audio tone, got RMS=$positiveRms", positiveRms > 0.08)
        assertTrue("Expected a clear 1 kHz tone from the positive sideband", positiveTone > 0.05)
        assertTrue(
            "Expected mirrored sideband suppression, got mirrored RMS=$mirroredRms vs positive RMS=$positiveRms",
            mirroredRms < positiveRms * 0.45,
        )
        assertTrue(
            "Expected mirrored tone suppression, got mirrored magnitude=$mirroredTone vs positive magnitude=$positiveTone",
            mirroredTone < positiveTone * 0.45,
        )
    }

    private fun demodulateTone(frequencyHz: Double, negativeSideband: Boolean): FloatArray {
        val collected = ArrayList<Float>()
        val demodulator = RtlSdrIqDemodulator(
            onAudioFrame = { frame ->
                for (sample in frame) {
                    collected += sample
                }
            },
            onSignalLevel = {},
        )

        val seconds = 1.2
        val sampleCount = (RTL_INPUT_SAMPLE_RATE * seconds).toInt()
        val iq = ByteArray(sampleCount * 2)
        for (index in 0 until sampleCount) {
            val phase = 2.0 * PI * frequencyHz * index / RTL_INPUT_SAMPLE_RATE.toDouble()
            val i = 0.6 * cos(phase)
            val q = if (negativeSideband) {
                -0.6 * sin(phase)
            } else {
                0.6 * sin(phase)
            }
            iq[index * 2] = toUnsignedIqByte(i)
            iq[index * 2 + 1] = toUnsignedIqByte(q)
        }

        demodulator.pushInterleavedUnsignedIq(iq)
        demodulator.flush()

        val discard = (RTL_AUDIO_SAMPLE_RATE * 0.15).toInt().coerceAtMost(collected.size)
        return collected.drop(discard).toFloatArray()
    }

    private fun toUnsignedIqByte(value: Double): Byte {
        val scaled = ((value * 127.0) + 127.5).roundToInt().coerceIn(0, 255)
        return scaled.toByte()
    }

    private fun rms(values: FloatArray): Double {
        if (values.isEmpty()) return 0.0
        var sum = 0.0
        for (value in values) {
            sum += value * value
        }
        return sqrt(sum / values.size)
    }

    private fun goertzelMagnitude(values: FloatArray, sampleRate: Int, targetHz: Double): Double {
        if (values.isEmpty()) return 0.0
        val omega = 2.0 * PI * targetHz / sampleRate.toDouble()
        val coeff = 2.0 * cos(omega)
        var q0 = 0.0
        var q1 = 0.0
        var q2 = 0.0
        for (value in values) {
            q0 = value + coeff * q1 - q2
            q2 = q1
            q1 = q0
        }
        val power = q1 * q1 + q2 * q2 - coeff * q1 * q2
        return sqrt(power / values.size.coerceAtLeast(1))
    }
}
