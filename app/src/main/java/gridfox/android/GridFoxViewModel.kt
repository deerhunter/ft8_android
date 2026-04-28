package gridfox.android

import android.app.Application
import android.content.Context
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.sqrt

class GridFoxViewModel(application: Application) : AndroidViewModel(application) {
    private val journalStore = JournalStore(application)
    private val prefs = application.getSharedPreferences("gridfox-prefs", Context.MODE_PRIVATE)
    private val kiwiStations = defaultKiwiStations()
    private val sampleReplayRepository = SampleReplayRepository(application)
    private val kiwiClient = KiwiStreamClient()
    private val rtlClient = RtlSdrStreamClient(application)

    private val _uiState = MutableStateFlow(loadInitialState())
    val uiState: StateFlow<GridFoxUiState> = _uiState.asStateFlow()

    private var receiverJob: Job? = null
    private var kiwiSession: KiwiStreamClient.Session? = null
    private var rtlSession: RtlSdrStreamClient.Session? = null
    private var sampleReplayIndex = 0
    private var receiverGeneration = 0L

    init {
        startUtcTicker()
    }

    fun setScreen(screen: AppScreen) {
        _uiState.update { it.copy(screen = screen) }
    }

    fun selectBand(bandId: String) {
        val band = defaultBands.firstOrNull { it.id == bandId } ?: return
        _uiState.update {
            it.copy(
                selectedBand = band,
                runtime = it.runtime.copy(
                    sourceHeadline = headlineForSelection(it.sourceType, it.selectedStationId, band),
                ),
            )
        }
        persistSelection()
        restartIfRunning()
    }

    fun selectSourceType(sourceType: ReceiverSourceType) {
        _uiState.update {
            it.copy(
                sourceType = sourceType,
                runtime = it.runtime.copy(
                    sourceHeadline = headlineForSelection(sourceType, it.selectedStationId, it.selectedBand),
                ),
            )
        }
        persistSelection()
        restartIfRunning()
    }

    fun selectStation(stationId: String) {
        val station = kiwiStations.firstOrNull { it.id == stationId } ?: return
        _uiState.update {
            it.copy(
                selectedStationId = station.id,
                runtime = it.runtime.copy(
                    sourceHeadline = headlineForSelection(it.sourceType, station.id, it.selectedBand),
                ),
            )
        }
        persistSelection()
        restartIfRunning()
    }

    fun toggleRunning() {
        if (_uiState.value.running) {
            stopReceiver()
        } else {
            startReceiver()
        }
    }

    fun setJournalQuery(query: String) {
        _uiState.update { it.copy(journalQuery = query) }
    }

    fun setJournalBandFilter(bandId: String?) {
        _uiState.update { it.copy(journalBandFilter = bandId) }
    }

    fun setJournalTimeScope(scope: JournalTimeScope) {
        _uiState.update { it.copy(journalTimeScope = scope) }
    }

    fun clearJournal() {
        _uiState.update { it.copy(journalEntries = emptyList(), selectedMapDecodeId = null) }
        persistJournalAsync()
    }

    fun clearLiveDecodes() {
        _uiState.update { it.copy(liveDecodes = emptyList()) }
    }

    fun deleteJournalEntry(decodeId: String) {
        _uiState.update { state ->
            val nextJournal = state.journalEntries.filterNot { it.id == decodeId }
            val nextSelected = if (state.selectedMapDecodeId == decodeId) {
                nextJournal.firstOrNull { it.latitude != null && it.longitude != null }?.id
            } else {
                state.selectedMapDecodeId
            }
            state.copy(
                journalEntries = nextJournal,
                selectedMapDecodeId = nextSelected,
            )
        }
        persistJournalAsync()
    }

    fun selectMapDecode(decodeId: String?) {
        _uiState.update { it.copy(selectedMapDecodeId = decodeId) }
    }

    private fun loadInitialState(): GridFoxUiState {
        val bandId = prefs.getString("band_id", "20m")
        val sourceTypeName = prefs.getString("source_type", ReceiverSourceType.DEMO.name)
        val storedStationId = prefs.getString("station_id", kiwiStations.first().id)
        val band = defaultBands.firstOrNull { it.id == bandId } ?: defaultBands.first { it.id == "20m" }
        val sourceType = ReceiverSourceType.entries.firstOrNull { it.name == sourceTypeName } ?: ReceiverSourceType.DEMO
        val stationId = kiwiStations.firstOrNull { it.id == storedStationId }?.id ?: kiwiStations.first().id
        val journal = journalStore.load().sortedByDescending { it.timestampUtcMillis }

        return GridFoxUiState(
            selectedBand = band,
            sourceType = sourceType,
            selectedStationId = stationId,
            journalEntries = journal,
            selectedMapDecodeId = journal.firstOrNull { it.latitude != null && it.longitude != null }?.id,
            runtime = ReceiverRuntimeState(
                sourceHeadline = headlineForSelection(sourceType, stationId, band),
                audioStatus = decoderStatusLabel(),
                waterfallStatus = "Awaiting start",
                timeStatus = "UTC slot idle",
            ),
        )
    }

    private fun startUtcTicker() {
        viewModelScope.launch {
            while (isActive) {
                val now = System.currentTimeMillis()
                val slotStart = now - (now % 15_000L)
                val progress = ((now - slotStart) / 15_000f).coerceIn(0f, 1f)
                _uiState.update {
                    it.copy(
                        runtime = it.runtime.copy(
                            slotProgress = progress,
                            currentSlotUtcMillis = slotStart,
                            timeStatus = if (it.running) {
                                "UTC ${formatUtcTime(slotStart)} | slot ${(15 - ((now - slotStart) / 1000L)).coerceIn(0L, 15L)}s"
                            } else {
                                "UTC ${formatUtcTime(slotStart)} | idle"
                            },
                        ),
                    )
                }
                delay(250L)
            }
        }
    }

    private fun startReceiver() {
        stopLiveSource()
        val decoderError = NativeFt8Decoder.availabilityErrorMessage()
        if (decoderError != null) {
            _uiState.update {
                it.copy(
                    running = false,
                    runtime = it.runtime.copy(
                        audioStatus = "Decoder unavailable: $decoderError",
                        waterfallStatus = "Native decoder failed to load",
                        signalLevel = 0f,
                    ),
                )
            }
            return
        }

        val state = _uiState.value
        val generation = ++receiverGeneration
        _uiState.update {
            it.copy(
                running = true,
                liveDecodes = emptyList(),
                runtime = it.runtime.copy(
                    sourceHeadline = headlineForSelection(it.sourceType, it.selectedStationId, it.selectedBand),
                    audioStatus = if (state.sourceType == ReceiverSourceType.DEMO) {
                        "Loading sample replay..."
                    } else {
                        "Connecting audio..."
                    },
                    waterfallStatus = if (state.sourceType == ReceiverSourceType.DEMO) {
                        "Preparing audio-derived waterfall..."
                    } else {
                        "Connecting waterfall..."
                    },
                    signalLevel = 0f,
                    waterfallRows = emptyList(),
                    lastDecodeSummary = "Waiting for first FT8 slot",
                ),
            )
        }

        when (state.sourceType) {
            ReceiverSourceType.DEMO -> startSampleReplay(generation, state.selectedBand)
            ReceiverSourceType.KIWI -> startKiwiLoop(
                generation = generation,
                band = state.selectedBand,
                station = kiwiStations.firstOrNull { it.id == state.selectedStationId } ?: kiwiStations.first(),
            )
            ReceiverSourceType.RTL_USB -> startRtlLoop(
                generation = generation,
                band = state.selectedBand,
            )
        }
    }

    private fun stopReceiver() {
        receiverGeneration++
        stopLiveSource()
        _uiState.update {
            it.copy(
                running = false,
                runtime = it.runtime.copy(
                    audioStatus = "Receiver stopped",
                    waterfallStatus = "Receiver stopped",
                    signalLevel = 0f,
                ),
            )
        }
    }

    private fun restartIfRunning() {
        if (_uiState.value.running) {
            startReceiver()
        }
    }

    private fun startSampleReplay(generation: Long, band: BandProfile) {
        receiverJob = viewModelScope.launch(Dispatchers.Default) {
            val slots = runCatching { sampleReplayRepository.loadSlots() }.getOrElse { error ->
                handleReceiverFailure(generation, "Sample replay error: ${error.message ?: "asset load failed"}")
                return@launch
            }
            if (slots.isEmpty()) {
                handleReceiverFailure(generation, "No sample replay assets were found")
                return@launch
            }

            while (isActive && isGenerationActive(generation)) {
                val slot = slots[sampleReplayIndex % slots.size]
                sampleReplayIndex++
                val slotStartUtcMillis = System.currentTimeMillis().let { it - (it % 15_000L) }

                _uiState.update {
                    it.copy(
                        runtime = it.runtime.copy(
                            sourceHeadline = "${slot.label} | Sample Replay | ${band.label}",
                            audioStatus = "Replaying ${slot.label}",
                            waterfallStatus = "Audio-derived waterfall",
                        ),
                    )
                }

                val frameSize = maxOf(256, slot.sampleRate / 10)
                var offset = 0
                while (offset < slot.samples.size && isActive && isGenerationActive(generation)) {
                    val end = minOf(offset + frameSize, slot.samples.size)
                    val frame = slot.samples.copyOfRange(offset, end)
                    updateRuntimeRow(
                        row = buildAudioWaterfallRow(frame, slot.sampleRate),
                        signalLevel = frameRms(frame),
                    )
                    offset = end
                    delay(((frame.size * 1_000L) / slot.sampleRate).coerceAtLeast(50L))
                }

                decodeAudioSlot(
                    generation = generation,
                    slotStartUtcMillis = slotStartUtcMillis,
                    samples = slot.samples,
                    sampleRate = slot.sampleRate,
                    band = band,
                    sourceId = slot.id,
                    sourceLabel = slot.label,
                )
            }
        }
    }

    private fun startKiwiLoop(generation: Long, band: BandProfile, station: KiwiStation) {
        val waterfallSeen = AtomicBoolean(false)
        val slotCollector = Ft8SlotCollector(sampleRate = 12_000) { slotStartUtcMillis, samples ->
            val slotCopy = samples.copyOf()
            viewModelScope.launch(Dispatchers.Default) {
                decodeAudioSlot(
                    generation = generation,
                    slotStartUtcMillis = slotStartUtcMillis,
                    samples = slotCopy,
                    sampleRate = 12_000,
                    band = band,
                    sourceId = station.id,
                    sourceLabel = station.name,
                )
            }
        }

        kiwiSession = kiwiClient.connect(
            station = station,
            band = band,
            onSourceHeadline = { headline ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(sourceHeadline = headline)) }
                }
            },
            onAudioStatus = { status ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(audioStatus = status)) }
                }
            },
            onWaterfallStatus = { status ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(waterfallStatus = status)) }
                }
            },
            onAudioFrame = { frame ->
                if (!isGenerationActive(generation)) return@connect
                slotCollector.push(frame)
                if (!waterfallSeen.get()) {
                    updateRuntimeRow(
                        row = buildAudioWaterfallRow(frame, 12_000),
                        signalLevel = frameRms(frame),
                    )
                }
            },
            onWaterfallRow = { row ->
                if (!isGenerationActive(generation)) return@connect
                waterfallSeen.set(true)
                updateRuntimeRow(row, _uiState.value.runtime.signalLevel)
            },
            onSignalLevel = { level ->
                if (!isGenerationActive(generation)) return@connect
                _uiState.update {
                    val smoothed = (it.runtime.signalLevel * 0.75f + level * 0.25f).coerceIn(0f, 1f)
                    it.copy(runtime = it.runtime.copy(signalLevel = smoothed))
                }
            },
            onFailure = { message ->
                handleReceiverFailure(generation, message)
            },
        )
    }

    private fun startRtlLoop(generation: Long, band: BandProfile) {
        val slotCollector = Ft8SlotCollector(sampleRate = RTL_AUDIO_SAMPLE_RATE) { slotStartUtcMillis, samples ->
            val slotCopy = samples.copyOf()
            viewModelScope.launch(Dispatchers.Default) {
                decodeAudioSlot(
                    generation = generation,
                    slotStartUtcMillis = slotStartUtcMillis,
                    samples = slotCopy,
                    sampleRate = RTL_AUDIO_SAMPLE_RATE,
                    band = band,
                    sourceId = "rtl-usb",
                    sourceLabel = "RTL-SDR USB",
                )
            }
        }

        rtlSession = rtlClient.connect(
            band = band,
            onSourceHeadline = { headline ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(sourceHeadline = headline)) }
                }
            },
            onAudioStatus = { status ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(audioStatus = status)) }
                }
            },
            onWaterfallStatus = { status ->
                if (isGenerationActive(generation)) {
                    _uiState.update { it.copy(runtime = it.runtime.copy(waterfallStatus = status)) }
                }
            },
            onAudioFrame = { frame ->
                if (!isGenerationActive(generation)) return@connect
                slotCollector.push(frame)
                updateRuntimeRow(
                    row = buildAudioWaterfallRow(frame, RTL_AUDIO_SAMPLE_RATE),
                    signalLevel = frameRms(frame),
                )
            },
            onSignalLevel = { level ->
                if (!isGenerationActive(generation)) return@connect
                _uiState.update {
                    val smoothed = (it.runtime.signalLevel * 0.70f + level * 0.30f).coerceIn(0f, 1f)
                    it.copy(runtime = it.runtime.copy(signalLevel = smoothed))
                }
            },
            onFailure = { message ->
                handleReceiverFailure(generation, message)
            },
        )
    }

    private fun decodeAudioSlot(
        generation: Long,
        slotStartUtcMillis: Long,
        samples: FloatArray,
        sampleRate: Int,
        band: BandProfile,
        sourceId: String,
        sourceLabel: String,
    ) {
        if (!isGenerationActive(generation)) return

        val nativeDecodes = NativeFt8Decoder.decodeSlot(samples = samples, sampleRate = sampleRate)
        val batch = nativeDecodes.mapIndexed { index, decode ->
            val messageText = decode.messageText.trim()
            val grid = extractGrid(messageText)
            val coordinates = grid?.let(::gridToCoordinates)
            GridFoxDecode(
                id = "$slotStartUtcMillis-$sourceId-$index-${decode.audioOffsetHz}",
                timestampUtcMillis = slotStartUtcMillis + 14_500L + index,
                slotStartUtcMillis = slotStartUtcMillis,
                bandId = band.id,
                bandLabel = band.label,
                sourceId = sourceId,
                sourceLabel = sourceLabel,
                snrDb = decode.snrDb,
                dtSeconds = decode.dtSeconds,
                audioOffsetHz = decode.audioOffsetHz,
                messageText = messageText,
                callsign = extractCallsign(messageText),
                grid = grid,
                latitude = coordinates?.first,
                longitude = coordinates?.second,
                isCq = messageText.uppercase(Locale.US).startsWith("CQ"),
            )
        }.sortedBy { it.audioOffsetHz }

        if (!isGenerationActive(generation)) return

        _uiState.update {
            val nextJournal = (batch + it.journalEntries)
                .distinctBy { decode -> listOf(decode.slotStartUtcMillis, decode.sourceId, decode.messageText, decode.audioOffsetHz) }
                .sortedByDescending { decode -> decode.timestampUtcMillis }
                .take(600)

            it.copy(
                liveDecodes = batch,
                journalEntries = nextJournal,
                selectedMapDecodeId = when {
                    it.selectedMapDecodeId != null -> it.selectedMapDecodeId
                    else -> batch.firstOrNull { decode -> decode.latitude != null && decode.longitude != null }?.id
                },
                runtime = it.runtime.copy(
                    lastDecodeSummary = summarizeBatch(batch, slotStartUtcMillis),
                ),
            )
        }
        persistJournalAsync()
    }

    private fun summarizeBatch(batch: List<GridFoxDecode>, slotStartUtcMillis: Long): String {
        if (batch.isEmpty()) {
            return "No decodes in slot ${formatUtcTime(slotStartUtcMillis)}"
        }
        val featured = batch.maxByOrNull { it.snrDb } ?: batch.first()
        val preview = featured.messageText.let { text ->
            if (text.length <= 48) text else "${text.take(45)}..."
        }
        return "${batch.size} decodes in ${formatUtcTime(slotStartUtcMillis)} | $preview"
    }

    private fun updateRuntimeRow(row: FloatArray, signalLevel: Float) {
        _uiState.update {
            val nextRows = (it.runtime.waterfallRows + listOf(row)).takeLast(84)
            it.copy(
                runtime = it.runtime.copy(
                    signalLevel = signalLevel.coerceIn(0f, 1f),
                    waterfallRows = nextRows,
                ),
            )
        }
    }

    private fun stopLiveSource() {
        receiverJob?.cancel()
        receiverJob = null
        kiwiSession?.stop()
        kiwiSession = null
        rtlSession?.stop()
        rtlSession = null
    }

    private fun handleReceiverFailure(generation: Long, message: String) {
        if (!isGenerationActive(generation)) return
        receiverGeneration++
        stopLiveSource()
        _uiState.update {
            it.copy(
                running = false,
                runtime = it.runtime.copy(
                    audioStatus = message,
                    waterfallStatus = message,
                    signalLevel = 0f,
                    lastDecodeSummary = message,
                ),
            )
        }
    }

    private fun isGenerationActive(generation: Long): Boolean {
        return generation == receiverGeneration && _uiState.value.running
    }

    private fun persistSelection() {
        val state = _uiState.value
        prefs.edit()
            .putString("band_id", state.selectedBand.id)
            .putString("source_type", state.sourceType.name)
            .putString("station_id", state.selectedStationId)
            .apply()
    }

    private fun persistJournalAsync() {
        val snapshot = _uiState.value.journalEntries
        viewModelScope.launch(Dispatchers.IO) {
            journalStore.save(snapshot)
        }
    }

    private fun decoderStatusLabel(): String {
        return NativeFt8Decoder.availabilityErrorMessage()?.let { "Decoder unavailable: $it" } ?: "Native decoder armed"
    }

    private fun headlineForSelection(
        sourceType: ReceiverSourceType,
        stationId: String?,
        band: BandProfile,
    ): String {
        return when (sourceType) {
            ReceiverSourceType.DEMO -> "Sample replay | ${band.label} | Native FT8"
            ReceiverSourceType.KIWI -> {
                val station = kiwiStations.firstOrNull { it.id == stationId } ?: kiwiStations.first()
                "${station.name} | ${band.label} | ${band.frequencyLabel()}"
            }
            ReceiverSourceType.RTL_USB -> "RTL-SDR USB | ${band.label} | ${band.frequencyLabel()}"
        }
    }

    private fun frameRms(frame: FloatArray): Float {
        if (frame.isEmpty()) return 0f
        var sum = 0.0
        for (sample in frame) {
            sum += sample * sample
        }
        return sqrt(sum / frame.size).toFloat().coerceIn(0f, 1f)
    }

    override fun onCleared() {
        super.onCleared()
        stopLiveSource()
    }
}
