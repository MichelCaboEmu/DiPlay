// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.view.KeyEvent
import java.io.ByteArrayOutputStream
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint

/** Spotify's players: the head unit's own app if there is one, otherwise the iPhone's. */
object SpotifyPhone {
    private const val PACKAGE = "com.spotify.music"

    /** Asks the head unit's Spotify app to play without leaving CarPlay. False when it is not installed. */
    fun wakeHeadUnitApp(context: Context): Boolean {
        val button = Intent(Intent.ACTION_MEDIA_BUTTON).setPackage(PACKAGE)
        val receiver = context.packageManager.queryBroadcastReceivers(button, 0).firstOrNull()?.activityInfo ?: return false
        val now = SystemClock.uptimeMillis()
        for (action in listOf(KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP)) {
            context.sendBroadcast(Intent(button).setClassName(receiver.packageName, receiver.name)
                .putExtra(Intent.EXTRA_KEY_EVENT, KeyEvent(now, now, action, KeyEvent.KEYCODE_MEDIA_PLAY, 0)))
        }
        return true
    }

    /** The icon the iPhone shows on CarPlay's home screen, as an opaque square: the iPhone rounds it. */
    fun icon(size: Int): ByteArray {
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        val paint = Paint(Paint.ANTI_ALIAS_FLAG)
        val s = size / 100f
        canvas.drawColor(Color.rgb(18, 18, 18))
        paint.color = Color.rgb(30, 215, 96)
        canvas.drawCircle(50 * s, 50 * s, 34 * s, paint)
        paint.color = Color.rgb(18, 18, 18)
        paint.style = Paint.Style.STROKE
        paint.strokeCap = Paint.Cap.ROUND
        for ((width, y, reach, bend) in listOf(floatArrayOf(6.4f, 41f, 20f, 9f), floatArrayOf(5.2f, 52.5f, 17f, 8f), floatArrayOf(4.2f, 63f, 14f, 6.5f))) {
            paint.strokeWidth = width * s
            canvas.drawPath(android.graphics.Path().apply {
                moveTo((50 - reach) * s, (y - bend * 0.25f) * s)
                quadTo((50 + reach * 0.1f) * s, (y - bend) * s, (50 + reach) * s, (y + bend * 0.55f) * s)
            }, paint)
        }
        return ByteArrayOutputStream().use {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)
            bitmap.recycle()
            it.toByteArray()
        }
    }
}
