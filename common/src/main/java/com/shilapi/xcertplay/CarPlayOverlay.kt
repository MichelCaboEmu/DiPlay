// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.animation.PathInterpolator
import android.widget.FrameLayout

/** How CarPlay's own dock stays visible and touchable beside an app that DiPlay draws. */
internal object CarPlayOverlaySettings {
    private const val PREFS = "carplay_overlay"
    private const val KEY_DOCK = "dock_per_mille"
    private const val KEY_FLOATING = "dock_floating"
    private const val KEY_ADJUSTED = "adjusted"

    /**
     * CarPlay's measures in points, from the figures of Apple's CarPlay Developer Guide (October 2026): the dock ends
     * 49 points from the screen's edge and floats 4 points inside it.
     */
    const val DOCK_POINTS = 49f
    const val DOCK_INSET_POINTS = 4f

    /** Per mille of the screen's shorter side. */
    val DOCK_RANGE = 60..350

    /** Nothing tells DiPlay how large the iPhone draws a point, so this is Apple's rule until the driver adjusts it. */
    fun dock(context: Context, shortSide: Int): Int = prefs(context).getInt(KEY_DOCK, 0).takeIf { it in DOCK_RANGE }
        ?: (DOCK_POINTS * (if (shortSide >= 700) 3 else 2) * 1000 / maxOf(1, shortSide)).toInt().coerceIn(DOCK_RANGE)
    fun saveDock(context: Context, value: Int) = prefs(context).edit().putInt(KEY_DOCK, value.coerceIn(DOCK_RANGE)).apply()

    /** Since iOS 26 the dock is a rounded bar over the app; before, a straight one beside it. */
    fun floating(context: Context): Boolean = prefs(context).getBoolean(KEY_FLOATING, true)
    fun saveFloating(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_FLOATING, value).apply()

    /** False until the driver confirmed that the overlay meets the dock. */
    fun adjusted(context: Context): Boolean = prefs(context).getBoolean(KEY_ADJUSTED, false)
    fun saveAdjusted(context: Context, value: Boolean) = prefs(context).edit().putBoolean(KEY_ADJUSTED, value).apply()

    /** The strip of CarPlay's [screen] that holds its dock. An automatic dock is at the bottom of an upright screen. */
    fun dockStrip(screen: Rect, dock: CarPlayDock, rightHandDrive: Boolean, perMille: Int): Rect {
        val strip = minOf(screen.width(), screen.height()) * perMille / 1000
        val bottom = dock == CarPlayDock.BOTTOM || (dock == CarPlayDock.AUTOMATIC && screen.height() > screen.width())
        return Rect(screen).apply {
            when {
                bottom -> top = this.bottom - strip
                rightHandDrive -> left = right - strip
                else -> right = left + strip
            }
        }
    }

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}

/**
 * Holds an app drawn over CarPlay's whole screen, with an opening through which CarPlay's own dock shows and is touched.
 * The app opens from its icon, the way CarPlay opens its own.
 */
@SuppressLint("ViewConstructor")
internal class CarPlayOverlay(context: Context, private val closeRequested: () -> Unit) : FrameLayout(context) {
    var shown = false
        private set
    private var strip = Rect()
    private val opening = Path()

    init { visibility = View.GONE }

    /** [fromX] and [fromY] is the touched icon, in the parent's pixels. */
    fun open(fromX: Float, fromY: Float) {
        val app = getChildAt(0) ?: return
        if (shown) return
        shown = true
        val at = layoutParams as LayoutParams
        app.animate().cancel()
        app.pivotX = (fromX - at.leftMargin).coerceIn(0f, at.width.toFloat())
        app.pivotY = (fromY - at.topMargin).coerceIn(0f, at.height.toFloat())
        app.scaleX = SMALL
        app.scaleY = SMALL
        app.alpha = 0f
        visibility = View.VISIBLE
        app.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(330).setInterpolator(EASE).withEndAction(null).start()
    }

    fun close() {
        if (!shown) return
        shown = false
        val app = getChildAt(0) ?: return
        app.animate().cancel()
        app.animate().scaleX(SMALL).scaleY(SMALL).alpha(0f).setDuration(260).setInterpolator(EASE)
            .withEndAction { visibility = View.GONE }.start()
    }

    /** [screen] and [dock] in the parent's pixels. */
    fun place(screen: Rect, dock: Rect, floating: Boolean) {
        val old = layoutParams as? LayoutParams
        if (old == null || old.width != screen.width() || old.height != screen.height() ||
            old.leftMargin != screen.left || old.topMargin != screen.top) {
            // Pixels of the picture, independent of the reading direction.
            layoutParams = LayoutParams(screen.width(), screen.height(), Gravity.TOP or Gravity.LEFT)
                .apply { leftMargin = screen.left; topMargin = screen.top }
        }
        strip = Rect(dock).apply { offset(-screen.left, -screen.top) }
        opening.reset()
        opening.fillType = Path.FillType.EVEN_ODD
        opening.addRect(0f, 0f, screen.width().toFloat(), screen.height().toFloat(), Path.Direction.CW)
        if (floating) {
            val thickness = minOf(strip.width(), strip.height())
            val inset = thickness * CarPlayOverlaySettings.DOCK_INSET_POINTS / CarPlayOverlaySettings.DOCK_POINTS
            // The strip ends at the dock's inner edge; towards the screen's edges the dock keeps its distance.
            val bar = RectF(strip).apply {
                if (strip.left == 0) left += inset
                if (strip.top == 0) top += inset
                if (strip.right == screen.width()) right -= inset
                if (strip.bottom == screen.height()) bottom -= inset
            }
            val radius = minOf(bar.width(), bar.height()) / 2
            opening.addRoundRect(bar, radius, radius, Path.Direction.CW)
        } else opening.addRect(RectF(strip), Path.Direction.CW)
        invalidate()
    }

    override fun dispatchDraw(canvas: Canvas) {
        val saved = canvas.save()
        canvas.clipPath(opening)
        super.dispatchDraw(canvas)
        canvas.restoreToCount(saved)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            if (!shown) return false
            val x = event.x.toInt()
            val y = event.y.toInt()
            if (strip.contains(x, y)) {
                // CarPlay is on its home screen behind the app: its home button would leave that too, so it only closes the app.
                val upright = strip.height() > strip.width()
                if (upright && y >= strip.bottom - strip.width()) {
                    closeRequested()
                    return true
                }
                return false
            }
        }
        super.dispatchTouchEvent(event)
        return true
    }

    private companion object {
        const val SMALL = 0.15f
        val EASE = PathInterpolator(0.2f, 0.8f, 0.2f, 1f)
    }
}
