package com.neuromaniac.phantomfetch.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.BatteryManager
import com.neuromaniac.phantomfetch.PhantomFetchApp
import com.neuromaniac.phantomfetch.data.NetworkPolicy

/**
 * Monitors connectivity and charging transitions to drive WAITING_NETWORK auto-pause/resume.
 */
class NetworkWatchdog(private val app: PhantomFetchApp) {
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private var started = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = evaluateNow()
        override fun onLost(network: Network) = evaluateNow()
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = evaluateNow()
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = evaluateNow()
    }

    fun start() {
        if (started) return
        started = true
        runCatching { cm.registerDefaultNetworkCallback(networkCallback) }
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_POWER_CONNECTED)
            addAction(Intent.ACTION_POWER_DISCONNECTED)
        }
        runCatching { app.registerReceiver(powerReceiver, filter) }
    }

    fun isAllowedNow(forceOverride: Boolean = false): Boolean {
        if (forceOverride) return hasAnyNetwork()
        val cfg = app.prefs.current()
        if (cfg.onlyWhileCharging && !isCharging()) return false
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        if (!caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)) return false
        return when (cfg.networkPolicy) {
            NetworkPolicy.ANY -> true
            NetworkPolicy.WIFI_ONLY -> caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
            NetworkPolicy.UNMETERED -> caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
        }
    }

    fun hasAnyNetwork(): Boolean {
        val active = cm.activeNetwork ?: return false
        val caps = cm.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    fun isCharging(): Boolean {
        val status = app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
        return status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
    }

    fun evaluateNow() {
        val action = if (isAllowedNow()) DownloadService.ACTION_RESUME_WAITING else DownloadService.ACTION_POLICY_BLOCKED
        DownloadService.start(app, action)
    }
}
