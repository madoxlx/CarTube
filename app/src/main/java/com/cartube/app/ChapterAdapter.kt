package com.cartube.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView

class ChapterAdapter(private val onClick: (Chapter) -> Unit) : RecyclerView.Adapter<ChapterAdapter.VH>() {
    var chapters: List<Chapter> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }
    var current = -1
        set(v) { if (field != v) { field = v; notifyDataSetChanged() } }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val time: TextView = v.findViewById(R.id.time)
        val title: TextView = v.findViewById(R.id.title)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
        VH(LayoutInflater.from(parent.context).inflate(R.layout.item_chapter, parent, false))

    override fun getItemCount() = chapters.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val c = chapters[position]
        h.time.text = Format.time(c.start)
        h.title.text = c.title
        h.itemView.isActivated = position == current
        h.itemView.setOnClickListener { onClick(c) }
    }
}
