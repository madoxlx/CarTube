package com.cartube.app

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners

/** Grid / list adapter for videos, playlists and channels. */
class ItemAdapter(
    private val compact: Boolean = false,
    private val onClick: (index: Int, item: Item) -> Unit,
    private val onLongClick: ((Item) -> Unit)? = null,
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {

    val items = mutableListOf<Item>()
    val videos get() = items.filterIsInstance<Item.V>().map { it.video }

    var highlightId: String? = null
        set(v) { field = v; notifyDataSetChanged() }

    fun set(list: List<Item>) { items.clear(); items.addAll(list); notifyDataSetChanged() }
    fun add(list: List<Item>) {
        val start = items.size
        val keys = items.map { it.key }.toHashSet()
        val fresh = list.filter { keys.add(it.key) }
        items.addAll(fresh); notifyItemRangeInserted(start, fresh.size)
    }

    override fun getItemViewType(position: Int) = when (items[position]) {
        is Item.V -> 0; is Item.P -> 1; is Item.C -> 2
    }

    override fun getItemCount() = items.size

    class VideoVH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val duration: TextView = v.findViewById(R.id.duration)
        val title: TextView = v.findViewById(R.id.title)
        val meta: TextView = v.findViewById(R.id.meta)
        val progress: ProgressBar = v.findViewById(R.id.watched)
    }
    class PlaylistVH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val count: TextView = v.findViewById(R.id.count)
        val title: TextView = v.findViewById(R.id.title)
        val meta: TextView = v.findViewById(R.id.meta)
    }
    class ChannelVH(v: View) : RecyclerView.ViewHolder(v) {
        val avatar: ImageView = v.findViewById(R.id.avatar)
        val title: TextView = v.findViewById(R.id.title)
        val meta: TextView = v.findViewById(R.id.meta)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inf = LayoutInflater.from(parent.context)
        return when (viewType) {
            0 -> VideoVH(inf.inflate(if (compact) R.layout.item_video_small else R.layout.item_video, parent, false))
            1 -> PlaylistVH(inf.inflate(R.layout.item_playlist, parent, false))
            else -> ChannelVH(inf.inflate(R.layout.item_channel, parent, false))
        }
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, position: Int) {
        val item = items[position]
        h.itemView.setOnClickListener { val p = h.bindingAdapterPosition; if (p >= 0) onClick(p, items[p]) }
        h.itemView.setOnLongClickListener { onLongClick?.invoke(item); onLongClick != null }
        val radius = h.itemView.resources.getDimensionPixelSize(if (compact) R.dimen.radius_small else R.dimen.radius)
        when {
            h is VideoVH && item is Item.V -> bindVideo(h, item.video, radius)
            h is PlaylistVH && item is Item.P -> {
                val p = item.playlist
                h.title.text = p.title
                h.meta.text = Format.join(p.channelTitle, h.itemView.context.getString(R.string.playlist))
                h.count.text = if (p.count >= 0) p.count.toString() else ""
                loadRounded(h.thumb, p.thumb, radius)
            }
            h is ChannelVH && item is Item.C -> {
                val c = item.channel
                h.title.text = c.title
                h.meta.text = Format.join(Format.subs(c.subscribers),
                    if (c.videoCount >= 0) Format.videoCount(c.videoCount.toInt()) else "")
                Glide.with(h.avatar).load(c.thumb).placeholder(R.drawable.circle_placeholder)
                    .transform(CircleCrop()).into(h.avatar)
            }
        }
    }

    private fun bindVideo(h: VideoVH, v: Video, radius: Int) {
        h.title.text = v.title
        h.meta.text = Format.meta(v)
        when {
            v.isLive -> { h.duration.setText(R.string.live); h.duration.setBackgroundResource(R.drawable.badge_live); h.duration.visibility = View.VISIBLE }
            v.durationSec > 0 -> { h.duration.text = Format.time(v.durationSec); h.duration.setBackgroundResource(R.drawable.badge); h.duration.visibility = View.VISIBLE }
            else -> h.duration.visibility = View.GONE
        }
        val pos = Store.position(v.id)
        if (pos > 0 && v.durationSec > 0) {
            h.progress.visibility = View.VISIBLE
            h.progress.max = v.durationSec; h.progress.progress = pos
        } else h.progress.visibility = View.GONE
        h.itemView.isActivated = v.id == highlightId
        loadRounded(h.thumb, v.thumb, radius)
    }

    private fun loadRounded(iv: ImageView, url: String, radius: Int) {
        Glide.with(iv).load(url).placeholder(R.drawable.thumb_placeholder)
            .transform(CenterCrop(), RoundedCorners(radius)).into(iv)
    }
}
