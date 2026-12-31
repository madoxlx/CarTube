package com.cartube.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/** Local storage: history, favorites, saved playlists, resume positions, search history, settings. */
object Store {
    private lateinit var prefs: SharedPreferences

    fun init(ctx: Context) {
        prefs = ctx.getSharedPreferences("cartube", Context.MODE_PRIVATE)
    }

    private fun bool(key: String, def: Boolean) = prefs.getBoolean(key, def)
    private fun setBool(key: String, v: Boolean) = prefs.edit().putBoolean(key, v).apply()

    var region: String
        get() = prefs.getString("region", "EG")!!
        set(v) = prefs.edit().putString("region", v).apply()

    var autoplay: Boolean get() = bool("autoplay", true); set(v) = setBool("autoplay", v)
    var captions: Boolean get() = bool("captions", false); set(v) = setBool("captions", v)
    var suggestions: Boolean get() = bool("suggestions", true); set(v) = setBool("suggestions", v)
    var languageInitialized: Boolean get() = bool("langInit", false); set(v) = setBool("langInit", v)

    // ---- video lists ----
    private fun videos(key: String): MutableList<Video> {
        val arr = JSONArray(prefs.getString(key, "[]"))
        return (0 until arr.length()).map { Video.fromJson(arr.getJSONObject(it)) }.toMutableList()
    }

    private fun saveVideos(key: String, items: List<Video>) {
        val arr = JSONArray(); items.forEach { arr.put(it.toJson()) }
        prefs.edit().putString(key, arr.toString()).apply()
    }

    fun history() = videos("history")
    fun addHistory(v: Video) {
        if (v.title.isEmpty()) return
        val l = history(); l.removeAll { it.id == v.id }; l.add(0, v)
        saveVideos("history", l.take(200))
    }
    fun clearHistory() { saveVideos("history", emptyList()); prefs.edit().remove("positions").apply() }

    fun favorites() = videos("favorites")
    fun isFavorite(id: String) = favorites().any { it.id == id }
    /** Returns true if now a favorite. */
    fun toggleFavorite(v: Video): Boolean {
        val l = favorites()
        val removed = l.removeAll { it.id == v.id }
        if (!removed) l.add(0, v)
        saveVideos("favorites", l)
        return !removed
    }

    // ---- saved playlists ----
    fun playlists(): MutableList<Playlist> {
        val arr = JSONArray(prefs.getString("playlists", "[]"))
        return (0 until arr.length()).map { Playlist.fromJson(arr.getJSONObject(it)) }.toMutableList()
    }
    fun isSaved(id: String) = playlists().any { it.id == id }
    fun toggleSaved(p: Playlist): Boolean {
        val l = playlists()
        val removed = l.removeAll { it.id == p.id }
        if (!removed) l.add(0, p)
        val arr = JSONArray(); l.forEach { arr.put(it.toJson()) }
        prefs.edit().putString("playlists", arr.toString()).apply()
        return !removed
    }

    // ---- resume positions ----
    private fun positions() = JSONObject(prefs.getString("positions", "{}"))
    fun position(id: String): Int = positions().optInt(id, 0)
    fun savePosition(id: String, sec: Int, duration: Int) {
        val p = positions()
        if (sec < 10 || (duration > 0 && sec > duration - 15)) p.remove(id) else p.put(id, sec)
        if (p.length() > 300) p.remove(p.keys().next())
        prefs.edit().putString("positions", p.toString()).apply()
    }

    // ---- search history ----
    fun searches(): List<String> {
        val arr = JSONArray(prefs.getString("searches", "[]"))
        return (0 until arr.length()).map { arr.getString(it) }
    }
    fun addSearch(q: String) {
        val l = searches().toMutableList(); l.remove(q); l.add(0, q)
        prefs.edit().putString("searches", JSONArray(l.take(50)).toString()).apply()
    }
    fun clearSearches() = prefs.edit().remove("searches").apply()
}
