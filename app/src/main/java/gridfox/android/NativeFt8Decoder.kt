package gridfox.android

object NativeFt8Decoder {
    private val loadError: Throwable? by lazy {
        runCatching { System.loadLibrary("gridfox_ft8") }.exceptionOrNull()
    }

    fun availabilityErrorMessage(): String? {
        val error = loadError ?: return null
        return error.message?.takeIf { it.isNotBlank() } ?: error.javaClass.simpleName
    }

    fun decodeSlot(samples: FloatArray, sampleRate: Int = 12_000, maxIterations: Int = 25): List<NativeFt8Decode> {
        if (loadError != null) return emptyList()
        val rawLines = runCatching { nativeDecodeSlotLines(samples, sampleRate, maxIterations) }.getOrNull() ?: return emptyList()
        return rawLines.mapNotNull { line ->
            val parts = line.split("|", limit = 5)
            if (parts.size != 5) return@mapNotNull null
            NativeFt8Decode(
                snrDb = parts[0].toIntOrNull() ?: return@mapNotNull null,
                dtSeconds = parts[1].toFloatOrNull() ?: return@mapNotNull null,
                audioOffsetHz = parts[2].toIntOrNull() ?: return@mapNotNull null,
                candidateScore = parts[3].toIntOrNull() ?: return@mapNotNull null,
                messageText = parts[4],
            )
        }
    }

    private external fun nativeDecodeSlotLines(samples: FloatArray, sampleRate: Int, maxIterations: Int): Array<String>?
}

data class NativeFt8Decode(
    val snrDb: Int,
    val dtSeconds: Float,
    val audioOffsetHz: Int,
    val candidateScore: Int,
    val messageText: String,
)
