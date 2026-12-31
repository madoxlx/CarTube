package com.cartube.app

import android.content.res.Resources
import androidx.core.text.BidiFormatter
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

object Format {
    /** Localized resources of the current activity (set by BaseActivity). */
    lateinit var res: Resources

    private val isoDur = Regex("""P(?:(\d+)D)?T?(?:(\d+)H)?(?:(\d+)M)?(?:(\d+)S)?""")

    fun parseIsoDuration(s: String): Int {
        val m = isoDur.matchEntire(s) ?: return 0
        val (d, h, mi, se) = m.destructured
        return (d.toIntOrNull() ?: 0) * 86400 + (h.toIntOrNull() ?: 0) * 3600 +
            (mi.toIntOrNull() ?: 0) * 60 + (se.toIntOrNull() ?: 0)
    }

    fun time(totalSec: Int): String {
        val s = totalSec.coerceAtLeast(0)
        val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, sec)
        else String.format(Locale.US, "%d:%02d", m, sec)
    }

    private fun short(x: Double) = String.format(Locale.US, if (x < 10) "%.1f" else "%.0f", x).removeSuffix(".0")

    /** 1.2M / 1.2 مليون */
    fun compact(n: Long): String = when {
        n >= 1_000_000_000 -> res.getString(R.string.num_b, short(n / 1e9))
        n >= 1_000_000 -> res.getString(R.string.num_m, short(n / 1e6))
        n >= 1_000 -> res.getString(R.string.num_k, short(n / 1e3))
        else -> n.toString()
    }

    fun views(n: Long): String = when {
        n < 0 -> ""
        n >= 1_000_000_000 -> res.getString(R.string.views_b, short(n / 1e9))
        n >= 1_000_000 -> res.getString(R.string.views_m, short(n / 1e6))
        n >= 1_000 -> res.getString(R.string.views_k, short(n / 1e3))
        else -> res.getString(R.string.views_n, n.toString())
    }

    fun subs(n: Long) = if (n < 0) "" else res.getString(R.string.subs, compact(n))
    fun videoCount(n: Int) = if (n < 0) "" else qty(R.plurals.video_count, n)

    /** Plural string with Western digits everywhere (consistent with view counts and times). */
    private fun qty(id: Int, n: Int) = String.format(Locale.US, res.getQuantityString(id, n), n)

    fun ago(iso: String): String {
        if (iso.length < 19) return ""
        val t = try {
            SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
                .parse(iso.substring(0, 19))?.time ?: return ""
        } catch (_: Exception) { return "" }
        val sec = (System.currentTimeMillis() - t) / 1000
        fun q(id: Int, n: Long) = n.toInt().coerceAtLeast(1).let { qty(id, it) }
        return when {
            sec < 3600 -> q(R.plurals.ago_min, sec / 60)
            sec < 86400 -> q(R.plurals.ago_hour, sec / 3600)
            sec < 86400 * 30 -> q(R.plurals.ago_day, sec / 86400)
            sec < 86400 * 365 -> q(R.plurals.ago_month, sec / (86400 * 30))
            else -> q(R.plurals.ago_year, sec / (86400 * 365))
        }
    }

    /** Joins mixed Arabic/English parts; each part keeps its own direction so numbers stay with their words. */
    fun join(vararg parts: String): String {
        val rtl = res.configuration.layoutDirection == android.view.View.LAYOUT_DIRECTION_RTL
        val bidi = BidiFormatter.getInstance(rtl)
        return parts.filter { it.isNotEmpty() }.joinToString(" • ") { bidi.unicodeWrap(it) }
    }
    fun meta(v: Video) = join(v.channelTitle, views(v.views), ago(v.publishedAt))

    // ---- chapters & timestamps in descriptions ----
    val timestamp = Regex("""(?<![\d:])(?:(\d{1,2}):)?(\d{1,2}):(\d{2})(?![\d:])""")

    fun tsSeconds(m: MatchResult): Int {
        val (h, mi, s) = m.destructured
        return (h.toIntOrNull() ?: 0) * 3600 + mi.toInt() * 60 + s.toInt()
    }

    /** YouTube-style chapters: lines starting/ending with timestamps, first one at 0:00, at least 3. */
    fun chapters(description: String): List<Chapter> {
        val list = description.lines().mapNotNull { line ->
            val m = timestamp.find(line) ?: return@mapNotNull null
            val title = line.removeRange(m.range).trim().trim('-', '–', '—', ':', '|', '(', ')', '[', ']', '.', ' ')
            if (title.isEmpty() || title.length > 100) null else Chapter(tsSeconds(m), title)
        }.distinctBy { it.start }.sortedBy { it.start }
        return if (list.size >= 3 && list.first().start == 0) list else emptyList()
    }
}
