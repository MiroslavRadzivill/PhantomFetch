package com.neuromaniac.phantomfetch.xposed

import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentValues
import android.net.Uri
import android.os.Binder
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import io.github.libxposed.api.XposedModuleInterface.SystemServerStartingParam
import org.json.JSONObject
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "PhantomFetchHook"
private const val TARGET_PKG = "com.android.providers.downloads"
private const val PROVIDER_CLASS = "com.android.providers.downloads.DownloadProvider"
private val BRIDGE_URI: Uri = Uri.parse("content://com.neuromaniac.phantomfetch.bridge")

private const val CONFIG_CACHE_TTL_MS = 5_000L
private const val CONFIG_TIMEOUT_MS = 800L
private const val PREPARE_TIMEOUT_MS = 2_500L
private const val CONFIRM_TIMEOUT_MS = 1_000L

/**
 * Intercepts DownloadProvider.insert(Uri, ContentValues) inside com.android.providers.downloads.
 *
 * Hardened contract:
 *  - Never returns null.
 *  - Always fail-open on error or IPC timeout.
 *  - Caches bridge config in-memory for 5s so insert() stays fast on HyperOS.
 *  - Uses bounded ExecutorService timeouts so a frozen/dead PhantomFetch never hangs DownloadProvider.
 *  - Checks BOTH real UID-derived calling packages and notificationpackage against the blacklist.
 *  - Two-phase handoff (prepare -> sentinel insert -> confirm / abort) eliminates double downloads.
 */
class PhantomFetchHook : XposedModule() {

    private data class CachedConfig(
        val enabled: Boolean,
        val pauseUntilMs: Long,
        val extraBlacklist: Set<String>,
    )

    private val ipcExecutor = Executors.newCachedThreadPool { r ->
        Thread(r, "pf-bridge-ipc").apply { isDaemon = true }
    }
    private val cachedConfig = AtomicReference(CachedConfig(true, 0L, emptySet()))
    private val cachedAtMs = AtomicLong(0L)

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        log(Log.INFO, TAG, "Loaded in ${param.processName} (api=$apiVersion)")
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        log(Log.INFO, TAG, "onSystemServerStarting (api=$apiVersion)")
        ClipboardServiceHook.install(this, param.classLoader)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName == "android") {
            ClipboardServiceHook.install(this, param.classLoader)
            return
        }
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

        // Capture authentic caller UID & packages BEFORE clearing calling identity.
        val callingUid = Binder.getCallingUid()
        val callingPkg = runCatching { provider.callingPackage }.getOrNull()
        val uidPackages = runCatching {
            context.packageManager.getPackagesForUid(callingUid)?.toSet().orEmpty()
        }.getOrDefault(emptySet())

        return try {
            val resolver = context.contentResolver
            val config = fetchConfigCached(resolver)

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
                callingPackages = uidPackages,
            )

            val decision = DownloadInterceptPolicy.evaluate(
                req = raw,
                enabled = config.enabled,
                pauseUntilMs = config.pauseUntilMs,
                nowMs = System.currentTimeMillis(),
                extraBlacklist = config.extraBlacklist,
            )

            val callerLabel = callingPkg ?: raw.notificationPackage ?: "uid:$callingUid"
            val intercept = when (decision) {
                is DownloadInterceptPolicy.Decision.Intercept -> decision
                is DownloadInterceptPolicy.Decision.PassThrough -> {
                    if (decision.reason != "sentinel_or_empty_uri") {
                        log(Log.INFO, TAG, "PassThrough $callerLabel: ${decision.reason}")
                        recordEventAsync(resolver, "$callerLabel → пропущен (${decision.reason})")
                    }
                    return chain.proceed()
                }
            }

            val payload = Bundle().apply {
                putString("uri", intercept.uri)
                putString("title", intercept.title)
                putString("mime_type", intercept.mimeType)
                putString("source_pkg", intercept.sourcePackage)
                putString("hint", intercept.hint)
                putString("headers_json", JSONObject(intercept.headers).toString())
            }

            // Phase 1: prepare (task saved PAUSED, DownloadService NOT started yet).
            val prepReply = callBridgeWithTimeout(resolver, "prepare", payload, PREPARE_TIMEOUT_MS)
            val accepted = prepReply?.getBoolean("accepted", false) == true
            val taskId = prepReply?.getString("task_id")
            val dedup = prepReply?.getBoolean("deduplicated", false) == true
            if (!accepted || taskId.isNullOrBlank()) {
                val why = prepReply?.getString("reason")
                    ?: if (prepReply == null) "таймаут/недоступен мост" else "отклонён"
                log(Log.WARN, TAG, "Prepare failed ($why) for $callerLabel")
                recordEventAsync(resolver, "$callerLabel → системный ($why)")
                return chain.proceed()
            }

            // Phase 2: write harmless sentinel row (destination=6, status=200) to avoid NPE and double fetch.
            val displayTitle = intercept.title
                ?: intercept.uri.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
            val sentinelValues = ContentValues(values).apply {
                // Strip request/auth headers, file paths, and non-public columns rejected by checkInsertPermissions().
                val toRemove = keySet().filter {
                    it.startsWith("http_header_") ||
                        it == "cookiedata" ||
                        it == "useragent" ||
                        it == "referer" ||
                        it == "hint" ||
                        it == "_data" ||
                        it == "local_filename" ||
                        it == "etag" ||
                        it == "_display_name"
                }
                toRemove.forEach { remove(it) }
                put("uri", DownloadInterceptPolicy.SENTINEL_URI)
                put("destination", DownloadInterceptPolicy.DESTINATION_NON_DOWNLOADMANAGER_DOWNLOAD)
                put("status", 200)
                // Never force visibility=2 (VISIBILITY_HIDDEN): unprivileged callers fail
                // DownloadProvider.checkInsertPermissions() with SecurityException.
                if (!containsKey("visibility")) {
                    put("visibility", 0)
                }
                put("title", displayTitle)
                if (!intercept.mimeType.isNullOrBlank()) {
                    put("mimetype", intercept.mimeType)
                }
            }
            val originalUri = chain.args[0]
            var sentinelErr: String? = null
            val sentinelResult = try {
                chain.proceed(arrayOf(originalUri, sentinelValues))
            } catch (t: SecurityException) {
                if (t.message?.contains("status", ignoreCase = true) == true) {
                    sentinelValues.remove("status")
                    try {
                        chain.proceed(arrayOf(originalUri, sentinelValues))
                    } catch (t2: Throwable) {
                        sentinelErr = "${t2.javaClass.simpleName}: ${t2.message ?: ""}".trim()
                        null
                    }
                } else {
                    sentinelErr = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
                    null
                }
            } catch (t: Throwable) {
                sentinelErr = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
                null
            }

            val phase2Payload = Bundle().apply {
                putString("task_id", taskId)
                putBoolean("deduplicated", dedup)
            }
            if (sentinelResult != null) {
                // Best-effort finalize & hide placeholder row as provider identity.
                if (sentinelResult is Uri) {
                    val tok = Binder.clearCallingIdentity()
                    try {
                        resolver.update(
                            sentinelResult,
                            ContentValues().apply {
                                put("status", 200)
                                put("visibility", 2)
                                put("is_visible_in_downloads_ui", 0)
                                put("_display_name", displayTitle)
                            },
                            null,
                            null,
                        )
                    } catch (_: Throwable) {
                    } finally {
                        Binder.restoreCallingIdentity(tok)
                    }
                }
                callBridgeWithTimeout(resolver, "confirm", phase2Payload, CONFIRM_TIMEOUT_MS)
                log(Log.INFO, TAG, "Intercepted $callerLabel -> $displayTitle (dedup=$dedup)")
                recordEventAsync(resolver, "$callerLabel → перехвачен: $displayTitle" + if (dedup) " (дубль)" else "")
                sentinelResult
            } else {
                // Sentinel failed -> abort prepared task so only the original DownloadProvider runs.
                callBridgeWithTimeout(resolver, "abort", phase2Payload, CONFIRM_TIMEOUT_MS)
                val detail = sentinelErr ?: "null return"
                log(Log.WARN, TAG, "Sentinel failed for $callerLabel: $detail")
                recordEventAsync(resolver, "$callerLabel → системный (sentinel: $detail)")
                chain.proceed()
            }
        } catch (t: Throwable) {
            log(Log.WARN, TAG, "Fail-open on DownloadProvider.insert: ${t.message}")
            chain.proceed()
        }
    }

    private fun recordEventAsync(resolver: ContentResolver, msg: String) {
        ipcExecutor.submit {
            val token = Binder.clearCallingIdentity()
            try {
                resolver.call(BRIDGE_URI, "record_hook_event", null, Bundle().apply { putString("msg", msg) })
            } catch (_: Throwable) {
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }

    private fun fetchConfigCached(resolver: ContentResolver): CachedConfig {
        val now = System.currentTimeMillis()
        if (now - cachedAtMs.get() < CONFIG_CACHE_TTL_MS) {
            return cachedConfig.get()
        }
        val bundle = callBridgeWithTimeout(resolver, "get_config", null, CONFIG_TIMEOUT_MS)
        if (bundle != null) {
            val fresh = CachedConfig(
                enabled = bundle.getBoolean("enabled", true),
                pauseUntilMs = bundle.getLong("pause_until_ms", 0L),
                extraBlacklist = bundle.getStringArrayList("extra_blacklist")?.toSet().orEmpty(),
            )
            cachedConfig.set(fresh)
            cachedAtMs.set(now)
            return fresh
        }
        return cachedConfig.get()
    }

    private fun callBridgeWithTimeout(
        resolver: ContentResolver,
        method: String,
        extras: Bundle?,
        timeoutMs: Long,
    ): Bundle? {
        val future = ipcExecutor.submit<Bundle?> {
            val token = Binder.clearCallingIdentity()
            try {
                resolver.call(BRIDGE_URI, method, null, extras)
            } catch (_: Throwable) {
                null
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
        return try {
            future.get(timeoutMs, TimeUnit.MILLISECONDS)
        } catch (_: Throwable) {
            future.cancel(true)
            null
        }
    }
}
