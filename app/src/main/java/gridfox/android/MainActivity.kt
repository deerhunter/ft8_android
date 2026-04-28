@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package gridfox.android

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.spring
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallTopAppBar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.collectAsState
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent {
            GridFoxTheme {
                Surface(modifier = Modifier.fillMaxSize()) {
                    GridFoxApp()
                }
            }
        }
    }
}

@Composable
private fun GridFoxApp(viewModel: GridFoxViewModel = viewModel()) {
    val uiState by viewModel.uiState.collectAsState()
    var showBandDialog by remember { mutableStateOf(false) }
    var showSourceDialog by remember { mutableStateOf(false) }

    val filteredJournal = remember(
        uiState.journalEntries,
        uiState.journalQuery,
        uiState.journalBandFilter,
        uiState.journalTimeScope,
    ) {
        uiState.journalEntries.filtered(
            query = uiState.journalQuery,
            bandFilter = uiState.journalBandFilter,
            timeScope = uiState.journalTimeScope,
        )
    }
    val mappableEntries = remember(filteredJournal) { filteredJournal.filter { it.latitude != null && it.longitude != null } }

    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = {
                    Column {
                        Text("GridFox", fontWeight = FontWeight.Bold)
                        Text(
                            uiState.runtime.sourceHeadline,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
                actions = {
                    TextButton(onClick = viewModel::toggleRunning) {
                        Text(if (uiState.running) "Stop" else "Start")
                    }
                },
            )
        },
        bottomBar = {
            NavigationBar {
                AppScreen.entries.forEach { screen ->
                    NavigationBarItem(
                        selected = uiState.screen == screen,
                        onClick = { viewModel.setScreen(screen) },
                        icon = { Text(screen.label) },
                        label = null,
                    )
                }
            }
        },
    ) { padding ->
        when (uiState.screen) {
            AppScreen.RX -> RxScreen(
                state = uiState,
                onSelectBand = { showBandDialog = true },
                onSelectSource = { showSourceDialog = true },
                onClearLiveDecodes = viewModel::clearLiveDecodes,
                modifier = Modifier.padding(padding),
            )
            AppScreen.MAP -> MapScreen(
                state = uiState,
                entries = mappableEntries,
                onSelectDecode = viewModel::selectMapDecode,
                onSetBandFilter = viewModel::setJournalBandFilter,
                onSetTimeScope = viewModel::setJournalTimeScope,
                modifier = Modifier.padding(padding),
            )
            AppScreen.JOURNAL -> JournalScreen(
                state = uiState,
                entries = filteredJournal,
                onQueryChange = viewModel::setJournalQuery,
                onSetBandFilter = viewModel::setJournalBandFilter,
                onSetTimeScope = viewModel::setJournalTimeScope,
                onClearJournal = viewModel::clearJournal,
                onDeleteJournalEntry = viewModel::deleteJournalEntry,
                modifier = Modifier.padding(padding),
            )
        }
    }

    if (showBandDialog) {
        SelectionDialog(
            title = "FT8 Band",
            onDismiss = { showBandDialog = false },
        ) {
            defaultBands.forEach { band ->
                RadioRow(
                    selected = band.id == uiState.selectedBand.id,
                    title = "${band.label}  ${band.frequencyLabel()}",
                    subtitle = if (band.regionNote.isBlank()) "Standard FT8 dial" else band.regionNote,
                    onClick = {
                        viewModel.selectBand(band.id)
                        showBandDialog = false
                    },
                )
            }
        }
    }

    if (showSourceDialog) {
        SelectionDialog(
            title = "Signal Source",
            onDismiss = { showSourceDialog = false },
        ) {
            ReceiverSourceType.entries.forEach { source ->
                RadioRow(
                    selected = source == uiState.sourceType,
                    title = source.label,
                    subtitle = source.description,
                    onClick = { viewModel.selectSourceType(source) },
                )
                if (source == ReceiverSourceType.KIWI && uiState.sourceType == ReceiverSourceType.KIWI) {
                    Spacer(Modifier.height(4.dp))
                    defaultKiwiStations().forEach { station ->
                        RadioRow(
                            selected = station.id == uiState.selectedStationId,
                            title = station.name,
                            subtitle = station.location,
                            indent = 20.dp,
                            onClick = { viewModel.selectStation(station.id) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun RxScreen(
    state: GridFoxUiState,
    onSelectBand: () -> Unit,
    onSelectSource: () -> Unit,
    onClearLiveDecodes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Spacer(Modifier.height(8.dp))
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                AssistChip(onClick = onSelectBand, label = { Text("${state.selectedBand.label}  ${state.selectedBand.frequencyLabel()}") })
                AssistChip(onClick = onSelectSource, label = { Text(state.sourceType.label) })
            }
        }
        item {
            SignalStatusCard(state)
        }
        item {
            WaterfallCard(state.runtime, state.liveDecodes)
        }
        item {
            DecodeHeader(
                count = state.liveDecodes.size,
                slotStartUtcMillis = state.runtime.currentSlotUtcMillis,
                onClear = if (state.liveDecodes.isNotEmpty()) onClearLiveDecodes else null,
                clearLabel = "Clear RX",
            )
        }
        items(state.liveDecodes, key = { it.id }) { decode ->
            DecodeRow(decode = decode)
        }
        item {
            Spacer(Modifier.height(88.dp))
        }
    }
}

@Composable
private fun SignalStatusCard(state: GridFoxUiState) {
    Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
        Column(modifier = Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Receiver status", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Text(state.runtime.audioStatus, style = MaterialTheme.typography.bodyMedium)
            Text(state.runtime.waterfallStatus, style = MaterialTheme.typography.bodyMedium)
            Text(state.runtime.timeStatus, style = MaterialTheme.typography.bodyMedium)
            Text(state.runtime.lastDecodeSummary, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            LinearProgressIndicator(progress = state.runtime.signalLevel.coerceIn(0f, 1f), modifier = Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun WaterfallCard(runtime: ReceiverRuntimeState, decodes: List<GridFoxDecode>) {
    Card {
        Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("FT8 activity window", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(220.dp)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(Color(0xFF071511), Color(0xFF0D241C)),
                        ),
                        androidx.compose.foundation.shape.RoundedCornerShape(18.dp),
                    )
                    .padding(10.dp),
            ) {
                Canvas(modifier = Modifier.fillMaxSize()) {
                    val rows = runtime.waterfallRows
                    val rowCount = rows.size.coerceAtLeast(1)
                    val rowHeight = size.height / rowCount
                    rows.forEachIndexed { rowIndex, row ->
                        val binWidth = size.width / row.size.coerceAtLeast(1)
                        row.forEachIndexed { columnIndex, value ->
                            val intensity = value.coerceIn(0f, 1f)
                            drawRect(
                                color = Color(
                                    red = 0.10f + intensity * 0.85f,
                                    green = 0.20f + intensity * 0.55f,
                                    blue = 0.16f + intensity * 0.18f,
                                ),
                                topLeft = Offset(columnIndex * binWidth, rowIndex * rowHeight),
                                size = Size(binWidth + 1f, rowHeight + 1f),
                            )
                        }
                    }

                    decodes.forEach { decode ->
                        val x = (decode.audioOffsetHz / 3_000f).coerceIn(0f, 1f) * size.width
                        drawLine(
                            color = Color(0xFFFFD35B),
                            start = Offset(x, 0f),
                            end = Offset(x, size.height),
                            strokeWidth = 1.5f,
                        )
                    }

                    drawRoundRect(
                        color = Color(0x44FFFFFF),
                        topLeft = Offset.Zero,
                        size = size,
                        style = Stroke(width = 2f),
                    )
                }
                LinearProgressIndicator(
                    progress = runtime.slotProgress.coerceIn(0f, 1f),
                    modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
private fun DecodeHeader(
    count: Int,
    slotStartUtcMillis: Long,
    onClear: (() -> Unit)? = null,
    clearLabel: String = "Clear",
) {
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
        Text("Decode list", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("$count entries | slot ${formatUtcTime(slotStartUtcMillis)}", style = MaterialTheme.typography.labelMedium)
            if (onClear != null) {
                OutlinedButton(onClick = onClear) {
                    Text(clearLabel)
                }
            }
        }
    }
}

@Composable
private fun DecodeRow(
    decode: GridFoxDecode,
    modifier: Modifier = Modifier,
    shape: Shape = CardDefaults.shape,
) {
    Card(
        modifier = modifier,
        shape = shape,
    ) {
        Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Text("${formatUtcTime(decode.timestampUtcMillis)}  ${decode.bandLabel}", fontWeight = FontWeight.SemiBold)
                Text("${decode.snrDb} dB  DT ${decode.dtSeconds}")
            }
            Text(decode.messageText, style = MaterialTheme.typography.bodyLarge)
            Text(
                "${decode.sourceLabel} | ${decode.audioOffsetHz} Hz${decode.grid?.let { " | $it" } ?: ""}",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun MapScreen(
    state: GridFoxUiState,
    entries: List<GridFoxDecode>,
    onSelectDecode: (String?) -> Unit,
    onSetBandFilter: (String?) -> Unit,
    onSetTimeScope: (JournalTimeScope) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selected = entries.firstOrNull { it.id == state.selectedMapDecodeId } ?: entries.firstOrNull()
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(8.dp)) }
        item {
            FilterStrip(
                bandFilter = state.journalBandFilter,
                timeScope = state.journalTimeScope,
                onSetBandFilter = onSetBandFilter,
                onSetTimeScope = onSetTimeScope,
            )
        }
        item {
            Card {
                Column(modifier = Modifier.fillMaxWidth().padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Station map", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                    InteractiveHeardGridMap(entries = entries, selectedId = selected?.id, onSelectDecode = onSelectDecode)
                }
            }
        }
        if (selected != null) {
            item {
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)) {
                    Column(modifier = Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(selected.callsign ?: selected.messageText, fontWeight = FontWeight.Bold)
                        Text(selected.messageText)
                        Text(
                            "${selected.grid ?: "No grid"} | ${selected.bandLabel} | ${selected.sourceLabel}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }
        item { Spacer(Modifier.height(88.dp)) }
    }
}

@Composable
private fun SwipeToDeleteJournalRow(
    decode: GridFoxDecode,
    isRevealed: Boolean,
    onRevealChange: (Boolean) -> Unit,
    onRequestDelete: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val revealWidth = 108.dp
    val revealPx = with(density) { revealWidth.toPx() }
    val dismissPx = with(density) { 170.dp.toPx() }
    val rowShape = RoundedCornerShape(18.dp)
    var offsetPx by remember(decode.id) { mutableFloatStateOf(0f) }
    var rowHeightPx by remember(decode.id) { mutableIntStateOf(0) }
    val settleJob = remember { mutableStateOf<Job?>(null) }

    fun settleTo(targetPx: Float) {
        settleJob.value?.cancel()
        settleJob.value = scope.launch {
            animate(
                initialValue = offsetPx,
                targetValue = targetPx,
                animationSpec = spring(
                    stiffness = Spring.StiffnessMediumLow,
                    dampingRatio = Spring.DampingRatioMediumBouncy,
                ),
            ) { value, _ ->
                offsetPx = value
            }
            offsetPx = targetPx
        }
    }

    fun openReveal() {
        if (isRevealed) {
            settleTo(-revealPx)
        } else {
            onRevealChange(true)
        }
    }

    fun closeReveal() {
        if (isRevealed) {
            onRevealChange(false)
        } else {
            settleTo(0f)
        }
    }

    fun requestDelete() {
        openReveal()
        onRequestDelete()
    }

    LaunchedEffect(isRevealed, revealPx) {
        settleTo(if (isRevealed) -revealPx else 0f)
    }

    Box(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 2.dp),
    ) {
        if (rowHeightPx > 0 && (isRevealed || offsetPx < -0.5f)) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(with(density) { rowHeightPx.toDp() }),
                shape = rowShape,
                colors = CardDefaults.cardColors(containerColor = Color(0xFFD5433B)),
            ) {
                Box(
                    modifier = Modifier.fillMaxSize(),
                    contentAlignment = Alignment.CenterEnd,
                ) {
                    TextButton(
                        onClick = ::requestDelete,
                        modifier = Modifier
                            .width(revealWidth)
                            .fillMaxHeight(),
                    ) {
                        Text("Delete", color = Color.White, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        DecodeRow(
            decode = decode,
            shape = rowShape,
            modifier = Modifier
                .fillMaxWidth()
                .onSizeChanged { rowHeightPx = it.height }
                .offset { IntOffset(offsetPx.roundToInt(), 0) }
                .pointerInput(decode.id, revealPx, dismissPx, isRevealed) {
                    detectHorizontalDragGestures(
                        onDragStart = { settleJob.value?.cancel() },
                        onHorizontalDrag = { change, dragAmount ->
                            change.consume()
                            offsetPx = (offsetPx + dragAmount).coerceIn(-dismissPx, 0f)
                        },
                        onDragEnd = {
                            when {
                                offsetPx <= -dismissPx * 0.82f -> requestDelete()
                                offsetPx <= -revealPx * 0.45f -> openReveal()
                                else -> closeReveal()
                            }
                        },
                        onDragCancel = {
                            if (offsetPx <= -revealPx * 0.45f) {
                                openReveal()
                            } else {
                                closeReveal()
                            }
                        },
                    )
                },
        )
    }
}

@Composable
private fun JournalScreen(
    state: GridFoxUiState,
    entries: List<GridFoxDecode>,
    onQueryChange: (String) -> Unit,
    onSetBandFilter: (String?) -> Unit,
    onSetTimeScope: (JournalTimeScope) -> Unit,
    onClearJournal: () -> Unit,
    onDeleteJournalEntry: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showDeleteAllDialog by remember { mutableStateOf(false) }
    var pendingDeleteEntry by remember { mutableStateOf<GridFoxDecode?>(null) }
    var revealedEntryId by remember { mutableStateOf<String?>(null) }
    LazyColumn(
        modifier = modifier.fillMaxSize().padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item { Spacer(Modifier.height(8.dp)) }
        item {
            OutlinedTextField(
                value = state.journalQuery,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Search callsign, grid or text") },
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters),
            )
        }
        item {
            FilterStrip(
                bandFilter = state.journalBandFilter,
                timeScope = state.journalTimeScope,
                onSetBandFilter = onSetBandFilter,
                onSetTimeScope = onSetTimeScope,
            )
        }
        item {
            Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("${entries.size} journal entries", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                OutlinedButton(onClick = { showDeleteAllDialog = true }) {
                    Text("Delete all")
                }
            }
        }
        items(entries, key = { it.id }) { decode ->
            SwipeToDeleteJournalRow(
                decode = decode,
                isRevealed = revealedEntryId == decode.id,
                onRevealChange = { revealed ->
                    revealedEntryId = if (revealed) decode.id else if (revealedEntryId == decode.id) null else revealedEntryId
                },
                onRequestDelete = {
                    revealedEntryId = decode.id
                    pendingDeleteEntry = decode
                },
            )
        }
        item { Spacer(Modifier.height(88.dp)) }
    }

    if (showDeleteAllDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteAllDialog = false },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteAllDialog = false
                        revealedEntryId = null
                        onClearJournal()
                    },
                ) {
                    Text("Delete all")
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteAllDialog = false }) {
                    Text("Cancel")
                }
            },
            title = { Text("Delete Journal Archive") },
            text = { Text("This removes all archived journal entries from the device.") },
        )
    }

    pendingDeleteEntry?.let { decode ->
        AlertDialog(
            onDismissRequest = {
                pendingDeleteEntry = null
                revealedEntryId = null
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntry = null
                        revealedEntryId = null
                        onDeleteJournalEntry(decode.id)
                    },
                ) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = {
                        pendingDeleteEntry = null
                        revealedEntryId = null
                    },
                ) {
                    Text("Keep")
                }
            },
            title = { Text("Delete Journal Entry") },
            text = { Text("Remove `${decode.messageText}` from the archived journal?") },
        )
    }
}

@Composable
private fun FilterStrip(
    bandFilter: String?,
    timeScope: JournalTimeScope,
    onSetBandFilter: (String?) -> Unit,
    onSetTimeScope: (JournalTimeScope) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = bandFilter == null,
                onClick = { onSetBandFilter(null) },
                label = { Text("All bands") },
            )
            defaultBands.forEach { band ->
                FilterChip(
                    selected = bandFilter == band.id,
                    onClick = { onSetBandFilter(band.id) },
                    label = { Text(band.label) },
                )
            }
        }
        Row(
            modifier = Modifier.horizontalScroll(rememberScrollState()),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            JournalTimeScope.entries.forEach { scope ->
                FilterChip(
                    selected = timeScope == scope,
                    onClick = { onSetTimeScope(scope) },
                    label = { Text(scope.label) },
                )
            }
        }
    }
}

@Composable
private fun SelectionDialog(
    title: String,
    onDismiss: () -> Unit,
    content: @Composable () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        },
        title = { Text(title) },
        text = {
            Column(
                modifier = Modifier.fillMaxWidth().height(420.dp).padding(end = 6.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                content()
            }
        },
    )
}

@Composable
private fun RadioRow(
    selected: Boolean,
    title: String,
    subtitle: String,
    onClick: () -> Unit,
    indent: androidx.compose.ui.unit.Dp = 0.dp,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(start = indent, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontWeight = FontWeight.SemiBold)
            Text(subtitle, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
