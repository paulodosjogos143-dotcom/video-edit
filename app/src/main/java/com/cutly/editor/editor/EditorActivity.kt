package com.cutly.editor.editor

import com.cutly.editor.R

import android.os.Bundle
import android.widget.FrameLayout
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.commit

/** Hosts [EditorFragment] with the project id passed via the intent. */
class EditorActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val container = FrameLayout(this).apply {
            id = R.id.editorContainer
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT,
            )
        }
        setContentView(container)

        if (savedInstanceState == null) {
            val projectId = intent.getStringExtra(EXTRA_PROJECT_ID)
            if (projectId == null) {
                finish()
                return
            }
            supportFragmentManager.commit {
                replace(R.id.editorContainer, EditorFragment.newInstance(projectId))
            }
        }
    }

    companion object {
        const val EXTRA_PROJECT_ID = "project_id"
    }
}
