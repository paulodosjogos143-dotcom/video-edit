package com.cutly.editor.home

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import androidx.activity.result.ActivityResultLauncher
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.cutly.core.model.Project
import com.cutly.core.model.Track
import com.cutly.core.model.TrackKind
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import com.cutly.editor.databinding.FragmentHomeBinding
import com.cutly.editor.editor.EditorActivity
import com.cutly.editor.settings.SettingsActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.UUID

class HomeFragment : Fragment() {

    private var binding: FragmentHomeBinding? = null
    private lateinit var adapter: ProjectAdapter

    private val pickMedia: ActivityResultLauncher<PickVisualMediaRequest> =
        registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(50)) { uris ->
            if (uris.isEmpty()) return@registerForActivityResult
            createProjectAndOpen(uris.map { it.toString() })
        }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?,
    ): View {
        val b = FragmentHomeBinding.inflate(inflater, container, false)
        binding = b
        return b.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        val b = binding ?: return

        adapter = ProjectAdapter(
            onClick = { project -> openEditor(project.id) },
            onMenu = { project, anchor -> showProjectMenu(project, anchor) },
        )
        b.projectsList.layoutManager = LinearLayoutManager(requireContext())
        b.projectsList.adapter = adapter

        b.fabNewProject.setOnClickListener { showNewProjectDialog() }
        b.btnSettings.setOnClickListener {
            startActivity(Intent(requireContext(), SettingsActivity::class.java))
        }

        ServiceLocator.performance.whenReady { profile ->
            view.post {
                b.perfBadgeText.text = profile.displayName
            }
        }

        refresh()
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val repo = ServiceLocator.projects
        viewLifecycleOwner.lifecycleScope.launch {
            val list = withContext(Dispatchers.IO) { repo.listSync() }
            adapter.submit(list)
            binding?.emptyState?.visibility =
                if (list.isEmpty()) View.VISIBLE else View.GONE
            binding?.projectsList?.visibility =
                if (list.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    private fun showNewProjectDialog() {
        val input = EditText(requireContext()).apply {
            hint = getString(R.string.new_project_name_hint)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val aspectBox = LinearLayout2(requireContext()).apply {
            orientation = LinearLayout2.VERTICAL
        }
        val aspects = listOf(
            Triple("16:9", 1920, 1080),
            Triple("9:16", 1080, 1920),
            Triple("1:1", 1080, 1080),
            Triple("4:3", 1440, 1080),
        )
        var chosen = 0
        val chips = ArrayList<android.widget.CheckBox>()
        aspects.forEachIndexed { index, a ->
            val cb = android.widget.CheckBox(requireContext()).apply {
                text = when (a.first) {
                    "16:9" -> getString(R.string.aspect_169)
                    "9:16" -> getString(R.string.aspect_916)
                    "1:1" -> getString(R.string.aspect_11)
                    else -> getString(R.string.aspect_43)
                }
                isChecked = index == 0
                setOnClickListener {
                    chosen = index
                    chips.forEachIndexed { i, c -> c.isChecked = i == index }
                }
            }
            chips.add(cb)
            aspectBox.addView(cb)
        }

        val box = LinearLayout2(requireContext()).apply {
            orientation = LinearLayout2.VERTICAL
            setPadding(dp(24), dp(8), dp(24), dp(0))
            addView(TextView2(requireContext(), getString(R.string.new_project_name)))
            addView(input)
            addView(TextView2(requireContext(), getString(R.string.new_project_aspect)))
            addView(aspectBox)
        }

        AlertDialog.Builder(requireContext())
            .setTitle(R.string.new_project_title)
            .setView(box)
            .setPositiveButton(R.string.create) { _, _ ->
                val name = input.text.toString().ifBlank {
                    getString(R.string.new_project_name_hint)
                }
                val (w, h) = aspects[chosen].let { it.second to it.third }
                createProject(name, w, h)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun createProject(name: String, width: Int, height: Int) {
        viewLifecycleOwner.lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) {
                val project = Project(
                    id = UUID.randomUUID().toString(),
                    name = name,
                    createdAtMs = System.currentTimeMillis(),
                    updatedAtMs = System.currentTimeMillis(),
                    canvasWidth = width,
                    canvasHeight = height,
                    tracks = listOf(
                        Track(
                            id = "main",
                            kind = TrackKind.VIDEO,
                            name = "Principal",
                        ),
                    ),
                )
                ServiceLocator.projects.saveSync(project)
                project.id
            }
            openEditor(id)
        }
    }

    /** Creates a project and pre-loads the picked media into it. */
    private fun createProjectAndOpen(uriStrings: List<String>) {
        viewLifecycleOwner.lifecycleScope.launch {
            val id = withContext(Dispatchers.IO) {
                val project = Project(
                    id = UUID.randomUUID().toString(),
                    name = getString(R.string.new_project_name_hint),
                    createdAtMs = System.currentTimeMillis(),
                    updatedAtMs = System.currentTimeMillis(),
                    tracks = listOf(
                        Track(id = "main", kind = TrackKind.VIDEO, name = "Principal"),
                    ),
                )
                ServiceLocator.projects.saveSync(project)
                project.id
            }
            openEditor(id, preloadedUris = uriStrings)
        }
    }

    private fun openEditor(projectId: String, preloadedUris: List<String> = emptyList()) {
        val intent = Intent(requireContext(), EditorActivity::class.java)
            .putExtra(EditorActivity.EXTRA_PROJECT_ID, projectId)
        if (preloadedUris.isNotEmpty()) {
            intent.putStringArrayListExtra("preload_uris", ArrayList(preloadedUris))
        }
        startActivity(intent)
    }

    private fun showProjectMenu(project: Project, anchor: View) {
        val options = arrayOf(
            getString(R.string.rename),
            getString(R.string.duplicate),
            getString(R.string.delete),
        )
        AlertDialog.Builder(requireContext())
            .setTitle(project.name)
            .setItems(options) { _, which ->
                when (which) {
                    0 -> showRenameDialog(project)
                    1 -> duplicate(project)
                    2 -> confirmDelete(project)
                }
            }
            .show()
    }

    private fun showRenameDialog(project: Project) {
        val input = EditText(requireContext()).apply {
            setText(project.name)
            inputType = InputType.TYPE_CLASS_TEXT
        }
        val box = FrameLayout(requireContext()).apply {
            setPadding(dp(24), 0, dp(24), 0)
            addView(input)
        }
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.rename)
            .setView(box)
            .setPositiveButton(R.string.create) { _, _ ->
                val name = input.text.toString().ifBlank { project.name }
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    ServiceLocator.projects.saveSync(project.copy(name = name))
                    withContext(Dispatchers.Main) { refresh() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun duplicate(project: Project) {
        viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
            ServiceLocator.projects.duplicateSync(
                project.id,
                UUID.randomUUID().toString(),
                project.name + " (cópia)",
            )
            withContext(Dispatchers.Main) { refresh() }
        }
    }

    private fun confirmDelete(project: Project) {
        AlertDialog.Builder(requireContext())
            .setTitle(R.string.delete)
            .setMessage(project.name)
            .setPositiveButton(R.string.delete) { _, _ ->
                viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                    ServiceLocator.projects.deleteSync(project.id)
                    withContext(Dispatchers.Main) { refresh() }
                }
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    override fun onDestroyView() {
        binding = null
        super.onDestroyView()
    }
}

// Small helpers to avoid importing android.widget classes twice in this file.
private typealias LinearLayout2 = android.widget.LinearLayout
private typealias TextView2 = android.widget.TextView

private fun TextView2(context: android.content.Context, text: String): TextView2 =
    android.widget.TextView(context).apply { this.text = text }
