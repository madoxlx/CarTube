package com.cartube.app

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.SpannableString
import android.text.Spanned
import android.text.TextPaint
import android.text.method.LinkMovementMethod
import android.text.style.ClickableSpan
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.bumptech.glide.Glide
import com.bumptech.glide.load.resource.bitmap.CenterCrop
import com.bumptech.glide.load.resource.bitmap.RoundedCorners
import com.cartube.app.databinding.ActivityPlayerBinding
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlaybackRate
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.PlayerConstants.PlayerState
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.YouTubePlayer
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.listeners.AbstractYouTubePlayerListener
import com.pierfrancescosoffritti.androidyoutubeplayer.core.player.options.IFramePlayerOptions
import kotlinx.coroutines.launch

class PlayerActivity : BaseActivity() {

    companion object {
        private var pendingQueue: List<Video> = emptyList()
        private var pendingIndex = 0
        private var pendingSource: QueueSource? = null
        private var pendingTitle: String? = null

        fun start(ctx: Context, queue: List<Video>, index: Int, source: QueueSource? = null, title: String? = null) {
            pendingQueue = queue; pendingIndex = index; pendingSource = source?.copy(); pendingTitle = title
            ctx.startActivity(Intent(ctx, PlayerActivity::class.java).putExtra("fromApp", true))
        }

        private val RATES = listOf(
            PlaybackRate.RATE_0_25 to "0.25x", PlaybackRate.RATE_0_5 to "0.5x", PlaybackRate.RATE_0_75 to "0.75x",
            PlaybackRate.RATE_1 to "1x", PlaybackRate.RATE_1_25 to "1.25x", PlaybackRate.RATE_1_5 to "1.5x",
            PlaybackRate.RATE_1_75 to "1.75x", PlaybackRate.RATE_2 to "2x",
        )
        private const val NORMAL_RATE = 3
        private const val HIDE_DELAY = 4000L
        private const val SEEK_STEP = 10f
    }

    private enum class Tab { QUEUE, CHANNEL, CHAPTERS }

    private lateinit var b: ActivityPlayerBinding
    private var player: YouTubePlayer? = null
    private val handler = Handler(Looper.getMainLooper())

    private var queue = mutableListOf<Video>()
    private var originalQueue: List<Video>? = null      // set while shuffle is on
    private var index = 0
    private val current get() = queue.getOrNull(index)
    private var source: QueueSource? = null
    private var queueTitle: String? = null
    private var loadingMore = false

    private var state = PlayerState.UNKNOWN
    private var second = 0f
    private var duration = 0f
    private var userSeeking = false
    private var fullscreen = false
    private var loop = false
    private var rateIdx = NORMAL_RATE
    private var lastSaved = 0L
    private var tab = Tab.QUEUE
    private var chapters: List<Chapter> = emptyList()
    private var spanClicked = false
    private var channelToken: String? = null

    private lateinit var listAdapter: ItemAdapter
    private lateinit var chapterAdapter: ChapterAdapter

    private val hideControls = Runnable { setControlsVisible(false) }
    private val hidePreview = Runnable { b.seekPreview.visibility = View.INVISIBLE }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        b = ActivityPlayerBinding.inflate(layoutInflater)
        setContentView(b.root)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

        listAdapter = ItemAdapter(compact = true, onClick = { i, _ -> onListClick(i) }, onLongClick = { item ->
            (item as? Item.V)?.let { toast(if (Store.toggleFavorite(it.video)) R.string.added_fav else R.string.removed_fav) }
        })
        chapterAdapter = ChapterAdapter { c -> seekTo(c.start.toFloat()) }
        b.upNext.layoutManager = LinearLayoutManager(this)
        b.upNext.adapter = listAdapter

        setupControls()
        applyOrientation(resources.configuration)
        initPlayer()
        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (intent.getBooleanExtra("fromApp", false)) {
            queue = pendingQueue.toMutableList(); index = pendingIndex
            source = pendingSource; queueTitle = pendingTitle; originalQueue = null
            b.shuffle.alpha = 0.5f
            intent.removeExtra("fromApp")
            selectTab(Tab.QUEUE)
            playCurrent()
            return
        }
        // Link opened/shared from another app
        val text = intent.dataString ?: intent.getStringExtra(Intent.EXTRA_TEXT) ?: ""
        val id = extractVideoId(text)
        val listId = Regex("""[?&]list=([A-Za-z0-9_-]+)""").find(text)?.groupValues?.get(1)
        if (id == null && listId == null) { toast(R.string.unsupported_link); finish(); return }
        queue = mutableListOf(); index = 0; source = null; queueTitle = null
        if (id != null) queue.add(Video(id, "", "", "", "https://i.ytimg.com/vi/$id/hqdefault.jpg"))
        if (id != null) playCurrent()
        lifecycleScope.launch {
            try {
                if (id != null) YouTubeApi.video(id)?.let { v -> if (current?.id == id) { queue[0] = v; showInfo() } }
                if (listId != null) {
                    val page = YouTubeApi.playlistVideos(listId, null)
                    queueTitle = YouTubeApi.playlist(listId)?.title
                    val rest = page.videos.filter { it.id != id }
                    queue.addAll(rest); source = QueueSource(listId, page.nextPageToken)
                    if (id == null) playCurrent() else refreshQueueList()
                }
            } catch (_: Exception) {}
        }
    }

    private fun extractVideoId(s: String): String? =
        Regex("""(?:v=|youtu\.be/|/shorts/|/embed/|/live/)([A-Za-z0-9_-]{11})""").find(s)?.groupValues?.get(1)

    // ------------------------------------------------------------------ player

    private fun initPlayer() {
        lifecycle.addObserver(b.youtube)
        val opts = IFramePlayerOptions.Builder(this)
            .controls(0)          // hide YouTube's own UI – we draw our own
            .rel(0)
            .ivLoadPolicy(3)      // no annotations
            .ccLoadPolicy(if (Store.captions) 1 else 0)
            .langPref(Lang.apiLang())
            .fullscreen(0)
            .build()

        b.youtube.initialize(object : AbstractYouTubePlayerListener() {
            override fun onReady(youTubePlayer: YouTubePlayer) {
                player = youTubePlayer
                current?.let { youTubePlayer.loadVideo(it.id, Store.position(it.id).toFloat()) }
            }

            override fun onStateChange(youTubePlayer: YouTubePlayer, state: PlayerState) {
                this@PlayerActivity.state = state
                b.buffering.visibility = if (state == PlayerState.BUFFERING) View.VISIBLE else View.GONE
                b.playPause.setImageResource(if (state == PlayerState.PLAYING) R.drawable.ic_pause else R.drawable.ic_play)
                when (state) {
                    PlayerState.PLAYING -> {
                        b.errorBox.visibility = View.GONE
                        current?.let { Store.addHistory(it) }
                        if (rateIdx != NORMAL_RATE) player?.setPlaybackRate(RATES[rateIdx].first)
                        scheduleHide()
                    }
                    PlayerState.PAUSED -> { setControlsVisible(true, autoHide = false); savePosition() }
                    PlayerState.ENDED -> onEnded()
                    else -> {}
                }
            }

            override fun onCurrentSecond(youTubePlayer: YouTubePlayer, second: Float) {
                this@PlayerActivity.second = second
                if (!userSeeking) {
                    b.seek.progress = second.toInt()
                    b.position.text = Format.time(second.toInt())
                }
                updateChapter(second.toInt())
                val now = System.currentTimeMillis()
                if (now - lastSaved > 5000) { lastSaved = now; savePosition() }
            }

            override fun onVideoDuration(youTubePlayer: YouTubePlayer, duration: Float) {
                this@PlayerActivity.duration = duration
                b.seek.max = duration.toInt()
                b.duration.text = Format.time(duration.toInt())
            }

            override fun onVideoLoadedFraction(youTubePlayer: YouTubePlayer, loadedFraction: Float) {
                b.seek.secondaryProgress = (loadedFraction * duration).toInt()
            }

            override fun onError(youTubePlayer: YouTubePlayer, error: PlayerConstants.PlayerError) {
                val msg = when (error) {
                    PlayerConstants.PlayerError.VIDEO_NOT_PLAYABLE_IN_EMBEDDED_PLAYER -> R.string.err_embed
                    PlayerConstants.PlayerError.VIDEO_NOT_FOUND -> R.string.err_not_found
                    PlayerConstants.PlayerError.HTML_5_PLAYER -> R.string.err_html5
                    else -> R.string.err_generic
                }
                b.errorText.setText(msg)
                b.errorBox.visibility = View.VISIBLE
                b.buffering.visibility = View.GONE
                b.errorNext.requestFocus()
                if (Store.autoplay && index < queue.size - 1) {
                    b.errorText.append("\n" + getString(R.string.err_next_soon))
                    handler.postDelayed({ if (b.errorBox.visibility == View.VISIBLE) next() }, 4000)
                }
            }
        }, true, opts)
    }

    private fun playCurrent() {
        val v = current ?: return
        second = 0f; duration = v.durationSec.toFloat()
        b.seek.progress = 0; b.seek.secondaryProgress = 0; b.seek.max = v.durationSec.coerceAtLeast(1)
        b.position.text = Format.time(0); b.duration.text = Format.time(v.durationSec)
        b.errorBox.visibility = View.GONE
        handler.removeCallbacksAndMessages(null)
        player?.loadVideo(v.id, Store.position(v.id).toFloat())
        // preload seek-preview frames
        (1..3).forEach { Glide.with(this).load(frameUrl(v.id, it)).preload() }
        showInfo()
        setControlsVisible(true)
        refreshQueueList()
        maybeLoadMore()
    }

    private fun showInfo() {
        val v = current ?: return
        b.title.text = v.title
        b.overlayTitle.text = v.title
        b.channel.text = v.channelTitle
        b.meta.text = Format.join(Format.views(v.views), Format.ago(v.publishedAt))
        b.favorite.setImageResource(if (Store.isFavorite(v.id)) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
        b.tabQueue.text = queueTitle ?: getString(R.string.up_next)

        chapters = Format.chapters(v.description)
        b.seek.chapters = chapters
        chapterAdapter.chapters = chapters
        chapterAdapter.current = -1
        b.tabChapters.visibility = if (chapters.isEmpty()) View.GONE else View.VISIBLE
        if (chapters.isEmpty() && tab == Tab.CHAPTERS) selectTab(Tab.QUEUE)

        b.description.text = linkifyTimestamps(v.description)
        b.description.maxLines = 3
        b.description.visibility = if (v.description.isBlank()) View.GONE else View.VISIBLE
    }

    /** Makes "12:34" in the description tappable (seeks the video). */
    private fun linkifyTimestamps(text: String): CharSequence {
        val s = SpannableString(text)
        val color = ContextCompat.getColor(this, R.color.link)
        Format.timestamp.findAll(text).forEach { m ->
            val sec = Format.tsSeconds(m)
            s.setSpan(object : ClickableSpan() {
                override fun onClick(widget: View) { spanClicked = true; seekTo(sec.toFloat()) }
                override fun updateDrawState(ds: TextPaint) { ds.color = color; ds.isUnderlineText = false }
            }, m.range.first, m.range.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    private fun updateChapter(sec: Int) {
        if (chapters.isEmpty()) return
        val i = chapters.indexOfLast { it.start <= sec }
        chapterAdapter.current = i
    }

    private fun chapterAt(sec: Int) = chapters.lastOrNull { it.start <= sec }?.title

    private fun onEnded() {
        Store.savePosition(current?.id ?: return, 0, 0)
        when {
            loop -> { player?.seekTo(0f); player?.play() }
            Store.autoplay && index < queue.size - 1 -> next()
            else -> setControlsVisible(true, autoHide = false)
        }
    }

    private fun next() { if (index < queue.size - 1) { savePosition(); index++; playCurrent() } }
    private fun previous() {
        if (second > 5 || index == 0) seekTo(0f) else { savePosition(); index--; playCurrent() }
    }

    private fun togglePlay() {
        if (state == PlayerState.PLAYING) player?.pause() else player?.play()
    }

    private fun seekTo(target: Float) {
        val t = target.coerceIn(0f, if (duration > 1) duration - 1 else Float.MAX_VALUE)
        player?.seekTo(t)
        second = t
        b.seek.progress = t.toInt()
        b.position.text = Format.time(t.toInt())
    }

    private fun seekBy(delta: Float) {
        seekTo(second + delta)
        b.seekHint.text = if (delta > 0) getString(R.string.seek_fwd, delta.toInt()) else getString(R.string.seek_back, -delta.toInt())
        b.seekHint.visibility = View.VISIBLE
        b.seekHint.removeCallbacks(hideSeekHint)
        b.seekHint.postDelayed(hideSeekHint, 700)
        showPreview(second.toInt(), autoHide = true)
    }
    private val hideSeekHint = Runnable { b.seekHint.visibility = View.GONE }

    private fun savePosition() {
        val v = current ?: return
        if (!v.isLive && second > 0) Store.savePosition(v.id, second.toInt(), duration.toInt())
    }

    // ------------------------------------------------------------------ seek preview

    /**
     * YouTube's public thumbnails include 3 auto-generated frames (≈25%, 50%, 75% of the video).
     * We show the nearest one together with the target time and chapter name.
     */
    private fun frameUrl(id: String, n: Int) = "https://i.ytimg.com/vi/$id/mq$n.jpg"

    private fun showPreview(sec: Int, autoHide: Boolean) {
        val v = current ?: return
        if (b.controls.visibility != View.VISIBLE) setControlsVisible(true)
        val max = b.seek.max.coerceAtLeast(1)
        val f = sec.toFloat() / max
        val frame = when { f < 0.375f -> 1; f < 0.625f -> 2; else -> 3 }
        Glide.with(this).load(frameUrl(v.id, frame)).placeholder(b.previewImage.drawable)
            .transform(CenterCrop(), RoundedCorners(resources.getDimensionPixelSize(R.dimen.radius_small)))
            .into(b.previewImage)
        b.previewTime.text = Format.time(sec)
        val ch = chapterAt(sec)
        b.previewChapter.text = ch ?: ""
        b.previewChapter.visibility = if (ch == null) View.GONE else View.VISIBLE

        b.seekPreview.visibility = View.VISIBLE
        b.seekPreview.post {
            val seek = b.seek
            val track = seek.width - seek.paddingLeft - seek.paddingRight
            val x = b.bottomBar.left + seek.left + seek.paddingLeft + track * f
            val maxX = (b.controls.width - b.seekPreview.width).toFloat()
            b.seekPreview.translationX = (x - b.seekPreview.width / 2f).coerceIn(0f, maxX.coerceAtLeast(0f))
        }
        b.seekPreview.removeCallbacks(hidePreview)
        if (autoHide) b.seekPreview.postDelayed(hidePreview, 900)
    }

    // ------------------------------------------------------------------ queue

    private fun refreshQueueList() {
        if (tab == Tab.QUEUE) {
            listAdapter.set(queue.map { Item.V(it) }); listAdapter.highlightId = current?.id
            b.upNext.scrollToPosition(index)
        } else listAdapter.highlightId = current?.id
    }

    /** Fetch the next page of a playlist / channel when nearing the end of the queue. */
    private fun maybeLoadMore() {
        val src = source ?: return
        if (loadingMore || src.token == null || index < queue.size - 4) return
        loadingMore = true
        lifecycleScope.launch {
            try {
                val page = YouTubeApi.playlistVideos(src.playlistId, src.token)
                src.token = page.nextPageToken
                val known = queue.map { it.id }.toHashSet()
                val more = page.videos.filter { known.add(it.id) }
                queue.addAll(more); originalQueue = originalQueue?.plus(more)
                if (tab == Tab.QUEUE) listAdapter.add(more.map { Item.V(it) })
            } catch (_: ApiException) {
            } finally { loadingMore = false }
        }
    }

    private fun toggleShuffle() {
        val cur = current ?: return
        val orig = originalQueue
        if (orig == null) {
            originalQueue = queue.toList()
            val rest = queue.filterIndexed { i, _ -> i != index }.shuffled()
            queue = (listOf(cur) + rest).toMutableList(); index = 0
            source = null   // shuffled: don't append pages in order
        } else {
            queue = orig.toMutableList(); index = queue.indexOfFirst { it.id == cur.id }.coerceAtLeast(0)
            originalQueue = null
        }
        val on = originalQueue != null
        b.shuffle.alpha = if (on) 1f else 0.5f
        toast(if (on) R.string.shuffle_on else R.string.shuffle_off)
        refreshQueueList()
    }

    // ------------------------------------------------------------------ side panel tabs

    private fun selectTab(t: Tab) {
        tab = t
        b.tabQueue.isSelected = t == Tab.QUEUE
        b.tabChannel.isSelected = t == Tab.CHANNEL
        b.tabChapters.isSelected = t == Tab.CHAPTERS
        when (t) {
            Tab.QUEUE -> { b.upNext.adapter = listAdapter; refreshQueueList() }
            Tab.CHAPTERS -> { b.upNext.adapter = chapterAdapter; b.upNext.scrollToPosition(chapterAdapter.current.coerceAtLeast(0)) }
            Tab.CHANNEL -> loadChannel()
        }
    }

    private fun loadChannel() {
        val v = current ?: return
        b.upNext.adapter = listAdapter
        listAdapter.set(emptyList())
        if (v.channelId.isEmpty()) return
        b.listProgress.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val page = YouTubeApi.playlistVideos(YouTubeApi.uploadsPlaylist(v.channelId), null)
                if (tab == Tab.CHANNEL) { listAdapter.set(page.items); listAdapter.highlightId = current?.id; channelToken = page.nextPageToken }
            } catch (e: ApiException) {
                Toast.makeText(this@PlayerActivity, e.message, Toast.LENGTH_SHORT).show()
            } finally { b.listProgress.visibility = View.GONE }
        }
    }

    private fun onListClick(i: Int) {
        savePosition()
        if (tab == Tab.CHANNEL) {
            // Playing from the channel list: it becomes the queue (and keeps paging).
            val v = current
            queue = listAdapter.videos.toMutableList(); index = i
            source = v?.let { QueueSource(YouTubeApi.uploadsPlaylist(it.channelId), channelToken) }
            queueTitle = v?.channelTitle; originalQueue = null; b.shuffle.alpha = 0.5f
            tab = Tab.QUEUE; b.tabQueue.isSelected = true; b.tabChannel.isSelected = false
        } else index = i
        playCurrent()
    }

    // ------------------------------------------------------------------ controls

    @SuppressLint("ClickableViewAccessibility")
    private fun setupControls() {
        val gestures = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onDown(e: MotionEvent) = true
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                setControlsVisible(b.controls.visibility != View.VISIBLE); return true
            }
            override fun onDoubleTap(e: MotionEvent): Boolean {
                seekBy(if (e.x < b.touchLayer.width / 2f) -SEEK_STEP else SEEK_STEP); return true
            }
        })
        b.touchLayer.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }
        b.controls.setOnTouchListener { _, ev -> gestures.onTouchEvent(ev) }

        b.playPause.setOnClickListener { togglePlay(); scheduleHide() }
        b.rewind.setOnClickListener { seekBy(-SEEK_STEP); scheduleHide() }
        b.forward.setOnClickListener { seekBy(SEEK_STEP); scheduleHide() }
        b.next.setOnClickListener { next() }
        b.prev.setOnClickListener { previous() }
        b.back.setOnClickListener { if (fullscreen) setFullscreen(false) else finish() }
        b.fullscreen.setOnClickListener { setFullscreen(!fullscreen) }
        b.speed.setOnClickListener { chooseSpeed() }
        b.shuffle.setOnClickListener { toggleShuffle() }
        b.shuffle.alpha = 0.5f
        b.loop.setOnClickListener {
            loop = !loop
            b.loop.alpha = if (loop) 1f else 0.5f
            toast(if (loop) R.string.loop_on else R.string.loop_off)
        }
        b.loop.alpha = 0.5f
        b.seek.setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: SeekBar, p: Int, fromUser: Boolean) {
                if (fromUser && userSeeking) { b.position.text = Format.time(p); showPreview(p, autoHide = false) }
            }
            override fun onStartTrackingTouch(sb: SeekBar) {
                userSeeking = true; handler.removeCallbacks(hideControls); showPreview(sb.progress, autoHide = false)
            }
            override fun onStopTrackingTouch(sb: SeekBar) {
                userSeeking = false; seekTo(sb.progress.toFloat()); scheduleHide()
                b.seekPreview.visibility = View.INVISIBLE
            }
        })
        // Remote: left/right on the focused seek bar = jump 10 s with preview
        b.seek.setOnKeyListener { _, keyCode, ev ->
            if (ev.action != KeyEvent.ACTION_DOWN) return@setOnKeyListener false
            when (keyCode) {
                KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-SEEK_STEP); scheduleHide(); true }
                KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(SEEK_STEP); scheduleHide(); true }
                else -> false
            }
        }
        b.errorOpenYt.setOnClickListener { current?.let { openInYouTube(it.id) } }
        b.errorNext.setOnClickListener { next() }

        b.favorite.setOnClickListener {
            val v = current ?: return@setOnClickListener
            val now = Store.toggleFavorite(v)
            b.favorite.setImageResource(if (now) R.drawable.ic_favorite else R.drawable.ic_favorite_border)
            toast(if (now) R.string.added_fav else R.string.removed_fav)
        }
        b.openYt.setOnClickListener { current?.let { openInYouTube(it.id) } }
        b.description.movementMethod = LinkMovementMethod.getInstance()
        b.description.setOnClickListener {
            if (spanClicked) { spanClicked = false; return@setOnClickListener }
            b.description.maxLines = if (b.description.maxLines == 3) 500 else 3
        }
        b.tabQueue.setOnClickListener { selectTab(Tab.QUEUE) }
        b.tabChannel.setOnClickListener { selectTab(Tab.CHANNEL) }
        b.tabChapters.setOnClickListener { selectTab(Tab.CHAPTERS) }
        b.channel.setOnClickListener { selectTab(Tab.CHANNEL) }
        b.channel.setOnLongClickListener {
            val v = current ?: return@setOnLongClickListener false
            startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                .putExtra("channelId", v.channelId).putExtra("channelName", v.channelTitle))
            true
        }
    }

    private fun chooseSpeed() {
        val labels = RATES.mapIndexed { i, r -> if (i == NORMAL_RATE) getString(R.string.speed_normal) else r.second }
        AlertDialog.Builder(this).setTitle(R.string.speed_title)
            .setSingleChoiceItems(labels.toTypedArray(), rateIdx) { d, i ->
                rateIdx = i
                player?.setPlaybackRate(RATES[i].first)
                b.speed.text = RATES[i].second
                d.dismiss()
            }.show()
    }

    private fun setControlsVisible(visible: Boolean, autoHide: Boolean = true) {
        handler.removeCallbacks(hideControls)
        if (!visible && b.controls.findFocus() != null) b.touchLayer.requestFocus()   // keep remote focus on the video
        b.controls.visibility = if (visible) View.VISIBLE else View.GONE
        if (!visible) b.seekPreview.visibility = View.INVISIBLE
        if (visible && autoHide) scheduleHide()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(hideControls)
        if (state == PlayerState.PLAYING && !userSeeking) handler.postDelayed(hideControls, HIDE_DELAY)
    }

    private fun setFullscreen(on: Boolean) {
        fullscreen = on
        b.sidePanel.visibility = if (on) View.GONE else View.VISIBLE
        b.fullscreen.setImageResource(if (on) R.drawable.ic_fullscreen_exit else R.drawable.ic_fullscreen)
        @Suppress("DEPRECATION")
        window.decorView.systemUiVisibility = if (on)
            View.SYSTEM_UI_FLAG_FULLSCREEN or View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        else View.SYSTEM_UI_FLAG_LAYOUT_STABLE
        applyOrientation(resources.configuration)
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        applyOrientation(newConfig)
    }

    /** Side-by-side on landscape (car screens), stacked on portrait. */
    private fun applyOrientation(cfg: Configuration) {
        val landscape = cfg.orientation == Configuration.ORIENTATION_LANDSCAPE
        b.root.orientation = if (landscape) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
        val playerLp = b.playerBox.layoutParams as LinearLayout.LayoutParams
        val panelLp = b.sidePanel.layoutParams as LinearLayout.LayoutParams
        if (landscape) {
            playerLp.width = 0; playerLp.height = LinearLayout.LayoutParams.MATCH_PARENT; playerLp.weight = 0.64f
            panelLp.width = 0; panelLp.height = LinearLayout.LayoutParams.MATCH_PARENT; panelLp.weight = 0.36f
        } else if (fullscreen) {
            playerLp.width = LinearLayout.LayoutParams.MATCH_PARENT; playerLp.height = 0; playerLp.weight = 1f
        } else {
            playerLp.width = LinearLayout.LayoutParams.MATCH_PARENT
            playerLp.height = resources.displayMetrics.widthPixels * 9 / 16; playerLp.weight = 0f
            panelLp.width = LinearLayout.LayoutParams.MATCH_PARENT; panelLp.height = 0; panelLp.weight = 1f
        }
        b.playerBox.layoutParams = playerLp
        b.sidePanel.layoutParams = panelLp
    }

    private fun openInYouTube(id: String) {
        try { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=$id"))) }
        catch (_: Exception) { toast(R.string.no_app_link) }
    }

    private fun toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()

    // ------------------------------------------------------------------ remote control / hardware keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            val code = event.keyCode
            // media keys work everywhere
            when (code) {
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_HEADSETHOOK -> { togglePlay(); setControlsVisible(true); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { player?.play(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_STOP -> { player?.pause(); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_CHANNEL_UP -> { next(); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS, KeyEvent.KEYCODE_CHANNEL_DOWN -> { previous(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(SEEK_STEP); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-SEEK_STEP); return true }
            }
            val focusInPanel = b.sidePanel.findFocus() != null
            val controlsShown = b.controls.visibility == View.VISIBLE
            if (!focusInPanel && b.errorBox.visibility != View.VISIBLE) {
                if (!controlsShown) {
                    // Controls hidden ("watching" mode), like a TV player:
                    when (code) {
                        KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_NUMPAD_ENTER, KeyEvent.KEYCODE_SPACE -> {
                            togglePlay(); setControlsVisible(true); b.playPause.requestFocus(); return true
                        }
                        KeyEvent.KEYCODE_DPAD_LEFT -> { seekBy(-SEEK_STEP); return true }
                        KeyEvent.KEYCODE_DPAD_RIGHT -> { seekBy(SEEK_STEP); return true }
                        KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN, KeyEvent.KEYCODE_MENU -> {
                            setControlsVisible(true); b.playPause.requestFocus(); return true
                        }
                    }
                } else {
                    scheduleHide()   // any key while controls are up keeps them visible
                    if (b.controls.findFocus() == null && code in listOf(KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN,
                            KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER)) {
                        b.playPause.requestFocus(); return true
                    }
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    private fun onBackPressedCompat() {
        when {
            // remote BACK first hides the controls (if playing), then leaves fullscreen, then exits
            b.controls.visibility == View.VISIBLE && state == PlayerState.PLAYING && b.controls.findFocus() != null -> setControlsVisible(false)
            fullscreen -> setFullscreen(false)
            else -> finish()
        }
    }

    @Deprecated("Deprecated in Java")
    @Suppress("DEPRECATION")
    override fun onBackPressed() = onBackPressedCompat()

    override fun onPause() {
        super.onPause()
        savePosition()
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
