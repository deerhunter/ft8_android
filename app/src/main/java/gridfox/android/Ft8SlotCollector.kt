package gridfox.android

class Ft8SlotCollector(
    private val sampleRate: Int = 12_000,
    private val slotDurationMillis: Long = 15_000L,
    private val onSlotReady: (slotStartUtcMillis: Long, samples: FloatArray) -> Unit,
) {
    private val targetSamples = ((sampleRate * slotDurationMillis) / 1000L).toInt()
    private var currentSlotStartUtcMillis: Long? = null
    private var currentSlotIsPartial = true
    private var writeIndex = 0
    private var buffer = FloatArray(targetSamples)

    @Synchronized
    fun push(frame: FloatArray, receivedAtUtcMillis: Long = System.currentTimeMillis()) {
        if (frame.isEmpty()) return

        val frameDurationMillis = (frame.size * 1_000.0) / sampleRate
        var frameCursorUtcMillis = receivedAtUtcMillis - frameDurationMillis
        var sourceIndex = 0

        while (sourceIndex < frame.size) {
            val slotStart = (frameCursorUtcMillis.toLong() / slotDurationMillis) * slotDurationMillis
            val slotEnd = slotStart + slotDurationMillis

            if (currentSlotStartUtcMillis == null || currentSlotStartUtcMillis != slotStart) {
                finalizeCurrentSlotIfReady()
                currentSlotStartUtcMillis = slotStart
                currentSlotIsPartial = (frameCursorUtcMillis - slotStart) > 3.0
                writeIndex = 0
                buffer = FloatArray(targetSamples)
            }

            val samplesUntilBoundary = (((slotEnd - frameCursorUtcMillis) * sampleRate) / 1_000.0)
                .toInt()
                .coerceAtLeast(1)
            val available = frame.size - sourceIndex
            val capacity = targetSamples - writeIndex
            val chunkSize = minOf(samplesUntilBoundary, available, capacity)
            if (chunkSize <= 0) {
                finalizeCurrentSlotIfReady()
                currentSlotStartUtcMillis = null
                currentSlotIsPartial = true
                writeIndex = 0
                buffer = FloatArray(targetSamples)
                continue
            }

            frame.copyInto(
                destination = buffer,
                destinationOffset = writeIndex,
                startIndex = sourceIndex,
                endIndex = sourceIndex + chunkSize,
            )
            writeIndex += chunkSize
            sourceIndex += chunkSize
            frameCursorUtcMillis += (chunkSize * 1_000.0) / sampleRate

            if (writeIndex >= targetSamples) {
                finalizeCurrentSlotIfReady()
                currentSlotStartUtcMillis = null
                currentSlotIsPartial = true
                writeIndex = 0
                buffer = FloatArray(targetSamples)
            }
        }
    }

    @Synchronized
    fun reset() {
        currentSlotStartUtcMillis = null
        currentSlotIsPartial = true
        writeIndex = 0
        buffer = FloatArray(targetSamples)
    }

    @Synchronized
    fun flushIfComplete() {
        finalizeCurrentSlotIfReady()
        writeIndex = 0
    }

    private fun finalizeCurrentSlotIfReady() {
        val slotStart = currentSlotStartUtcMillis ?: return
        if (currentSlotIsPartial) return
        if (writeIndex < targetSamples * 0.70f) return
        onSlotReady(slotStart, buffer.copyOf(writeIndex))
    }
}
