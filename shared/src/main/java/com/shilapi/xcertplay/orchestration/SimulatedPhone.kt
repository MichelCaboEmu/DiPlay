// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.orchestration

import com.shilapi.xcertplay.airplay.PairingStore
import com.shilapi.xcertplay.iap2.wire.Iap2Frame
import java.io.Closeable

/**
 * Stands in for the iPhone, so CarPlay can be tried in an emulator. Only the debug build of the app sets
 * [current]; without it nothing changes.
 */
interface SimulatedPhone {
    /**
     * Connects to DiPlay's control port on 127.0.0.1 from a thread of its own and returns at once.
     * [onFrame] takes the iAP2 messages (now playing) and [onArtwork] the covers that a real iPhone sends
     * over its iAP2 link. Closing the result pulls the cable.
     */
    fun plugIn(
        port: Int,
        pairings: PairingStore,
        onFrame: (Iap2Frame) -> Unit,
        onArtwork: (Int, ByteArray) -> Unit,
    ): Closeable

    companion object {
        @Volatile var current: SimulatedPhone? = null
    }
}
