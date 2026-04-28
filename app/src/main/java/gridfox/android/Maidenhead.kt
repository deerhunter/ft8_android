package gridfox.android

private val gridRegex = Regex("""\b([A-R]{2}\d{2}(?:[A-X]{2})?)\b""", RegexOption.IGNORE_CASE)
private val callsignRegex = Regex("""\b(?:CQ|DX|DE|RR73|73|R-?\d{2}|-?\d{2})\b|\b([A-Z0-9/]{3,})\b""", RegexOption.IGNORE_CASE)

data class MaidenheadCell(
    val locator: String,
    val minLat: Double,
    val maxLat: Double,
    val minLon: Double,
    val maxLon: Double,
)

fun gridToCoordinates(grid: String): Pair<Double, Double>? {
    val locator = grid.trim().uppercase()
    if (!locator.matches(Regex("""^[A-R]{2}\d{2}(?:[A-X]{2})?$"""))) return null

    var lon = -180.0 + (locator[0] - 'A') * 20.0 + (locator[2] - '0') * 2.0
    var lat = -90.0 + (locator[1] - 'A') * 10.0 + (locator[3] - '0')

    if (locator.length >= 6) {
        lon += (locator[4] - 'A') * (5.0 / 60.0)
        lat += (locator[5] - 'A') * (2.5 / 60.0)
        lon += 2.5 / 60.0
        lat += 1.25 / 60.0
    } else {
        lon += 1.0
        lat += 0.5
    }

    return lat to lon
}

fun extractGrid(message: String): String? {
    return gridRegex.find(message.uppercase())?.groupValues?.getOrNull(1)
}

fun extractCallsign(message: String): String? {
    val tokens = message.uppercase().split(" ")
    return tokens.firstOrNull {
        it.length >= 3 &&
            it.any(Char::isDigit) &&
            it.any(Char::isLetter) &&
            !it.startsWith("CQ") &&
            !it.startsWith("RR73")
    } ?: callsignRegex.find(message.uppercase())?.groupValues?.getOrNull(1)
}

fun gridPrefix(grid: String?, length: Int): String? {
    val normalized = grid?.trim()?.uppercase() ?: return null
    if (normalized.length < length) return null
    val prefix = normalized.take(length)
    return prefix.takeIf { it.matches(Regex("""^[A-R]{2}(?:\d{2})?(?:[A-X]{2})?$""")) }
}

fun locatorToCell(locator: String): MaidenheadCell? {
    val normalized = locator.trim().uppercase()
    if (!normalized.matches(Regex("""^[A-R]{2}(?:\d{2})?(?:[A-X]{2})?$"""))) return null

    var minLon = -180.0 + (normalized[0] - 'A') * 20.0
    var minLat = -90.0 + (normalized[1] - 'A') * 10.0
    var lonStep = 20.0
    var latStep = 10.0

    if (normalized.length >= 4) {
        minLon += (normalized[2] - '0') * 2.0
        minLat += (normalized[3] - '0') * 1.0
        lonStep = 2.0
        latStep = 1.0
    }

    if (normalized.length >= 6) {
        minLon += (normalized[4] - 'A') * (5.0 / 60.0)
        minLat += (normalized[5] - 'A') * (2.5 / 60.0)
        lonStep = 5.0 / 60.0
        latStep = 2.5 / 60.0
    }

    return MaidenheadCell(
        locator = normalized,
        minLat = minLat,
        maxLat = minLat + latStep,
        minLon = minLon,
        maxLon = minLon + lonStep,
    )
}

fun locatorAt(lat: Double, lon: Double, length: Int): String? {
    if (lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    if (length != 2 && length != 4 && length != 6) return null

    val safeLon = if (lon == 180.0) 179.999999 else lon
    val safeLat = if (lat == 90.0) 89.999999 else lat
    val normalizedLon = safeLon + 180.0
    val normalizedLat = safeLat + 90.0

    val fieldLon = (normalizedLon / 20.0).toInt().coerceIn(0, 17)
    val fieldLat = (normalizedLat / 10.0).toInt().coerceIn(0, 17)

    val builder = StringBuilder()
    builder.append(('A'.code + fieldLon).toChar())
    builder.append(('A'.code + fieldLat).toChar())

    if (length >= 4) {
        val squareLon = ((normalizedLon % 20.0) / 2.0).toInt().coerceIn(0, 9)
        val squareLat = ((normalizedLat % 10.0) / 1.0).toInt().coerceIn(0, 9)
        builder.append(('0'.code + squareLon).toChar())
        builder.append(('0'.code + squareLat).toChar())
    }

    if (length >= 6) {
        val subsquareLon = (((normalizedLon % 2.0) / (5.0 / 60.0)).toInt()).coerceIn(0, 23)
        val subsquareLat = (((normalizedLat % 1.0) / (2.5 / 60.0)).toInt()).coerceIn(0, 23)
        builder.append(('A'.code + subsquareLon).toChar())
        builder.append(('A'.code + subsquareLat).toChar())
    }

    return builder.toString()
}
