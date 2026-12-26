package com.neuromaniac.phantomfetch

import android.app.Application
import com.neuromaniac.phantomfetch.data.FetchDatabase
import com.neuromaniac.phantomfetch.data.FetchPrefs
import com.neuromaniac.phantomfetch.service.NetworkWatchdog
import com.neuromaniac.phantomfetch.xposed.XposedServiceConnection

class PhantomFetchApp : Application() {
    lateinit var db: FetchDatabase
        private set
    lateinit var prefs: FetchPrefs
        private set
    lateinit var xposed: XposedServiceConnection
        private set
    lateinit var networkWatchdog: NetworkWatchdog
        private set

    override fun onCreate() {
        super.onCreate()
        db = FetchDatabase.get(this)
        prefs = FetchPrefs(this)
        xposed = XposedServiceConnection()
        networkWatchdog = NetworkWatchdog(this).also { it.start() }
    }
}
