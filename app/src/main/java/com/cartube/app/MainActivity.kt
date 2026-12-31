package com.cartube.app

import android.content.Context
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.KeyEvent
import android.view.View
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.CircleCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.cartube.app.databinding.ActivityMainBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

class MainActivity : BaseActivity() {

    private sealed class Mode {
        data class Home(val categoryId: String?) : Mode()
        data class Search(val query: String, val filter: YouTubeApi.Filter) : Mode()
        data class ChannelPage(val id: String, val title: String, val playlists: Boolean) : Mode()
        data class PlaylistPage(val playlist: Playlist) : Mode()
        object History : Mode()
        object Favorites : Mode()
        object Saved : Mode()
    }

    /** A screen in the back stack, with what it had loaded so going back is instant. */
    private class Entry(val mode: Mode, var items: List<Item> = emptyList(), var token: String? = null, var scroll: Int = 0)

    private lateinit var b: ActivityMainBinding
    private lateinit var adapter: ItemAdapter
    private lateinit var suggestAdapter: SuggestAdapter
    private val stack = ArrayDeque<Entry>()
    private val mode get() = stack.last().mode
    private var nextToken: String? = null
    private var loading = false
    private var job: Job? = null
    private var suggestJob: Job? = null
    private var suppressSuggest = false

    private val categories = listOf(
        null to R.string.cat_all, "10" to R.string.cat_music, "17" to R.string.cat_sports, "20" to R.string.cat_gaming,
        "24" to R.string.cat_entertainment, "23" to R.string.cat_comedy, "25" to R.string.cat_news,
        "1" to R.string.cat_film, "28" to R.string.cat_tech,
    )
    private val filters = listOf(
        YouTubeApi.Filter.ALL to R.string.filter_all, YouTubeApi.Filter.VIDEOS to R.string.filter_videos,
        YouTubeApi.Filter.PLAYLISTS to R.string.filter_playlists, YouTubeApi.Filter.CHANNELS to R.string.filter_channels,
    )
    private val regionCodes = listOf("EG", "SA", "AE", "KW", "MA", "DZ", "IQ", "JO", "US", "GB")

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Lang.initDefault()   // Arabic on first launch (recreates the activity once)
        b = ActivityMainBinding.inflate(layoutInflater)
        setContentView(b.root)

        adapter = ItemAdapter(onClick = { i, item -> onItemClick(i, item) }, onLongClick = { onItemLongClick(it) })
        b.list.adapter = adapter
        b.list.layoutManager = GridLayoutManager(this, spanCount())
        b.list.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                val lm = rv.layoutManager as GridLayoutManager
                if (!loading && nextToken != null && lm.findLastVisibleItemPosition() > adapter.itemCount - 8) load(false)
            }
        })
        b.refresh.setColorSchemeResources(R.color.accent)
        b.refresh.setOnRefreshListener { load(true) }

        setupSearch()
        b.navHome.setOnClickListener { goRoot(Mode.Home(null)) }
        b.navHistory.setOnClickListener { goRoot(Mode.History) }
        b.navFavorites.setOnClickListener { goRoot(Mode.Favorites) }
        b.navPlaylists.setOnClickListener { goRoot(Mode.Saved) }
        b.navSettings.setOnClickListener { showSettings() }
        b.retry.setOnClickListener { load(true) }

        goRoot(Mode.Home(null))
        b.navHome.requestFocus()
    }

    override fun onResume() {
        super.onResume()
        adapter.notifyDataSetChanged()            // refresh watched-progress bars
        val m = mode
        if (m == Mode.History || m == Mode.Favorites || m == Mode.Saved) load(true)
        if (m is Mode.PlaylistPage) updateSaveButton(m.playlist)
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        (b.list.layoutManager as GridLayoutManager).spanCount = spanCount()
    }

    private fun spanCount(): Int {
        val dm = resources.displayMetrics
        val widthDp = dm.widthPixels / dm.density - 100   // minus side rail
        return (widthDp / 250).toInt().coerceIn(1, 6)
    }

    // ------------------------------------------------------------------ search

    private fun setupSearch() {
        suggestAdapter = SuggestAdapter(this)
        b.search.setAdapter(suggestAdapter)
        b.search.setOnEditorActionListener { _, actionId, ev ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH || actionId == EditorInfo.IME_ACTION_DONE ||
                ev?.keyCode == KeyEvent.KEYCODE_ENTER) { doSearch(); true } else false
        }
        b.search.setOnItemClickListener { _, _, pos, _ ->
            suppressSuggest = true
            b.search.setText(suggestAdapter.getItem(pos)); b.search.setSelection(b.search.text.length)
            suppressSuggest = false
            doSearch()
        }
        b.search.setOnFocusChangeListener { _, has -> if (has && b.search.text.isEmpty()) showSuggestions("") }
        b.search.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, c: Int, d: Int) {}
            override fun afterTextChanged(s: Editable?) {
                b.clearBtn.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                if (!suppressSuggest && b.search.hasFocus()) showSuggestions(s.toString())
            }
        })
        b.searchBtn.setOnClickListener { doSearch() }
        b.clearBtn.setOnClickListener { b.search.setText(""); b.search.requestFocus() }
        b.clearBtn.visibility = View.GONE
    }

    /** History matches first, then live suggestions from YouTube (debounced). */
    private fun showSuggestions(text: String) {
        suggestJob?.cancel()
        val q = text.trim()
        val history = Store.searches().filter { q.isEmpty() || it.contains(q, ignoreCase = true) }.take(if (q.isEmpty()) 10 else 4)
        publishSuggestions(history, history.toSet())
        if (q.isEmpty() || !Store.suggestions) return
        suggestJob = lifecycleScope.launch {
            delay(250)
            val remote = YouTubeApi.suggestions(q)
            if (b.search.text.toString().trim() != q) return@launch
            publishSuggestions((history + remote).distinct().take(10), history.toSet())
        }
    }

    private fun publishSuggestions(list: List<String>, history: Set<String>) {
        suggestAdapter.update(list, history)
        if (list.isNotEmpty() && b.search.hasFocus() && b.search.windowToken != null) b.search.showDropDown()
        else b.search.dismissDropDown()
    }

    private fun doSearch() {
        val q = b.search.text.toString().trim()
        if (q.isEmpty()) return
        suggestJob?.cancel()
        Store.addSearch(q)
        b.search.dismissDropDown()
        (getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager).hideSoftInputFromWindow(b.search.windowToken, 0)
        b.search.clearFocus()
        val filter = (mode as? Mode.Search)?.filter ?: YouTubeApi.Filter.ALL
        if (mode is Mode.Search) stack.removeLast()
        push(Mode.Search(q, filter))
        b.list.requestFocus()
    }

    // ------------------------------------------------------------------ navigation

    private fun goRoot(m: Mode) { stack.clear(); push(m) }

    private fun push(m: Mode) {
        stack.lastOrNull()?.let { saveState(it) }
        stack.addLast(Entry(m))
        show(restore = false)
    }

    /** Replace the current screen (e.g. switching a chip/filter) without growing the back stack. */
    private fun replace(m: Mode) { stack.removeLast(); stack.addLast(Entry(m)); show(restore = false) }

    private fun saveState(e: Entry) {
        e.items = adapter.items.toList(); e.token = nextToken
        e.scroll = (b.list.layoutManager as GridLayoutManager).findFirstVisibleItemPosition().coerceAtLeast(0)
    }

    private fun show(restore: Boolean) {
        val m = mode
        renderChrome(m)
        val e = stack.last()
        if (restore && e.items.isNotEmpty()) {
            job?.cancel(); loading = false
            b.progress.visibility = View.GONE; b.error.visibility = View.GONE; b.retry.visibility = View.GONE
            adapter.set(e.items); nextToken = e.token
            b.list.scrollToPosition(e.scroll)
        } else {
            adapter.set(emptyList())
            load(true)
        }
    }

    private fun chip(text: String, selected: Boolean, onClick: () -> Unit) {
        val c = layoutInflater.inflate(R.layout.chip, b.chips, false) as TextView
        c.text = text; c.isSelected = selected
        c.setOnClickListener { onClick() }
        b.chips.addView(c)
    }

    private fun renderChrome(m: Mode) {
        b.navHome.isSelected = m is Mode.Home || m is Mode.Search || m is Mode.ChannelPage
        b.navHistory.isSelected = m == Mode.History
        b.navFavorites.isSelected = m == Mode.Favorites
        b.navPlaylists.isSelected = m == Mode.Saved || m is Mode.PlaylistPage

        b.chips.removeAllViews()
        when (m) {
            is Mode.Home -> categories.forEach { (id, name) -> chip(getString(name), m.categoryId == id) { if (m.categoryId != id) replace(Mode.Home(id)) } }
            is Mode.Search -> filters.forEach { (f, name) -> chip(getString(name), m.filter == f) { if (m.filter != f) replace(m.copy(filter = f)) } }
            is Mode.ChannelPage -> {
                chip(getString(R.string.tab_videos), !m.playlists) { if (m.playlists) replace(m.copy(playlists = false)) }
                chip(getString(R.string.tab_playlists), m.playlists) { if (!m.playlists) replace(m.copy(playlists = true)) }
            }
            else -> {}
        }
        b.chipsScroll.visibility = if (b.chips.childCount > 0) View.VISIBLE else View.GONE

        val title = when (m) {
            is Mode.Search -> getString(R.string.results_for, m.query)
            Mode.History -> getString(R.string.history_title)
            Mode.Favorites -> getString(R.string.favorites_title)
            Mode.Saved -> getString(R.string.saved_playlists_title)
            else -> ""
        }
        b.header.text = title
        b.header.visibility = if (title.isEmpty()) View.GONE else View.VISIBLE

        b.detail.visibility = View.GONE
        if (m is Mode.PlaylistPage) renderPlaylistHeader(m.playlist)
        if (m is Mode.ChannelPage) renderChannelHeader(m)
    }

    private fun renderPlaylistHeader(p: Playlist) {
        b.detail.visibility = View.VISIBLE
        b.detailTitle.text = p.title
        b.detailMeta.text = Format.join(p.channelTitle, Format.videoCount(p.count))
        Glide.with(b.detailImage).load(p.thumb).placeholder(R.drawable.thumb_placeholder)
            .transform(CenterCrop(), RoundedCorners(resources.getDimensionPixelSize(R.dimen.radius_small))).into(b.detailImage)
        b.detailImage.layoutParams.width = resources.getDimensionPixelSize(R.dimen.detail_thumb_w)
        b.playAll.visibility = View.VISIBLE; b.shuffleAll.visibility = View.VISIBLE; b.saveBtn.visibility = View.VISIBLE
        b.playAll.setOnClickListener { playList(shuffle = false) }
        b.shuffleAll.setOnClickListener { playList(shuffle = true) }
        b.saveBtn.setOnClickListener {
            val now = Store.toggleSaved(p)
            toast(if (now) R.string.playlist_saved else R.string.playlist_removed)
            updateSaveButton(p)
        }
        updateSaveButton(p)
    }

    private fun updateSaveButton(p: Playlist) {
        val saved = Store.isSaved(p.id)
        b.saveBtn.setText(if (saved) R.string.saved else R.string.save)
        b.saveBtn.setCompoundDrawablesRelativeWithIntrinsicBounds(if (saved) R.drawable.ic_favorite else R.drawable.ic_favorite_border, 0, 0, 0)
    }

    private fun renderChannelHeader(m: Mode.ChannelPage) {
        b.detail.visibility = View.VISIBLE
        b.detailTitle.text = m.title
        b.detailMeta.text = ""
        b.detailImage.layoutParams.width = resources.getDimensionPixelSize(R.dimen.detail_avatar)
        b.detailImage.setImageResource(R.drawable.circle_placeholder)
        b.playAll.visibility = if (m.playlists) View.GONE else View.VISIBLE
        b.shuffleAll.visibility = View.GONE; b.saveBtn.visibility = View.GONE
        b.playAll.setOnClickListener { playList(shuffle = false) }
        lifecycleScope.launch {
            try {
                val c = YouTubeApi.channel(m.id) ?: return@launch
                if (mode != m) return@launch
                b.detailTitle.text = c.title
                b.detailMeta.text = Format.join(Format.subs(c.subscribers), if (c.videoCount >= 0) Format.videoCount(c.videoCount.toInt()) else "")
                Glide.with(b.detailImage).load(c.thumb).placeholder(R.drawable.circle_placeholder).transform(CircleCrop()).into(b.detailImage)
            } catch (_: ApiException) {}
        }
    }

    private fun playList(shuffle: Boolean) {
        val videos = adapter.videos
        if (videos.isEmpty()) return
        val m = mode
        val source = when {
            shuffle -> null
            m is Mode.PlaylistPage -> QueueSource(m.playlist.id, nextToken)
            m is Mode.ChannelPage -> QueueSource(YouTubeApi.uploadsPlaylist(m.id), nextToken)
            else -> null
        }
        val title = (m as? Mode.PlaylistPage)?.playlist?.title
        PlayerActivity.start(this, if (shuffle) videos.shuffled() else videos, 0, source, title)
    }

    // ------------------------------------------------------------------ loading

    private fun load(reset: Boolean) {
        if (reset) { nextToken = null; job?.cancel() } else if (loading) return
        loading = true
        b.error.visibility = View.GONE; b.retry.visibility = View.GONE
        if (reset && !b.refresh.isRefreshing) b.progress.visibility = View.VISIBLE
        val token = if (reset) null else nextToken
        val m = mode
        job = lifecycleScope.launch {
            try {
                val page = when (m) {
                    is Mode.Home -> YouTubeApi.trending(Store.region, m.categoryId, token)
                    is Mode.Search -> YouTubeApi.search(m.query, m.filter, Store.region, token)
                    is Mode.ChannelPage ->
                        if (m.playlists) YouTubeApi.channelPlaylists(m.id, token)
                        else YouTubeApi.playlistVideos(YouTubeApi.uploadsPlaylist(m.id), token)
                    is Mode.PlaylistPage -> YouTubeApi.playlistVideos(m.playlist.id, token)
                    Mode.History -> Page(Store.history().map { Item.V(it) }, null)
                    Mode.Favorites -> Page(Store.favorites().map { Item.V(it) }, null)
                    Mode.Saved -> Page(Store.playlists().map { Item.P(it) }, null)
                }
                if (m != mode) return@launch
                nextToken = page.nextPageToken
                if (reset) { adapter.set(page.items); b.list.scrollToPosition(0) } else adapter.add(page.items)
                if (adapter.itemCount == 0) showError(getString(R.string.empty), retry = false)
                // a playlist page with only hidden videos: keep paging
                if (page.items.isEmpty() && nextToken != null) { loading = false; load(false) }
            } catch (e: ApiException) {
                if (reset || adapter.itemCount == 0) showError(e.message ?: "", retry = true)
                else Toast.makeText(this@MainActivity, e.message, Toast.LENGTH_SHORT).show()
            } finally {
                loading = false
                b.progress.visibility = View.GONE
                b.refresh.isRefreshing = false
            }
        }
    }

    private fun showError(msg: String, retry: Boolean) {
        b.error.text = msg; b.error.visibility = View.VISIBLE
        b.retry.visibility = if (retry) View.VISIBLE else View.GONE
    }

    // ------------------------------------------------------------------ clicks

    private fun onItemClick(index: Int, item: Item) {
        when (item) {
            is Item.V -> {
                val videos = adapter.videos
                val start = videos.indexOf(item.video).coerceAtLeast(0)
                val m = mode
                val source = when (m) {
                    is Mode.PlaylistPage -> QueueSource(m.playlist.id, nextToken)
                    is Mode.ChannelPage -> QueueSource(YouTubeApi.uploadsPlaylist(m.id), nextToken)
                    else -> null
                }
                PlayerActivity.start(this, videos, start, source, (m as? Mode.PlaylistPage)?.playlist?.title)
            }
            is Item.P -> push(Mode.PlaylistPage(item.playlist))
            is Item.C -> push(Mode.ChannelPage(item.channel.id, item.channel.title, false))
        }
    }

    private fun onItemLongClick(item: Item) {
        when (item) {
            is Item.V -> {
                toast(if (Store.toggleFavorite(item.video)) R.string.added_fav else R.string.removed_fav)
                if (mode == Mode.Favorites) load(true)
            }
            is Item.P -> {
                toast(if (Store.toggleSaved(item.playlist)) R.string.playlist_saved else R.string.playlist_removed)
                if (mode == Mode.Saved) load(true)
            }
            is Item.C -> {}
        }
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ settings

    private fun onOff(v: Boolean) = getString(if (v) R.string.on else R.string.off)

    private fun showSettings() {
        val regionNames = resources.getStringArray(R.array.region_names)
        val langNames = listOf("العربية", "English", getString(R.string.lang_system))
        val cur = Lang.current().split(",")[0].take(2)
        val curLang = langNames[Lang.options.indexOf(cur).let { if (it < 0) 2 else it }]
        val items = arrayOf(
            getString(R.string.set_language, curLang),
            getString(R.string.set_region, regionNames.getOrNull(regionCodes.indexOf(Store.region)) ?: Store.region),
            getString(R.string.set_autoplay, onOff(Store.autoplay)),
            getString(R.string.set_captions, onOff(Store.captions)),
            getString(R.string.set_suggestions, onOff(Store.suggestions)),
            getString(R.string.clear_searches),
            getString(R.string.clear_history),
        )
        AlertDialog.Builder(this).setTitle(R.string.settings_title).setItems(items) { _, which ->
            when (which) {
                0 -> AlertDialog.Builder(this).setTitle(R.string.choose_language)
                    .setItems(langNames.toTypedArray()) { _, i -> Lang.set(Lang.options[i]) }.show()
                1 -> AlertDialog.Builder(this).setTitle(R.string.choose_country)
                    .setItems(regionNames) { _, i ->
                        Store.region = regionCodes[i]
                        if (mode is Mode.Home) load(true)
                    }.show()
                2 -> { Store.autoplay = !Store.autoplay; showSettings() }
                3 -> { Store.captions = !Store.captions; showSettings() }
                4 -> { Store.suggestions = !Store.suggestions; showSettings() }
                5 -> { Store.clearSearches(); toast(R.string.cleared) }
                6 -> { Store.clearHistory(); toast(R.string.cleared); if (mode == Mode.History) load(true) }
            }
        }.setNegativeButton(R.string.close, null).show()
    }

    // ------------------------------------------------------------------ back / keys

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        val ch = intent.getStringExtra("channelId") ?: return
        push(Mode.ChannelPage(ch, intent.getStringExtra("channelName") ?: "", false))
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        // remote "search" key jumps to the search box
        if (keyCode == KeyEvent.KEYCODE_SEARCH) { b.search.requestFocus(); return true }
        return super.onKeyDown(keyCode, event)
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            b.search.isPopupShowing -> b.search.dismissDropDown()
            stack.size > 1 -> { stack.removeLast(); show(restore = true) }
            mode != Mode.Home(null) -> goRoot(Mode.Home(null))
            else -> @Suppress("DEPRECATION") super.onBackPressed()
        }
    }
}
