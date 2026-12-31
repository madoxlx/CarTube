package com.cartube.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.nio.charset.Charset
import java.security.MessageDigest

/**
 * Thin client for YouTube Data API v3 (official).
 * Quota costs: videos/playlists/channels/playlistItems.list = 1, search.list = 100.
 */
object YouTubeApi {
    private const val BASE = "https://www.googleapis.com/youtube/v3/"
    private const val PAGE_SIZE = 24

    enum class Filter(val type: String) { ALL("video,playlist,channel"), VIDEOS("video"), PLAYLISTS("playlist"), CHANNELS("channel") }

    private var packageName = ""
    private var certSha1 = ""
    private val cache = HashMap<String, Page>()

    fun init(ctx: Context) {
        packageName = ctx.packageName
        certSha1 = signingSha1(ctx)
    }

    private fun hl() = Lang.apiLang()

    /** Most popular videos in a region, optionally in one category. */
    suspend fun trending(region: String, categoryId: String?, pageToken: String?): Page {
        val json = get("videos", mapOf(
            "part" to "snippet,contentDetails,statistics",
            "chart" to "mostPopular",
            "regionCode" to region,
            "videoCategoryId" to categoryId,
            "hl" to hl(),
            "maxResults" to PAGE_SIZE.toString(),
            "pageToken" to pageToken,
        ))
        return Page(parseVideos(json).map { Item.V(it) }, json.optString("nextPageToken").ifEmpty { null })
    }

    /** Keyword search over videos / playlists / channels (100 quota units per call, so cached). */
    suspend fun search(query: String, filter: Filter, region: String, pageToken: String?): Page {
        val key = "s|$query|$filter|$region|$pageToken"
        cache[key]?.let { return it }
        val json = get("search", mapOf(
            "part" to "snippet",
            "type" to filter.type,
            "q" to query,
            "regionCode" to region,
            "relevanceLanguage" to hl(),
            "maxResults" to PAGE_SIZE.toString(),
            "pageToken" to pageToken,
        ))
        val arr = json.getJSONArray("items")
        val refs = (0 until arr.length()).mapNotNull { arr.getJSONObject(it).optJSONObject("id") }
        val vIds = refs.mapNotNull { it.optString("videoId").ifEmpty { null } }
        val pIds = refs.mapNotNull { it.optString("playlistId").ifEmpty { null } }
        val cIds = refs.mapNotNull { it.optString("channelId").takeIf { _ -> it.optString("kind") == "youtube#channel" } }
        val videos = videoDetails(vIds).associateBy { it.id }
        val playlists = playlistDetails(pIds).associateBy { it.id }
        val channels = channelDetails(cIds).associateBy { it.id }
        val items = refs.mapNotNull { r ->
            when (r.optString("kind")) {
                "youtube#video" -> videos[r.optString("videoId")]?.let { Item.V(it) }
                "youtube#playlist" -> playlists[r.optString("playlistId")]?.let { Item.P(it) }
                "youtube#channel" -> channels[r.optString("channelId")]?.let { Item.C(it) }
                else -> null
            }
        }
        val page = Page(items, json.optString("nextPageToken").ifEmpty { null })
        cache[key] = page
        return page
    }

    fun uploadsPlaylist(channelId: String) =
        if (channelId.startsWith("UC")) "UU" + channelId.substring(2) else channelId

    /** Videos of a playlist (also used for a channel's uploads). */
    suspend fun playlistVideos(playlistId: String, pageToken: String?): Page {
        val json = get("playlistItems", mapOf(
            "part" to "contentDetails",
            "playlistId" to playlistId,
            "maxResults" to PAGE_SIZE.toString(),
            "pageToken" to pageToken,
        ))
        val arr = json.getJSONArray("items")
        val ids = (0 until arr.length()).map {
            arr.getJSONObject(it).getJSONObject("contentDetails").getString("videoId")
        }
        // private / deleted videos are dropped by videos.list
        return Page(videoDetails(ids).map { Item.V(it) }, json.optString("nextPageToken").ifEmpty { null })
    }

    /** Public playlists of a channel. */
    suspend fun channelPlaylists(channelId: String, pageToken: String?): Page {
        val json = get("playlists", mapOf(
            "part" to "snippet,contentDetails",
            "channelId" to channelId,
            "hl" to hl(),
            "maxResults" to PAGE_SIZE.toString(),
            "pageToken" to pageToken,
        ))
        return Page(parsePlaylists(json).filter { it.count != 0 }.map { Item.P(it) },
            json.optString("nextPageToken").ifEmpty { null })
    }

    suspend fun video(id: String): Video? = videoDetails(listOf(id)).firstOrNull()
    suspend fun channel(id: String): Channel? = channelDetails(listOf(id)).firstOrNull()
    suspend fun playlist(id: String): Playlist? = playlistDetails(listOf(id)).firstOrNull()

    /** Search-as-you-type suggestions (free, no quota). Returns empty on any failure. */
    suspend fun suggestions(query: String): List<String> = withContext(Dispatchers.IO) {
        try {
            val url = URL("https://suggestqueries.google.com/complete/search?client=firefox&ds=yt&hl=${hl()}&q=" +
                URLEncoder.encode(query, "UTF-8"))
            val conn = url.openConnection() as HttpURLConnection
            conn.connectTimeout = 5000; conn.readTimeout = 5000
            try {
                val charset = Regex("charset=([\\w-]+)").find(conn.contentType ?: "")?.groupValues?.get(1) ?: "UTF-8"
                val body = conn.inputStream.use { String(it.readBytes(), Charset.forName(charset)) }
                val arr = JSONArray(body).getJSONArray(1)
                (0 until arr.length()).map { arr.getString(it) }
            } finally { conn.disconnect() }
        } catch (_: Exception) { emptyList() }
    }

    // ------------------------------------------------------------------ details

    private suspend fun videoDetails(ids: List<String>): List<Video> {
        if (ids.isEmpty()) return emptyList()
        val json = get("videos", mapOf(
            "part" to "snippet,contentDetails,statistics",
            "id" to ids.joinToString(","),
            "hl" to hl(),
            "maxResults" to "50",
        ))
        val byId = parseVideos(json).associateBy { it.id }
        return ids.mapNotNull { byId[it] }   // keep original order
    }

    private suspend fun playlistDetails(ids: List<String>): List<Playlist> {
        if (ids.isEmpty()) return emptyList()
        val json = get("playlists", mapOf("part" to "snippet,contentDetails", "id" to ids.joinToString(","),
            "hl" to hl(), "maxResults" to "50"))
        val byId = parsePlaylists(json).associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private suspend fun channelDetails(ids: List<String>): List<Channel> {
        if (ids.isEmpty()) return emptyList()
        val json = get("channels", mapOf("part" to "snippet,statistics", "id" to ids.joinToString(","),
            "hl" to hl(), "maxResults" to "50"))
        val arr = json.optJSONArray("items") ?: return emptyList()
        val byId = (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val sn = o.getJSONObject("snippet"); val st = o.optJSONObject("statistics")
            Channel(
                id = o.getString("id"),
                title = sn.optJSONObject("localized")?.optString("title")?.ifEmpty { null } ?: sn.optString("title"),
                thumb = thumbOf(sn) ?: "",
                subscribers = if (st?.optBoolean("hiddenSubscriberCount") == true) -1 else st?.optString("subscriberCount")?.toLongOrNull() ?: -1,
                videoCount = st?.optString("videoCount")?.toLongOrNull() ?: -1,
            )
        }.associateBy { it.id }
        return ids.mapNotNull { byId[it] }
    }

    private fun thumbOf(sn: JSONObject): String? {
        val t = sn.optJSONObject("thumbnails") ?: return null
        return listOf("high", "medium", "default").firstNotNullOfOrNull { t.optJSONObject(it)?.optString("url") }
    }

    private fun localizedTitle(sn: JSONObject) =
        sn.optJSONObject("localized")?.optString("title")?.ifEmpty { null } ?: sn.optString("title")

    private fun parsePlaylists(json: JSONObject): List<Playlist> {
        val arr = json.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i); val sn = o.getJSONObject("snippet")
            Playlist(
                id = o.getString("id"),
                title = localizedTitle(sn),
                channelTitle = sn.optString("channelTitle"),
                channelId = sn.optString("channelId"),
                thumb = thumbOf(sn) ?: "",
                count = o.optJSONObject("contentDetails")?.optInt("itemCount", -1) ?: -1,
            )
        }
    }

    private fun parseVideos(json: JSONObject): List<Video> {
        val arr = json.optJSONArray("items") ?: return emptyList()
        return (0 until arr.length()).map { i ->
            val o = arr.getJSONObject(i)
            val sn = o.getJSONObject("snippet")
            Video(
                id = o.getString("id"),
                title = localizedTitle(sn),
                channelTitle = sn.optString("channelTitle"),
                channelId = sn.optString("channelId"),
                thumb = thumbOf(sn) ?: "https://i.ytimg.com/vi/${o.getString("id")}/hqdefault.jpg",
                durationSec = Format.parseIsoDuration(o.optJSONObject("contentDetails")?.optString("duration") ?: ""),
                views = o.optJSONObject("statistics")?.optString("viewCount")?.toLongOrNull() ?: -1,
                publishedAt = sn.optString("publishedAt"),
                description = sn.optJSONObject("localized")?.optString("description")?.ifEmpty { null } ?: sn.optString("description"),
                isLive = sn.optString("liveBroadcastContent") == "live",
            )
        }
    }

    // ------------------------------------------------------------------ http

    private suspend fun get(path: String, params: Map<String, String?>): JSONObject = withContext(Dispatchers.IO) {
        val query = params.filterValues { !it.isNullOrEmpty() }
            .map { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
            .plus("key=${BuildConfig.YT_API_KEY}")
            .joinToString("&")
        val conn = URL("$BASE$path?$query").openConnection() as HttpURLConnection
        try {
            conn.connectTimeout = 15000
            conn.readTimeout = 20000
            // Lets the key be restricted to this Android app in Google Cloud Console.
            conn.setRequestProperty("X-Android-Package", packageName)
            conn.setRequestProperty("X-Android-Cert", certSha1)
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() } ?: ""
            if (code !in 200..299) throw ApiException(errorMessage(code, body))
            JSONObject(body)
        } catch (e: ApiException) {
            throw e
        } catch (e: Exception) {
            throw ApiException(Format.res.getString(R.string.err_network))
        } finally {
            conn.disconnect()
        }
    }

    private fun errorMessage(code: Int, body: String): String {
        val reason = try {
            JSONObject(body).getJSONObject("error").getJSONArray("errors").getJSONObject(0).optString("reason")
        } catch (_: Exception) { "" }
        val r = Format.res
        return when (reason) {
            "quotaExceeded", "dailyLimitExceeded" -> r.getString(R.string.err_quota)
            "keyInvalid" -> r.getString(R.string.err_key)
            "forbidden", "accessNotConfigured", "ipRefererBlocked" -> r.getString(R.string.err_forbidden)
            else -> if (code == 404) r.getString(R.string.err_none) else r.getString(R.string.err_http, code)
        }
    }

    @SuppressLint("PackageManagerGetSignatures")
    @Suppress("DEPRECATION")
    private fun signingSha1(ctx: Context): String = try {
        val sig = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures!![0]
        MessageDigest.getInstance("SHA1").digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
    } catch (_: Exception) { "" }
}
