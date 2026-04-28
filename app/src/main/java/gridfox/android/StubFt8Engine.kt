package gridfox.android

import kotlin.random.Random

class StubFt8Engine {
    fun decodeSlot(
        slotStartUtcMillis: Long,
        band: BandProfile,
        sourceType: ReceiverSourceType,
        sourceLabel: String,
    ): List<GridFoxDecode> {
        val random = Random(slotStartUtcMillis / 15_000L + band.ft8DialFrequencyHz + sourceLabel.hashCode().toLong())
        val count = 4 + random.nextInt(5)
        return buildList {
            repeat(count) { index ->
                val seed = stationSeeds[random.nextInt(stationSeeds.size)]
                val isCq = random.nextFloat() > 0.28f
                val target = stationSeeds[random.nextInt(stationSeeds.size)]
                val report = listOf("-21", "-15", "-07", "-03", "+02", "R-09", "RR73", "73")[random.nextInt(8)]
                val message = when {
                    isCq && random.nextBoolean() -> "CQ ${seed.callsign} ${seed.grid}"
                    isCq -> "CQ DX ${seed.callsign} ${seed.grid}"
                    random.nextFloat() > 0.4f -> "${target.callsign} ${seed.callsign} $report"
                    else -> "${target.callsign} ${seed.callsign} ${seed.grid}"
                }
                val grid = extractGrid(message) ?: seed.grid
                val coords = gridToCoordinates(grid)
                add(
                    GridFoxDecode(
                        id = "$slotStartUtcMillis-${band.id}-${sourceType.name.lowercase()}-$index-${seed.callsign}",
                        timestampUtcMillis = slotStartUtcMillis + random.nextInt(14_000),
                        slotStartUtcMillis = slotStartUtcMillis,
                        bandId = band.id,
                        bandLabel = band.label,
                        sourceId = sourceType.name.lowercase(),
                        sourceLabel = sourceLabel,
                        snrDb = random.nextInt(-24, 11),
                        dtSeconds = ((random.nextInt(-45, 46)) / 100f),
                        audioOffsetHz = random.nextInt(180, 2_850),
                        messageText = message,
                        callsign = extractCallsign(message) ?: seed.callsign,
                        grid = grid,
                        latitude = coords?.first,
                        longitude = coords?.second,
                        isCq = isCq,
                    )
                )
            }
        }.sortedBy { it.audioOffsetHz }
    }

    private data class SeedStation(
        val callsign: String,
        val grid: String,
    )

    private companion object {
        val stationSeeds = listOf(
            SeedStation("K1ABC", "FN31"),
            SeedStation("LU1DZ", "GF05"),
            SeedStation("PY2ZZ", "GG66"),
            SeedStation("G4FOX", "IO91"),
            SeedStation("DL7QSO", "JO62"),
            SeedStation("F4VHF", "JN18"),
            SeedStation("EA3DX", "JN11"),
            SeedStation("OH2HAM", "KP20"),
            SeedStation("SV1RAD", "KM17"),
            SeedStation("ZS6FOX", "KG33"),
            SeedStation("VU2FT8", "MK82"),
            SeedStation("JA1CAT", "PM95"),
            SeedStation("VK3QRP", "QF22"),
            SeedStation("ZL1SNR", "RF73"),
            SeedStation("YB0DX", "OI33"),
            SeedStation("UA0AA", "PO89"),
            SeedStation("W6PAC", "CM87"),
            SeedStation("VE3CQ", "FN03"),
            SeedStation("XE1MX", "EK09"),
            SeedStation("CT1CQ", "IM58"),
        )
    }
}
