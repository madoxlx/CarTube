package com.cartube.app

import org.json.JSONObject

data class Video(
    val id: String,
    val title: String,
    val channelTitle: String,
    val channelId: String,
    val thumb: String,
    val durationSec: Int = 0,
    val views: Long = -1,
    val publishedAt: String = "",
    val description: String = "",
    val isLive: Boolean = false,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("title", title).put("channelTitle", channelTitle)
        .put("channelId", channelId).put("thumb", thumb).put("durationSec", durationSec)
        .put("views", views).put("publishedAt", publishedAt).put("isLive", isLive)

    companion object {
        fun fromJson(o: JSONObject) = Video(
            id = o.getString("id"),
            title = o.optString("title"),
            channelTitle = o.optString("channelTitle"),
            channelId = o.optString("channelId"),
            thumb = o.optString("thumb"),
            durationSec = o.optInt("durationSec"),
            views = o.optLong("views", -1),
            publishedAt = o.optString("publishedAt"),
            isLive = o.optBoolean("isLive"),
        )
    }
}

data class Playlist(
    val id: String,
    val title: String,
    val channelTitle: String,
    val channelId: String,
    val thumb: String,
    val count: Int = -1,
) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("title", title)
        .put("channelTitle", channelTitle).put("channelId", channelId).put("thumb", thumb).put("count", count)

    companion object {
        fun fromJson(o: JSONObject) = Playlist(o.getString("id"), o.optString("title"), o.optString("channelTitle"),
            o.optString("channelId"), o.optString("thumb"), o.optInt("count", -1))
    }
}

data class Channel(
    val id: String,
    val title: String,
    val thumb: String,
    val subscribers: Long = -1,
    val videoCount: Long = -1,
)

/** One cell in a list: a video, a playlist or a channel. */
sealed class Item {
    abstract val key: String
    data class V(val video: Video) : Item() { override val key get() = "v" + video.id }
    data class P(val playlist: Playlist) : Item() { override val key get() = "p" + playlist.id }
    data class C(val channel: Channel) : Item() { override val key get() = "c" + channel.id }
}

data class Page(val items: List<Item>, val nextPageToken: String?) {
    val videos get() = items.filterIsInstance<Item.V>().map { it.video }
}

data class Chapter(val start: Int, val title: String)

class ApiException(message: String) : Exception(message)

/** Where more videos for the player queue come from (a playlist or a channel's uploads). */
data class QueueSource(val playlistId: String, var token: String?)
