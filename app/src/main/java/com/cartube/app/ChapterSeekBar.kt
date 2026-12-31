package com.cartube.app

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.util.AttributeSet
import androidx.appcompat.widget.AppCompatSeekBar

/** SeekBar that draws small gaps at chapter boundaries, like YouTube. */
class ChapterSeekBar @JvmOverloads constructor(ctx: Context, attrs: AttributeSet? = null) :
    AppCompatSeekBar(ctx, attrs) {

    var chapters: List<Chapter> = emptyList()
        set(v) { field = v; invalidate() }

    private val gap = Paint().apply { color = 0xFF000000.toInt() }
    private val d = resources.displayMetrics.density

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        if (chapters.size < 2 || max <= 0) return
        val left = paddingLeft.toFloat(); val track = (width - paddingLeft - paddingRight).toFloat()
        val cy = height / 2f
        chapters.drop(1).forEach { c ->
            val x = left + track * c.start / max
            canvas.drawRect(x - d, cy - 3 * d, x + d, cy + 3 * d, gap)
        }
    }
}
