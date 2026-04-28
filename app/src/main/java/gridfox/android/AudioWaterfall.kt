package gridfox.android

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.log10

fun buildAudioWaterfallRow(
    frame: FloatArray,
    sampleRate: Int,
    targetBins: Int = 128,
    maxFrequencyHz: Float = 3_000f,
): FloatArray {
    if (frame.isEmpty() || sampleRate <= 0 || targetBins <= 0) return FloatArray(targetBins.coerceAtLeast(0))

    val powers = FloatArray(targetBins)
    val window = FloatArray(frame.size) { index ->
        val ratio = index.toDouble() / frame.size.coerceAtLeast(1).toDouble()
        (0.5 - 0.5 * cos(2.0 * PI * ratio)).toFloat()
    }

    for (binIndex in 0 until targetBins) {
        val frequencyHz = (binIndex.toFloat() / (targetBins - 1).coerceAtLeast(1)) * maxFrequencyHz
        val omega = 2.0 * PI * frequencyHz / sampleRate.toDouble()
        val coeff = (2.0 * cos(omega)).toFloat()
        var q0 = 0f
        var q1 = 0f
        var q2 = 0f
        for (sampleIndex in frame.indices) {
            q0 = frame[sampleIndex] * window[sampleIndex] + coeff * q1 - q2
            q2 = q1
            q1 = q0
        }
        val power = q1 * q1 + q2 * q2 - coeff * q1 * q2
        powers[binIndex] = (power / frame.size.coerceAtLeast(1)).coerceAtLeast(1e-9f)
    }

    val dbValues = FloatArray(targetBins) { index -> (10f * log10(powers[index])).coerceAtLeast(-120f) }
    val peak = dbValues.maxOrNull() ?: -120f
    return FloatArray(targetBins) { index ->
        ((dbValues[index] - peak + 42f) / 42f).coerceIn(0f, 1f)
    }
}
