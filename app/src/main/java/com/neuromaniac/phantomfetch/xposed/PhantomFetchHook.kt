package com.neuromaniac.phantomfetch.xposed

import android.content.ContentProvider
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import org.json.JSONObject

private const val TAG = "PhantomFetchHook"
private const val TARGET_PKG = "com.android.providers.downloads"
private const val PROVIDER_CLASS = "com.android.providers.downloads.DownloadProvider"
private val BRIDGE_URI: Uri = Uri.parse("content://com.neuromaniac.phantomfetch.bridge")

/**
 * Intercepts DownloadProvider.insert(Uri, ContentValues) inside the single system process
 * com.android.providers.downloads so downloads from Grok, Claude, browsers, 4PDA, etc. are
 * captured with zero per-app LSPosed scope entries.
 *
 * Strict safety contract:
 *  - Never returns null (callers crash with NPE).
 *  - Always fail-open: any error falls straight through to chain.proceed().
 *  - No network I/O inside insert().
 *  - Reads auth headers from http_header_N plus legacy cookiedata/useragent/referer.
 *  - On accepted handoff, delegates a harmless sentinel row (destination=6, status=200) to the
 *    original insert() so callers receive a real content://downloads/... Uri without double-fetch.
 */
class PhantomFetchHook : XposedModule() {

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(Log.INFO, TAG, "Loaded in ${param.processName} (api=$apiVersion)")
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName != TARGET_PKG) return
        runCatching {
            val providerCls = param.classLoader.loadClass(PROVIDER_CLASS)
            val insertMethod = providerCls.getDeclaredMethod(
                "insert",
                Uri::class.java,
                ContentValues::class.java,
            )
            runCatching { deoptimize(insertMethod) }
            hook(insertMethod)
                .setId("phantomfetch.downloadprovider.insert")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain -> handleInsert(chain) }
            log(Log.INFO, TAG, "Hooked $PROVIDER_CLASS.insert()")
        }.onFailure {
            log(Log.WARN, TAG, "Failed to hook DownloadProvider.insert: ${it.message}")
        }
    }

    private fun handleInsert(chain: XposedInterface.Chain): Any? {
        val values = chain.getArg(1) as? ContentValues ?: return chain.proceed()
        val provider = chain.thisObject as? ContentProvider ?: return chain.proceed()
        val context = provider.context ?: return chain.proceed()
        val callingPkg = runCatching { provider.callingPackage }.getOrNull()

        return try {
            val resolver = context.contentResolver
            val configToken = Binder.clearCallingIdentity()
            val configBundle = try {
                resolver.call(BRIDGE_URI, "get_config", null, null)
            } finally {
                Binder.restoreCallingIdentity(configToken)
            }

            val enabled = configBundle?.getBoolean("enabled", true) ?: true
            val pauseUntilMs = configBundle?.getLong("pause_until_ms", 0L) ?: 0L
            val extraBlacklist = configBundle?.getStringArrayList("extra_blacklist")?.toSet().orEmpty()

            val headerEntries = ArrayList<Pair<String, String?>>()
            for (key in values.keySet()) {
                if (key.startsWith("http_header_")) {
                    headerEntries.add(key to values.getAsString(key))
                }
            }
            val headers = DownloadInterceptPolicy.parseHeaders(
                rawEntries = headerEntries,
                legacyCookie = values.getAsString("cookiedata"),
                legacyUserAgent = values.getAsString("useragent"),
                legacyReferer = values.getAsString("referer"),
            )

            val raw = DownloadInterceptPolicy.RawInsertRequest(
                uri = values.getAsString("uri"),
                notificationPackage = values.getAsString("notificationpackage"),
                callingPackage = callingPkg,
                destination = values.getAsInteger("destination"),
                hint = values.getAsString("hint"),
                mimeType = values.getAsString("mimetype"),
                title = values.getAsString("title") ?: values.getAsString("_display_name"),
                description = values.getAsString("description"),
                headers = headers,
            )

            val decision = DownloadInterceptPolicy.evaluate(
                req = raw,
                enabled = enabled,
                pauseUntilMs = pauseUntilMs,
                nowMs = System.currentTimeMillis(),
                extraBlacklist = extraBlacklist,
            )

            val intercept = decision as? DownloadInterceptPolicy.Decision.Intercept
                ?: return chain.proceed()

            val payload = Bundle().apply {
                putString("uri", intercept.uri)
                putString("title", intercept.title)
                putString("mime_type", intercept.mimeType)
                putString("source_pkg", intercept.sourcePackage)
                putString("hint", intercept.hint)
                putString("headers_json", JSONObject(intercept.headers).toString())
            }

            val token = Binder.clearCallingIdentity()
            val reply = try {
                resolver.call(BRIDGE_URI, "enqueue", null, payload)
            } finally {
                Binder.restoreCallingIdentity(token)
            }

            val accepted = reply?.getBoolean("accepted", false) == true
            if (!accepted) return chain.proceed()

            // Verified on HyperOS OS3.0 Row 1: destination=6 + sentinel URI + status=200
            // yields a real content://downloads/... Uri without triggering a duplicate fetch.
            val displayTitle = intercept.title ?: intercept.uri.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
            val sentinelValues = ContentValues().apply {
                put("uri", DownloadInterceptPolicy.SENTINEL_URI)
                put("destination", DownloadInterceptPolicy.DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD)
                put("status", 200)
                put("visibility", 2)
                put("is_visible_in_downloads_ui", 0)
                put("title", displayTitle)
                put("_display_name", displayTitle)
                if (!intercept.mimeType.isNullOrBlank()) {
                    put("mimetype", intercept.mimeType)
                }
            }
            val originalUri = chain.args[0]
            val sentinelResult = runCatching {
                chain.proceed(arrayOf(originalUri, sentinelValues))
            }.getOrNull()

            // Never return null: fall back to original insert if sentinel row failed.
            sentinelResult ?: chain.proceed()
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Fail-open on DownloadProvider.insert: ${t.message}")
            chain.proceed()
        }
    }
}
