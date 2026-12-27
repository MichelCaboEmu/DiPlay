// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.net.Uri
import com.shilapi.xcertplay.spotify.SpotifyTransport.Response
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.IOException
import java.net.URLDecoder

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], manifest = Config.NONE)
class SpotifyTest {
    private class Request(val method: String, val url: String, val body: String?)

    private val real = SpotifyTransport.current
    private val requests = mutableListOf<Request>()
    private val account = SpotifyAccount(RuntimeEnvironment.getApplication())
    private val client = SpotifyClient { "token" }

    private fun answer(reply: (Request) -> Response) {
        SpotifyTransport.current = SpotifyTransport { method, url, _, body -> Request(method, url, body).also(requests::add).let(reply) }
    }

    @After fun reset() {
        SpotifyTransport.current = real
        account.clientId = ""
        account.signOut()
    }

    private fun form(body: String?) = body!!.split('&').associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), "UTF-8") }

    private fun signIn() {
        account.clientId = " my-client "
        val state = account.signInUri().getQueryParameter("state")
        assertTrue(account.finishSignIn(Uri.parse("${account.redirectUri}?code=abc&state=$state")))
    }

    @Test fun signingInProvesItIsTheSameApp() {
        answer { Response(200, """{"access_token":"a1","expires_in":3600,"refresh_token":"r1"}""") }
        account.clientId = " my-client "
        val page = account.signInUri()
        assertEquals("my-client", page.getQueryParameter("client_id"))
        assertEquals(account.redirectUri, page.getQueryParameter("redirect_uri"))
        assertFalse(account.finishSignIn(Uri.parse("${account.redirectUri}?code=abc&state=other")))
        assertTrue(requests.isEmpty())
        assertTrue(account.finishSignIn(Uri.parse("${account.redirectUri}?code=abc&state=${page.getQueryParameter("state")}")))
        val form = form(requests.single().body)
        val digest = java.security.MessageDigest.getInstance("SHA-256").digest(form.getValue("code_verifier").toByteArray())
        assertEquals(java.util.Base64.getUrlEncoder().withoutPadding().encodeToString(digest), page.getQueryParameter("code_challenge"))
        assertTrue(account.signedIn)
        assertEquals("a1", account.accessToken())
    }

    @Test fun onlySpotifysRefusalEndsTheSession() {
        answer { Response(200, """{"access_token":"a1","expires_in":3600,"refresh_token":"r1"}""") }
        signIn()
        answer { Response(503, "") }
        assertThrows(IOException::class.java) { account.accessToken(renew = true) }
        assertTrue(account.signedIn)
        answer { Response(400, """{"error":"invalid_grant"}""") }
        assertNull(account.accessToken(renew = true))
        assertFalse(account.signedIn)
        assertEquals("my-client", account.clientId)
    }

    @Test fun readsThePlayerAndLists() {
        answer {
            when {
                "/me/playlists" in it.url -> Response(200, """{"items":[{"type":"playlist","id":"p","uri":"spotify:playlist:p","name":"Route",
                    "owner":{"display_name":"Moi"},"images":null},null],"next":"more"}""")
                else -> Response(200, """{"is_playing":true,"progress_ms":1000,"shuffle_state":true,"repeat_state":"track","device":{"name":"iPhone"},
                    "item":{"type":"track","id":"t","uri":"spotify:track:t","name":"Titre","duration_ms":9000,"artists":[{"name":"A"},{"name":"B"}],
                    "album":{"name":"Album","images":[{"url":"big"},{"url":"middle"}]}}}""")
            }
        }
        val player = client.player()!!
        assertEquals(SpotifyItem(SpotifyKind.TRACK, "t", "spotify:track:t", "Titre", "A, B", "middle"), player.item)
        assertEquals("Album", player.album)
        assertEquals("track", player.repeat)
        val page = client.playlists()
        assertEquals("Moi", page.items.single().subtitle)
        assertNull(page.items.single().image)
        assertEquals(2, page.next)
        answer { Response(204, "") }
        assertNull(client.player())
    }

    @Test fun aSongStartsInsideItsList() {
        answer { Response(204, "") }
        val song = SpotifyItem(SpotifyKind.TRACK, "t2", "spotify:track:t2", "", "", null)
        client.play(song, SpotifyItem(SpotifyKind.PLAYLIST, "p", "spotify:playlist:p", "", "", null))
        JSONObject(requests.last().body!!).let {
            assertEquals("spotify:playlist:p", it.getString("context_uri"))
            assertEquals("spotify:track:t2", it.getJSONObject("offset").getString("uri"))
        }
        client.play(song, null, listOf(song.copy(uri = "spotify:track:t1"), song, song.copy(uri = "spotify:track:t3")))
        assertEquals("""["spotify:track:t2","spotify:track:t3"]""", JSONObject(requests.last().body!!).getJSONArray("uris").toString())
    }

    private fun devices(vararg rows: String) = answer {
        when {
            it.url.endsWith("/devices") -> Response(200, """{"devices":[${rows.joinToString()}]}""")
            "device_id=" in it.url -> Response(204, "")
            else -> Response(404, "")
        }
    }

    @Test fun anIdlePlayerIsWokenButNeverAStrangeSpeaker() {
        val speaker = """{"id":"s","name":"Salon","type":"Speaker","is_active":false}"""
        devices(speaker)
        assertEquals(SpotifyException.Reason.NO_DEVICE, assertThrows(SpotifyException::class.java) { client.resume() }.reason)
        devices(speaker, """{"id":"i","name":"iPhone","type":"Smartphone","is_active":false}""", """{"id":"c","name":"Autoradio","type":"Tablet","is_active":false}""")
        client.resume()
        assertTrue(requests.last().url.endsWith("device_id=i"))
        client.preferredDevice = "Autoradio"
        client.resume()
        assertTrue(requests.last().url.endsWith("device_id=c"))
    }

    @Test fun refusalsAreToldApart() {
        fun reason(status: Int, body: String = "") = answer { Response(status, body) }
            .let { assertThrows(SpotifyException::class.java) { client.next() }.reason }
        assertEquals(SpotifyException.Reason.PREMIUM, reason(403, """{"error":{"reason":"PREMIUM_REQUIRED"}}"""))
        assertEquals(SpotifyException.Reason.BUSY, reason(429))
        assertEquals(SpotifyException.Reason.SIGNED_OUT, reason(401))
        assertEquals(SpotifyException.Reason.FAILED, reason(500))
    }
}
