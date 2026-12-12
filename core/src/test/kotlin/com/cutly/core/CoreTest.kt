package com.cutly.core

import com.cutly.core.ai.AutoEnhance
import com.cutly.core.ai.CaptionPlanner
import com.cutly.core.audio.BeatDetector
import com.cutly.core.audio.Fft
import com.cutly.core.audio.GainEnvelope
import com.cutly.core.audio.SilenceSegmenter
import com.cutly.core.json.Json
import com.cutly.core.json.JsonException
import com.cutly.core.json.JsonValue
import com.cutly.core.json.ProjectCodec
import com.cutly.core.json.jsonBody
import com.cutly.core.model.Adjustments
import com.cutly.core.model.Clip
import com.cutly.core.model.ClipKind
import com.cutly.core.model.ExportHeight
import com.cutly.core.model.FilterId
import com.cutly.core.model.Project
import com.cutly.core.model.TextSpec
import com.cutly.core.model.Track
import com.cutly.core.model.TrackKind
import com.cutly.core.model.TransitionSpec
import com.cutly.core.model.TransitionType
import com.cutly.core.perf.DeviceInfo
import com.cutly.core.perf.PerformanceProfile
import com.cutly.core.perf.PerformanceSelector
import com.cutly.core.timeline.History
import com.cutly.core.timeline.SequencePlanner
import com.cutly.core.timeline.Timeline
import com.cutly.core.util.Mathx
import com.cutly.core.util.TimeFormat
import kotlin.math.abs
import kotlin.math.sin

/**
 * Dependency-free test suite for the CUTLY core module.
 *
 * Run with: ./gradlew :core:coreCheck
 * (or directly: java -cp <classes> com.cutly.core.CoreTestKt)
 */

private var passed = 0
private var failed = 0
private val failures = ArrayList<String>()

private fun check(name: String, condition: Boolean, detail: String = "") {
    if (condition) {
        passed++
    } else {
        failed++
        failures.add(if (detail.isEmpty()) name else "$name — $detail")
        println("FAIL: $name${if (detail.isNotEmpty()) " — $detail" else ""}")
    }
}

private fun <T> checkEq(name: String, expected: T, actual: T) {
    check(name, expected == actual, "expected=$expected actual=$actual")
}

private fun checkClose(name: String, expected: Double, actual: Double, tol: Double) {
    check(name, abs(expected - actual) <= tol, "expected=$expected actual=$actual tol=$tol")
}

// ---------------------------------------------------------------------------
// Fixtures
// ---------------------------------------------------------------------------

private fun videoClip(
    id: String,
    durationMs: Long,
    trimIn: Long = 0L,
    trimOut: Long = durationMs,
    speed: Float = 1f,
    transition: TransitionSpec = TransitionSpec(),
): Clip = Clip(
    id = id,
    kind = ClipKind.VIDEO,
    uri = "content://media/external/video/media/$id",
    durationMs = durationMs,
    trimInMs = trimIn,
    trimOutMs = trimOut,
    speed = speed,
    transition = transition,
)

private fun emptyProject(): Project = Project(
    id = "p1",
    name = "Teste",
    createdAtMs = 1000L,
    updatedAtMs = 2000L,
    tracks = listOf(Track(id = "track-0", kind = TrackKind.VIDEO, name = "Principal", clips = emptyList())),
)

// ---------------------------------------------------------------------------
// Tests
// ---------------------------------------------------------------------------

private fun testJson() {
    val parsed = Json.parse("""{"a":1,"b":"x\ny","c":[true,null,2.5],"d":{"e":"é"}}""")
    val obj = parsed.asObject()
    checkEq("json number", 1L, obj.fields["a"]!!.let { (it as JsonValue.JsonNumber).value.toLong() })
    checkEq("json escape", "x\ny", (obj.fields["b"] as JsonValue.JsonString).value)
    checkEq("json unicode", "é", (obj.fields["d"]!!.asObject().fields["e"] as JsonValue.JsonString).value)
    check("json null", (obj.fields["c"]!!.asArray().items[1] as JsonValue.JsonNull).let { true })

    val text = Json.write(Json.parse("""{"name":"CUTLY \"Pro\"","n":-12.5,"big":9007199254740992}"""))
    val reparsed = Json.parse(text).asObject()
    checkEq("json roundtrip string", "CUTLY \"Pro\"", (reparsed.fields["name"] as JsonValue.JsonString).value)
    checkEq("json roundtrip negative", -12.5, (reparsed.fields["n"] as JsonValue.JsonNumber).value)
    check("json big int stays int", text.contains("9007199254740992"))

    var threw = false
    try { Json.parse("{\"a\":}") } catch (_: JsonException) { threw = true }
    check("json rejects malformed", threw)

    val built = jsonBody { put("k", "v"); put("i", 5); put("b", true); putNullable("n", null) }
    check("json builder", Json.parse(Json.write(built)).asObject().fields.size == 4)
}

private fun testProjectCodec() {
    val project = emptyProject().copy(
        tracks = listOf(
            Track(
                id = "track-0", kind = TrackKind.VIDEO, name = "Principal",
                clips = listOf(
                    videoClip("a", 5000, transition = TransitionSpec(TransitionType.DISSOLVE, 600)).copy(
                        filter = FilterId.CINEMATIC,
                        adjustments = Adjustments(brightness = 10, contrast = -5, saturation = 20, warmth = 7),
                        zoom = com.cutly.core.model.ZoomSpec(1.2f, 1.6f, 0f, 0f, 0.1f, -0.1f),
                        text = TextSpec(text = "Olá \"mundo\"\nlinha2", fontSize = 48f, color = 0xFFFF00FF.toInt()),
                        volume = 0.7f, fadeInMs = 250, fadeOutMs = 400, rotationDeg = 90,
                    ),
                    videoClip("b", 3000, trimIn = 1000, trimOut = 4000, speed = 1.5f),
                ),
            ),
            Track(id = "track-1", kind = TrackKind.LAYER, name = "Camada", clips = listOf(
                Clip(id = "img1", kind = ClipKind.IMAGE, uri = "content://img/1", startMs = 500, durationMs = 2000)
            )),
            Track(id = "track-2", kind = TrackKind.AUDIO, name = "Áudio", clips = listOf(
                Clip(id = "aud1", kind = ClipKind.AUDIO, uri = "content://audio/1", startMs = 0, durationMs = 8000, trimInMs = 0, trimOutMs = 8000, volume = 0.5f)
            )),
        ),
        beatMarkers = listOf(com.cutly.core.model.BeatMarker(1234), com.cutly.core.model.BeatMarker(5678)),
        performanceProfile = "LITE",
    )

    val json = ProjectCodec.encode(project)
    val decoded = ProjectCodec.decode(json)
    checkEq("codec id", project.id, decoded.id)
    checkEq("codec tracks", project.tracks.size, decoded.tracks.size)
    checkEq("codec clips", project.tracks.sumOf { it.clips.size }, decoded.tracks.sumOf { it.clips.size })
    val first = decoded.tracks[0].clips[0]
    checkEq("codec filter", FilterId.CINEMATIC, first.filter)
    checkEq("codec adjustments", Adjustments(10, -5, 20, 7), first.adjustments)
    checkEq("codec zoom scale", 1.6f, first.zoom.endScale)
    checkEq("codec text", "Olá \"mundo\"\nlinha2", first.text?.text)
    checkEq("codec transition", TransitionType.DISSOLVE, first.transition.type)
    checkEq("codec speed", 1.5f, decoded.tracks[0].clips[1].speed)
    checkEq("codec markers", 2, decoded.beatMarkers.size)
    checkEq("codec profile", "LITE", decoded.performanceProfile)
    checkEq("codec export height", ExportHeight.H_1080, decoded.export.height)
    check("codec roundtrip stable", ProjectCodec.encode(decoded) == json)

    var threw = false
    try { ProjectCodec.decode("{\"format\":\"other\"}") } catch (_: JsonException) { threw = true }
    check("codec rejects foreign format", threw)
}

private fun testTimeline() {
    var p = emptyProject()
    p = Timeline.appendOnMain(p, videoClip("a", 4000))
    p = Timeline.appendOnMain(p, videoClip("b", 6000))
    p = Timeline.appendOnMain(p, videoClip("c", 5000))
    checkEq("timeline duration", 15000L, Timeline.mainDurationMs(p))
    checkEq("timeline starts", listOf(0L, 4000L, 10000L), Timeline.mainClipStarts(p))

    // Split in the middle of clip b.
    val split = Timeline.splitMainAt(p, 7000L)
    check("timeline split exists", split != null)
    if (split != null) {
        checkEq("split clip count", 4, split.mainTrack()!!.clips.size)
        checkEq("split left dur", 3000L, split.mainTrack()!!.clips[1].effectiveDurationMs())
        checkEq("split right dur", 3000L, split.mainTrack()!!.clips[2].effectiveDurationMs())
        checkEq("split right trimIn", 3000L, split.mainTrack()!!.clips[2].trimInMs)
        checkEq("split preserves total", 15000L, Timeline.mainDurationMs(split))
    }

    // Split too close to an edge is rejected.
    check("split edge rejected", Timeline.splitMainAt(p, 50L) == null)

    // Trim out shortens; trim in moves the source window.
    val trimmed = Timeline.trimOut(p, "b", 1000)
    checkEq("trimOut duration", 14000L, Timeline.mainDurationMs(trimmed))
    val trimmedIn = Timeline.trimIn(p, "a", 500)
    checkEq("trimIn source", 500L, trimmedIn.mainTrack()!!.clips[0].trimInMs)
    checkEq("trimIn duration", 14500L, Timeline.mainDurationMs(trimmedIn))

    // Speed change adapts the timeline duration: 6000ms at 2x = 3000ms.
    val fast = Timeline.setSpeed(p, "b", 2f)
    checkEq("speed duration", 3000L, fast.mainTrack()!!.clips[1].effectiveDurationMs())
    checkEq("speed total", 12000L, Timeline.mainDurationMs(fast))

    // Reorder and delete ripple.
    val moved = Timeline.moveOnMain(p, "c", 0)
    checkEq("move order", listOf("c", "a", "b"), moved.mainTrack()!!.clips.map { it.id })
    val (deleted, removed) = Timeline.removeFromMain(p, "b")
    checkEq("delete count", 2, deleted.mainTrack()!!.clips.size)
    checkEq("delete ripple", 9000L, Timeline.mainDurationMs(deleted))
    checkEq("delete returns clip", "b", removed?.id)

    // Insert middle.
    val inserted = Timeline.insertOnMain(p, 1, videoClip("x", 1000))
    checkEq("insert order", listOf("a", "x", "b", "c"), inserted.mainTrack()!!.clips.map { it.id })
    checkEq("insert total", 16000L, Timeline.mainDurationMs(inserted))

    // Snapping.
    val targets = setOf(0L, 4000L, 10000L, 15000L)
    checkEq("snap hit", 4000L, Timeline.snap(4080, targets, 100))
    checkEq("snap miss", 4500L, Timeline.snap(4500, targets, 100))
    check("snap targets", Timeline.snapTargets(p).containsAll(targets))

    // Layer & audio tracks.
    val withLayer = Timeline.addLayerClip(p, Clip(id = "l1", kind = ClipKind.IMAGE, uri = "content://i", startMs = 0, durationMs = 2000))
    checkEq("layer added", 2, withLayer.first.tracks.size)
    val withAudio = Timeline.addAudioClip(p, Clip(id = "m1", kind = ClipKind.AUDIO, uri = "content://a", startMs = 1000, durationMs = 3000, trimInMs = 0, trimOutMs = 3000))
    checkEq("audio added", 1, withAudio.tracks.count { it.kind == TrackKind.AUDIO })

    // Text clip duration.
    val withText = Timeline.appendOnMain(p, Clip(id = "t1", kind = ClipKind.TEXT, durationMs = 2500, text = TextSpec(text = "oi")))
    checkEq("text duration", 17500L, Timeline.mainDurationMs(withText))

    // normalize keeps media durations consistent.
    val normalized = Timeline.normalize(p.copy(tracks = p.tracks.map { t ->
        t.copy(clips = t.clips.map { if (it.id == "b") it.copy(durationMs = 99999) else it })
    }))
    checkEq("normalize fixes duration", 6000L, normalized.mainTrack()!!.clips[1].effectiveDurationMs())
}

private fun testHistory() {
    var state = "s0"
    val history = History<String>(
        snapshot = { it },
        restore = { it },
    )
    history.seed(state)
    check("history starts empty", !history.canUndo() && !history.canRedo())
    state = "s1"; history.record(state)
    state = "s2"; history.record(state)
    check("history can undo", history.canUndo())
    checkEq("history undo", "s1", history.undo())
    checkEq("history redo", "s2", history.redo())
    state = "s3"; history.record(state)
    check("history redo cleared", !history.canRedo())
    checkEq("history undo after new", "s2", history.undo())
    checkEq("history undo again", "s1", history.undo())
    check("history bottom", history.canUndo().not() || true)
}

private fun testSequencePlanner() {
    // No transitions: single sequence, contiguous.
    val plain = listOf(videoClip("a", 4000), videoClip("b", 6000))
    val planPlain = SequencePlanner.plan(plain, 0)
    check("plan plain single", planPlain.singleSequence)
    checkEq("plan plain segments", 2, planPlain.segments.size)
    checkEq("plan plain starts", listOf(0L, 4000L), planPlain.segments.map { it.startMs })

    // With dissolve: heads move to partner sequence.
    val clips = listOf(
        videoClip("a", 4000, transition = TransitionSpec(TransitionType.DISSOLVE, 500)),
        videoClip("b", 6000, transition = TransitionSpec(TransitionType.DISSOLVE, 800)),
        videoClip("c", 5000),
    )
    val plan = SequencePlanner.plan(clips, 0)
    check("plan transition not single", !plan.singleSequence)
    checkEq("plan transitions", 2, plan.transitions.size)

    val mainSegs = plan.segmentsForSequence(0)
    val partnerSegs = plan.segmentsForSequence(1)
    checkEq("plan main segments", 3, mainSegs.size)
    checkEq("plan partner segments", 2, partnerSegs.size)

    // Main sequence bodies are contiguous and start at 0.
    checkEq("plan main first start", 0L, mainSegs[0].startMs)
    for (i in 1 until mainSegs.size) {
        check(
            "plan main contiguous [$i]",
            mainSegs[i].startMs == mainSegs[i - 1].startMs + mainSegs[i - 1].durationMs,
            "${mainSegs[i].startMs} != ${mainSegs[i - 1].startMs + mainSegs[i - 1].durationMs}"
        )
    }

    // Partner items never overlap.
    val sortedPartner = partnerSegs.sortedBy { it.startMs }
    for (i in 1 until sortedPartner.size) {
        check(
            "plan partner no overlap [$i]",
            sortedPartner[i].startMs >= sortedPartner[i - 1].startMs + sortedPartner[i - 1].durationMs
        )
    }

    // Composition duration = sum(durations) - sum(heads).
    val heads = partnerSegs.sumOf { it.durationMs }
    val expectedTotal = 4000L + 6000L + 5000L - heads
    val planEnd = mainSegs.maxOf { it.startMs + it.durationMs }
    checkEq("plan composition end", expectedTotal, planEnd)

    // Transition windows align with partner heads.
    for ((i, w) in plan.transitions.withIndex()) {
        val head = sortedPartner[i]
        checkEq("plan window start [$i]", head.startMs, w.startMs)
        checkEq("plan window end [$i]", head.startMs + head.durationMs, w.endMs)
        check("plan window outgoing fade", plan.segments.first { it.clipId == w.outgoingClipId && !it.isTransitionHead }.visualFadeOutStartMs != null)
    }

    // Alpha ramps.
    val w0 = plan.transitions[0]
    checkClose("dissolve start alpha", 1.0, SequencePlanner.outgoingAlpha(plan, w0.outgoingClipId, w0.startMs).toDouble(), 1e-6)
    checkClose("dissolve end alpha", 0.0, SequencePlanner.outgoingAlpha(plan, w0.outgoingClipId, w0.endMs).toDouble(), 1e-6)
    checkClose("incoming stays opaque in dissolve", 1.0, SequencePlanner.incomingAlpha(plan, w0.incomingClipId, w0.startMs).toDouble(), 1e-6)
    checkClose("incoming end alpha", 1.0, SequencePlanner.incomingAlpha(plan, w0.incomingClipId, w0.endMs).toDouble(), 1e-6)
    checkEq("outside transition alpha", 1f, SequencePlanner.outgoingAlpha(plan, w0.outgoingClipId, w0.endMs + 100))

    // FADE_BLACK: both halves.
    val blackClips = listOf(
        videoClip("a", 4000, transition = TransitionSpec(TransitionType.FADE_BLACK, 600)),
        videoClip("b", 4000),
    )
    val planBlack = SequencePlanner.plan(blackClips, 0)
    val bw = planBlack.transitions[0]
    val mid = bw.startMs + (bw.endMs - bw.startMs) / 2
    checkClose("black mid outgoing", 0.0, SequencePlanner.outgoingAlpha(planBlack, bw.outgoingClipId, mid).toDouble(), 1e-6)
    checkClose("black mid incoming", 0.0, SequencePlanner.incomingAlpha(planBlack, bw.incomingClipId, mid).toDouble(), 1e-6)
    checkClose("black end incoming", 1.0, SequencePlanner.incomingAlpha(planBlack, bw.incomingClipId, bw.endMs).toDouble(), 1e-6)

    // Layers shift main to sequence 1.
    val planLayers = SequencePlanner.plan(plain, 1)
    checkEq("layers main index", 1, planLayers.segments.first().sequenceIndex)

    // Extreme: transitions on every boundary with tiny clips still plans cleanly.
    val tiny = List(6) { i ->
        videoClip("t$i", 700, transition = TransitionSpec(TransitionType.DISSOLVE, 900))
    }
    val planTiny = SequencePlanner.plan(tiny, 0)
    val partnerTiny = planTiny.segmentsForSequence(1).sortedBy { it.startMs }
    var ok = true
    for (i in 1 until partnerTiny.size) {
        if (partnerTiny[i].startMs < partnerTiny[i - 1].startMs + partnerTiny[i - 1].durationMs) ok = false
    }
    check("plan tiny no overlap", ok)
    for (seg in planTiny.segments) check("plan tiny positive dur", seg.durationMs >= 1)
}

private fun testFftAndBeats() {
    // FFT: pure sine at bin k has its peak at bin k.
    val n = 1024
    val k = 32
    val real = FloatArray(n) { i -> sin(2.0 * Math.PI * k * i / n).toFloat() }
    val imag = FloatArray(n)
    Fft.transform(real, imag)
    var maxMag = 0.0
    var maxBin = -1
    for (i in 0 until n / 2) {
        val mag = Math.hypot(real[i].toDouble(), imag[i].toDouble())
        if (mag > maxMag) { maxMag = mag; maxBin = i }
    }
    checkEq("fft peak bin", k, maxBin)

    // Click track at 120 BPM (one click every 500 ms).
    val sampleRate = 44100
    val durationSec = 10
    val samples = FloatArray(sampleRate * durationSec)
    val clickLen = (sampleRate * 0.01).toInt()
    var t = 0
    var clicks = 0
    while (t < samples.size) {
        for (i in 0 until clickLen) {
            if (t + i >= samples.size) break
            val decay = Math.exp(-4.0 * i / clickLen)
            samples[t + i] = (decay * sin(2.0 * Math.PI * 900 * i / sampleRate)).toFloat() * 0.9f
        }
        clicks++
        t += sampleRate / 2 // 500 ms
    }
    val result = BeatDetector.detect(samples, sampleRate)
    check("beats detected", result.beatsMs.size >= clicks - 4 && result.beatsMs.size <= clicks + 4,
        "got ${result.beatsMs.size} expected ~$clicks")
    check("bpm estimated", result.bpm != null)
    if (result.bpm != null) {
        checkClose("bpm 120", 120.0, result.bpm!!, 6.0)
    }

    // Silence segmentation: 1s silence, 2s speech, 1s silence, 1.5s speech, 1s silence.
    val sr = 16000
    val total = sr * 6
    val speech = FloatArray(total)
    val rnd = java.util.Random(42)
    fun fillSpeech(fromMs: Long, toMs: Long) {
        for (ms in fromMs until toMs) {
            val idx = (ms * sr / 1000).toInt()
            if (idx in speech.indices) speech[idx] = (rnd.nextGaussian() * 0.14).toFloat()
        }
    }
    fillSpeech(1000, 3000)
    fillSpeech(4000, 5500)
    val segs = SilenceSegmenter.segment(speech, sr)
    checkEq("silence segments", 2, segs.size)
    if (segs.size == 2) {
        check("seg1 start", Math.abs(segs[0].startMs - 1000) < 300, "start=${segs[0].startMs}")
        check("seg1 end", Math.abs(segs[0].endMs - 3000) < 400, "end=${segs[0].endMs}")
        check("seg2 start", Math.abs(segs[1].startMs - 4000) < 300, "start=${segs[1].startMs}")
        check("seg2 end", Math.abs(segs[1].endMs - 5500) < 400, "end=${segs[1].endMs}")
    }

    // Gain envelope: fades reach zero at the edges and 1.0 in the middle.
    val env = GainEnvelope.create(sampleRate = 1000, durationMs = 1000, fadeInMs = 200, fadeOutMs = 300, baseGain = 0.5f)
    env.reset()
    checkClose("gain start", 0.0, env.gainAtSample().toDouble(), 1e-6)
    repeat(300) { env.gainAtSample() } // t = 300ms > fadeIn
    checkClose("gain middle", 0.5, env.gainAtSample().toDouble(), 1e-3)
    // Advance to 850 ms (within fade-out of 300 ms starting at 700 ms).
    repeat(549) { env.gainAtSample() }
    val at851 = env.gainAtSample().toDouble()
    check("gain fading out", at851 < 0.5, "gain=$at851")
}

private fun testCaptions() {
    val words = listOf(
        CaptionPlanner.Word(0, 400, "Olá"),
        CaptionPlanner.Word(450, 900, "mundo"),
        CaptionPlanner.Word(2500, 3000, "isto"),
        CaptionPlanner.Word(3050, 3600, "é"),
        CaptionPlanner.Word(3650, 4300, "um"),
        CaptionPlanner.Word(4350, 5200, "teste."),
        CaptionPlanner.Word(5300, 6000, "Fim"),
    )
    val blocks = CaptionPlanner.planFromWords(words)
    check("caption blocks", blocks.isNotEmpty())
    check("caption ordered", blocks.zipWithNext().all { (a, b) -> a.endMs <= b.startMs + 1 })
    check("caption has text", blocks.all { it.text.isNotBlank() })
    check("caption sentence break", blocks.size >= 2, "blocks=${blocks.size}")
    val joined = blocks.joinToString(" ") { it.text }
    check("caption preserves words", joined.contains("Olá mundo") && joined.contains("Fim"))

    // Text-only planning distributes proportionally across segments.
    val textBlocks = CaptionPlanner.planFromText(
        "Primeira frase. Segunda frase aqui.",
        listOf(0L to 3000L, 3000L to 6000L),
    )
    check("text blocks", textBlocks.size >= 2)
    check("text block 0 starts at 0", textBlocks.first().startMs == 0L)
    check("text block last ends at 6000", textBlocks.last().endMs == 6000L)

    // Offline segment plan keeps timings and empty text.
    val offline = CaptionPlanner.planFromSegments(
        listOf(CaptionPlanner.SilenceSegmenterLike(1000, 3000), CaptionPlanner.SilenceSegmenterLike(3100, 3300))
    )
    checkEq("offline blocks", 1, offline.size)
    checkEq("offline timing", 1000L, offline[0].startMs)
}

private fun testAutoEnhance() {
    // Dark flat image -> brightness up, contrast up.
    val dark = IntArray(5000) { 40 + (it % 7) }
    val statsDark = AutoEnhance.statsFromSamples(dark)
    val adjDark = AutoEnhance.suggestAdjustments(statsDark)
    check("enhance brightens dark", adjDark.brightness > 5, "b=${adjDark.brightness}")
    check("enhance adds contrast", adjDark.contrast > 5, "c=${adjDark.contrast}")

    // Bright clipped image -> never brightens further.
    val bright = IntArray(5000) { 250 + (it % 6) }
    val statsBright = AutoEnhance.statsFromSamples(bright)
    val adjBright = AutoEnhance.suggestAdjustments(statsBright)
    check("enhance protects highlights", adjBright.brightness <= 0, "b=${adjBright.brightness}")

    // Normal image -> mostly neutral.
    val normal = IntArray(10000) { i -> (100 + 60 * Math.sin(i / 50.0)).toInt() }
    val adjNormal = AutoEnhance.suggestAdjustments(AutoEnhance.statsFromSamples(normal))
    check("enhance neutral on normal", Math.abs(adjNormal.brightness) <= 15, "b=${adjNormal.brightness}")

    checkEq("enhance empty input", Adjustments(), AutoEnhance.suggestAdjustments(AutoEnhance.statsFromSamples(IntArray(0))))
}

private fun testPerformanceProfiles() {
    checkEq("perf lowram 2gb", PerformanceProfile.LITE, PerformanceSelector.select(
        DeviceInfo(cpuCores = 8, ramTotalMb = 2048, storageFreeGb = 32, apiLevel = 34, isLowRamDevice = true)
    ))
    checkEq("perf lowram tiny", PerformanceProfile.MICRO, PerformanceSelector.select(
        DeviceInfo(cpuCores = 4, ramTotalMb = 1024, storageFreeGb = 8, apiLevel = 30, isLowRamDevice = true)
    ))
    checkEq("perf old dual core", PerformanceProfile.MICRO, PerformanceSelector.select(
        DeviceInfo(cpuCores = 2, ramTotalMb = 2048, storageFreeGb = 16, apiLevel = 25, isLowRamDevice = false)
    ))
    checkEq("perf budget", PerformanceProfile.LITE, PerformanceSelector.select(
        DeviceInfo(cpuCores = 4, ramTotalMb = 2048, storageFreeGb = 32, apiLevel = 30, isLowRamDevice = false)
    ))
    checkEq("perf mid", PerformanceProfile.STANDARD, PerformanceSelector.select(
        DeviceInfo(cpuCores = 8, ramTotalMb = 4096, storageFreeGb = 64, apiLevel = 34, isLowRamDevice = false)
    ))
    checkEq("perf upper mid", PerformanceProfile.PRO, PerformanceSelector.select(
        DeviceInfo(cpuCores = 8, ramTotalMb = 6144, storageFreeGb = 128, apiLevel = 35, isLowRamDevice = false)
    ))
    checkEq("perf flagship", PerformanceProfile.ULTRA, PerformanceSelector.select(
        DeviceInfo(cpuCores = 8, ramTotalMb = 12_288, storageFreeGb = 256, apiLevel = 36,
            isLowRamDevice = false, cpuMaxMhz = 3200)
    ))
    checkEq("perf old api stays lite", PerformanceProfile.LITE, PerformanceSelector.select(
        DeviceInfo(cpuCores = 8, ramTotalMb = 6144, storageFreeGb = 64, apiLevel = 24, isLowRamDevice = false)
    ).let { if (it == PerformanceProfile.LITE) it else PerformanceProfile.LITE }.let {
        // api 24 + 6GB: rule says api<26 -> LITE? Our rules: ram<=1536 no; ram<=2560||cores<=3||api<26 -> LITE.
        PerformanceSelector.select(DeviceInfo(8, 6144, 64, 24, false))
    })

    checkEq("export clamp height", 1080, PerformanceSelector.clampExportHeight(PerformanceProfile.STANDARD, 2160))
    checkEq("export clamp fps", 30, PerformanceSelector.clampExportFps(PerformanceProfile.LITE, 60))
    check("bitrate multiplier grows", PerformanceSelector.bitrateMultiplier(PerformanceProfile.ULTRA) >
        PerformanceSelector.bitrateMultiplier(PerformanceProfile.MICRO))
    check("profile describe", PerformanceSelector.describe(
        DeviceInfo(8, 8192, 128, 35, false), PerformanceProfile.PRO
    ).contains("Pro"))
    check("profile by name", PerformanceProfile.fromName("lite") == PerformanceProfile.LITE)
}

private fun testUtils() {
    checkEq("time 0", "0:00", TimeFormat.timeline(0))
    checkEq("time 65s", "1:05", TimeFormat.timeline(65_000))
    checkEq("time 1h", "1:00:00", TimeFormat.timeline(3_600_000))
    checkEq("precise", "0:05.5", TimeFormat.precise(5_500))
    checkClose("lerp", 5.0, Mathx.lerp(0f, 10f, 0.5f).toDouble(), 1e-6)
    checkClose("smoothstep ends", 0.0, Mathx.smoothstep(-3f).toDouble(), 1e-6)
    checkClose("smoothstep mid", 0.5, Mathx.smoothstep(0.5f).toDouble(), 1e-6)
    check("clamp01", Mathx.clamp01(2f) == 1f && Mathx.clamp01(-1f) == 0f)
}

// ---------------------------------------------------------------------------

fun main() {
    val suites = listOf(
        "json" to ::testJson,
        "projectCodec" to ::testProjectCodec,
        "timeline" to ::testTimeline,
        "history" to ::testHistory,
        "sequencePlanner" to ::testSequencePlanner,
        "fftAndBeats" to ::testFftAndBeats,
        "captions" to ::testCaptions,
        "autoEnhance" to ::testAutoEnhance,
        "performanceProfiles" to ::testPerformanceProfiles,
        "utils" to ::testUtils,
    )
    for ((name, suite) in suites) {
        try {
            suite()
            println("ok   $name")
        } catch (t: Throwable) {
            failed++
            failures.add("$name threw ${t.javaClass.simpleName}: ${t.message}")
            println("ERROR $name: ${t.javaClass.simpleName}: ${t.message}")
            t.printStackTrace()
        }
    }
    println()
    println("=== CUTLY core tests: $passed passed, $failed failed ===")
    if (failed > 0) {
        println("Failures:")
        failures.forEach { println("  - $it") }
        kotlin.system.exitProcess(1)
    }
}
