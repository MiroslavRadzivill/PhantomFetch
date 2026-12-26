package com.neuromaniac.phantomfetch.xposed

import android.util.Log
import io.github.libxposed.service.XposedService
import io.github.libxposed.service.XposedServiceHelper
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private const val TAG = "PhantomFetchXposed"
const val DOWNLOAD_PROVIDER_PKG = "com.android.providers.downloads"
const val SYSTEM_SERVER_PKG = "android"

data class XposedStatus(
    val connected: Boolean = false,
    val downloadProviderInScope: Boolean = false,
    val clipboardInScope: Boolean = false,
    val frameworkName: String? = null,
    val apiVersion: Int = 0,
)

class XposedServiceConnection {
    @Volatile
    var service: XposedService? = null
        private set

    private val _status = MutableStateFlow(XposedStatus())
    val status: StateFlow<XposedStatus> = _status.asStateFlow()

    init {
        runCatching {
            XposedServiceHelper.registerListener(object : XposedServiceHelper.OnServiceListener {
                override fun onServiceBind(service: XposedService) {
                    this@XposedServiceConnection.service = service
                    refreshStatus()
                }

                override fun onServiceDied(service: XposedService) {
                    if (this@XposedServiceConnection.service === service) {
                        this@XposedServiceConnection.service = null
                        _status.value = XposedStatus()
                    }
                }
            })
        }.onFailure {
            Log.w(TAG, "LSPosed listener registration skipped: ${it.message}")
        }
    }

    fun refreshStatus() {
        val current = service
        if (current == null) {
            _status.value = XposedStatus()
            return
        }
        val scope = runCatching { current.scope }.getOrDefault(emptyList())
        _status.value = XposedStatus(
            connected = true,
            downloadProviderInScope = DOWNLOAD_PROVIDER_PKG in scope,
            clipboardInScope = SYSTEM_SERVER_PKG in scope,
            frameworkName = runCatching { current.frameworkName }.getOrNull(),
            apiVersion = runCatching { current.apiVersion }.getOrDefault(0),
        )
    }

    fun requestDownloadProviderScope(onResult: (approved: Boolean, message: String?) -> Unit) {
        requestScopePkg(DOWNLOAD_PROVIDER_PKG, onResult)
    }

    fun requestClipboardScope(onResult: (approved: Boolean, message: String?) -> Unit) {
        requestScopePkg(SYSTEM_SERVER_PKG, onResult)
    }

    private fun requestScopePkg(pkg: String, onResult: (approved: Boolean, message: String?) -> Unit) {
        val current = service
        if (current == null) {
            onResult(false, "LSPosed не подключён")
            return
        }
        val already = runCatching { current.scope }.getOrDefault(emptyList()).contains(pkg)
        if (already) {
            refreshStatus()
            onResult(true, null)
            return
        }
        current.requestScope(
            listOf(pkg),
            object : XposedService.OnScopeEventListener {
                override fun onScopeRequestApproved(approved: List<String>) {
                    refreshStatus()
                    onResult(pkg in approved, null)
                }

                override fun onScopeRequestFailed(message: String) {
                    refreshStatus()
                    onResult(false, message)
                }
            },
        )
    }
}
