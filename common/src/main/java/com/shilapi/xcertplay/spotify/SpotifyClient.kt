// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.net.Uri
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

enum class SpotifyKind { TRACK, EPISODE, PLAYLIST, ALBUM, ARTIST, LIKED }

data class SpotifyItem(
    val kind: SpotifyKind,
    val id: String,
    val uri: String,
    val title: String,
    val subtitle: String,
    val image: String?,
)

/** Part of a list; [next] is the offset of the part after it, or null at the end. */
data class SpotifyPage(val items: List<SpotifyItem>, val next: Int?)

data class SpotifyPlayer(
    val item: SpotifyItem?,
    val album: String,
    val playing: Boolean,
    val progressMillis: Long,
    val durationMillis: Long,
    val shuffle: Boolean,
    val repeat: String,
    val device: String?,
)

data class SpotifyDevice(val id: String, val name: String, val type: String, val active: Boolean)

class SpotifyException(val reason: Reason) : IOException(reason.name) {
    enum class Reason { SIGNED_OUT, NO_DEVICE, PREMIUM, BUSY, FAILED }
}

/** The parts of Spotify's Web API the CarPlay screen uses. Every call blocks. The chosen Spotify player makes the sound. */
class SpotifyClient(private val token: (Boolean) -> String?) {
    /** The name of the player the driver chose; Spotify may give it a new id each time. */
    var preferredDevice: String? = null


    fun player(): SpotifyPlayer? {
        val json = call("GET", "/me/player?additional_types=track,episode") ?: return null
        val item = json.optJSONObject("item")
        return SpotifyPlayer(
            item = item?.let { parse(it) },
            album = item?.optJSONObject("album")?.text("name").orEmpty(),
            playing = json.optBoolean("is_playing"),
            progressMillis = json.optLong("progress_ms"),
            durationMillis = item?.optLong("duration_ms") ?: 0,
            shuffle = json.optBoolean("shuffle_state"),
            repeat = json.optString("repeat_state", "off"),
            device = json.optJSONObject("device")?.text("name"),
        )
    }

    /** The last songs, each once. */
    fun recent(): SpotifyPage = SpotifyPage(
        rows(call("GET", "/me/player/recently-played?limit=50"), "track").distinctBy { it.uri }, null)

    fun playlists(offset: Int = 0) = page("/me/playlists", offset)
    fun albums(offset: Int = 0) = page("/me/albums", offset, "album")

    fun contents(of: SpotifyItem, offset: Int = 0): SpotifyPage = when (of.kind) {
        SpotifyKind.PLAYLIST -> page("/playlists/${of.id}/items", offset, "item", "track")
        SpotifyKind.ALBUM -> page("/albums/${of.id}/tracks", offset).let { page ->
            page.copy(items = page.items.map { it.copy(image = of.image) })
        }
        SpotifyKind.ARTIST -> page("/artists/${of.id}/albums", offset, limit = 10)
        SpotifyKind.LIKED -> page("/me/tracks", offset, "track")
        else -> SpotifyPage(emptyList(), null)
    }

    fun search(words: String): List<SpotifyItem> {
        val json = call("GET", "/search?type=track,artist,album,playlist&limit=5&q=${Uri.encode(words)}") ?: return emptyList()
        return listOf("tracks", "artists", "albums", "playlists").flatMap { rows(json.optJSONObject(it)) }
    }

    /** Plays [item]: a song inside [parent] so the rest of the list follows, or a whole album, playlist or artist. */
    fun play(item: SpotifyItem, parent: SpotifyItem? = null, visible: List<SpotifyItem> = emptyList()) {
        val song = item.kind == SpotifyKind.TRACK || item.kind == SpotifyKind.EPISODE
        val body = when {
            !song -> JSONObject().put("context_uri", item.uri)
            parent != null && parent.kind != SpotifyKind.LIKED && parent.kind != SpotifyKind.ARTIST ->
                JSONObject().put("context_uri", parent.uri).put("offset", JSONObject().put("uri", item.uri))
            else -> {
                // No list Spotify can play by itself (liked songs, recent songs, a search): send the songs.
                val songs = visible.filter { it.kind == item.kind }.map { it.uri }.ifEmpty { listOf(item.uri) }
                val start = songs.indexOf(item.uri).coerceAtLeast(0)
                JSONObject().put("uris", JSONArray(songs.drop(start).take(100)))
            }
        }
        control("PUT", "/me/player/play", body)
    }

    /** Every player Spotify sees now: the iPhone, the head unit's own Spotify app, a speaker. */
    fun devices(): List<SpotifyDevice> = call("GET", "/me/player/devices")?.optJSONArray("devices").objects()
        .filter { !it.optBoolean("is_restricted") }
        .mapNotNull { SpotifyDevice(it.text("id") ?: return@mapNotNull null, it.text("name").orEmpty(), it.optString("type"), it.optBoolean("is_active")) }

    /** Moves the music to [device]; it keeps playing or stays paused. */
    fun use(device: SpotifyDevice) {
        preferredDevice = device.name
        call("PUT", "/me/player", JSONObject().put("device_ids", JSONArray().put(device.id)))
    }

    fun resume() = control("PUT", "/me/player/play")
    fun pause() = control("PUT", "/me/player/pause")
    fun next() = control("POST", "/me/player/next")
    fun previous() = control("POST", "/me/player/previous")
    fun seek(millis: Long) = control("PUT", "/me/player/seek?position_ms=$millis")
    fun shuffle(on: Boolean) = control("PUT", "/me/player/shuffle?state=$on")
    fun repeat(state: String) = control("PUT", "/me/player/repeat?state=$state")

    /** Without an active player Spotify refuses commands, so a player is named and the command sent again. */
    private fun control(method: String, path: String, body: JSONObject? = null) {
        try {
            call(method, path, body)
        } catch (error: SpotifyException) {
            if (error.reason != SpotifyException.Reason.NO_DEVICE) throw error
            val device = device() ?: throw error
            call(method, path + (if ('?' in path) "&" else "?") + "device_id=" + Uri.encode(device), body)
        }
    }

    private fun device(): String? {
        val devices = devices()
        // Never a speaker the driver did not choose: starting one at home from the car would be worse than an error.
        return (devices.firstOrNull { it.active } ?: devices.firstOrNull { it.name == preferredDevice }
            ?: devices.firstOrNull { it.type.lowercase() in setOf("smartphone", "tablet", "automobile") })?.id
    }

    private fun page(path: String, offset: Int, vararg inside: String, limit: Int = 50): SpotifyPage {
        val json = call("GET", "$path?limit=$limit&offset=$offset")
        val size = json?.optJSONArray("items")?.length() ?: 0
        val more = json != null && size > 0 && json.text("next") != null
        return SpotifyPage(rows(json, *inside), if (more) offset + size else null)
    }

    private fun rows(json: JSONObject?, vararg inside: String): List<SpotifyItem> =
        json?.optJSONArray("items").objects().mapNotNull { row ->
            parse(inside.firstNotNullOfOrNull { row.optJSONObject(it) } ?: row)
        }

    private fun parse(json: JSONObject): SpotifyItem? {
        val kind = when (json.optString("type")) {
            "track" -> SpotifyKind.TRACK
            "episode" -> SpotifyKind.EPISODE
            "playlist" -> SpotifyKind.PLAYLIST
            "album" -> SpotifyKind.ALBUM
            "artist" -> SpotifyKind.ARTIST
            else -> return null
        }
        val uri = json.text("uri") ?: return null
        val artists = json.optJSONArray("artists").objects().mapNotNull { it.text("name") }.joinToString(", ")
        val images = sequenceOf(json, json.optJSONObject("album"), json.optJSONObject("show"))
            .mapNotNull { it?.optJSONArray("images") }.firstOrNull().objects()
        return SpotifyItem(
            kind = kind,
            id = json.text("id") ?: uri.substringAfterLast(':'),
            uri = uri,
            title = json.text("name").orEmpty(),
            subtitle = when (kind) {
                SpotifyKind.PLAYLIST -> json.optJSONObject("owner")?.text("display_name").orEmpty()
                SpotifyKind.EPISODE -> json.optJSONObject("show")?.text("name").orEmpty()
                else -> artists
            },
            // Largest first; the middle one is enough for a car screen.
            image = (images.getOrNull(1) ?: images.firstOrNull())?.text("url"),
        )
    }

    private fun call(method: String, path: String, body: JSONObject? = null): JSONObject? {
        var renew = false
        while (true) {
            val access = token(renew) ?: throw SpotifyException(SpotifyException.Reason.SIGNED_OUT)
            val answer = SpotifyTransport.current.request(method, "https://api.spotify.com/v1$path",
                mapOf("Authorization" to "Bearer $access", "Content-Type" to "application/json"), body?.toString())
            when (answer.status) {
                in 200..299 -> return runCatching { JSONObject(answer.body) }.getOrNull()
                401 -> if (renew) throw SpotifyException(SpotifyException.Reason.SIGNED_OUT) else renew = true
                403 -> throw SpotifyException(if ("PREMIUM" in answer.body.uppercase()) SpotifyException.Reason.PREMIUM
                    else SpotifyException.Reason.FAILED)
                404 -> throw SpotifyException(if ("/me/player" in path) SpotifyException.Reason.NO_DEVICE
                    else SpotifyException.Reason.FAILED)
                429 -> throw SpotifyException(SpotifyException.Reason.BUSY)
                else -> throw SpotifyException(SpotifyException.Reason.FAILED)
            }
        }
    }
}

/** A text value; org.json reads a JSON null as the word "null". */
private fun JSONObject.text(name: String): String? = if (isNull(name)) null else optString(name).takeIf { it.isNotEmpty() }

private fun JSONArray?.objects(): List<JSONObject> =
    if (this == null) emptyList() else (0 until length()).mapNotNull(::optJSONObject)
