// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.spotify

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import com.shilapi.xcertplay.DiPlayActivity
import com.shilapi.xcertplay.host.R

/** Receives Spotify's answer from the browser, then returns to DiPlay's settings. */
class SpotifyLoginActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val answer = intent.data
        val app = applicationContext
        if (savedInstanceState == null && answer != null) Thread({
            val done = runCatching { SpotifyAccount(app).finishSignIn(answer) }.getOrDefault(false)
            runOnUiThread {
                Toast.makeText(app, if (done) R.string.car_spotify_signed_in else R.string.car_spotify_sign_in_failed, Toast.LENGTH_LONG).show()
                startActivity(Intent(this, DiPlayActivity::class.java).putExtra("page", "settings").putExtra("category", "vehicle")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
                finish()
            }
        }, "spotify-sign-in").start() else finish()
    }
}
