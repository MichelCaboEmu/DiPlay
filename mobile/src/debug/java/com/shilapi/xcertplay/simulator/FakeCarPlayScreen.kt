// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.simulator

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import java.io.ByteArrayOutputStream
import java.text.DateFormat
import java.util.Date

/**
 * What the simulated iPhone shows: a home screen laid out like CarPlay's, with drawings of its own instead of
 * Apple's artwork, and a few working apps. The car icon and its name are the ones DiPlay sent in /info.
 * The event thread and the drawing thread both use it, so every entry point holds the lock.
 */
class FakeCarPlayScreen(info: Map<*, *>, display: Map<*, *>, private val phone: Phone) {
    interface Phone {
        fun requestCarScreen()
        fun playing(song: Song, playing: Boolean, elapsedMillis: Long, newSong: Boolean)
    }

    class Song(val title: String, val artist: String, val album: String, val durationMillis: Long, val artworkId: Int, val color: Int) {
        fun artworkPng(): ByteArray = ByteArrayOutputStream().use { out ->
            val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
            drawCover(Canvas(bitmap), RectF(0f, 0f, 300f, 300f), this)
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out)
            bitmap.recycle()
            out.toByteArray()
        }
    }

    private enum class Page { HOME, MUSIC, MAPS, PHONE, MESSAGES, INFO }
    private class App(val name: String, val glyph: String, val color: Int, val page: Page?)
    private class Button(val area: RectF, val action: () -> Unit)

    val width = (display["widthPixels"] as Number).toInt()
    val height = (display["heightPixels"] as Number).toInt()
    private val areas = (display["viewAreas"] as? List<*>).orEmpty().map { area ->
        val map = area as Map<*, *>
        fun n(key: String) = (map[key] as Number).toFloat()
        RectF(n("originXPixels"), n("originYPixels"), n("originXPixels") + n("widthPixels"), n("originYPixels") + n("heightPixels"))
    }.ifEmpty { listOf(RectF(0f, 0f, width.toFloat(), height.toFloat())) }
    private var area = areas[((display["initialViewArea"] as? Number)?.toInt() ?: 0).coerceIn(areas.indices)]
    private val rightHandDrive = info["rightHandDrive"] == true
    private val carName = (info["oemIconLabel"] as? String).orEmpty()
    private val carIcon: Bitmap? = ((info["oemIcons"] as? List<*>)?.firstOrNull() as? Map<*, *>)
        ?.let { it["imageData"] as? ByteArray }?.let { BitmapFactory.decodeByteArray(it, 0, it.size) }
    private val facts = listOf("Écran" to "$width × $height, ${display["maxFPS"]} i/s",
        "Taille physique" to "${display["widthPhysical"]} × ${display["heightPhysical"]} mm",
        "Autoradio" to "${info["manufacturer"]} ${info["model"]}", "Icône de la voiture" to carName.ifEmpty { "aucune" })

    private var page = Page.HOME
    private var night = true
    private var songIndex = 0
    private var playing = false
    private var elapsedAtStart = 0L
    private var startedAt = 0L
    private var ringing = false
    private var callSince = 0L
    private var siriUntil = 0L
    private var pressed: Button? = null
    private var finger: Pair<Float, Float>? = null
    private var lastTouchAt = 0L
    private var changed = true
    private var buttons = ArrayList<Button>()
    private val recent = ArrayList(listOf(Page.MAPS, Page.MUSIC, Page.PHONE))
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val text = Paint(Paint.ANTI_ALIAS_FLAG)

    // --- Input ----------------------------------------------------------------------------------------------

    @Synchronized fun touch(down: Boolean, x: Int, y: Int) {
        val at = x.toFloat() to y.toFloat()
        val hit = buttons.lastOrNull { it.area.contains(at.first, at.second) }
        lastTouchAt = SystemClock.uptimeMillis()
        if (down) {
            if (finger == null) pressed = hit
            finger = at
        } else if (finger != null) {
            // The release report carries no position, so the last one counts.
            val last = finger!!
            val button = pressed
            finger = null
            pressed = null
            if (button != null && button.area.contains(last.first, last.second)) button.action()
        }
        changed = true
    }

    @Synchronized fun home() { page = Page.HOME; changed = true }
    @Synchronized fun night(on: Boolean) { night = on; changed = true }
    @Synchronized fun siri() { siriUntil = SystemClock.uptimeMillis() + 3_000; changed = true }
    @Synchronized fun viewArea(index: Int) { areas.getOrNull(index)?.let { area = it }; changed = true }
    @Synchronized fun incomingCall() { ringing = true; callSince = 0; changed = true }

    /** [on] null toggles. */
    @Synchronized fun play(on: Boolean?) {
        val next = on ?: !playing
        if (next == playing) return
        elapsedAtStart = elapsed()
        startedAt = SystemClock.uptimeMillis()
        playing = next
        phone.playing(SONGS[songIndex], playing, elapsedAtStart, false)
        changed = true
    }

    @Synchronized fun skip(by: Int) {
        songIndex = (songIndex + by + SONGS.size) % SONGS.size
        elapsedAtStart = 0
        startedAt = SystemClock.uptimeMillis()
        songChanged()
        changed = true
    }

    @Synchronized fun songChanged() = phone.playing(SONGS[songIndex], playing, elapsedAtStart, true)

    @Synchronized fun needsFrame(): Boolean {
        if (playing && elapsed() >= SONGS[songIndex].durationMillis) skip(1)
        return changed || page == Page.MAPS || SystemClock.uptimeMillis() < siriUntil + 300
    }

    private fun elapsed() = elapsedAtStart + if (playing) SystemClock.uptimeMillis() - startedAt else 0

    private fun open(target: Page) {
        page = target
        if (target != Page.INFO && target != Page.HOME) { recent.remove(target); recent.add(0, target); if (recent.size > 3) recent.removeAt(3) }
    }

    // --- Drawing --------------------------------------------------------------------------------------------

    private val ink get() = if (night) Color.WHITE else Color.BLACK
    private val soft get() = if (night) 0xffa0a0a8.toInt() else 0xff606068.toInt()
    private val panel get() = if (night) 0xff2a2a30.toInt() else 0xffffffff.toInt()

    @Synchronized fun draw(canvas: Canvas) {
        changed = false
        buttons = ArrayList()
        canvas.drawColor(Color.BLACK)
        val a = area
        paint.shader = LinearGradient(a.left, a.top, a.right, a.bottom,
            if (night) 0xff1b2340.toInt() else 0xffcfe0f5.toInt(), if (night) 0xff0a0b12.toInt() else 0xfff4e9f1.toInt(), Shader.TileMode.CLAMP)
        canvas.drawRect(a, paint)
        paint.shader = null
        val wide = a.width() >= a.height()
        // As in Apple's CarPlay Developer Guide: the dock ends 49 points from the edge and floats 4 points inside it.
        val point = if (minOf(canvas.width, canvas.height) >= 700) 3f else 2f
        val dock = 49 * point
        val dockArea = when {
            !wide -> RectF(a.left, a.bottom - dock, a.right, a.bottom)
            rightHandDrive -> RectF(a.right - dock, a.top, a.right, a.bottom)
            else -> RectF(a.left, a.top, a.left + dock, a.bottom)
        }
        val body = when {
            !wide -> RectF(a.left, a.top, a.right, dockArea.top)
            rightHandDrive -> RectF(a.left, a.top, dockArea.left, a.bottom)
            else -> RectF(dockArea.right, a.top, a.right, a.bottom)
        }
        val u = minOf(body.width() / 8f, body.height() / 5f)
        when (page) {
            Page.HOME -> drawHome(canvas, body)
            Page.MUSIC -> drawMusic(canvas, body, u)
            Page.MAPS -> drawMaps(canvas, body, u)
            Page.PHONE -> drawPhone(canvas, body, u)
            Page.MESSAGES -> drawRows(canvas, body, u, "Messages", listOf("Camille" to "On se retrouve à 18 h ?", "Garage" to "Votre voiture est prête.", "Alex" to "Bien arrivé !"))
            Page.INFO -> drawRows(canvas, body, u, "iPhone simulé", facts)
        }
        drawDock(canvas, RectF(dockArea).apply { inset(4 * point, 4 * point); if (!wide) top = dockArea.top else if (rightHandDrive) left = dockArea.left else right = dockArea.right }, wide)
        if (ringing || callSince > 0) drawCall(canvas, body, u)
        if (SystemClock.uptimeMillis() < siriUntil) {
            for (i in 0..2) circle(canvas, body.centerX() + (i - 1) * u * 0.5f, body.bottom - u * 0.7f,
                u * (0.3f + 0.08f * Math.sin(SystemClock.uptimeMillis() / 150.0 + i).toFloat()), listOf(0xff4aa8ff, 0xffb05cff, 0xffff5c9a)[i].toInt())
        }
        finger?.let { circle(canvas, it.first, it.second, u * 0.25f, 0x66ffffff) }
    }

    private fun drawDock(canvas: Canvas, d: RectF, wide: Boolean) {
        round(canvas, d, minOf(d.width(), d.height()) / 2, if (night) 0xcc26262c.toInt() else 0xccf2f2f6.toInt())
        val cell = if (wide) d.height() / 5.4f else d.width() / 5.4f
        val icon = minOf(cell, minOf(d.width(), d.height())) * 0.68f
        fun center(n: Float) = if (wide) d.centerX() to d.top + cell * n else d.left + cell * n to d.centerY()
        val (cx, cy) = center(0.6f)
        label(canvas, DateFormat.getTimeInstance(DateFormat.SHORT).format(Date()), cx, cy, icon * 0.36f, ink, bold = true)
        label(canvas, "5G  ▮▮▮", cx, cy + icon * 0.4f, icon * 0.2f, soft)
        recent.forEachIndexed { i, target ->
            val (x, y) = center(1.6f + i)
            val app = APPS.first { it.page == target }
            appIcon(canvas, x, y, icon, app)
            press(RectF(x - icon / 2, y - icon / 2, x + icon / 2, y + icon / 2)) { open(target) }
        }
        val (x, y) = center(4.75f)
        val r = icon * 0.4f
        val s = r * 0.42f
        val spot = RectF(x - r, y - r, x + r, y + r)
        round(canvas, spot, r * 0.5f, if (page == Page.HOME) 0x55888890 else 0x33888890)
        for (dx in listOf(-1, 1)) for (dy in listOf(-1, 1)) RectF(x + dx * r * 0.42f - s, y + dy * r * 0.42f - s, x + dx * r * 0.42f + s, y + dy * r * 0.42f + s)
            .apply { inset(s * 0.25f, s * 0.25f) }.let { round(canvas, it, s * 0.3f, ink) }
        press(spot) { page = Page.HOME }
    }

    private fun drawHome(canvas: Canvas, b: RectF) {
        val columns = if (b.width() >= b.height()) 4 else 3
        val rows = Math.ceil((APPS.size + if (carIcon != null) 1 else 0) / columns.toDouble()).toInt()
        val cellWidth = b.width() * 0.94f / columns
        val cellHeight = b.height() * 0.94f / rows
        val icon = minOf(cellWidth, cellHeight) * 0.58f
        for (i in 0..APPS.size) {
            val x = b.left + b.width() * 0.03f + cellWidth * (i % columns + 0.5f)
            val y = b.top + b.height() * 0.03f + cellHeight * (i / columns + 0.43f)
            val spot = RectF(x - icon / 2, y - icon / 2, x + icon / 2, y + icon / 2)
            if (i < APPS.size) {
                val app = APPS[i]
                appIcon(canvas, x, y, icon, app)
                label(canvas, app.name, x, y + icon * 0.72f, icon * 0.19f, ink)
                press(spot) { app.page?.let(::open) }
            } else if (carIcon != null) {
                canvas.save()
                canvas.clipPath(Path().apply { addRoundRect(spot, icon * 0.23f, icon * 0.23f, Path.Direction.CW) })
                canvas.drawBitmap(carIcon, null, spot, paint)
                canvas.restore()
                shade(canvas, spot, icon * 0.23f)
                label(canvas, carName, x, y + icon * 0.72f, icon * 0.19f, ink, maxWidth = cellWidth * 0.95f)
                press(spot) { phone.requestCarScreen() }
            }
        }
    }

    private fun drawMusic(canvas: Canvas, b: RectF, u: Float) {
        val song = SONGS[songIndex]
        val cover = RectF(b.left + u * 0.6f, b.top + u * 0.7f, b.left + u * 3f, b.top + u * 3.1f)
        drawCover(canvas, cover, song)
        val left = cover.right + u * 0.4f
        label(canvas, song.title, left, b.top + u * 1.4f, u * 0.42f, ink, bold = true, align = Paint.Align.LEFT, maxWidth = b.right - left - u * 0.3f)
        label(canvas, song.artist, left, b.top + u * 1.95f, u * 0.3f, soft, align = Paint.Align.LEFT)
        label(canvas, song.album, left, b.top + u * 2.4f, u * 0.26f, soft, align = Paint.Align.LEFT)
        val bar = RectF(b.left + u * 0.6f, b.top + u * 3.45f, b.right - u * 0.6f, b.top + u * 3.53f)
        round(canvas, bar, u * 0.04f, 0x55888890)
        val part = (elapsed().toFloat() / song.durationMillis).coerceIn(0f, 1f)
        round(canvas, RectF(bar.left, bar.top, bar.left + bar.width() * part, bar.bottom), u * 0.04f, ink)
        label(canvas, clock(elapsed()), bar.left + u * 0.2f, bar.bottom + u * 0.3f, u * 0.2f, soft)
        label(canvas, "-" + clock(song.durationMillis - elapsed()), bar.right - u * 0.2f, bar.bottom + u * 0.3f, u * 0.2f, soft)
        val y = b.top + u * 4.3f
        val x = b.centerX()
        for (side in listOf(-1, 1)) {
            val cx = x + side * u * 1.6f
            triangle(canvas, cx - side * u * 0.12f, y, u * 0.22f, side)
            triangle(canvas, cx + side * u * 0.16f, y, u * 0.22f, side)
            press(square(cx, y, u * 0.55f)) { skip(side) }
        }
        if (playing) for (side in listOf(-1, 1)) rect(canvas, RectF(x + side * u * 0.15f - u * 0.08f, y - u * 0.28f, x + side * u * 0.15f + u * 0.08f, y + u * 0.28f), ink)
        else triangle(canvas, x + u * 0.05f, y, u * 0.34f, 1)
        press(square(x, y, u * 0.6f)) { play(null) }
    }

    /** A made-up map that scrolls, so motion and frame rate can be judged. */
    private fun drawMaps(canvas: Canvas, b: RectF, u: Float) {
        canvas.save()
        canvas.clipRect(b)
        rect(canvas, b, if (night) 0xff20242c.toInt() else 0xffe9e6dc.toInt())
        val shift = (SystemClock.uptimeMillis() / 25f) % (u * 2)
        val road = if (night) 0xff3b4250.toInt() else Color.WHITE
        var y = b.top - u * 2 + shift
        while (y < b.bottom + u) { rect(canvas, RectF(b.left, y, b.right, y + u * 0.22f), road); y += u * 2 }
        var x = b.left + u * 0.8f
        while (x < b.right) { rect(canvas, RectF(x, b.top, x + u * 0.22f, b.bottom), road); x += u * 2.4f }
        rect(canvas, RectF(b.centerX() - u * 0.2f, b.top, b.centerX() + u * 0.2f, b.bottom), 0xff2f8bff.toInt())
        canvas.drawPath(Path().apply {
            moveTo(b.centerX(), b.bottom - u * 1.9f); lineTo(b.centerX() + u * 0.35f, b.bottom - u); lineTo(b.centerX(), b.bottom - u * 1.2f)
            lineTo(b.centerX() - u * 0.35f, b.bottom - u); close()
        }, paint.apply { color = Color.WHITE })
        canvas.restore()
        val card = RectF(b.left + u * 0.25f, b.top + u * 0.25f, b.left + u * 3f, b.top + u * 1.5f)
        round(canvas, card, u * 0.2f, 0xee1f6f43.toInt())
        label(canvas, "↑  300 m", card.centerX(), card.top + u * 0.5f, u * 0.4f, Color.WHITE, bold = true)
        label(canvas, "Trajet fictif", card.centerX(), card.top + u * 0.98f, u * 0.25f, Color.WHITE)
    }

    private fun drawPhone(canvas: Canvas, b: RectF, u: Float) {
        drawRows(canvas, b, u, "Téléphone", listOf("Camille" to "mobile", "Garage" to "travail", "Alex" to "mobile")) {
            callSince = SystemClock.uptimeMillis()
        }
        val test = RectF(b.right - u * 3.3f, b.top + u * 0.25f, b.right - u * 0.4f, b.top + u * 0.8f)
        round(canvas, test, u * 0.27f, 0xff34a853.toInt())
        label(canvas, "Simuler un appel", test.centerX(), test.centerY() + u * 0.08f, u * 0.24f, Color.WHITE)
        press(test) { incomingCall() }
    }

    private fun drawRows(canvas: Canvas, b: RectF, u: Float, title: String, rows: List<Pair<String, String>>, tap: (() -> Unit)? = null) {
        label(canvas, title, b.left + u * 0.4f, b.top + u * 0.65f, u * 0.4f, ink, bold = true, align = Paint.Align.LEFT)
        rows.forEachIndexed { i, (name, detail) ->
            val row = RectF(b.left + u * 0.3f, b.top + u * (1f + i * 0.95f), b.right - u * 0.3f, b.top + u * (1.85f + i * 0.95f))
            round(canvas, row, u * 0.15f, panel)
            label(canvas, name, row.left + u * 0.25f, row.top + u * 0.38f, u * 0.28f, ink, bold = true, align = Paint.Align.LEFT)
            label(canvas, detail, row.left + u * 0.25f, row.top + u * 0.7f, u * 0.22f, soft, align = Paint.Align.LEFT, maxWidth = row.width() - u * 0.5f)
            if (tap != null) press(row, tap)
        }
    }

    private fun drawCall(canvas: Canvas, b: RectF, u: Float) {
        val card = RectF(b.centerX() - u * 2.4f, b.centerY() - u * 1.4f, b.centerX() + u * 2.4f, b.centerY() + u * 1.4f)
        press(b) {} // nothing behind the card reacts
        round(canvas, card, u * 0.3f, 0xf01c1c22.toInt())
        label(canvas, "Camille", card.centerX(), card.top + u * 0.7f, u * 0.42f, Color.WHITE, bold = true)
        label(canvas, if (ringing) "Appel entrant" else clock(SystemClock.uptimeMillis() - callSince), card.centerX(), card.top + u * 1.15f, u * 0.25f, 0xffb0b0b8.toInt())
        val choices = if (ringing) listOf(-1 to 0xffe5393b.toInt(), 1 to 0xff34a853.toInt()) else listOf(0 to 0xffe5393b.toInt())
        for ((side, color) in choices) {
            val x = card.centerX() + side * u * 1.1f
            val y = card.bottom - u * 0.65f
            circle(canvas, x, y, u * 0.42f, color)
            label(canvas, if (side == 1) "✓" else "✕", x, y + u * 0.14f, u * 0.38f, Color.WHITE)
            press(square(x, y, u * 0.45f)) { ringing = false; callSince = if (side == 1) SystemClock.uptimeMillis() else 0 }
        }
    }

    private fun press(spot: RectF, action: () -> Unit) { buttons.add(Button(spot, action)) }
    private fun square(x: Float, y: Float, r: Float) = RectF(x - r, y - r, x + r, y + r)

    private fun shade(canvas: Canvas, spot: RectF, radius: Float) {
        if (pressed?.area == spot) round(canvas, spot, radius, 0x66000000)
    }

    private fun appIcon(canvas: Canvas, x: Float, y: Float, size: Float, app: App) {
        val spot = RectF(x - size / 2, y - size / 2, x + size / 2, y + size / 2)
        round(canvas, spot, size * 0.23f, app.color)
        label(canvas, app.glyph + "\uFE0E", x, y + size * 0.2f, size * 0.55f, Color.WHITE)
        shade(canvas, spot, size * 0.23f)
    }

    private fun rect(canvas: Canvas, r: RectF, color: Int) { paint.color = color; canvas.drawRect(r, paint) }
    private fun round(canvas: Canvas, r: RectF, radius: Float, color: Int) { paint.color = color; canvas.drawRoundRect(r, radius, radius, paint) }
    private fun circle(canvas: Canvas, x: Float, y: Float, r: Float, color: Int) { paint.color = color; canvas.drawCircle(x, y, r, paint) }
    private fun triangle(canvas: Canvas, x: Float, y: Float, r: Float, side: Int) {
        paint.color = ink
        canvas.drawPath(Path().apply { moveTo(x - side * r * 0.7f, y - r); lineTo(x + side * r * 0.8f, y); lineTo(x - side * r * 0.7f, y + r); close() }, paint)
    }

    private fun label(canvas: Canvas, value: String, x: Float, y: Float, size: Float, color: Int, bold: Boolean = false,
        align: Paint.Align = Paint.Align.CENTER, maxWidth: Float = Float.MAX_VALUE) {
        text.color = color
        text.textSize = size
        text.textAlign = align
        text.typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        val fits = text.breakText(value, true, maxWidth, null)
        canvas.drawText(if (fits < value.length) value.take(maxOf(0, fits - 1)) + "…" else value, x, y, text)
    }

    private fun clock(millis: Long) = "%d:%02d".format(millis / 60_000, millis / 1000 % 60)

    private companion object {
        val APPS = listOf(
            App("Téléphone", "☎", 0xff34c759.toInt(), Page.PHONE), App("Musique", "♫", 0xfffa3b55.toInt(), Page.MUSIC),
            App("Plans", "➤", 0xff2f8bff.toInt(), Page.MAPS), App("Messages", "✉", 0xff30b94d.toInt(), Page.MESSAGES),
            App("Infos écran", "⚙", 0xff7b7b84.toInt(), Page.INFO),
        )
        val SONGS = listOf(
            Song("Route de nuit", "iPhone simulé", "Essais DiPlay", 95_000, 0, 0xff5b3fd6.toInt()),
            Song("Un titre volontairement très long pour vérifier le défilement", "Artiste fictif", "Essais DiPlay", 80_000, 1, 0xffd6603f.toInt()),
            Song("Périphérique", "Groupe imaginaire", "Bouchons", 70_000, 2, 0xff2c9c82.toInt()),
        )

        fun drawCover(canvas: Canvas, r: RectF, song: Song) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG)
            p.color = song.color
            canvas.drawRect(r, p)
            p.color = 0x44ffffff
            canvas.drawCircle(r.left + r.width() * 0.7f, r.top + r.height() * 0.3f, r.width() * 0.45f, p)
            p.color = Color.WHITE
            p.textAlign = Paint.Align.CENTER
            p.textSize = r.width() * 0.4f
            canvas.drawText("♫", r.centerX(), r.centerY() + r.width() * 0.14f, p)
        }
    }
}
