// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay

import android.graphics.Rect
import android.view.MotionEvent
import android.view.View
import android.widget.FrameLayout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class CarPlayOverlayTest {
    private val context get() = RuntimeEnvironment.getApplication()

    @Test fun theDockIsWhereCarPlayDrawsIt() {
        val wide = Rect(0, 0, 1920, 720)
        val dock = CarPlayOverlaySettings.dock(context, 720)
        assertEquals(147, 720 * dock / 1000 + 1)
        fun strip(place: CarPlayDock, right: Boolean, screen: Rect = wide) = CarPlayOverlaySettings.dockStrip(screen, place, right, 200)
        assertEquals(Rect(0, 0, 144, 720), strip(CarPlayDock.DRIVER_SIDE, false))
        assertEquals(Rect(1776, 0, 1920, 720), strip(CarPlayDock.AUTOMATIC, true))
        assertEquals(Rect(0, 576, 1920, 720), strip(CarPlayDock.BOTTOM, false))
        assertEquals(Rect(0, 1720, 1000, 1920), strip(CarPlayDock.AUTOMATIC, false, Rect(0, 0, 1000, 1920)))
    }

    @Test fun carPlaysDockStaysTouchableAndItsHomeButtonClosesTheApp() {
        var closes = 0
        val parent = FrameLayout(context)
        val overlay = CarPlayOverlay(context) { closes++ }
        parent.addView(overlay, FrameLayout.LayoutParams(0, 0))
        overlay.addView(View(context))
        overlay.place(Rect(0, 0, 1000, 600), Rect(0, 0, 100, 600), floating = true)
        parent.measure(View.MeasureSpec.makeMeasureSpec(1000, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(600, View.MeasureSpec.EXACTLY))
        parent.layout(0, 0, 1000, 600)
        fun touch(x: Float, y: Float) = overlay.dispatchTouchEvent(MotionEvent.obtain(0, 0, MotionEvent.ACTION_DOWN, x, y, 0))
        assertFalse(touch(500f, 300f))
        overlay.open(300f, 300f)
        assertTrue(overlay.shown)
        assertFalse("an app in the dock", touch(50f, 300f))
        assertTrue("Spotify itself", touch(500f, 300f))
        assertEquals(0, closes)
        assertTrue("the home button", touch(50f, 560f))
        assertEquals(1, closes)
        overlay.close()
        assertFalse(touch(500f, 300f))
    }
}
