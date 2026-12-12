package com.cutly.editor.editor

import com.cutly.editor.data.MediaUri

import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Space
import android.widget.Switch
import android.widget.TextView
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.fragment.app.Fragment
import androidx.fragment.app.viewModels
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cutly.core.model.Adjustments
import com.cutly.core.model.ExportHeight
import com.cutly.core.model.ExportFps
import com.cutly.core.model.ExportQuality
import com.cutly.core.model.FilterId
import com.cutly.core.model.LayerSpec
import com.cutly.core.model.TextSpec
import com.cutly.core.model.TransitionType
import com.cutly.core.model.ZoomSpec
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import com.cutly.editor.data.SettingsRepository
import com.cutly.editor.databinding.ActivityEditorBinding
import com.cutly.editor.engine.Filters
import com.cutly.editor.engine.PreviewEngine
import com.cutly.editor.export.ExportBus
import com.cutly.editor.export.ExportService
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class EditorFragment : Fragment() {

    companion object {
        private const val ARG_PROJECT_ID = "project_id"
        fun newInstance(projectId: String) = EditorFragment().apply {
            arguments = Bundle().apply { putString(ARG_PROJECT_ID, projectId) }
        }
    }

    private val viewModel: EditorViewModel by viewModels()
    private var binding: ActivityEditorBinding? = null
    private val previewEngine = PreviewEngine()

    private var currentPanel: String? = null

    private val pickVideo: ActivityResultLauncher<PickVisualMediaRequest> =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let {
                MediaUri.takePersistable(requireContext(), it)
                viewModel.addVideoClips(listOf(it.toString()))
            }
        }

    private val pickImage: ActivityResultLauncher<PickVisualMediaRequest> =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let {
                MediaUri.takePersistable(requireContext(), it)
                viewModel.addImage(it.toString())
            }
        }

    private val pickPip: ActivityResultLauncher<PickVisualMediaRequest> =
        registerForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
            uri?.let {
                MediaUri.takePersistable(requireContext(), it)
                viewModel.addPipVideo(it.toString())
            }
        }

    private val pickAudio: ActivityResultLauncher<Array<String>> =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let {
                MediaUri.takePersistable(requireContext(), it)
                viewModel.addMusic(it.toString())
            }
        }

    // ------------------------------------------------------------------

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val b = ActivityEditorBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return
        val projectId = requireArguments().getString(ARG_PROJECT_ID) ?: run {
            requireActivity().finish()
            return
        }
        viewModel.load(projectId)

        setupPreview(b)
        setupTimeline(b)
        setupToolbar(b)
        setupTopBar(b)
        observeState(b)
    }

    // ------------------------------------------------------------------

    private fun setupPreview(b: ActivityEditorBinding) {
        b.previewSurface.holder.addCallback(object : android.view.SurfaceHolder.Callback {
            override fun surfaceCreated(holder: android.view.SurfaceHolder) {
                previewEngine.attach(b.previewSurface)
            }

            override fun surfaceChanged(
                holder: android.view.SurfaceHolder,
                format: Int,
                width: Int,
                height: Int,
            ) = Unit

            override fun surfaceDestroyed(holder: android.view.SurfaceHolder) {
                previewEngine.detach()
            }
        })

        previewEngine.listener = object : PreviewEngine.Listener {
            override fun onPlaybackChanged(isPlaying: Boolean, positionMs: Long, durationMs: Long) {
                viewModel.seek(positionMs)
                binding?.let { updatePlayButton(it, isPlaying) }
            }

            override fun onError(message: String) {
                binding?.previewError?.apply {
                    text = getString(R.string.editor_preview_error, message)
                    visibility = View.VISIBLE
                    postDelayed({ visibility = View.GONE }, 5_000)
                }
            }

            override fun onFirstFrame() {
                binding?.previewLoading?.visibility = View.GONE
            }
        }

        b.previewInteraction.listener = object : PreviewInteractionView.Listener {
            override fun onTap() {
                if (previewEngine.isPlaying()) previewEngine.pause() else previewEngine.play()
            }

            override fun onManualZoom(scale: Float, panX: Float, panY: Float) {
                val surface = binding?.previewSurface ?: return
                surface.scaleX = scale
                surface.scaleY = scale
                surface.translationX = panX * surface.width / 2f
                surface.translationY = -panY * surface.height / 2f
            }

            override fun onGestureEnd() {
                val surface = binding?.previewSurface ?: return
                val scale = surface.scaleX
                val panX = surface.translationX / (surface.width / 2f).coerceAtLeast(1f)
                val panY = -surface.translationY / (surface.height / 2f).coerceAtLeast(1f)
                surface.animate().scaleX(1f).scaleY(1f).translationX(0f).translationY(0f)
                    .setDuration(160).start()
                val clip = viewModel.selectedClip() ?: return
                viewModel.setZoom(
                    clip.zoom.copy(
                        startScale = scale.coerceIn(1f, 4f),
                        endScale = scale.coerceIn(1f, 4f),
                        startPanX = panX.coerceIn(-1f, 1f),
                        startPanY = panY.coerceIn(-1f, 1f),
                        endPanX = panX.coerceIn(-1f, 1f),
                        endPanY = panY.coerceIn(-1f, 1f),
                    ),
                )
            }
        }
    }

    private fun updatePlayButton(b: ActivityEditorBinding, playing: Boolean) {
        // Play/pause is handled by tap on preview; no dedicated button in layout.
        b.previewInteraction.contentDescription =
            if (playing) "Pausar" else "Reproduzir"
    }

    private fun setupTimeline(b: ActivityEditorBinding) {
        b.timeline.listener = object : TimelineView.Listener {
            override fun onSeek(timeMs: Long) {
                viewModel.seek(timeMs)
                previewEngine.seekTo(timeMs)
            }

            override fun onSelect(clipId: String?) {
                viewModel.select(clipId)
            }

            override fun onMoveClip(clipId: String, toIndex: Int, newStartMs: Long) {
                viewModel.moveClip(clipId, toIndex, newStartMs)
            }

            override fun onHaptic() {
                binding?.timeline?.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS)
            }
        }
    }

    private fun setupTopBar(b: ActivityEditorBinding) {
        b.btnBack.setOnClickListener {
            previewEngine.pause()
            requireActivity().finish()
        }
        b.btnUndo.setOnClickListener { viewModel.undo() }
        b.btnRedo.setOnClickListener { viewModel.redo() }
        b.btnExport.setOnClickListener { showExportDialog() }
    }

    // ------------------------------------------------------------------
    // Tools
    // ------------------------------------------------------------------

    private val tools = listOf(
        Tool("add", R.string.editor_add, R.drawable.ic_plus),
        Tool("split", R.string.tool_split_panel, R.drawable.ic_scissors),
        Tool("speed", R.string.tool_speed, R.drawable.ic_speed),
        Tool("filter", R.string.tool_filters, R.drawable.ic_filter),
        Tool("adjust", R.string.tool_adjust, R.drawable.ic_adjust),
        Tool("audio", R.string.tool_volume, R.drawable.ic_volume),
        Tool("text", R.string.tool_text, R.drawable.ic_text),
        Tool("transition", R.string.tool_transition, R.drawable.ic_transition),
        Tool("zoom", R.string.tool_zoom, R.drawable.ic_zoom),
        Tool("layers", R.string.tool_layers, R.drawable.ic_layers),
        Tool("captions", R.string.tool_captions_panel, R.drawable.ic_captions),
        Tool("auto", R.string.tool_auto, R.drawable.ic_wand),
    )

    private fun setupToolbar(b: ActivityEditorBinding) {
        val adapter = ToolAdapter(tools) { tool -> onTool(tool.id) }
        b.toolBar.layoutManager =
            LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        b.toolBar.adapter = adapter
    }

    private fun onTool(id: String) {
        if (currentPanel == id) {
            hidePanel()
            return
        }
        currentPanel = id
        when (id) {
            "add" -> panelAdd()
            "split" -> panelSplit()
            "speed" -> panelSpeed()
            "filter" -> panelFilter()
            "adjust" -> panelAdjust()
            "audio" -> panelAudio()
            "text" -> panelText()
            "transition" -> panelTransition()
            "zoom" -> panelZoom()
            "layers" -> panelLayers()
            "captions" -> panelCaptions()
            "auto" -> panelAuto()
        }
    }

    private fun hidePanel() {
        currentPanel = null
        binding?.panelContainer?.visibility = View.GONE
        binding?.panelContainer?.removeAllViews()
    }

    private fun panelFrame(title: Int): LinearLayout {
        val b = binding ?: error("no binding")
        val container = b.panelContainer
        container.removeAllViews()
        container.visibility = View.VISIBLE

        val root = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(10), dp(14), dp(14))
        }

        val header = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        header.addView(TextView(requireContext()).apply {
            text = getString(title)
            textSize = 14f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_primary))
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        })
        header.addView(Button(requireContext()).apply {
            text = "✕"
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_secondary))
            background = null
            setOnClickListener { hidePanel() }
        })
        root.addView(header)

        val content = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
        root.addView(content)
        container.addView(root)
        return content
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun row(): LinearLayout = LinearLayout(requireContext()).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT,
        )
    }

    private fun label(text: String, widthDp: Int = 110): TextView =
        TextView(requireContext()).apply {
            this.text = text
            textSize = 12f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_secondary))
            layoutParams = LinearLayout.LayoutParams(dp(widthDp), LinearLayout.LayoutParams.WRAP_CONTENT)
        }

    private fun slider(
        max: Int,
        progress: Int,
        onChange: (Int) -> Unit,
        onCommit: ((Int) -> Unit)? = null,
    ): SeekBar = SeekBar(requireContext()).apply {
        this.max = max
        this.progress = progress
        layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar?, p: Int, fromUser: Boolean) {
                if (fromUser) onChange(p)
            }
            override fun onStartTrackingTouch(sb: SeekBar?) = Unit
            override fun onStopTrackingTouch(sb: SeekBar?) {
                onCommit?.invoke(sb?.progress ?: 0)
            }
        })
    }

    private fun chip(text: String, checked: Boolean, onClick: () -> Unit): Chip =
        Chip(requireContext()).apply {
            this.text = text
            isCheckable = true
            isChecked = checked
            isClickable = true
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_primary))
            chipBackgroundColor = android.content.res.ColorStateList.valueOf(
                ContextCompat.getColor(
                    requireContext(),
                    if (checked) R.color.cutly_primary_dim else R.color.cutly_surface_high,
                ),
            )
            setOnClickListener { onClick() }
        }

    private fun chipRow(vararg chips: Chip): HorizontalScrollView {
        val group = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, dp(4), 0, dp(4))
        }
        for (c in chips) {
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
            lp.marginEnd = dp(6)
            group.addView(c, lp)
        }
        return HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(group)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            )
        }
    }

    private fun requireSelected(): Boolean {
        if (viewModel.selectedClip() == null) {
            toast(getString(R.string.editor_no_clip))
            return false
        }
        return true
    }

    private fun toast(msg: String) {
        android.widget.Toast.makeText(requireContext(), msg, android.widget.Toast.LENGTH_SHORT).show()
    }

    // ------------------------------------------------------------------
    // Panels
    // ------------------------------------------------------------------

    private fun panelAdd() {
        val content = panelFrame(R.string.editor_add)
        val grid = LinearLayout(requireContext()).apply { orientation = LinearLayout.VERTICAL }

        fun button(text: Int, icon: Int, onClick: () -> Unit) {
            grid.addView(MaterialButton(requireContext()).apply {
                setText(text)
                setIconResource(icon)
                iconGravity = MaterialButton.ICON_GRAVITY_START
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            })
        }
        button(R.string.tool_layers, R.drawable.ic_video) {
            pickVideo.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo))
        }
        button(R.string.layers_add_image, R.drawable.ic_image) {
            pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
        }
        button(R.string.layers_add_video, R.drawable.ic_plus) {
            pickPip.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
        }
        button(R.string.audio_pick_music, R.drawable.ic_music) {
            pickAudio.launch(arrayOf("audio/*"))
        }
        button(R.string.text_add, R.drawable.ic_text) { showTextDialog(null) }
        content.addView(grid)
    }

    private fun panelSplit() {
        val content = panelFrame(R.string.tool_split_panel)
        fun button(text: Int, onClick: () -> Unit) {
            content.addView(MaterialButton(requireContext()).apply {
                setText(text)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            })
        }
        button(R.string.split_at_playhead) {
            viewModel.splitAtPlayhead()
            toast(getString(R.string.editor_saved))
        }
        button(R.string.split_body) { viewModel.bodySplitSelected() }
        button(R.string.split_duplicate) { viewModel.duplicateSelected() }
        button(R.string.split_delete) { viewModel.deleteSelected() }
    }

    private fun panelSpeed() {
        if (!requireSelected()) return
        val content = panelFrame(R.string.speed_title)
        val clip = viewModel.selectedClip()
        val speeds = listOf(0.25f, 0.5f, 0.75f, 1f, 1.5f, 2f, 3f, 4f)
        content.addView(chipRow(*speeds.map { s ->
            chip(
                if (s == 1f) "1x" else "${s}x",
                clip?.speed == s,
            ) { viewModel.setSpeed(s); hidePanel() }
        }.toTypedArray()))
        content.addView(TextView(requireContext()).apply {
            text = getString(R.string.speed_hint)
            textSize = 11f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_muted))
        })
    }

    private fun panelFilter() {
        if (!requireSelected()) return
        val content = panelFrame(R.string.filters_title)
        val clip = viewModel.selectedClip()
        val ids = FilterId.values()
        val row1 = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
        val row2 = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
        ids.forEachIndexed { index, id ->
            val c = chip(Filters.labelOf(id), clip?.filter == id) {
                viewModel.setFilter(id)
                hidePanel()
            }
            val target = if (index < 5) row1 else row2
            val lp = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { marginEnd = dp(6) }
            target.addView(c, lp)
        }
        content.addView(HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(row1)
        })
        content.addView(HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(row2)
        })
    }

    private fun panelAdjust() {
        if (!requireSelected()) return
        val content = panelFrame(R.string.tool_adjust)
        val clip = viewModel.selectedClip() ?: return
        val start = clip.adjustments

        fun adjustRow(name: Int, value: Int, get: (Adjustments, Int) -> Adjustments) {
            val row = row()
            row.addView(label(getString(name)))
            row.addView(slider(
                max = 200,
                progress = value + 100,
                onChange = { p ->
                    val v = p - 100
                    viewModel.setAdjustments(get(start.copy(), v))
                },
                onCommit = { p ->
                    val v = p - 100
                    viewModel.setAdjustments(get(start.copy(), v))
                },
            ))
            content.addView(row)
        }
        adjustRow(R.string.adjust_brightness, start.brightness) { a, v -> a.copy(brightness = v) }
        adjustRow(R.string.adjust_contrast, start.contrast) { a, v -> a.copy(contrast = v) }
        adjustRow(R.string.adjust_saturation, start.saturation) { a, v -> a.copy(saturation = v) }
        adjustRow(R.string.adjust_warmth, start.warmth) { a, v -> a.copy(warmth = v) }

        val actions = row()
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.adjust_reset)
            setOnClickListener {
                viewModel.setAdjustments(Adjustments())
                hidePanel()
            }
        })
        (actions.getChildAt(0) as View).layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT,
        ).apply { marginEnd = dp(8) }
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.adjust_auto)
            setOnClickListener {
                viewModel.autoEnhanceSelected()
                hidePanel()
            }
        })
        val spacer = Space(requireContext())
        spacer.layoutParams = LinearLayout.LayoutParams(0, 1, 1f)
        actions.addView(spacer)
        content.addView(actions)
    }

    private fun panelAudio() {
        val content = panelFrame(R.string.tool_volume)
        val clip = viewModel.selectedClip()

        if (clip != null) {
            val volRow = row()
            volRow.addView(label(getString(R.string.audio_volume)))
            volRow.addView(slider(
                max = 200,
                progress = (clip.volume * 100).toInt(),
                onChange = { p ->
                    viewModel.setVolume(
                        p / 100f, clip.fadeInMs, clip.fadeOutMs, clip.muted,
                    )
                },
                onCommit = { p ->
                    viewModel.setVolume(
                        p / 100f, clip.fadeInMs, clip.fadeOutMs, clip.muted,
                    )
                },
            ))
            content.addView(volRow)

            val fadeRow = row()
            fadeRow.addView(label(getString(R.string.audio_fade_in), 80))
            fadeRow.addView(slider(
                max = 3000,
                progress = clip.fadeInMs.toInt(),
                onChange = {},
                onCommit = { p ->
                    viewModel.setVolume(clip.volume, p.toLong(), clip.fadeOutMs, clip.muted)
                },
            ))
            content.addView(fadeRow)

            val fadeOutRow = row()
            fadeOutRow.addView(label(getString(R.string.audio_fade_out), 80))
            fadeOutRow.addView(slider(
                max = 3000,
                progress = clip.fadeOutMs.toInt(),
                onChange = {},
                onCommit = { p ->
                    viewModel.setVolume(clip.volume, clip.fadeInMs, p.toLong(), clip.muted)
                },
            ))
            content.addView(fadeOutRow)

            val muteRow = row()
            muteRow.addView(label(getString(R.string.audio_mute)))
            muteRow.addView(Switch(requireContext()).apply {
                isChecked = clip.muted
                setOnCheckedChangeListener { _, checked ->
                    viewModel.setVolume(clip.volume, clip.fadeInMs, clip.fadeOutMs, checked)
                }
            })
            content.addView(muteRow)
        }

        val actions = row()
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.audio_pick_music)
            setOnClickListener { pickAudio.launch(arrayOf("audio/*")) }
        })
        actions.addView(Space(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), 1)
        })
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.audio_detect_beats)
            setOnClickListener {
                viewModel.detectBeatsOnSelected()
                hidePanel()
            }
        })
        content.addView(actions)

        val actions2 = row()
        actions2.addView(MaterialButton(requireContext()).apply {
            setText(R.string.audio_split_beats)
            setOnClickListener {
                viewModel.splitOnBeats()
                hidePanel()
            }
        })
        actions2.addView(Space(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), 1)
        })
        actions2.addView(MaterialButton(requireContext()).apply {
            setText(R.string.audio_clear_beats)
            setOnClickListener { viewModel.clearBeatMarkers() }
        })
        content.addView(actions2)
    }

    private fun panelText() {
        val content = panelFrame(R.string.tool_text)
        val selected = viewModel.selectedClip()
        if (selected?.kind == com.cutly.core.model.ClipKind.TEXT) {
            content.addView(MaterialButton(requireContext()).apply {
                setText(R.string.text_edit)
                setOnClickListener { showTextDialog(selected.id) }
            })
        } else {
            content.addView(MaterialButton(requireContext()).apply {
                setText(R.string.text_add)
                setOnClickListener { showTextDialog(null) }
            })
        }
        content.addView(TextView(requireContext()).apply {
            text = getString(R.string.zoom_hint)
            textSize = 11f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_muted))
        })
    }

    private fun showTextDialog(existingClipId: String?) {
        val existing = existingClipId?.let { id ->
            viewModel.project.value?.findClip(id)?.second
        }
        val spec = existing?.text ?: TextSpec()
        val input = EditText(requireContext()).apply {
            setText(spec.text)
            hint = getString(R.string.text_content)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            minLines = 2
        }
        val box = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(0))
            addView(input)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(if (existing == null) R.string.text_add else R.string.text_edit)
            .setView(box)
            .setPositiveButton(R.string.create) { _, _ ->
                val text = input.text.toString()
                if (text.isBlank()) return@setPositiveButton
                if (existing != null && existingClipId != null) {
                    viewModel.editCaptionText(existingClipId, text)
                } else {
                    viewModel.addText(spec.copy(text = text))
                }
                hidePanel()
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun panelTransition() {
        if (!requireSelected()) return
        val content = panelFrame(R.string.transition_title)
        val clip = viewModel.selectedClip() ?: return
        val types = listOf(
            TransitionType.NONE, TransitionType.DISSOLVE, TransitionType.FADE_BLACK,
            TransitionType.SLIDE_LEFT, TransitionType.SLIDE_RIGHT,
        )
        val labels = mapOf(
            TransitionType.NONE to getString(R.string.transition_none),
            TransitionType.DISSOLVE to getString(R.string.transition_dissolve),
            TransitionType.FADE_BLACK to getString(R.string.transition_fade_black),
            TransitionType.SLIDE_LEFT to getString(R.string.transition_slide_left),
            TransitionType.SLIDE_RIGHT to getString(R.string.transition_slide_right),
        )
        val rowView = LinearLayout(requireContext()).apply { orientation = LinearLayout.HORIZONTAL }
        for (t in types) {
            rowView.addView(
                chip(labels[t] ?: t.name, clip.transition.type == t) {
                    viewModel.setTransition(t, clip.transition.durationMs)
                    hidePanel()
                },
                LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { marginEnd = dp(6) },
            )
        }
        content.addView(HorizontalScrollView(requireContext()).apply {
            isHorizontalScrollBarEnabled = false
            addView(rowView)
        })

        val durRow = row()
        durRow.addView(label(getString(R.string.transition_duration)))
        durRow.addView(slider(
            max = 1800,
            progress = (clip.transition.durationMs - 200).toInt().coerceAtLeast(0),
            onChange = {},
            onCommit = { p ->
                viewModel.setTransition(clip.transition.type, p.toLong() + 200)
            },
        ))
        content.addView(durRow)
    }

    private fun panelZoom() {
        if (!requireSelected()) return
        val content = panelFrame(R.string.zoom_title)
        val clip = viewModel.selectedClip() ?: return
        val zoom = clip.zoom

        val scaleRow = row()
        scaleRow.addView(label(getString(R.string.zoom_scale)))
        scaleRow.addView(slider(
            max = 300,
            progress = ((zoom.startScale - 1f) * 100).toInt(),
            onChange = { p ->
                val s = 1f + p / 100f
                viewModel.setZoom(
                    zoom.copy(startScale = s, endScale = if (zoom.isAnimated()) zoom.endScale else s),
                )
            },
            onCommit = { p ->
                val s = 1f + p / 100f
                viewModel.setZoom(
                    zoom.copy(startScale = s, endScale = if (zoom.isAnimated()) zoom.endScale else s),
                )
            },
        ))
        content.addView(scaleRow)

        val endRow = row()
        endRow.addView(label(getString(R.string.zoom_set_end), 150))
        endRow.addView(slider(
            max = 300,
            progress = ((zoom.endScale - 1f) * 100).toInt(),
            onChange = {},
            onCommit = { p ->
                viewModel.setZoom(zoom.copy(endScale = 1f + p / 100f))
            },
        ))
        content.addView(endRow)

        val panRow = row()
        panRow.addView(label("Pan X"))
        panRow.addView(slider(
            max = 200,
            progress = ((zoom.startPanX + 1f) * 100).toInt(),
            onChange = { p ->
                val v = p / 100f - 1f
                viewModel.setZoom(
                    zoom.copy(startPanX = v, endPanX = if (zoom.isAnimated()) zoom.endPanX else v),
                )
            },
            onCommit = { p ->
                val v = p / 100f - 1f
                viewModel.setZoom(
                    zoom.copy(startPanX = v, endPanX = if (zoom.isAnimated()) zoom.endPanX else v),
                )
            },
        ))
        content.addView(panRow)

        val actions = row()
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.zoom_reset)
            setOnClickListener {
                viewModel.setZoom(ZoomSpec())
                hidePanel()
            }
        })
        actions.addView(Space(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), 1)
        })
        actions.addView(MaterialButton(requireContext()).apply {
            setText(R.string.zoom_animate)
            setOnClickListener {
                val current = viewModel.selectedClip()?.zoom ?: ZoomSpec()
                viewModel.setZoom(
                    if (current.isAnimated()) current.copy(endScale = current.startScale, endPanX = current.startPanX, endPanY = current.startPanY)
                    else current.copy(endScale = (current.startScale * 1.4f).coerceAtMost(4f)),
                )
                hidePanel()
            }
        })
        content.addView(actions)
        content.addView(TextView(requireContext()).apply {
            text = getString(R.string.zoom_hint)
            textSize = 11f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_muted))
        })
    }

    private fun panelLayers() {
        val content = panelFrame(R.string.layers_title)
        val clip = viewModel.selectedClip()
        val layer = clip?.layer

        if (layer != null) {
            fun layerRow(name: Int, value: Float, min: Float, max: Float, commit: (Float) -> Unit) {
                val r = row()
                r.addView(label(getString(name), 90))
                r.addView(slider(
                    max = 1000,
                    progress = (((value - min) / (max - min)) * 1000).toInt().coerceIn(0, 1000),
                    onChange = {},
                    onCommit = { p -> commit(min + (p / 1000f) * (max - min)) },
                ))
                content.addView(r)
            }
            layerRow(R.string.layers_size, layer.widthFrac, 0.1f, 1f) { v ->
                viewModel.setLayerSpec(layer.copy(widthFrac = v))
            }
            layerRow(R.string.text_align, layer.cx, 0f, 1f) { v ->
                viewModel.setLayerSpec(layer.copy(cx = v))
            }
            val yRow = row()
            yRow.addView(label("Y", 90))
            yRow.addView(slider(
                max = 1000,
                progress = (layer.cy * 1000).toInt(),
                onChange = {},
                onCommit = { p -> viewModel.setLayerSpec(layer.copy(cy = p / 1000f)) },
            ))
            content.addView(yRow)
        }

        val buttons = row()
        buttons.addView(MaterialButton(requireContext()).apply {
            setText(R.string.layers_add_image)
            setOnClickListener {
                pickImage.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            }
        })
        buttons.addView(Space(requireContext()).apply {
            layoutParams = LinearLayout.LayoutParams(dp(8), 1)
        })
        buttons.addView(MaterialButton(requireContext()).apply {
            setText(R.string.layers_add_video)
            setOnClickListener {
                pickPip.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.VideoOnly))
            }
        })
        content.addView(buttons)

        if (clip == null) {
            content.addView(TextView(requireContext()).apply {
                text = getString(R.string.layers_empty)
                textSize = 11f
                setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_muted))
            })
        }
    }

    private fun panelCaptions() {
        val content = panelFrame(R.string.captions_title)
        fun button(text: Int, onClick: () -> Unit) {
            content.addView(MaterialButton(requireContext()).apply {
                setText(text)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT,
                ).apply { bottomMargin = dp(6) }
                setOnClickListener { onClick() }
            })
        }
        button(R.string.captions_offline) {
            viewModel.generateCaptionsOffline()
            hidePanel()
        }
        button(R.string.captions_online) {
            viewModel.generateCaptionsOnline()
            hidePanel()
        }
        button(R.string.captions_clear) {
            viewModel.clearCaptions()
            hidePanel()
        }
        content.addView(TextView(requireContext()).apply {
            text = getString(R.string.captions_need_config)
            textSize = 11f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_muted))
        })
    }

    private fun panelAuto() {
        val content = panelFrame(R.string.tool_auto)
        content.addView(MaterialButton(requireContext()).apply {
            setText(R.string.adjust_auto)
            setOnClickListener {
                viewModel.autoEnhanceSelected()
                hidePanel()
            }
        })
        content.addView(MaterialButton(requireContext()).apply {
            setText(R.string.split_body)
            setOnClickListener {
                viewModel.bodySplitSelected()
                hidePanel()
            }
        })
    }

    // ------------------------------------------------------------------
    // Export
    // ------------------------------------------------------------------

    private fun showExportDialog() {
        if (!viewModel.hasVideoContent()) {
            toast(getString(R.string.export_empty_project))
            return
        }
        val settings = ServiceLocator.settings
        val profile = viewModel.profile

        val box = LinearLayout(requireContext()).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(0))
        }

        fun sectionTitle(text: String): TextView = TextView(requireContext()).apply {
            this.text = text
            textSize = 12f
            setTextColor(ContextCompat.getColor(requireContext(), R.color.cutly_text_secondary))
            setTypeface(typeface, Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT,
            ).apply { topMargin = dp(10) }
        }

        var chosenHeight = viewModel.exportHeight()
        var chosenFps = viewModel.exportFps()
        var chosenQuality = viewModel.exportQuality()
        var includeAudio = true

        box.addView(sectionTitle(getString(R.string.export_resolution)))
        val heightOptions = listOf(ExportHeight.H_720, ExportHeight.H_1080, ExportHeight.H_2160)
        val heightGroup = ChipGroup(requireContext()).apply { isSingleSelection = true }
        for (h in heightOptions) {
            val capped = com.cutly.core.perf.PerformanceSelector.clampExportHeight(profile, h.pixels)
            val supported = capped >= h.pixels
            val chip = Chip(requireContext()).apply {
                text = when (h) {
                    ExportHeight.H_480 -> "480p"
                    ExportHeight.H_720 -> "720p"
                    ExportHeight.H_1080 -> "1080p"
                    ExportHeight.H_2160 -> "4K"
                }
                isCheckable = true
                isChecked = h == chosenHeight
                isEnabled = supported
                setOnClickListener {
                    chosenHeight = h
                    heightGroup.clearCheck()
                    isChecked = true
                }
            }
            if (!supported) {
                chip.isEnabled = false
                chip.alpha = 0.4f
            }
            heightGroup.addView(chip)
        }
        box.addView(heightGroup)

        box.addView(sectionTitle(getString(R.string.export_fps)))
        val fpsGroup = ChipGroup(requireContext()).apply { isSingleSelection = true }
        for (f in listOf(ExportFps.FPS_24, ExportFps.FPS_30, ExportFps.FPS_60)) {
            val chip = Chip(requireContext()).apply {
                text = "${f.value} fps"
                isCheckable = true
                isChecked = f == chosenFps
                setOnClickListener {
                    chosenFps = f
                    fpsGroup.clearCheck()
                    isChecked = true
                }
            }
            fpsGroup.addView(chip)
        }
        box.addView(fpsGroup)

        box.addView(sectionTitle(getString(R.string.export_quality)))
        val qualityGroup = ChipGroup(requireContext()).apply { isSingleSelection = true }
        for (q in listOf(ExportQuality.DRAFT, ExportQuality.STANDARD, ExportQuality.HIGH)) {
            val chip = Chip(requireContext()).apply {
                text = when (q) {
                    ExportQuality.DRAFT -> getString(R.string.export_quality_draft)
                    ExportQuality.STANDARD -> getString(R.string.export_quality_standard)
                    ExportQuality.HIGH -> getString(R.string.export_quality_high)
                }
                isCheckable = true
                isChecked = q == chosenQuality
                setOnClickListener {
                    chosenQuality = q
                    qualityGroup.clearCheck()
                    isChecked = true
                }
            }
            qualityGroup.addView(chip)
        }
        box.addView(qualityGroup)

        box.addView(sectionTitle(getString(R.string.audio_volume)))
        val audioCheck = CheckBox(requireContext()).apply {
            text = getString(R.string.audio_volume)
            isChecked = true
            setOnCheckedChangeListener { _, checked -> includeAudio = checked }
        }
        box.addView(audioCheck)

        AlertDialog.Builder(requireContext())
            .setTitle(R.string.export_title)
            .setView(box)
            .setPositiveButton(R.string.export_start) { _, _ ->
                startExport(chosenHeight, chosenFps, chosenQuality, includeAudio)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun startExport(
        height: ExportHeight,
        fps: ExportFps,
        quality: ExportQuality,
        includeAudio: Boolean,
    ) {
        viewModel.rememberExport(height, fps, quality)
        val (w, h) = viewModel.resolveExportSize(height)
        val bitrate = viewModel.videoBitrateFor(height, quality)
        val videoMime = androidx.media3.common.MimeTypes.VIDEO_H264
        ExportService.start(
            requireContext(),
            projectId = viewModelProjectId(),
            width = w,
            height = h,
            fps = fps.value,
            videoMime = videoMime,
            videoBitrate = bitrate,
            audioBitrate = 128_000,
        )
        toast(getString(R.string.export_progress, 0))
    }

    private fun viewModelProjectId(): String =
        requireArguments().getString(ARG_PROJECT_ID) ?: ""

    // ------------------------------------------------------------------
    // State observation
    // ------------------------------------------------------------------

    private fun observeState(b: ActivityEditorBinding) {
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.project.collectLatest { p ->
                if (p != null) {
                    b.projectTitle.text = p.name
                    b.timeline.project = p
                    b.timeline.post { b.timeline.invalidate() }
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.selectedId.collectLatest { id ->
                b.timeline.selectedClipId = id
                val clip = id?.let { viewModel.project.value?.findClip(it)?.second }
                b.previewInteraction.reset(
                    clip?.zoom?.startScale ?: 1f,
                    clip?.zoom?.startPanX ?: 0f,
                    clip?.zoom?.startPanY ?: 0f,
                )
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.playhead.collectLatest { t ->
                b.timeline.playheadMs = t
                b.timeline.ensureVisible(t)
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.composition.collectLatest { built ->
                if (built != null) {
                    b.previewLoading.visibility = View.VISIBLE
                    previewEngine.setComposition(
                        built.composition,
                        built.plan.let { viewModel.project.value?.totalDurationMs() ?: 0L },
                        restartAtZero = false,
                    )
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.undoEnabled.collectLatest { b.btnUndo.alpha = if (it) 1f else 0.35f }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.redoEnabled.collectLatest { b.btnRedo.alpha = if (it) 1f else 0.35f }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.busy.collectLatest { busy ->
                b.previewLoading.visibility = if (busy) View.VISIBLE else View.GONE
                b.previewLoadingText.setText(
                    if (busy) R.string.split_analysing else R.string.loading,
                )
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            viewModel.events.collectLatest { event ->
                when (event) {
                    is EditorViewModel.UiEvent.Toast -> toast(event.message)
                    is EditorViewModel.UiEvent.ToastRes ->
                        toast(
                            if (event.arg != null) getString(event.resId, event.arg)
                            else getString(event.resId),
                        )
                    is EditorViewModel.UiEvent.CaptionsReady ->
                        toast(getString(R.string.captions_done, event.count))
                }
            }
        }
        viewLifecycleOwner.lifecycleScope.launch {
            ExportBus.state.collectLatest { state ->
                when {
                    state.running -> {
                        b.saveState.visibility = View.VISIBLE
                        b.saveState.text = getString(R.string.export_progress, state.progress)
                    }
                    state.completedPath != null -> {
                        b.saveState.visibility = View.VISIBLE
                        b.saveState.text = getString(R.string.export_done)
                        toast(getString(R.string.export_done))
                        ExportBus.reset()
                    }
                    state.error != null -> {
                        b.saveState.visibility = View.GONE
                        toast(getString(R.string.export_failed, state.error ?: ""))
                        ExportBus.reset()
                    }
                }
            }
        }
    }

    override fun onPause() {
        previewEngine.pause()
        super.onPause()
    }

    override fun onDestroyView() {
        previewEngine.release()
        binding = null
        super.onDestroyView()
    }
}

// ------------------------------------------------------------------
// Tool bar adapter
// ------------------------------------------------------------------

private data class Tool(val id: String, val label: Int, val icon: Int)

private class ToolAdapter(
    private val tools: List<Tool>,
    private val onClick: (Tool) -> Unit,
) : RecyclerView.Adapter<ToolAdapter.Holder>() {

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val icon: android.widget.ImageView = view.findViewById(R.id.toolIcon)
        val label: TextView = view.findViewById(R.id.toolLabel)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_tool, parent, false)
        return Holder(view)
    }

    override fun getItemCount(): Int = tools.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val tool = tools[position]
        holder.icon.setImageResource(tool.icon)
        holder.label.setText(tool.label)
        holder.itemView.setOnClickListener { onClick(tool) }
    }
}
