// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.SystemClock
import android.util.Log
import android.util.LruCache
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.net.URL

/** What the Spotify screen shows. Changed on the main thread only. */
class SpotifyModel(
    private val client: SpotifyClient,
    private val scope: CoroutineScope,
    private val deviceChosen: (String) -> Unit = {},
) {
    enum class Tab { HOME, LIBRARY, SEARCH }

    /** One list on the screen; [of] is null for a tab's own list. */
    class ListState(val of: SpotifyItem?) {
        val items = mutableStateListOf<SpotifyItem>()
        var next by mutableStateOf<Int?>(null)
        var loading by mutableStateOf(false)
        var problem by mutableStateOf<SpotifyException.Reason?>(null)
        internal var loadedAt = 0L
    }

    var tab by mutableStateOf(Tab.HOME)
        private set
    val home = ListState(null)
    val library = ListState(null)
    val results = ListState(null)
    /** Lists opened from a tab, the visible one last. */
    val opened = mutableStateListOf<ListState>()
    var nowPlaying by mutableStateOf(false)
    var player by mutableStateOf<SpotifyPlayer?>(null)
        private set
    /** Why the last tap did nothing; shown until the next one works. */
    var notice by mutableStateOf<SpotifyException.Reason?>(null)
    /** The players to choose from while the driver picks one, otherwise null. */
    var devices by mutableStateOf<List<SpotifyDevice>?>(null)
    private var playerAt = 0L
    private var polling: Job? = null
    private var searching: Job? = null

    /** The name of the row for liked songs, which Spotify does not list as a playlist. */
    var likedTitle = ""

    fun progressMillis(): Long = player?.let {
        (it.progressMillis + if (it.playing) SystemClock.elapsedRealtime() - playerAt else 0).coerceIn(0, maxOf(0, it.durationMillis))
    } ?: 0

    fun shown() {
        polling?.cancel()
        polling = scope.launch {
            select(tab)
            while (isActive) {
                refreshPlayer()
                val left = player?.takeIf { it.playing }?.let { it.durationMillis - progressMillis() } ?: Long.MAX_VALUE
                delay(left.coerceIn(800, POLL_MILLIS))
            }
        }
    }

    fun hidden() { polling?.cancel(); polling = null }

    fun select(next: Tab) {
        if (next != tab) opened.clear()
        tab = next
        nowPlaying = false
        when (next) {
            Tab.HOME -> load(home) { client.recent() }
            Tab.LIBRARY -> load(library) {
                val lists = client.playlists()
                val albums = client.albums()
                SpotifyPage(listOf(SpotifyItem(SpotifyKind.LIKED, "liked", "", likedTitle, "", null)) + lists.items + albums.items, null)
            }
            Tab.SEARCH -> Unit
        }
    }

    fun search(words: String) {
        searching?.cancel()
        results.items.clear()
        results.problem = null
        if (words.isBlank()) return
        searching = scope.launch {
            delay(400)
            results.loadedAt = 0
            load(results) { SpotifyPage(client.search(words), null) }.join()
        }
    }

    fun open(item: SpotifyItem) {
        val list = ListState(item)
        opened.add(list)
        load(list) { client.contents(item) }
    }

    fun more(list: ListState) {
        val offset = list.next ?: return
        val of = list.of ?: return
        if (list.loading) return
        list.loading = true
        scope.launch {
            attempt({ client.contents(of, offset) })?.let { list.items.addAll(it.items); list.next = it.next }
            list.loading = false
        }
    }

    /** False when the first list is already on the screen. */
    fun back(): Boolean = when {
        nowPlaying -> { nowPlaying = false; true }
        opened.isNotEmpty() -> { opened.removeAt(opened.lastIndex); true }
        else -> false
    }

    fun play(item: SpotifyItem, list: ListState) {
        nowPlaying = true
        command { client.play(item, list.of, list.items.toList()) }
    }

    fun playAll(item: SpotifyItem, list: ListState) {
        if (item.kind == SpotifyKind.LIKED) list.items.firstOrNull()?.let { play(it, list) }
        else { nowPlaying = true; command { client.play(item) } }
    }

    fun toggle() {
        val playing = player?.playing == true
        change { it.copy(playing = !playing, progressMillis = progressMillis()) }
        command { if (playing) client.pause() else client.resume() }
    }

    fun next() = command { client.next() }
    fun previous() = command { if (progressMillis() > 4_000) client.seek(0) else client.previous() }
    fun seek(millis: Long) {
        change { it.copy(progressMillis = millis) }
        command { client.seek(millis) }
    }
    fun shuffle() {
        val on = player?.shuffle != true
        change { it.copy(shuffle = on) }
        command { client.shuffle(on) }
    }
    fun repeat() {
        val state = when (player?.repeat) { "off", null -> "context"; "context" -> "track"; else -> "off" }
        change { it.copy(repeat = state) }
        command { client.repeat(state) }
    }

    fun chooseDevice() {
        scope.launch { attempt { client.devices() }?.let { found -> if (found.isEmpty()) notice = SpotifyException.Reason.NO_DEVICE else devices = found } }
    }
    fun use(device: SpotifyDevice) {
        devices = null
        deviceChosen(device.name)
        command { client.use(device) }
    }

    private fun change(edit: (SpotifyPlayer) -> SpotifyPlayer) {
        player = player?.let(edit) ?: return
        playerAt = SystemClock.elapsedRealtime()
    }

    private fun command(work: () -> Unit) {
        scope.launch {
            val done = attempt(work) != null
            // Spotify reports the change a moment after it accepted it.
            delay(350)
            refreshPlayer()
            if (done) { delay(1_200); refreshPlayer() }
        }
    }

    private suspend fun refreshPlayer() {
        runCatching { withContext(Dispatchers.IO) { client.player() } }.onSuccess {
            player = it
            playerAt = SystemClock.elapsedRealtime()
        }
    }

    private fun load(list: ListState, work: () -> SpotifyPage): Job {
        if (list.loading || (list.items.isNotEmpty() && SystemClock.elapsedRealtime() - list.loadedAt < FRESH_MILLIS)) return Job().apply { complete() }
        list.loading = true
        list.problem = null
        return scope.launch {
            try {
                val page = withContext(Dispatchers.IO) { work() }
                list.items.clear()
                list.items.addAll(page.items)
                list.next = page.next
                list.loadedAt = SystemClock.elapsedRealtime()
            } catch (error: java.io.IOException) {
                list.problem = reason(error)
            } catch (error: org.json.JSONException) {
                list.problem = reason(error)
            } finally {
                list.loading = false
            }
        }
    }

    private suspend fun <T> attempt(work: () -> T): T? = try {
        withContext(Dispatchers.IO) { work() }.also { notice = null }
    } catch (error: java.io.IOException) {
        notice = reason(error)
        null
    }

    private fun reason(error: Exception): SpotifyException.Reason {
        Log.w("DiPlay-Spotify", "request failed: $error")
        return (error as? SpotifyException)?.reason ?: SpotifyException.Reason.FAILED
    }

    private companion object {
        const val POLL_MILLIS = 5_000L
        const val FRESH_MILLIS = 120_000L
    }
}

/** Covers by address, kept in memory. */
object SpotifyImages {
    /** Set by the simulator, whose covers are drawn on the spot. */
    @Volatile var source: (String) -> Bitmap? = { address ->
        URL(address).openConnection().apply { connectTimeout = 8_000; readTimeout = 12_000 }
            .getInputStream().use(BitmapFactory::decodeStream)
    }
    private val cache = object : LruCache<String, Bitmap>(24 * 1024) {
        override fun sizeOf(key: String, value: Bitmap) = value.byteCount / 1024
    }

    fun cached(address: String?): Bitmap? = address?.let(cache::get)

    suspend fun load(address: String): Bitmap? = cached(address) ?: withContext(Dispatchers.IO) {
        runCatching { source(address) }.getOrNull()?.also { cache.put(address, it) }
    }
}
