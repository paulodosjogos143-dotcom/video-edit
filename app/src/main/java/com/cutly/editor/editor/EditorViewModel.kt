package com.cutly.editor.editor

import android.app.Application
import com.cutly.editor.R
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.cutly.core.ai.AutoEnhance
import com.cutly.core.json.ProjectCodec
import com.cutly.core.model.Adjustments
import com.cutly.core.model.BeatMarker
import com.cutly.core.model.Clip
import com.cutly.core.model.ClipKind
import com.cutly.core.model.ExportHeight
import com.cutly.core.model.ExportFps
import com.cutly.core.model.ExportQuality
import com.cutly.core.model.FilterId
import com.cutly.core.model.LayerSpec
import com.cutly.core.model.Project
import com.cutly.core.model.TextSpec
import com.cutly.core.model.Track
import com.cutly.core.model.TrackKind
import com.cutly.core.model.TransitionSpec
import com.cutly.core.model.TransitionType
import com.cutly.core.model.ZoomSpec
import com.cutly.core.timeline.History
import com.cutly.core.timeline.Timeline
import com.cutly.editor.ServiceLocator
import com.cutly.editor.ai.CaptionEngine
import com.cutly.editor.ai.TranscriptionClient
import com.cutly.editor.engine.CompositionFactory
import com.cutly.editor.media.FrameAnalyzer
import com.cutly.editor.media.PcmDecoder
import com.cutly.core.perf.PerformanceProfile
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * State + operations for the editor screen. Every mutation goes through
 * [mutate], which records an undo snapshot, persists the project (debounced)
 * and rebuilds the preview composition (debounced).
 */
class EditorViewModel(app: Application) : AndroidViewModel(app) {

    sealed class UiEvent {
        data class Toast(val message: String) : UiEvent()
        data class ToastRes(val resId: Int, val arg: String? = null) : UiEvent()
        data class CaptionsReady(val count: Int) : UiEvent()
    }

    private val repo = ServiceLocator.projects
    private val settings = ServiceLocator.settings
    private val performance = ServiceLocator.performance

    private val history = History<Project>(
        limit = 60,
        snapshot = { ProjectCodec.encode(it) },
        restore = { ProjectCodec.decode(it) },
    )

    private val _project = MutableStateFlow<Project?>(null)
    val project: StateFlow<Project?> = _project

    private val _selectedId = MutableStateFlow<String?>(null)
    val selectedId: StateFlow<String?> = _selectedId

    private val _playhead = MutableStateFlow(0L)
    val playhead: StateFlow<Long> = _playhead

    private val _composition = MutableStateFlow<CompositionFactory.Built?>(null)
    val composition: StateFlow<CompositionFactory.Built?> = _composition

    private val _undoEnabled = MutableStateFlow(false)
    val undoEnabled: StateFlow<Boolean> = _undoEnabled

    private val _redoEnabled = MutableStateFlow(false)
    val redoEnabled: StateFlow<Boolean> = _redoEnabled

    private val _busy = MutableStateFlow(false)
    val busy: StateFlow<Boolean> = _busy

    private val _events = MutableSharedFlow<UiEvent>(extraBufferCapacity = 16)
    val events: SharedFlow<UiEvent> = _events

    private val _saveState = MutableStateFlow("")
    val saveState: StateFlow<String> = _saveState

    private var compositionJob: Job? = null
    private var saveJob: Job? = null
    private var loadedId: String? = null

    val profile: PerformanceProfile get() = performance.profile

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    fun load(projectId: String) {
        if (loadedId == projectId && _project.value != null) return
        viewModelScope.launch(Dispatchers.IO) {
            val p = repo.loadSync(projectId)
            withContext(Dispatchers.Main) {
                if (p == null) {
                    _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_load_failed))
                } else {
                    loadedId = projectId
                    history.seed(p)
                    _project.value = p
                    updateUndoRedo()
                    rebuildComposition()
                }
            }
        }
    }

    fun selectedClip(): Clip? {
        val id = _selectedId.value ?: return null
        return _project.value?.findClip(id)?.second
    }

    fun select(clipId: String?) {
        _selectedId.value = clipId
    }

    fun seek(timeMs: Long) {
        val dur = _project.value?.totalDurationMs() ?: 0L
        _playhead.value = timeMs.coerceIn(0L, dur)
    }

    fun clearSelection() {
        _selectedId.value = null
    }

    // ------------------------------------------------------------------
    // Mutation plumbing
    // ------------------------------------------------------------------

    private fun mutate(rebuild: Boolean = true, fn: (Project) -> Project) {
        val current = _project.value ?: return
        val next = fn(current)
        if (next === current) return
        applyState(next, rebuild)
    }

    private fun applyState(next: Project, rebuild: Boolean) {
        history.record(next)
        _project.value = next
        updateUndoRedo()
        scheduleSave(next)
        if (rebuild) scheduleRebuild()
    }

    private fun updateUndoRedo() {
        _undoEnabled.value = history.canUndo()
        _redoEnabled.value = history.canRedo()
    }

    fun undo() {
        history.undo()?.let { restored ->
            _project.value = restored
            updateUndoRedo()
            scheduleSave(restored)
            scheduleRebuild()
            restoreSelection(restored)
        }
    }

    fun redo() {
        history.redo()?.let { restored ->
            _project.value = restored
            updateUndoRedo()
            scheduleSave(restored)
            scheduleRebuild()
            restoreSelection(restored)
        }
    }

    private fun restoreSelection(p: Project) {
        val id = _selectedId.value
        if (id != null && p.findClip(id) == null) _selectedId.value = null
    }

    private fun scheduleSave(project: Project) {
        saveJob?.cancel()
        saveJob = viewModelScope.launch(Dispatchers.IO) {
            delay(400)
            repo.saveSync(Timeline.withUpdatedTimestamp(project, System.currentTimeMillis()))
            withContext(Dispatchers.Main) { _saveState.value = "ok" }
        }
    }

    private fun scheduleRebuild() {
        compositionJob?.cancel()
        compositionJob = viewModelScope.launch {
            delay(260)
            rebuildComposition()
        }
    }

    fun rebuildComposition() {
        val p = _project.value ?: return
        viewModelScope.launch {
            try {
                val built = CompositionFactory(getApplication()).build(
                    project = p,
                    outputWidth = p.canvasWidth,
                    outputHeight = p.canvasHeight,
                    includeAudio = true,
                    exportFps = null,
                )
                _composition.value = built
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.Toast("Erro na pré-visualização: ${e.message ?: "desconhecido"}"))
            }
        }
    }

    // ------------------------------------------------------------------
    // Editing operations
    // ------------------------------------------------------------------

    fun splitAtPlayhead() {
        val t = _playhead.value
        mutate { Timeline.splitMainAt(it, t) ?: it }
    }

    fun deleteSelected() {
        val id = _selectedId.value ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_no_clip))
            return
        }
        mutate { Timeline.removeClipAnywhere(it, id) }
        _selectedId.value = null
    }

    fun duplicateSelected() {
        val id = _selectedId.value ?: return
        mutate { p ->
            val found = p.findClip(id) ?: return@mutate p
            val (track, clip) = found
            when (track.kind) {
                TrackKind.VIDEO -> {
                    val main = p.mainTrack() ?: return@mutate p
                    val index = main.clips.indexOfFirst { it.id == id }
                    if (index < 0) return@mutate p
                    val copy = clip.copy(id = UUID.randomUUID().toString())
                    val clips = main.clips.toMutableList()
                    clips.add(index + 1, copy)
                    Timeline.replaceTrack(p, main.copy(clips = clips))
                }
                TrackKind.LAYER, TrackKind.AUDIO -> {
                    val copy = clip.copy(
                        id = UUID.randomUUID().toString(),
                        startMs = clip.startMs + clip.effectiveDurationMs(),
                    )
                    Timeline.replaceTrack(p, track.copy(clips = track.clips + copy))
                }
            }
        }
    }

    fun moveClip(clipId: String, toIndex: Int, newStartMs: Long) {
        mutate { p ->
            val found = p.findClip(clipId) ?: return@mutate p
            val (track, clip) = found
            if (toIndex >= 0 && track.kind == TrackKind.VIDEO) {
                Timeline.moveOnMain(p, clipId, toIndex)
            } else {
                val moved = clip.copy(startMs = newStartMs.coerceAtLeast(0L))
                Timeline.replaceTrack(p, track.copy(clips = track.clips.map {
                    if (it.id == clipId) moved else it
                }))
            }
        }
    }

    fun addVideoClips(uris: List<String>) {
        if (uris.isEmpty()) return
        mutate { p ->
            var out = p
            for (uri in uris) {
                val durationMs = PcmDecoder.readDurationMs(getApplication(), Uri.parse(uri))
                    .coerceAtLeast(1_000L)
                val clip = Clip(
                    id = UUID.randomUUID().toString(),
                    kind = ClipKind.VIDEO,
                    uri = uri,
                    trimInMs = 0L,
                    trimOutMs = durationMs,
                )
                out = Timeline.appendOnMain(out, clip)
            }
            out
        }
    }

    fun addMusic(uri: String) {
        mutate { p ->
            val durationMs = PcmDecoder.readDurationMs(getApplication(), Uri.parse(uri))
                .coerceAtLeast(1_000L)
            val clip = Clip(
                id = UUID.randomUUID().toString(),
                kind = ClipKind.AUDIO,
                uri = uri,
                startMs = 0L,
                trimInMs = 0L,
                trimOutMs = durationMs,
            )
            Timeline.addAudioClip(p, clip)
        }
    }

    fun addImage(uri: String) {
        mutate { p ->
            val clip = Clip(
                id = UUID.randomUUID().toString(),
                kind = ClipKind.IMAGE,
                uri = uri,
                startMs = _playhead.value,
                durationMs = 4_000L,
                layer = LayerSpec(),
            )
            val (out, _) = Timeline.addLayerClip(p, clip)
            out
        }
    }

    fun addText(spec: TextSpec) {
        mutate { p ->
            val clip = Clip(
                id = UUID.randomUUID().toString(),
                kind = ClipKind.TEXT,
                startMs = _playhead.value,
                durationMs = 4_000L,
                text = spec,
            )
            val (out, _) = Timeline.addLayerClip(p, clip)
            out
        }
    }

    fun addPipVideo(uri: String): Boolean {
        val maxLayers = profile.maxVideoLayers
        val currentLayers = _project.value?.tracks
            ?.filter { it.kind == TrackKind.LAYER }
            ?.sumOf { t -> t.clips.count { it.kind == ClipKind.VIDEO } } ?: 0
        if (currentLayers >= maxLayers) {
            _events.tryEmit(
                UiEvent.ToastRes(
                    com.cutly.editor.R.string.layers_limit,
                    "${profile.name} · $maxLayers",
                ),
            )
            return false
        }
        mutate { p ->
            val durationMs = PcmDecoder.readDurationMs(getApplication(), Uri.parse(uri))
                .coerceAtLeast(1_000L)
            val clip = Clip(
                id = UUID.randomUUID().toString(),
                kind = ClipKind.VIDEO,
                uri = uri,
                startMs = _playhead.value,
                trimInMs = 0L,
                trimOutMs = durationMs,
                layer = LayerSpec(),
            )
            val (out, _) = Timeline.addLayerClip(p, clip)
            out
        }
        return true
    }

    fun setSpeed(speed: Float) = withSelected { clip ->
        clip.copy(speed = speed.coerceIn(0.25f, 4f))
    }

    fun setFilter(filter: FilterId) = withSelected { it.copy(filter = filter) }

    fun setAdjustments(adj: Adjustments) = withSelected { it.copy(adjustments = adj) }

    fun setVolume(volume: Float, fadeIn: Long, fadeOut: Long, muted: Boolean) = withSelected {
        it.copy(
            volume = volume.coerceIn(0f, 2f),
            fadeInMs = fadeIn.coerceAtLeast(0L),
            fadeOutMs = fadeOut.coerceAtLeast(0L),
            muted = muted,
        )
    }

    fun setZoom(zoom: ZoomSpec) = withSelected { it.copy(zoom = zoom) }

    fun setText(spec: TextSpec) = withSelected { clip ->
        if (clip.kind == ClipKind.TEXT) clip.copy(text = spec) else clip
    }

    fun setTextDuration(durationMs: Long) = withSelected { clip ->
        if (clip.kind == ClipKind.TEXT || clip.kind == ClipKind.IMAGE) {
            clip.copy(durationMs = durationMs.coerceAtLeast(500L))
        } else clip
    }

    fun setLayerSpec(spec: LayerSpec) = withSelected { clip ->
        if (clip.layer != null) clip.copy(layer = spec) else clip
    }

    fun setTransition(type: TransitionType, durationMs: Long) {
        val id = _selectedId.value ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_no_clip))
            return
        }
        mutate { p ->
            val found = p.findClip(id) ?: return@mutate p
            val (track, clip) = found
            if (track.kind != TrackKind.VIDEO) return@mutate p
            if (type == TransitionType.NONE) {
                Timeline.replaceClip(p, id) { it.copy(transition = TransitionSpec()) }
            } else {
                val index = track.clips.indexOfFirst { it.id == id }
                if (index < 0 || index >= track.clips.size - 1) {
                    _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.transition_need_next))
                    return@mutate p
                }
                Timeline.replaceClip(p, id) {
                    it.copy(transition = TransitionSpec(type, durationMs.coerceIn(200L, 2_000L)))
                }
            }
        }
    }

    /** Main-track clip under the playhead (for context actions). */
    fun clipAtPlayhead(): Clip? {
        val p = _project.value ?: return null
        return Timeline.mainClipAt(p, _playhead.value)
    }

    private fun withSelected(fn: (Clip) -> Clip) {
        val id = _selectedId.value ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_no_clip))
            return
        }
        mutate { p ->
            val before = p.findClip(id)?.second ?: return@mutate p
            val after = fn(before)
            if (after == before) return@mutate p
            var out = Timeline.replaceClip(p, id) { after }
            // Ripple positions after duration changes on layer/audio tracks.
            val track = out.findClip(id)?.first
            if (track != null && track.kind != TrackKind.VIDEO) {
                out = Timeline.compactTrack(out, track.id)
            }
            out
        }
    }

    // ------------------------------------------------------------------
    // Advanced tools
    // ------------------------------------------------------------------

    fun autoEnhanceSelected() {
        val id = _selectedId.value ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_no_clip))
            return
        }
        val clip = selectedClip() ?: return
        val uri = clip.uri ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_missing_media))
            return
        }
        viewModelScope.launch {
            _busy.value = true
            try {
                val stats = withContext(Dispatchers.IO) {
                    FrameAnalyzer.lumaStats(
                        getApplication(),
                        Uri.parse(uri),
                        clip.effectiveDurationMs(),
                        sampleCount = 20,
                    )
                }
                val adjustments = AutoEnhance.suggestAdjustments(stats)
                val filter = AutoEnhance.suggestFilter(stats)
                withSelected { it.copy(adjustments = adjustments, filter = filter) }
                _events.tryEmit(
                    UiEvent.ToastRes(com.cutly.editor.R.string.adjust_auto_done),
                )
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.Toast("Falha na análise: ${e.message ?: ""}"))
            } finally {
                _busy.value = false
            }
        }
    }

    /** Body Split: cuts at detected scene changes inside the selected clip. */
    fun bodySplitSelected() {
        val clip = selectedClip() ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.editor_no_clip))
            return
        }
        val uri = clip.uri ?: return
        val track = _project.value?.findClip(clip.id)?.first ?: return
        if (track.kind != TrackKind.VIDEO) return
        viewModelScope.launch {
            _busy.value = true
            try {
                val cuts = withContext(Dispatchers.IO) {
                    FrameAnalyzer.detectScenes(
                        getApplication(),
                        Uri.parse(uri),
                        clip.effectiveDurationMs(),
                    ).cutPositionsMs
                }
                val baseStart = Timeline.mainClipStarts(_project.value!!)
                    .getOrNull(
                        _project.value!!.mainTrack()!!.clips.indexOfFirst { it.id == clip.id },
                    ) ?: 0L
                val validCuts = cuts.filter {
                    it > 400 && it < clip.effectiveDurationMs() - 400
                }.sorted()
                if (validCuts.isEmpty()) {
                    _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.split_none_found))
                    return@launch
                }
                mutate { p ->
                    var out = p
                    // Split from the end so earlier offsets stay valid.
                    for (cut in validCuts.reversed()) {
                        out = Timeline.splitMainAt(out, baseStart + cut) ?: out
                    }
                    out
                }
                _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.split_found, "${validCuts.size}"))
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.Toast("Falha ao analisar: ${e.message ?: ""}"))
            } finally {
                _busy.value = false
            }
        }
    }

    fun detectBeatsOnSelected() {
        val clip = selectedClip() ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.audio_no_clip))
            return
        }
        val uri = clip.uri ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                val result = withContext(Dispatchers.IO) {
                    val pcm = PcmDecoder.decode(getApplication(), Uri.parse(uri), targetSampleRate = 22_050)
                        ?: return@withContext null
                    com.cutly.core.audio.BeatDetector.detect(pcm.samples, pcm.sampleRate)
                }
                if (result == null) {
                    _events.tryEmit(UiEvent.Toast("Não foi possível ler o áudio"))
                    return@launch
                }
                val offset = clipTrackStart(clip.id)
                val markers = result.beatsMs.map { BeatMarker(it + offset) }
                mutate(rebuild = false) { it.copy(beatMarkers = markers) }
                val bpm = result.bpm?.let { String.format("%.1f", it) } ?: "?"
                _events.tryEmit(
                    UiEvent.ToastRes(
                        com.cutly.editor.R.string.audio_beats_found,
                        "${markers.size} · $bpm",
                    ),
                )
            } finally {
                _busy.value = false
            }
        }
    }

    fun clearBeatMarkers() {
        mutate(rebuild = false) { it.copy(beatMarkers = emptyList()) }
    }

    /** Splits the clip under the playhead at every beat marker inside it. */
    fun splitOnBeats() {
        val p = _project.value ?: return
        if (p.beatMarkers.isEmpty()) {
            _events.tryEmit(UiEvent.Toast("Detecte as batidas primeiro"))
            return
        }
        val clip = clipAtPlayhead() ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.audio_no_clip))
            return
        }
        val baseStart = Timeline.mainClipStarts(p)
            .getOrNull(p.mainTrack()?.clips?.indexOfFirst { it.id == clip.id } ?: -1) ?: 0L
        val clipEnd = baseStart + clip.effectiveDurationMs()
        val markers = p.beatMarkers.map { it.timeMs }
            .filter { it > baseStart + 300 && it < clipEnd - 300 }
            .sorted()
        if (markers.isEmpty()) {
            _events.tryEmit(UiEvent.Toast("Nenhuma batida dentro deste clipe"))
            return
        }
        mutate { out ->
            var acc = out
            for (m in markers.reversed()) {
                acc = Timeline.splitMainAt(acc, m) ?: acc
            }
            acc
        }
        _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.split_found, "${markers.size}"))
    }

    private fun clipTrackStart(clipId: String): Long {
        val p = _project.value ?: return 0L
        return Timeline.mainClipStarts(p).getOrNull(
            p.mainTrack()?.clips?.indexOfFirst { it.id == clipId } ?: -1,
        ) ?: p.findClip(clipId)?.second?.startMs ?: 0L
    }

    // ------------------------------------------------------------------
    // Captions
    // ------------------------------------------------------------------

    fun generateCaptionsOffline() {
        val clip = clipAtPlayhead() ?: selectedClip() ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.audio_no_clip))
            return
        }
        val uri = clip.uri ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                val blocks = CaptionEngine.detectSpeechBlocks(
                    getApplication(),
                    Uri.parse(uri),
                    clip.effectiveDurationMs(),
                )
                if (blocks.isEmpty()) {
                    _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.captions_empty))
                    return@launch
                }
                addCaptionBlocks(blocks.map { it.copy(text = it.text.ifBlank { "Legenda" }) })
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.Toast("Falha nas legendas: ${e.message ?: ""}"))
            } finally {
                _busy.value = false
            }
        }
    }

    fun generateCaptionsOnline() {
        val url = settings.transcriptionUrl
        val key = settings.transcriptionKey
        if (url.isBlank()) {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.captions_need_config))
            return
        }
        val clip = clipAtPlayhead() ?: selectedClip() ?: run {
            _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.audio_no_clip))
            return
        }
        val uri = clip.uri ?: return
        viewModelScope.launch {
            _busy.value = true
            try {
                val blocks = CaptionEngine.transcribeOnline(
                    getApplication(),
                    Uri.parse(uri),
                    TranscriptionClient.Config(
                        url = url,
                        key = key,
                        model = settings.transcriptionModel,
                        language = "pt",
                    ),
                )
                if (blocks.isEmpty()) {
                    _events.tryEmit(UiEvent.ToastRes(com.cutly.editor.R.string.captions_empty))
                    return@launch
                }
                addCaptionBlocks(blocks)
            } catch (e: Exception) {
                _events.tryEmit(UiEvent.Toast(e.message ?: "Falha na transcrição"))
            } finally {
                _busy.value = false
            }
        }
    }

    private fun addCaptionBlocks(blocks: List<com.cutly.core.ai.CaptionPlanner.Block>) {
        val offset = clipTrackStart((clipAtPlayhead() ?: selectedClip())?.id ?: return)
        mutate { p ->
            var out = removeCaptionsInternal(p)
            for ((i, block) in blocks.withIndex()) {
                val clip = Clip(
                    id = UUID.randomUUID().toString(),
                    kind = ClipKind.TEXT,
                    startMs = offset + block.startMs,
                    durationMs = (block.endMs - block.startMs).coerceAtLeast(600L),
                    text = TextSpec(
                        text = block.text,
                        fontSize = 48f,
                        cy = 0.86f,
                        backgroundColor = 0x66000000,
                        shadow = false,
                    ),
                    autoGenerated = true,
                )
                val (next, _) = Timeline.addLayerClip(out, clip)
                out = next
            }
            out
        }
        _events.tryEmit(UiEvent.CaptionsReady(blocks.size))
    }

    fun clearCaptions() {
        mutate { removeCaptionsInternal(it) }
    }

    private fun removeCaptionsInternal(p: Project): Project {
        val tracks = p.tracks.map { track ->
            if (track.clips.any { it.autoGenerated }) {
                track.copy(clips = track.clips.filterNot { it.autoGenerated })
            } else track
        }.filterNot { it.kind == TrackKind.LAYER && it.clips.isEmpty() }
        return p.copy(tracks = tracks)
    }

    fun editCaptionText(clipId: String, text: String) {
        mutate { p ->
            Timeline.replaceClip(p, clipId) { clip ->
                val cur = clip.text
                if (clip.kind == ClipKind.TEXT && cur != null) {
                    clip.copy(text = cur.copy(text = text))
                } else clip
            }
        }
    }

    // ------------------------------------------------------------------
    // Export
    // ------------------------------------------------------------------

    fun exportHeight(): ExportHeight = settings.lastExportHeight.let { ExportHeight.fromName(it) }
    fun exportFps(): ExportFps = settings.lastExportFps.let { ExportFps.fromName(it) }
    fun exportQuality(): ExportQuality = settings.lastExportQuality.let { ExportQuality.fromName(it) }

    fun rememberExport(height: ExportHeight, fps: ExportFps, quality: ExportQuality) {
        settings.lastExportHeight = height.name
        settings.lastExportFps = fps.name
        settings.lastExportQuality = quality.name
    }

    /** True when the project has at least one video clip on the main track. */
    fun hasVideoContent(): Boolean =
        _project.value?.mainTrack()?.clips?.any { it.kind == ClipKind.VIDEO } == true

    /** Resolves the export size clamped by the device profile and codec caps. */
    fun resolveExportSize(height: ExportHeight): Pair<Int, Int> {
        val p = _project.value
        val aspect = if (p != null && p.canvasWidth > 0) p.aspectRatio() else 16f / 9f
        val profile = performance.profile
        val capped = com.cutly.core.perf.PerformanceSelector.clampExportHeight(profile, height.pixels)
        val w = (capped * aspect).toInt().let { if (it % 2 != 0) it + 1 else it }
        val h = if (capped % 2 != 0) capped + 1 else capped
        return w to h
    }

    fun videoBitrateFor(height: ExportHeight, quality: ExportQuality): Int {
        val base = when (quality) {
            ExportQuality.DRAFT -> 2_500_000
            ExportQuality.STANDARD -> 8_000_000
            ExportQuality.HIGH -> 16_000_000
        }
        val scale = height.pixels / 1080f
        val mult = com.cutly.core.perf.PerformanceSelector.bitrateMultiplier(performance.profile)
        return (base * scale * mult).toInt().coerceIn(800_000, 40_000_000)
    }

    suspend fun buildForExport(
        width: Int,
        height: Int,
        fps: Int,
        includeAudio: Boolean,
    ): CompositionFactory.Built {
        val p = _project.value ?: error("Sem projeto")
        return CompositionFactory(getApplication()).build(
            project = p,
            outputWidth = width,
            outputHeight = height,
            includeAudio = includeAudio,
            exportFps = fps,
        )
    }
}
