package gridfox.android

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

const val RTL_INPUT_SAMPLE_RATE = 240_000
const val RTL_AUDIO_SAMPLE_RATE = 12_000

class RtlSdrIqDemodulator(
    private val onAudioFrame: (FloatArray) -> Unit,
    private val onSignalLevel: (Float) -> Unit,
) {
    private val decimator = ComplexFirDecimator(
        decimation = 20,
        taps = designLowPassTaps(
            sampleRate = RTL_INPUT_SAMPLE_RATE.toFloat(),
            cutoffHz = 4_200f,
            tapCount = 181,
        ),
    )
    private val usbFilter = ComplexFirFilter(
        realTaps = designUsbBandpassRealTaps(
            sampleRate = RTL_AUDIO_SAMPLE_RATE.toFloat(),
            lowCutHz = 180f,
            highCutHz = 3_100f,
            tapCount = 81,
        ),
        imagTaps = designUsbBandpassImagTaps(
            sampleRate = RTL_AUDIO_SAMPLE_RATE.toFloat(),
            lowCutHz = 180f,
            highCutHz = 3_100f,
            tapCount = 81,
        ),
    )

    private val audioFrameBuffer = FloatArray(1_200)
    private var audioFrameIndex = 0
    private var pendingByte = -1
    private var dcI = 0f
    private var dcQ = 0f

    fun pushInterleavedUnsignedIq(buffer: ByteArray, length: Int = buffer.size) {
        var index = 0
        if (pendingByte >= 0 && length > 0) {
            processUnsignedSamplePair(pendingByte, buffer[0].toInt() and 0xFF)
            pendingByte = -1
            index = 1
        }

        while (index + 1 < length) {
            val iByte = buffer[index].toInt() and 0xFF
            val qByte = buffer[index + 1].toInt() and 0xFF
            processUnsignedSamplePair(iByte, qByte)
            index += 2
        }

        if (index < length) {
            pendingByte = buffer[index].toInt() and 0xFF
        }
    }

    fun flush() {
        if (audioFrameIndex <= 0) return
        emitAudioFrame(audioFrameBuffer.copyOf(audioFrameIndex))
        audioFrameIndex = 0
    }

    private fun processUnsignedSamplePair(iByte: Int, qByte: Int) {
        var i = ((iByte - 127.5f) / 128f)
        var q = ((qByte - 127.5f) / 128f)

        dcI += (i - dcI) * 0.0004f
        dcQ += (q - dcQ) * 0.0004f
        i -= dcI
        q -= dcQ

        val decimated = decimator.push(i, q) ?: return
        val filtered = usbFilter.push(decimated.first, decimated.second)
        appendAudioSample(filtered.first.coerceIn(-1.25f, 1.25f))
    }

    private fun appendAudioSample(sample: Float) {
        audioFrameBuffer[audioFrameIndex] = sample
        audioFrameIndex += 1
        if (audioFrameIndex >= audioFrameBuffer.size) {
            emitAudioFrame(audioFrameBuffer.copyOf())
            audioFrameIndex = 0
        }
    }

    private fun emitAudioFrame(frame: FloatArray) {
        if (frame.isEmpty()) return
        val rms = frameRms(frame)
        val scale = if (rms > 0.45f) 0.45f / rms else 1f
        if (scale != 1f) {
            for (index in frame.indices) {
                frame[index] = (frame[index] * scale).coerceIn(-1f, 1f)
            }
        }
        onSignalLevel(frameRms(frame))
        onAudioFrame(frame)
    }
}

private class ComplexFirDecimator(
    private val decimation: Int,
    taps: FloatArray,
) {
    private val tapCount = taps.size
    private val coeffs = taps
    private val iHistory = FloatArray(tapCount)
    private val qHistory = FloatArray(tapCount)
    private var writeIndex = 0
    private var phase = 0

    fun push(i: Float, q: Float): Pair<Float, Float>? {
        iHistory[writeIndex] = i
        qHistory[writeIndex] = q
        writeIndex = (writeIndex + 1) % tapCount

        phase += 1
        if (phase < decimation) {
            return null
        }
        phase = 0

        var sumI = 0f
        var sumQ = 0f
        var historyIndex = (writeIndex - 1 + tapCount) % tapCount
        for (tapIndex in coeffs.indices) {
            val coeff = coeffs[tapIndex]
            sumI += coeff * iHistory[historyIndex]
            sumQ += coeff * qHistory[historyIndex]
            historyIndex -= 1
            if (historyIndex < 0) historyIndex = tapCount - 1
        }
        return sumI to sumQ
    }
}

private class ComplexFirFilter(
    private val realTaps: FloatArray,
    private val imagTaps: FloatArray,
) {
    private val tapCount = realTaps.size
    private val iHistory = FloatArray(tapCount)
    private val qHistory = FloatArray(tapCount)
    private var writeIndex = 0

    fun push(i: Float, q: Float): Pair<Float, Float> {
        iHistory[writeIndex] = i
        qHistory[writeIndex] = q
        writeIndex = (writeIndex + 1) % tapCount

        var outI = 0f
        var outQ = 0f
        var historyIndex = (writeIndex - 1 + tapCount) % tapCount
        for (tapIndex in realTaps.indices) {
            val tapReal = realTaps[tapIndex]
            val tapImag = imagTaps[tapIndex]
            val sampleI = iHistory[historyIndex]
            val sampleQ = qHistory[historyIndex]
            outI += tapReal * sampleI - tapImag * sampleQ
            outQ += tapReal * sampleQ + tapImag * sampleI
            historyIndex -= 1
            if (historyIndex < 0) historyIndex = tapCount - 1
        }
        return outI to outQ
    }
}

private fun designLowPassTaps(
    sampleRate: Float,
    cutoffHz: Float,
    tapCount: Int,
): FloatArray {
    val taps = FloatArray(tapCount)
    val normalizedCutoff = cutoffHz / sampleRate
    val middle = (tapCount - 1) / 2.0f
    var gain = 0.0
    for (index in 0 until tapCount) {
        val offset = index - middle
        val sinc = if (offset == 0f) {
            2f * normalizedCutoff
        } else {
            val angle = (2f * PI.toFloat() * normalizedCutoff * offset)
            (sin(angle.toDouble()).toFloat() / (PI.toFloat() * offset))
        }
        val window = blackman(index, tapCount)
        val value = sinc * window
        taps[index] = value
        gain += value.toDouble()
    }
    if (gain != 0.0) {
        for (index in taps.indices) {
            taps[index] = (taps[index] / gain.toFloat())
        }
    }
    return taps
}

private fun designUsbBandpassRealTaps(
    sampleRate: Float,
    lowCutHz: Float,
    highCutHz: Float,
    tapCount: Int,
): FloatArray {
    val taps = FloatArray(tapCount)
    val bandwidthHz = (highCutHz - lowCutHz).coerceAtLeast(100f)
    val centerHz = (lowCutHz + highCutHz) * 0.5f
    val prototype = designLowPassTaps(sampleRate, bandwidthHz * 0.5f, tapCount)
    val middle = (tapCount - 1) / 2.0f
    for (index in 0 until tapCount) {
        val offset = index - middle
        val phase = (2.0 * PI * centerHz * offset / sampleRate).toFloat()
        taps[index] = prototype[index] * cos(phase.toDouble()).toFloat()
    }
    return taps
}

private fun designUsbBandpassImagTaps(
    sampleRate: Float,
    lowCutHz: Float,
    highCutHz: Float,
    tapCount: Int,
): FloatArray {
    val taps = FloatArray(tapCount)
    val bandwidthHz = (highCutHz - lowCutHz).coerceAtLeast(100f)
    val centerHz = (lowCutHz + highCutHz) * 0.5f
    val prototype = designLowPassTaps(sampleRate, bandwidthHz * 0.5f, tapCount)
    val middle = (tapCount - 1) / 2.0f
    for (index in 0 until tapCount) {
        val offset = index - middle
        val phase = (2.0 * PI * centerHz * offset / sampleRate).toFloat()
        taps[index] = prototype[index] * sin(phase.toDouble()).toFloat()
    }
    return taps
}

private fun blackman(index: Int, length: Int): Float {
    if (length <= 1) return 1f
    val ratio = index.toDouble() / (length - 1).toDouble()
    return (
        0.42 -
            0.5 * cos(2.0 * PI * ratio) +
            0.08 * cos(4.0 * PI * ratio)
        ).toFloat()
}

private fun frameRms(frame: FloatArray): Float {
    if (frame.isEmpty()) return 0f
    var sum = 0.0
    for (sample in frame) {
        sum += sample * sample
    }
    return sqrt(sum / frame.size).toFloat().coerceIn(0f, 1f)
}
