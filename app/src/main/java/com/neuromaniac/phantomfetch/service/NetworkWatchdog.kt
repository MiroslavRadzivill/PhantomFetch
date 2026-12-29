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

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Monitors connectivity and charging transitions to drive WAITING_NETWORK auto-pause/resume.
 * Never wakes DownloadService when the queue has no matching tasks or when allowance did not change.
 */
class NetworkWatchdog(private val app: PhantomFetchApp) {
    private val cm = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var started = false
    @Volatile private var lastAllowed: Boolean? = null

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) = evaluateNow(force = false)
        override fun onLost(network: Network) = evaluateNow(force = false)
        override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) = evaluateNow(force = false)
    }

    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) = evaluateNow(force = false)
    }

    fun start() {
        if (started) return
        started = true
        lastAllowed = runCatching { isAllowedNow() }.getOrNull()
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

    fun evaluateNow(force: Boolean = true) {
        val allowed = isAllowedNow()
        val prev = lastAllowed
        lastAllowed = allowed
        if (!force && prev == allowed) return

        scope.launch {
            val dao = app.db.downloadDao()
            if (allowed) {
                if (!app.prefs.current().autoResumeOnNetwork) return@launch
                if (dao.countWaitingNetwork() > 0) {
                    DownloadService.start(app, DownloadService.ACTION_RESUME_WAITING)
                }
            } else {
                if (dao.countRunningOrQueued() > 0) {
                    DownloadService.start(app, DownloadService.ACTION_POLICY_BLOCKED)
                }
            }
        }
    }
}
