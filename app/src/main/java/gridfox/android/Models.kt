package gridfox.android

import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter

enum class AppScreen(val label: String) {
    RX("RX"),
    MAP("Map"),
    JOURNAL("Journal"),
}

enum class ReceiverSourceType(val label: String, val description: String) {
    DEMO("Sample Replay", "Offline replay of real FT8 capture through the native decoder"),
    KIWI("Public KiwiSDR", "Live internet KiwiSDR sources with real audio, waterfall and FT8 decoding"),
    RTL_USB("RTL-SDR USB", "Direct USB RTL-SDR reception on the phone with local FT8 audio demodulation"),
}

enum class JournalTimeScope(val label: String, val windowMillis: Long?) {
    ALL("All", null),
    LAST_15_MIN("15m", 15 * 60 * 1000L),
    LAST_HOUR("1h", 60 * 60 * 1000L),
    LAST_DAY("24h", 24 * 60 * 60 * 1000L),
}

data class BandProfile(
    val id: String,
    val label: String,
    val ft8DialFrequencyHz: Long,
    val regionNote: String = "",
)

data class KiwiStation(
    val id: String,
    val name: String,
    val location: String,
    val url: String,
    val note: String = "",
)

data class GridFoxDecode(
    val id: String,
    val timestampUtcMillis: Long,
    val slotStartUtcMillis: Long,
    val bandId: String,
    val bandLabel: String,
    val sourceId: String,
    val sourceLabel: String,
    val snrDb: Int,
    val dtSeconds: Float,
    val audioOffsetHz: Int,
    val messageText: String,
    val callsign: String?,
    val grid: String?,
    val latitude: Double?,
    val longitude: Double?,
    val isCq: Boolean,
)

data class ReceiverRuntimeState(
    val sourceHeadline: String = "Ready",
    val audioStatus: String = "Idle",
    val waterfallStatus: String = "Idle",
    val timeStatus: String = "Waiting",
    val signalLevel: Float = 0f,
    val slotProgress: Float = 0f,
    val currentSlotUtcMillis: Long = 0L,
    val waterfallRows: List<FloatArray> = emptyList(),
    val lastDecodeSummary: String = "No decodes yet",
)

data class GridFoxUiState(
    val screen: AppScreen = AppScreen.RX,
    val running: Boolean = false,
    val selectedBand: BandProfile = defaultBands.first { it.id == "20m" },
    val sourceType: ReceiverSourceType = ReceiverSourceType.DEMO,
    val selectedStationId: String = defaultKiwiStations().first().id,
    val runtime: ReceiverRuntimeState = ReceiverRuntimeState(
        sourceHeadline = "Sample replay ready",
        audioStatus = "Native decoder armed",
        waterfallStatus = "Awaiting start",
        timeStatus = "UTC slot idle",
    ),
    val liveDecodes: List<GridFoxDecode> = emptyList(),
    val journalEntries: List<GridFoxDecode> = emptyList(),
    val journalQuery: String = "",
    val journalBandFilter: String? = null,
    val journalTimeScope: JournalTimeScope = JournalTimeScope.ALL,
    val selectedMapDecodeId: String? = null,
)

val defaultBands = listOf(
    BandProfile("160m", "160m", 1_840_000L),
    BandProfile("80m", "80m", 3_573_000L),
    BandProfile("60m", "60m", 5_357_000L, "Region-dependent allocations"),
    BandProfile("40m", "40m", 7_074_000L),
    BandProfile("30m", "30m", 10_136_000L),
    BandProfile("20m", "20m", 14_074_000L),
    BandProfile("17m", "17m", 18_100_000L),
    BandProfile("15m", "15m", 21_074_000L),
    BandProfile("12m", "12m", 24_915_000L),
    BandProfile("10m", "10m", 28_074_000L),
    BandProfile("6m", "6m", 50_313_000L),
    BandProfile("2m", "2m", 144_174_000L),
)

private val timeFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm:ss")
    .withZone(ZoneOffset.UTC)

fun BandProfile.frequencyLabel(): String {
    return if (ft8DialFrequencyHz >= 1_000_000L) {
        String.format("%.3f MHz", ft8DialFrequencyHz / 1_000_000.0)
    } else {
        String.format("%.3f kHz", ft8DialFrequencyHz / 1_000.0)
    }
}

fun formatUtcTime(millis: Long): String = timeFormatter.format(Instant.ofEpochMilli(millis))

fun List<GridFoxDecode>.filtered(
    query: String,
    bandFilter: String?,
    timeScope: JournalTimeScope,
    nowUtcMillis: Long = System.currentTimeMillis(),
): List<GridFoxDecode> {
    val normalizedQuery = query.trim().lowercase()
    val earliestAllowed = timeScope.windowMillis?.let { nowUtcMillis - it }
    return asSequence()
        .filter { bandFilter == null || it.bandId == bandFilter }
        .filter { earliestAllowed == null || it.timestampUtcMillis >= earliestAllowed }
        .filter {
            normalizedQuery.isBlank() ||
                it.messageText.lowercase().contains(normalizedQuery) ||
                (it.callsign?.lowercase()?.contains(normalizedQuery) == true) ||
                (it.grid?.lowercase()?.contains(normalizedQuery) == true)
        }
        .sortedByDescending { it.timestampUtcMillis }
        .toList()
}
