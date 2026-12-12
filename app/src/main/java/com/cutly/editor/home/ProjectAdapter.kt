package com.cutly.editor.home

import android.graphics.Bitmap
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.cutly.core.model.ClipKind
import com.cutly.core.model.Project
import com.cutly.editor.R
import com.cutly.editor.ServiceLocator
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class ProjectAdapter(
    private val onClick: (Project) -> Unit,
    private val onMenu: (Project, View) -> Unit,
) : RecyclerView.Adapter<ProjectAdapter.Holder>() {

    private val items = ArrayList<Project>()
    private val dateFmt = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())

    fun submit(list: List<Project>) {
        items.clear()
        items.addAll(list)
        notifyDataSetChanged()
    }

    class Holder(view: View) : RecyclerView.ViewHolder(view) {
        val thumb: ImageView = view.findViewById(R.id.projectThumb)
        val name: TextView = view.findViewById(R.id.projectName)
        val meta: TextView = view.findViewById(R.id.projectMeta)
        val menu: ImageView = view.findViewById(R.id.projectMenu)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder =
        Holder(LayoutInflater.from(parent.context).inflate(R.layout.item_project, parent, false))

    override fun getItemCount(): Int = items.size

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val project = items[position]
        holder.name.text = project.name
        val duration = project.totalDurationMs() / 1000
        val m = duration / 60
        val sec = duration % 60
        holder.meta.text = "${project.tracks.sumOf { it.clips.size }} itens · " +
            dateFmt.format(Date(project.updatedAtMs)) + " · " +
            if (m > 0) "${m}m${sec}s" else "${sec}s"

        holder.thumb.setImageResource(R.drawable.bg_clip_thumb_placeholder)
        val firstVideo = project.tracks
            .flatMap { it.clips }
            .firstOrNull { it.kind == ClipKind.VIDEO && it.uri != null }
        val firstUri = firstVideo?.uri
        if (firstUri != null && firstVideo != null) {
            val start = firstVideo.trimInMs
            ServiceLocator.thumbnails.request(firstUri, start, 160) { bmp: Bitmap? ->
                if (bmp != null && holder.bindingAdapterPosition != RecyclerView.NO_POSITION) {
                    holder.thumb.setImageBitmap(bmp)
                }
            }
        }

        holder.itemView.setOnClickListener { onClick(project) }
        holder.menu.setOnClickListener { onMenu(project, holder.menu) }
    }
}
