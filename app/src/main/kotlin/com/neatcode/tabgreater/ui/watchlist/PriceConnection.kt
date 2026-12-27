package com.neatcode.tabgreater.ui.watchlist

import android.content.Context
import android.database.ContentObserver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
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
    vpnLinks: Collection<PriceConnection>? = null,
): PriceConnection? = when {
    blocked -> PriceConnection.BLOCKED
    // A VPN can keep INTERNET and VALIDATED even with no network carrying its traffic.
    // null means the default is not a VPN, or the passive listener is unavailable.
    !hasNetwork || vpnLinks?.isEmpty() == true ->
        if (airplaneMode) PriceConnection.AIRPLANE else PriceConnection.OFFLINE
    captivePortal || vpnLinks?.all { it == PriceConnection.SIGN_IN } == true -> PriceConnection.SIGN_IN
    vpnLinks != null && PriceConnection.ONLINE !in vpnLinks -> PriceConnection.UNVERIFIED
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
    // Listen passively. Never request a network, bind traffic to it or bypass a VPN.
    // Keep distinct entries so losing one SIM or Wi-Fi during handover cannot hide another.
    val links = mutableMapOf<Network, PriceConnection>()
    var observingLinks = false
    var initialLinksPending = true
    fun publish() {
        if (!known) return
        val vpn = observingLinks && caps?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        if (vpn && initialLinksPending && !blocked) return
        trySend(priceConnection(
            hasNetwork = current != null,
            airplaneMode = airplane,
            validated = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
            captivePortal = caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) == true,
            blocked = blocked,
            vpnLinks = if (vpn) links.values else null,
        ))
    }
    val linkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            links[network] = when {
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_CAPTIVE_PORTAL) -> PriceConnection.SIGN_IN
                networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) -> PriceConnection.ONLINE
                else -> PriceConnection.UNVERIFIED
            }
            initialLinksPending = false
            publish()
        }

        override fun onLost(network: Network) {
            links.remove(network)
            initialLinksPending = false
            publish()
        }
    }
    // A passive callback reports existing matches asynchronously, and sends nothing if
    // there are none. Only the initial empty snapshot needs a grace period, never onLost.
    val finishInitialLinks = Runnable {
        if (initialLinksPending) {
            initialLinksPending = false
            publish()
        }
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
    observingLinks = runCatching {
        val request = NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
        manager.registerNetworkCallback(request, linkCallback, handler)
    }.isSuccess
    if (observingLinks) handler.postDelayed(finishInitialLinks, INITIAL_LINKS_GRACE_MS)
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
        handler.removeCallbacks(finishInitialLinks)
        if (observingLinks) runCatching { manager.unregisterNetworkCallback(linkCallback) }
        if (observingNetwork) runCatching { manager.unregisterNetworkCallback(callback) }
        if (observingSettings) runCatching { contentResolver.unregisterContentObserver(settings) }
    }
}.flowOn(Dispatchers.Main.immediate).distinctUntilChanged()

private const val INITIAL_LINKS_GRACE_MS = 300L
