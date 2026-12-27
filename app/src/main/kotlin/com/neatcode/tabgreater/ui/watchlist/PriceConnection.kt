package com.neatcode.tabgreater.ui.watchlist

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.annotation.StringRes
import com.neatcode.tabgreater.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn

/** Current device conditions are separate from the outcome of an earlier request. */
enum class PriceConnection(@get:StringRes val label: Int, @get:StringRes val advice: Int) {
    ONLINE(R.string.price_back_online, R.string.price_back_online_detail),
    AIRPLANE(R.string.price_airplane, R.string.price_airplane_detail),
    OFFLINE(R.string.price_offline, R.string.price_offline_detail),
    SIGN_IN(R.string.price_sign_in, R.string.price_sign_in_detail),
    UNVERIFIED(R.string.price_unverified, R.string.price_unverified_detail),
    BLOCKED(R.string.price_blocked, R.string.price_blocked_detail);

    /** Android not having verified a network yet is not proof of an outage. */
    val preventsUpdates: Boolean get() = this != ONLINE && this != UNVERIFIED
}

internal fun priceConnection(
    hasNetwork: Boolean,
    airplaneMode: Boolean,
    validated: Boolean?,
    captivePortal: Boolean,
    blocked: Boolean,
): PriceConnection? = when {
    blocked -> PriceConnection.BLOCKED
    // Wi-Fi can work in airplane mode, including through a VPN.
    !hasNetwork -> if (airplaneMode) PriceConnection.AIRPLANE else PriceConnection.OFFLINE
    captivePortal -> PriceConnection.SIGN_IN
    validated == true -> PriceConnection.ONLINE
    validated == false -> PriceConnection.UNVERIFIED
    // An unknown capability during handover is not evidence that the phone is offline.
    else -> null
}

/** Observe only while the watchlist is visible. No probes, network names or background service. */
internal fun Context.observePriceConnection(): Flow<PriceConnection?> = callbackFlow {
    val manager = getSystemService(ConnectivityManager::class.java) ?: run {
        close()
        return@callbackFlow
    }
    val handler = Handler(Looper.getMainLooper())
    var current: Network? = null
    var caps: NetworkCapabilities? = null
    var known = false
    var blocked = false
    fun airplaneMode() = try {
        Settings.Global.getInt(contentResolver, Settings.Global.AIRPLANE_MODE_ON, 0) == 1
    } catch (_: SecurityException) {
        false
    }
    var airplane = false
    fun publish() {
        if (!known) return
        trySend(priceConnection(
            hasNetwork = current != null,
            airplaneMode = airplane,
            validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
            blocked = blocked,
        ))
    }
    val settings = object : ContentObserver(handler) {
        override fun onChange(selfChange: Boolean) {
            airplane = airplaneMode()
            publish()
        }
    }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            current = network
            known = true
            blocked = false
            caps = null
            // API 26+ follows with capabilities. Never query network state inside a callback.
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            if (network != current) return
            caps = networkCapabilities
            publish()
        }

        override fun onBlockedStatusChanged(network: Network, blockedStatus: Boolean) {
            if (network != current) return
            blocked = blockedStatus
            publish()
        }

        override fun onLost(network: Network) {
            if (network != current) return
            current = null
            caps = null
            blocked = false
            publish()
        }
    }
    // Event delivery and the initial snapshot share the main looper. A restricted device can
    // refuse one observer independently of the other. Keep request-level messages in that case.
    val observingSettings = runCatching {
        contentResolver.registerContentObserver(Settings.Global.getUriFor(Settings.Global.AIRPLANE_MODE_ON), false, settings)
    }.isSuccess
    val observingNetwork = runCatching { manager.registerDefaultNetworkCallback(callback, handler) }.isSuccess
    try {
        airplane = airplaneMode()
        current = manager.activeNetwork
        caps = current?.let(manager::getNetworkCapabilities)
        known = true
        publish()
    } catch (_: SecurityException) {
        trySend(null)
    }
    awaitClose {
        if (observingNetwork) runCatching { manager.unregisterNetworkCallback(callback) }
        if (observingSettings) runCatching { contentResolver.unregisterContentObserver(settings) }
    }
}.flowOn(Dispatchers.Main.immediate).distinctUntilChanged()
