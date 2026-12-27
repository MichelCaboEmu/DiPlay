// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.os.Build
import java.io.ByteArrayOutputStream

internal class InstalledApp(val component: ComponentName, val label: String, private val info: ActivityInfo) {
    fun icon(context: Context): Drawable = info.loadIcon(context.packageManager)
}

/** The apps the car button can open, and their icons in the shape CarPlay expects. */
internal object CarButtonApps {
    // Some head units do not list their vehicle settings as an app.
    private val UNLISTED = listOf(ComponentName("com.xyauto.Settings", "com.xyauto.Settings.MainActivity"))

    /** Apps with a launcher icon and other home screens, by name. Reads every label: call off the main thread. */
    fun installed(context: Context): List<InstalledApp> {
        val pm = context.packageManager
        val listed = listOf(Intent.CATEGORY_LAUNCHER, Intent.CATEGORY_HOME).flatMap { category ->
            pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(category), 0).mapNotNull { it.activityInfo }
        }
        val unlisted = UNLISTED.filter { hidden -> listed.none { it.packageName == hidden.packageName } }
            .mapNotNull { runCatching { pm.getActivityInfo(it, 0) }.getOrNull() }
        return (listed + unlisted)
            .filter { it.exported && it.packageName != context.packageName }
            .distinctBy { ComponentName(it.packageName, it.name) }
            .map { InstalledApp(ComponentName(it.packageName, it.name), it.loadLabel(pm).toString(), it) }
            .filter { it.label.isNotBlank() } // Android's own stand-in home screen has no name
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.label })
    }

    fun find(context: Context, component: ComponentName): InstalledApp? = runCatching {
        val info = context.packageManager.getActivityInfo(component, 0)
        InstalledApp(component, info.loadLabel(context.packageManager).toString(), info)
    }.getOrNull()

    /**
     * The icon as an opaque square: the iPhone rounds the corners itself. An adaptive icon fills the
     * square with its own background; any other icon with transparent corners goes on white, or on
     * a dark square when the drawing itself is nearly white.
     */
    fun carPlayIcon(icon: Drawable, size: Int = AirPlayIconSizing.MAX_PIXELS): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.WHITE)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && icon is AdaptiveIconDrawable) {
            // The layers are 108 units wide, of which a launcher shows the middle 72.
            val bleed = size / 4
            listOfNotNull(icon.background, icon.foreground).forEach {
                it.setBounds(-bleed, -bleed, size + bleed, size + bleed)
                it.draw(canvas)
            }
        } else {
            val (fillsSquare, nearlyWhite) = probe(icon)
            if (nearlyWhite) canvas.drawColor(DARK)
            val inset = if (fillsSquare) 0 else size / 10
            icon.setBounds(inset, inset, size - inset, size - inset)
            icon.draw(canvas)
        }
        return ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
            it.toByteArray()
        }
    }

    private val DARK = Color.rgb(28, 28, 30)

    /** Whether [icon] is opaque up to its corners, and whether what it draws is nearly white. */
    private fun probe(icon: Drawable): Pair<Boolean, Boolean> {
        val side = 48
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
        icon.setBounds(0, 0, side, side)
        icon.draw(Canvas(bitmap))
        val pixels = IntArray(side * side)
        bitmap.getPixels(pixels, 0, side, 0, 0, side, side)
        bitmap.recycle()
        val last = side - 1
        val fillsSquare = listOf(0, last, last * side, last * side + last).all { Color.alpha(pixels[it]) == 255 }
        val drawn = pixels.filter { Color.alpha(it) > 128 }
        val white = drawn.count { minOf(Color.red(it), Color.green(it), Color.blue(it)) > 225 }
        return fillsSquare to (drawn.isNotEmpty() && white > drawn.size * 0.9)
    }
}
