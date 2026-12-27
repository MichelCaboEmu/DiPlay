// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.simulator

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.net.Uri
import android.os.SystemClock
import com.shilapi.xcertplay.spotify.SpotifyTransport
import com.shilapi.xcertplay.spotify.SpotifyTransport.Response
import org.json.JSONArray
import org.json.JSONObject

/** Answers DiPlay's Spotify requests with an invented library, so its screen can be tried without an account. */
object FakeSpotify : SpotifyTransport {
    private val albums = listOf("Bitume" to "Les Phares", "Marées hautes" to "Anna Sorel", "Nuit blanche" to "Kowalski", "Plein sud" to "Duo Solano")
    private val playlists = listOf("Sur la route", "Concentration", "Dimanche matin", "Années 80 imaginaires")
    private var songs = songsOf(0)
    private var at = 0
    private var playing = false
    private var shuffle = false
    private var repeat = "off"
    private var elapsed = 0L
    private var since = 0L
    private var device = "iPhone simulé"

    private fun position() = elapsed + if (playing) SystemClock.elapsedRealtime() - since else 0
    private fun move(millis: Long) { elapsed = millis; since = SystemClock.elapsedRealtime() }

    private fun songsOf(list: Int) = (0 until 60).map { song(list, it) }
    private fun song(list: Int, index: Int): JSONObject = (list + index).mod(albums.size).let { album ->
        JSONObject().put("type", "track").put("id", "t$list-$index").put("uri", "spotify:track:t$list-$index")
            .put("name", "${listOf("Départ", "Rocade", "Virage", "Horizon", "Feu vert").get(index % 5)} ${index + 1}")
            .put("duration_ms", 150_000 + index * 4_000).put("artists", artists(album)).put("album", album(album))
    }
    private fun artists(album: Int) = JSONArray().put(JSONObject().put("type", "artist").put("id", "r$album")
        .put("uri", "spotify:artist:r$album").put("name", albums[album].second))
    private fun album(index: Int): JSONObject = JSONObject().put("type", "album").put("id", "a$index").put("uri", "spotify:album:a$index")
        .put("name", albums[index].first).put("artists", artists(index)).put("images", images(index))
    private fun playlist(index: Int) = JSONObject().put("type", "playlist").put("id", "p$index").put("uri", "spotify:playlist:p$index")
        .put("name", playlists[index]).put("owner", JSONObject().put("display_name", "Compte simulé")).put("images", images(index + 4))
    private fun images(index: Int) = JSONArray().put(JSONObject().put("url", "fake:$index"))
    private fun list(rows: List<Any>, next: Boolean = false) =
        JSONObject().put("items", JSONArray(rows)).put("next", if (next) "more" else JSONObject.NULL)

    @Synchronized
    override fun request(method: String, url: String, headers: Map<String, String>, body: String?): Response {
        SystemClock.sleep(120)
        val uri = Uri.parse(url)
        val path = uri.path.orEmpty().removePrefix("/v1")
        val offset = uri.getQueryParameter("offset")?.toInt() ?: 0
        fun part(all: List<JSONObject>, wrap: String) =
            list(all.drop(offset).take(50).map { JSONObject().put(wrap, it) }, offset + 50 < all.size)
        val answer: JSONObject? = when {
            method == "GET" && path == "/me/player" -> state()
            path == "/me/player/recently-played" -> part(songsOf(1).take(20), "track")
            path == "/me/player/devices" -> JSONObject().put("devices", JSONArray(listOf("iPhone simulé" to "Smartphone", "Autoradio" to "Tablet").map { (name, type) ->
                JSONObject().put("id", name).put("name", name).put("type", type).put("is_active", name == device) }))
            path == "/me/playlists" -> list(playlists.indices.map(::playlist))
            path == "/me/albums" -> list(albums.indices.map { JSONObject().put("album", album(it)) })
            path == "/me/tracks" -> part(songsOf(2), "track")
            path.startsWith("/playlists/") -> part(songsOf(path[12].digitToInt()), "item")
            path.startsWith("/albums/") -> list(songsOf(path[9].digitToInt()).take(12))
            path.startsWith("/artists/") -> list(listOf(album(path[10].digitToInt())))
            path == "/search" -> JSONObject().put("tracks", list(songsOf(3).take(5))).put("artists", list(listOf(artists(0).getJSONObject(0))))
                .put("albums", list(listOf(album(1)))).put("playlists", list(listOf(JSONObject.NULL, playlist(0))))
            path == "/me/player" -> { device = JSONObject(body!!).getJSONArray("device_ids").getString(0); null }
            else -> { control(path.substringAfterLast('/'), uri, body?.let(::JSONObject)); null }
        }
        return if (answer == null) Response(204, "") else Response(200, answer.toString())
    }

    private fun control(name: String, uri: Uri, body: JSONObject?) {
        when (name) {
            "play" -> {
                if (body != null) start(body)
                since = SystemClock.elapsedRealtime()
                playing = true
            }
            "pause" -> { elapsed = position(); playing = false }
            "next" -> { at = (at + 1) % songs.size; move(0) }
            "previous" -> { at = (at - 1).mod(songs.size); move(0) }
            "seek" -> move(uri.getQueryParameter("position_ms")!!.toLong())
            "shuffle" -> shuffle = uri.getQueryParameter("state") == "true"
            "repeat" -> repeat = uri.getQueryParameter("state")!!
        }
        // The simulated iPhone makes the sound.
        if (name == "play" || name == "pause") Simulator.phone?.screen?.play(playing)
        if (name == "next") Simulator.phone?.screen?.skip(1)
        if (name == "previous") Simulator.phone?.screen?.skip(-1)
    }

    private fun start(body: JSONObject) {
        val context = body.optString("context_uri")
        val wanted = body.optJSONObject("offset")?.optString("uri") ?: body.optJSONArray("uris")?.getString(0)
        val source = wanted?.substringAfter(":t")?.substringBefore('-') ?: context.takeLast(1)
        songs = songsOf(source.takeLast(1).toIntOrNull() ?: 0)
        at = songs.indexOfFirst { it.getString("uri") == wanted }.coerceAtLeast(0)
        move(0)
    }

    private fun state(): JSONObject {
        if (position() >= songs[at].getLong("duration_ms")) { at = (at + 1) % songs.size; move(0) }
        return JSONObject().put("is_playing", playing).put("progress_ms", position()).put("item", songs[at])
            .put("shuffle_state", shuffle).put("repeat_state", repeat).put("device", JSONObject().put("name", device))
    }

    fun cover(address: String): Bitmap {
        val index = address.substringAfter(':').toInt()
        val bitmap = Bitmap.createBitmap(300, 300, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        canvas.drawColor(Color.HSVToColor(floatArrayOf(index * 47f % 360, 0.65f, 0.75f)))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0x55FFFFFF }
        canvas.drawCircle(60f + index * 30, 200f, 120f, paint)
        canvas.drawRect(150f, 0f, 170f + index * 8, 300f, paint)
        return bitmap
    }
}
