// SPDX-License-Identifier: GPL-3.0-only
package com.shilapi.xcertplay.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities

/** The head unit's internet through the cable of wired CarPlay: the switch and what became of it. */
object UsbInternet {
    enum class State {
        /** The head unit had working internet of its own when CarPlay started, so it keeps that. */
        OTHER_NETWORK,
        /** The iPhone's USB connection has no hotspot interface. */
        NOT_OFFERED,
        /** CarPlay starts first. */
        WAITING,
        HOTSPOT_OFF,
        CONNECTING,
        CONNECTED,
        FAILED,
    }

    private const val PREFS = "usb_internet"
    private const val KEY_ENABLED = "enabled"

    /** The state in the CarPlay session that runs now, or in the last one since DiPlay started. */
    @Volatile var state: State? = null
        internal set

    fun enabled(context: Context): Boolean = prefs(context).getBoolean(KEY_ENABLED, false)
    fun saveEnabled(context: Context, enabled: Boolean) = prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()

    /** Whether Android already reached the internet over Wi-Fi, a SIM card or a cable. */
    internal fun hasOtherInternet(context: Context): Boolean {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return false
        return networks(connectivity).any { network ->
            val found = connectivity.getNetworkCapabilities(network) ?: return@any false
            !found.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                found.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                found.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
        }
    }

    /** Android's handle for the CarPlay tunnel. */
    internal fun tunnel(context: Context): Network? {
        val connectivity = context.getSystemService(ConnectivityManager::class.java) ?: return null
        return networks(connectivity).firstOrNull { network ->
            connectivity.getLinkProperties(network)?.linkAddresses.orEmpty()
                .any { it.address.hostAddress == IphoneInternetLink.TUNNEL_ADDRESS_TEXT }
        }
    }

    @Suppress("DEPRECATION") // The replacement is a callback; both callers need the answer now.
    private fun networks(connectivity: ConnectivityManager): List<Network> = connectivity.allNetworks.toList()

    private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
}
