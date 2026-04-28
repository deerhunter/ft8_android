package gridfox.android

import android.graphics.Paint
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.imageResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.roundToInt

private data class GeoPoint(
    val lon: Double,
    val lat: Double,
)

private data class GeoBounds(
    val minLon: Double,
    val maxLon: Double,
    val minLat: Double,
    val maxLat: Double,
)

private data class MapViewport(
    val scale: Float = 1f,
    val centerLon: Double = 0.0,
    val centerLat: Double = 0.0,
) {
    fun visibleBounds(): GeoBounds {
        val lonSpan = 360.0 / scale
        val latSpan = 180.0 / scale
        return GeoBounds(
            minLon = centerLon - lonSpan / 2.0,
            maxLon = centerLon + lonSpan / 2.0,
            minLat = centerLat - latSpan / 2.0,
            maxLat = centerLat + latSpan / 2.0,
        )
    }

    fun screenToGeo(offset: Offset, size: Size): GeoPoint {
        val bounds = visibleBounds()
        val lon = bounds.minLon + (offset.x / size.width) * (bounds.maxLon - bounds.minLon)
        val lat = bounds.maxLat - (offset.y / size.height) * (bounds.maxLat - bounds.minLat)
        return GeoPoint(lon = lon, lat = lat)
    }

    fun geoToScreen(point: GeoPoint, size: Size): Offset {
        val bounds = visibleBounds()
        val x = ((point.lon - bounds.minLon) / (bounds.maxLon - bounds.minLon) * size.width).toFloat()
        val y = ((bounds.maxLat - point.lat) / (bounds.maxLat - bounds.minLat) * size.height).toFloat()
        return Offset(x, y)
    }

    fun transform(centroid: Offset, pan: Offset, zoomChange: Float, size: IntSize): MapViewport {
        if (size.width == 0 || size.height == 0) return this

        val canvasSize = Size(size.width.toFloat(), size.height.toFloat())
        val anchor = screenToGeo(centroid, canvasSize)
        val nextScale = (scale * zoomChange).coerceIn(1f, 12f)
        val lonSpan = 360.0 / nextScale
        val latSpan = 180.0 / nextScale

        val centeredLon = anchor.lon - ((centroid.x / canvasSize.width) - 0.5f) * lonSpan
        val centeredLat = anchor.lat + ((centroid.y / canvasSize.height) - 0.5f) * latSpan

        val pannedLon = centeredLon - (pan.x / canvasSize.width) * lonSpan
        val pannedLat = centeredLat + (pan.y / canvasSize.height) * latSpan

        return MapViewport(
            scale = nextScale,
            centerLon = pannedLon,
            centerLat = pannedLat,
        ).clamp()
    }

    fun clamp(): MapViewport {
        val lonSpan = 360.0 / scale
        val latSpan = 180.0 / scale
        val halfLon = lonSpan / 2.0
        val halfLat = latSpan / 2.0

        val clampedLon = if (lonSpan >= 360.0) {
            0.0
        } else {
            centerLon.coerceIn(-180.0 + halfLon, 180.0 - halfLon)
        }

        val clampedLat = if (latSpan >= 180.0) {
            0.0
        } else {
            centerLat.coerceIn(-90.0 + halfLat, 90.0 - halfLat)
        }

        return copy(centerLon = clampedLon, centerLat = clampedLat)
    }
}

private enum class GridOverlayLevel(
    val label: String,
    val locatorLength: Int,
    val lonStep: Double,
    val latStep: Double,
) {
    FIELD("20x10 fields", 2, 20.0, 10.0),
    SQUARE("2x1 squares", 4, 2.0, 1.0),
}

@Composable
fun InteractiveHeardGridMap(
    entries: List<GridFoxDecode>,
    selectedId: String?,
    onSelectDecode: (String?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val resources = LocalContext.current.resources
    var viewport by remember { mutableStateOf(MapViewport()) }
    var canvasSize by remember { mutableStateOf(IntSize.Zero) }

    val basemap = remember(resources) {
        ImageBitmap.imageResource(resources, R.drawable.world_political_equirect)
    }
    val selectedDecode = remember(entries, selectedId) { entries.firstOrNull { it.id == selectedId } }
    val fieldCounts = remember(entries) { countHeardLocators(entries, 2) }
    val squareCounts = remember(entries) { countHeardLocators(entries, 4) }
    val labelPaint = remember {
        Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.argb(210, 236, 249, 242)
            textSize = 24f
        }
    }
    val infoText = remember(entries, squareCounts) {
        "${entries.size} mapped stations | ${squareCounts.size} grids heard"
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(320.dp)
            .background(Color(0xFF06120F), RoundedCornerShape(18.dp))
            .padding(10.dp),
    ) {
        Canvas(
            modifier = Modifier
                .fillMaxSize()
                .background(Color(0xFFEAEAEA), RoundedCornerShape(18.dp))
                .onSizeChanged { canvasSize = it }
                .pointerInput(canvasSize) {
                    detectDragGestures { change, dragAmount ->
                        change.consume()
                        viewport = viewport.transform(
                            centroid = Offset(canvasSize.width / 2f, canvasSize.height / 2f),
                            pan = dragAmount,
                            zoomChange = 1f,
                            size = canvasSize,
                        )
                    }
                }
                .pointerInput(canvasSize) {
                    detectTransformGestures { centroid, pan, zoom, _ ->
                        viewport = viewport.transform(centroid, pan, zoom, canvasSize)
                    }
                }
                .pointerInput(entries, selectedId, canvasSize, viewport) {
                    detectTapGestures { tap ->
                        if (canvasSize.width == 0 || canvasSize.height == 0) return@detectTapGestures

                        val size = Size(canvasSize.width.toFloat(), canvasSize.height.toFloat())
                        val nearest = entries.mapNotNull { decode ->
                            val lat = decode.latitude ?: return@mapNotNull null
                            val lon = decode.longitude ?: return@mapNotNull null
                            val point = viewport.geoToScreen(GeoPoint(lon = lon, lat = lat), size)
                            decode to point
                        }.minByOrNull { (_, point) ->
                            hypot(point.x - tap.x, point.y - tap.y)
                        }

                        if (nearest != null && hypot(nearest.second.x - tap.x, nearest.second.y - tap.y) < 26f) {
                            onSelectDecode(nearest.first.id)
                            return@detectTapGestures
                        }

                        val geo = viewport.screenToGeo(tap, size)
                        val targetLength = gridLevelForScale(viewport.scale).locatorLength
                        val targetCell = locatorAt(lat = geo.lat, lon = geo.lon, length = targetLength)
                        val fallback = entries
                            .filter { gridPrefix(it.grid, targetLength) == targetCell }
                            .maxByOrNull { it.timestampUtcMillis }
                        onSelectDecode(fallback?.id)
                    }
                },
        ) {
            val level = gridLevelForScale(viewport.scale)
            val heardCells = if (level == GridOverlayLevel.FIELD) fieldCounts else squareCounts

            drawBasemapImage(viewport, basemap)
            drawMapTint()
            drawGraticule(viewport)
            drawHeardGridCells(viewport, heardCells, selectedDecode?.grid, level)
            drawMaidenheadGrid(viewport, level, labelPaint, heardCells)
            drawDecodePoints(entries, selectedId, viewport)
            drawFrame()
        }

        Row(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .background(Color(0xAA082019), RoundedCornerShape(12.dp))
                .padding(horizontal = 8.dp, vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = infoText,
                color = Color(0xFFE0FFF3),
                style = MaterialTheme.typography.labelMedium,
            )
            Text(
                text = gridLevelForScale(viewport.scale).label,
                color = Color(0xFFC7F6E3),
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawBasemapImage(
    viewport: MapViewport,
    basemap: ImageBitmap,
) {
    val bounds = viewport.visibleBounds()
    val imageWidth = basemap.width
    val imageHeight = basemap.height

    val srcLeft = (((bounds.minLon + 180.0) / 360.0) * imageWidth).roundToInt().coerceIn(0, imageWidth - 1)
    val srcTop = (((90.0 - bounds.maxLat) / 180.0) * imageHeight).roundToInt().coerceIn(0, imageHeight - 1)
    val srcRight = (((bounds.maxLon + 180.0) / 360.0) * imageWidth).roundToInt().coerceIn(srcLeft + 1, imageWidth)
    val srcBottom = (((90.0 - bounds.minLat) / 180.0) * imageHeight).roundToInt().coerceIn(srcTop + 1, imageHeight)

    drawImage(
        image = basemap,
        srcOffset = IntOffset(srcLeft, srcTop),
        srcSize = IntSize(srcRight - srcLeft, srcBottom - srcTop),
        dstOffset = IntOffset.Zero,
        dstSize = IntSize(size.width.roundToInt().coerceAtLeast(1), size.height.roundToInt().coerceAtLeast(1)),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMapTint() {
    drawRect(Color(0x12061A13))
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawGraticule(viewport: MapViewport) {
    for (lon in -180..180 step 30) {
        val start = viewport.geoToScreen(GeoPoint(lon.toDouble(), 90.0), size)
        val end = viewport.geoToScreen(GeoPoint(lon.toDouble(), -90.0), size)
        drawLine(Color(0x2247D5A3), start, end, strokeWidth = 1f)
    }
    for (lat in -60..60 step 30) {
        val start = viewport.geoToScreen(GeoPoint(-180.0, lat.toDouble()), size)
        val end = viewport.geoToScreen(GeoPoint(180.0, lat.toDouble()), size)
        drawLine(Color(0x2247D5A3), start, end, strokeWidth = 1f)
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawHeardGridCells(
    viewport: MapViewport,
    heardCells: Map<String, Int>,
    selectedGrid: String?,
    level: GridOverlayLevel,
) {
    val selectedPrefix = gridPrefix(selectedGrid, level.locatorLength)
    val maxCount = heardCells.values.maxOrNull()?.coerceAtLeast(1) ?: 1

    heardCells.forEach { (locator, count) ->
        val cell = locatorToCell(locator) ?: return@forEach
        if (!cellIntersectsViewport(cell, viewport.visibleBounds())) return@forEach

        val topLeft = viewport.geoToScreen(GeoPoint(cell.minLon, cell.maxLat), size)
        val bottomRight = viewport.geoToScreen(GeoPoint(cell.maxLon, cell.minLat), size)
        val rectSize = Size(
            width = abs(bottomRight.x - topLeft.x),
            height = abs(bottomRight.y - topLeft.y),
        )
        val fillColor = if (locator == selectedPrefix) {
            Color(0x66FFD35B)
        } else {
            Color(0xAA2FD99A).copy(alpha = 0.16f + (count / maxCount.toFloat()) * 0.18f)
        }

        drawRect(
            color = fillColor,
            topLeft = Offset(minOf(topLeft.x, bottomRight.x), minOf(topLeft.y, bottomRight.y)),
            size = rectSize,
        )

        if (locator == selectedPrefix) {
            drawRect(
                color = Color(0xFFFFD35B),
                topLeft = Offset(minOf(topLeft.x, bottomRight.x), minOf(topLeft.y, bottomRight.y)),
                size = rectSize,
                style = Stroke(width = 2.2f),
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMaidenheadGrid(
    viewport: MapViewport,
    level: GridOverlayLevel,
    labelPaint: Paint,
    heardCells: Map<String, Int>,
) {
    val bounds = viewport.visibleBounds()
    val startLonIndex = floor((bounds.minLon + 180.0) / level.lonStep).toInt().coerceAtLeast(0)
    val endLonIndex = ceil((bounds.maxLon + 180.0) / level.lonStep).toInt()
        .coerceAtMost(if (level == GridOverlayLevel.FIELD) 18 else 180)
    val startLatIndex = floor((bounds.minLat + 90.0) / level.latStep).toInt().coerceAtLeast(0)
    val endLatIndex = ceil((bounds.maxLat + 90.0) / level.latStep).toInt()
        .coerceAtMost(if (level == GridOverlayLevel.FIELD) 18 else 180)

    for (index in startLonIndex..endLonIndex) {
        val lon = -180.0 + index * level.lonStep
        val start = viewport.geoToScreen(GeoPoint(lon, 90.0), size)
        val end = viewport.geoToScreen(GeoPoint(lon, -90.0), size)
        drawLine(
            color = if (level == GridOverlayLevel.FIELD) Color(0x663BF3B4) else Color(0x3347D5A3),
            start = start,
            end = end,
            strokeWidth = if (level == GridOverlayLevel.FIELD) 1.4f else 0.8f,
        )
    }

    for (index in startLatIndex..endLatIndex) {
        val lat = -90.0 + index * level.latStep
        val start = viewport.geoToScreen(GeoPoint(-180.0, lat), size)
        val end = viewport.geoToScreen(GeoPoint(180.0, lat), size)
        drawLine(
            color = if (level == GridOverlayLevel.FIELD) Color(0x663BF3B4) else Color(0x3347D5A3),
            start = start,
            end = end,
            strokeWidth = if (level == GridOverlayLevel.FIELD) 1.4f else 0.8f,
        )
    }

    if (level == GridOverlayLevel.FIELD) {
        for (lonIndex in startLonIndex until endLonIndex.coerceAtMost(18)) {
            for (latIndex in startLatIndex until endLatIndex.coerceAtMost(18)) {
                val locator = buildFieldLocator(lonIndex, latIndex)
                val cell = locatorToCell(locator) ?: continue
                val topLeft = viewport.geoToScreen(GeoPoint(cell.minLon, cell.maxLat), size)
                val bottomRight = viewport.geoToScreen(GeoPoint(cell.maxLon, cell.minLat), size)
                if (abs(bottomRight.x - topLeft.x) < 36f || abs(bottomRight.y - topLeft.y) < 24f) continue
                drawMapLabel(locator, topLeft, labelPaint)
            }
        }
    } else {
        heardCells.keys.forEach { locator ->
            val cell = locatorToCell(locator) ?: return@forEach
            if (!cellIntersectsViewport(cell, bounds)) return@forEach
            val topLeft = viewport.geoToScreen(GeoPoint(cell.minLon, cell.maxLat), size)
            val bottomRight = viewport.geoToScreen(GeoPoint(cell.maxLon, cell.minLat), size)
            if (abs(bottomRight.x - topLeft.x) < 58f || abs(bottomRight.y - topLeft.y) < 22f) return@forEach
            drawMapLabel(locator, topLeft, labelPaint)
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawDecodePoints(
    entries: List<GridFoxDecode>,
    selectedId: String?,
    viewport: MapViewport,
) {
    entries.forEach { decode ->
        val lat = decode.latitude ?: return@forEach
        val lon = decode.longitude ?: return@forEach
        val point = viewport.geoToScreen(GeoPoint(lon, lat), size)
        val selected = decode.id == selectedId

        drawCircle(
            color = if (selected) Color(0xFFFFCD57) else if (decode.isCq) Color(0xFF56F0B5) else Color(0xFF66B8FF),
            radius = if (selected) 8.5f else 5.4f,
            center = point,
        )

        if (selected) {
            drawCircle(
                color = Color(0x99FFF4C0),
                radius = 14f,
                center = point,
                style = Stroke(width = 2f),
            )
        }
    }
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawFrame() {
    drawRoundRect(
        color = Color(0x553AF3B4),
        style = Stroke(width = 2f),
    )
}

private fun androidx.compose.ui.graphics.drawscope.DrawScope.drawMapLabel(
    text: String,
    topLeft: Offset,
    paint: Paint,
) {
    drawContext.canvas.nativeCanvas.drawText(
        text,
        topLeft.x + 6f,
        topLeft.y + 24f,
        paint,
    )
}

private fun countHeardLocators(entries: List<GridFoxDecode>, length: Int): Map<String, Int> {
    return buildMap {
        entries.forEach { decode ->
            val locator = gridPrefix(decode.grid, length) ?: return@forEach
            put(locator, (get(locator) ?: 0) + 1)
        }
    }
}

private fun gridLevelForScale(scale: Float): GridOverlayLevel {
    return if (scale >= 1.9f) GridOverlayLevel.SQUARE else GridOverlayLevel.FIELD
}

private fun cellIntersectsViewport(cell: MaidenheadCell, bounds: GeoBounds): Boolean {
    return cell.maxLon >= bounds.minLon &&
        cell.minLon <= bounds.maxLon &&
        cell.maxLat >= bounds.minLat &&
        cell.minLat <= bounds.maxLat
}

private fun buildFieldLocator(lonIndex: Int, latIndex: Int): String {
    return buildString {
        append(('A'.code + lonIndex.coerceIn(0, 17)).toChar())
        append(('A'.code + latIndex.coerceIn(0, 17)).toChar())
    }
}
