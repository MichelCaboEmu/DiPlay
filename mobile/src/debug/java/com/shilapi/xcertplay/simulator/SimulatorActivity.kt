// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.simulator

import android.app.Activity
import android.content.ContentProvider
import android.content.ContentValues
import android.content.Intent
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.shilapi.xcertplay.AirPlayPersistence
import com.shilapi.xcertplay.CarPlayHostActivity
import com.shilapi.xcertplay.DiPlayActivity
import com.shilapi.xcertplay.orchestration.MfiTarget
import com.shilapi.xcertplay.orchestration.SimulatedPhone
import com.shilapi.xcertplay.spotify.SpotifyAccount
import com.shilapi.xcertplay.spotify.SpotifyImages
import com.shilapi.xcertplay.spotify.SpotifyTransport

/** Runs before any screen of the debug app, so its own Connect button reaches the simulated iPhone too. */
class SimulatorProvider : ContentProvider() {
    override fun onCreate(): Boolean {
        SimulatedPhone.current = Simulator
        context?.let {
            // The local target would look for authentication files that this build does not have.
            AirPlayPersistence.saveMfiTarget(it, MfiTarget.USB_CH341)
            AirPlayPersistence.saveWirelessEnabled(it, false)
            // With a client ID in the settings, the real Spotify is used instead.
            if (SpotifyAccount(it).clientId.isEmpty()) {
                SpotifyTransport.current = FakeSpotify
                SpotifyTransport.simulated = true
                SpotifyImages.source = FakeSpotify::cover
            }
        }
        return true
    }

    override fun query(uri: Uri, projection: Array<String>?, selection: String?, args: Array<String>?, order: String?): Cursor? = null
    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, args: Array<String>?) = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<String>?) = 0
}

/** Plugs the simulated iPhone in and out. `adb shell am start -n …/…SimulatorActivity -e do plug` does it too. */
class SimulatorActivity : Activity() {
    private lateinit var status: TextView
    private val main = Handler(Looper.getMainLooper())
    private val refresh = object : Runnable {
        override fun run() {
            status.text = if (Simulator.phone?.running == true) "iPhone simulé : branché" else "iPhone simulé : débranché"
            main.postDelayed(this, 500)
        }
    }

    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val gap = (resources.displayMetrics.density * 16).toInt()
        val column = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(gap * 2, gap * 2, gap * 2, gap * 2)
        }
        status = TextView(this).apply { textSize = 22f; setPadding(0, 0, 0, gap) }
        column.addView(status)
        ACTIONS.forEach { (key, title) ->
            column.addView(Button(this).apply { text = title; textSize = 18f; setOnClickListener { act(key) } },
                LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        setContentView(ScrollView(this).apply { addView(column); fitsSystemWindows = true })
        intent.getStringExtra("do")?.let(::act)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        intent.getStringExtra("do")?.let(::act)
    }

    override fun onResume() { super.onResume(); refresh.run() }
    override fun onPause() { super.onPause(); main.removeCallbacks(refresh) }

    private fun act(key: String) {
        when (key) {
            "plug" -> openCarPlay()
            "unplug" -> Thread { Simulator.phone?.close() }.start()
            "call" -> { Simulator.phone?.screen?.incomingCall(); openCarPlay() }
            "settings" -> startActivity(Intent(this, DiPlayActivity::class.java).putExtra("page", "settings"))
        }
    }

    private fun openCarPlay() = startActivity(Intent(this, CarPlayHostActivity::class.java))

    private companion object {
        val ACTIONS = listOf("plug" to "Brancher l’iPhone et ouvrir CarPlay", "call" to "Simuler un appel entrant",
            "unplug" to "Débrancher l’iPhone", "settings" to "Ouvrir les réglages de DiPlay")
    }
}
