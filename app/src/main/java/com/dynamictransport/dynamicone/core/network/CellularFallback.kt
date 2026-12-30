package com.dynamictransport.dynamicone.core.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.Looper
import com.dynamictransport.dynamicone.core.common.AppLogger
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** Whether the app talks to the server over mobile data beside a Wi-Fi that has no internet (docs/29 §21.4). */
fun interface CellularLink {
    fun isActive(): Boolean
}

/** The network Android sends everything over, as far as this rule needs it. */
data class DefaultNetworkState(val wifi: Boolean, val validated: Boolean)

object CellularFallbackRule {
    /**
     * A Wi-Fi without internet that the phone's user chose to keep (a camera's own network) stays Android's default
     * network: nothing reaches the server, and no push arrives. Then, and only then, the app asks for mobile data.
     * No network at all is not this case: Android brings mobile data up by itself.
     */
    fun needed(default: DefaultNetworkState?): Boolean = default != null && default.wifi && !default.validated

    /** A Wi-Fi that has just connected is not validated for a few seconds: wait before taking it for one without internet. */
    const val SETTLE_MILLIS = 6_000L
}

/**
 * Keeps the app online on a phone whose Wi-Fi is a camera's own network (docs/29 §21.4): asks Android for a mobile
 * data network beside the Wi-Fi and sends this process's connections over it. Other apps are not touched: the
 * camera's app stays on the Wi-Fi. Given back as soon as the default network has internet again.
 */
@Singleton
class AndroidCellularFallback @Inject constructor(
    @param:ApplicationContext private val context: Context,
    private val logger: AppLogger,
) : CellularLink {

    private val main = Handler(Looper.getMainLooper())
    private val connectivity: ConnectivityManager? get() = context.getSystemService(ConnectivityManager::class.java)

    private var started = false
    private var default: DefaultNetworkState? = null
    private var request: ConnectivityManager.NetworkCallback? = null

    @Volatile
    private var bound: Network? = null

    private val evaluate = Runnable { if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) apply() }

    override fun isActive(): Boolean = bound != null

    fun start() {
        // Following the default network on a thread of the app's choice needs Android 8.
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        main.post { startOnMain() }
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun startOnMain() {
        run {
            if (started) return
            started = true
            try {
                connectivity?.registerDefaultNetworkCallback(
                    object : ConnectivityManager.NetworkCallback() {
                        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
                            onDefault(
                                DefaultNetworkState(
                                    wifi = capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI),
                                    validated = capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED),
                                ),
                            )
                        }

                        override fun onLost(network: Network) = onDefault(null)
                    },
                    main,
                )
            } catch (e: RuntimeException) {
                logger.warn("cellular fallback: default network", e)
            }
        }
    }

    private fun onDefault(state: DefaultNetworkState?) {
        default = state
        main.removeCallbacks(evaluate)
        // Giving mobile data back never waits; asking for it waits until the Wi-Fi had time to be checked.
        if (CellularFallbackRule.needed(state)) main.postDelayed(evaluate, CellularFallbackRule.SETTLE_MILLIS) else evaluate.run()
    }

    @androidx.annotation.RequiresApi(Build.VERSION_CODES.O)
    private fun apply() {
        val manager = connectivity ?: return
        if (CellularFallbackRule.needed(default)) {
            if (request != null) return
            val callback = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    if (request !== this) return
                    if (manager.bindProcessToNetwork(network)) {
                        bound = network
                        logger.event("cellular_fallback_on")
                    }
                }

                override fun onLost(network: Network) {
                    if (request !== this || bound != network) return
                    manager.bindProcessToNetwork(null)
                    bound = null
                }
            }
            try {
                manager.requestNetwork(
                    NetworkRequest.Builder()
                        .addTransportType(NetworkCapabilities.TRANSPORT_CELLULAR)
                        .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                        .build(),
                    callback,
                    main,
                )
                request = callback
            } catch (e: RuntimeException) {
                // Mobile data may be refused (no SIM, a policy): the app stays as it was.
                logger.warn("cellular fallback: request", e)
            }
        } else {
            val callback = request ?: return
            request = null
            try {
                manager.unregisterNetworkCallback(callback)
            } catch (_: RuntimeException) {
                // Already gone.
            }
            if (bound != null) {
                manager.bindProcessToNetwork(null)
                bound = null
                logger.event("cellular_fallback_off")
            }
        }
    }
}
