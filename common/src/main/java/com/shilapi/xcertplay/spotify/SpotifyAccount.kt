// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.content.Context
import android.net.Uri
import android.util.Base64
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom

/** One HTTP exchange. The debug build's simulator answers in its place, so no account is needed there. */
fun interface SpotifyTransport {
    class Response(val status: Int, val body: String)

    fun request(method: String, url: String, headers: Map<String, String>, body: String?): Response

    companion object {
        @Volatile var current: SpotifyTransport = SpotifyTransport(::http)

        /** True when Spotify is simulated: there is nothing to sign in to. */
        @Volatile var simulated = false

        private fun http(method: String, url: String, headers: Map<String, String>, body: String?): Response {
            val connection = URL(url).openConnection() as HttpURLConnection
            try {
                connection.requestMethod = method
                connection.connectTimeout = 8_000
                connection.readTimeout = 12_000
                headers.forEach(connection::setRequestProperty)
                if (body != null || method != "GET") {
                    connection.doOutput = true
                    // Spotify answers 411 to a PUT or POST that announces no length.
                    val bytes = body.orEmpty().toByteArray()
                    connection.setFixedLengthStreamingMode(bytes.size)
                    connection.outputStream.use { it.write(bytes) }
                }
                val status = connection.responseCode
                val stream = if (status < 400) connection.inputStream else connection.errorStream
                return Response(status, stream?.use { it.bufferedReader().readText() }.orEmpty())
            } finally {
                connection.disconnect()
            }
        }
    }
}

/**
 * The driver's Spotify sign-in (authorization code with PKCE, so no secret is stored). Spotify gives each developer
 * a client ID for personal use, which the driver enters once.
 */
class SpotifyAccount(private val context: Context) {
    private val prefs = context.getSharedPreferences("spotify_account", Context.MODE_PRIVATE)

    var clientId: String
        get() = prefs.getString("client", null).orEmpty()
        set(value) {
            if (value.trim() != clientId) prefs.edit().clear().putString("client", value.trim()).apply()
        }

    /** The player the driver chose for the music. */
    var device: String?
        get() = prefs.getString("device", null)
        set(value) = prefs.edit().putString("device", value).apply()

    val signedIn: Boolean get() = SpotifyTransport.simulated || prefs.contains("refresh")

    /** Must be entered exactly like this in the Spotify dashboard. */
    val redirectUri: String get() = "${context.packageName}://spotify"

    fun signOut() {
        val client = clientId
        prefs.edit().clear().putString("client", client).apply()
    }

    fun signInUri(): Uri {
        val verifier = random()
        val state = random()
        prefs.edit().putString("verifier", verifier).putString("state", state).apply()
        return Uri.parse("https://accounts.spotify.com/authorize").buildUpon()
            .appendQueryParameter("client_id", clientId)
            .appendQueryParameter("response_type", "code")
            .appendQueryParameter("redirect_uri", redirectUri)
            .appendQueryParameter("code_challenge_method", "S256")
            .appendQueryParameter("code_challenge", challenge(verifier))
            .appendQueryParameter("state", state)
            .appendQueryParameter("scope", SCOPES)
            .build()
    }

    /** Blocking. True once the answer to [signInUri] gave a session. */
    fun finishSignIn(answer: Uri): Boolean {
        val code = answer.getQueryParameter("code") ?: return false
        val state = prefs.getString("state", null) ?: return false
        if (answer.getQueryParameter("state") != state) return false
        val verifier = prefs.getString("verifier", null) ?: return false
        prefs.edit().remove("state").remove("verifier").apply()
        return token(mapOf("grant_type" to "authorization_code", "code" to code, "redirect_uri" to redirectUri,
            "client_id" to clientId, "code_verifier" to verifier))
    }

    /** Blocking. A valid access token, or null when the driver has to sign in again. */
    fun accessToken(renew: Boolean = false): String? = synchronized(LOCK) {
        if (SpotifyTransport.simulated) return "simulated"
        val current = prefs.getString("access", null)
        if (!renew && current != null && System.currentTimeMillis() < prefs.getLong("expires", 0)) return current
        val refresh = prefs.getString("refresh", null) ?: return null
        if (token(mapOf("grant_type" to "refresh_token", "refresh_token" to refresh, "client_id" to clientId))) {
            prefs.getString("access", null)
        } else null
    }

    private fun token(form: Map<String, String>): Boolean {
        val body = form.entries.joinToString("&") { "${it.key}=${URLEncoder.encode(it.value, "UTF-8")}" }
        val answer = SpotifyTransport.current.request("POST", "https://accounts.spotify.com/api/token",
            mapOf("Content-Type" to "application/x-www-form-urlencoded"), body)
        if (answer.status != 200) {
            // Spotify ends a session after some months; a network fault or an overload must not sign the driver out.
            if (answer.status == 400 && "invalid_grant" in answer.body) signOut()
            if (answer.status >= 500 || answer.status == 429) throw IOException("Spotify answered ${answer.status}")
            return false
        }
        val json = JSONObject(answer.body)
        prefs.edit().putString("access", json.getString("access_token"))
            .putLong("expires", System.currentTimeMillis() + (json.getLong("expires_in") - 60) * 1000)
            .apply { json.optString("refresh_token").takeIf { it.isNotEmpty() }?.let { putString("refresh", it) } }
            .apply()
        return true
    }

    internal companion object {
        private val LOCK = Any()
        const val SCOPES = "user-read-playback-state user-modify-playback-state user-read-recently-played " +
            "user-library-read playlist-read-private playlist-read-collaborative"

        private const val FLAGS = Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP

        fun challenge(verifier: String): String =
            Base64.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()), FLAGS)

        private fun random() = Base64.encodeToString(ByteArray(48).also(SecureRandom()::nextBytes), FLAGS)
    }
}
