package com.neuromaniac.phantomfetch.xposed

import android.app.NotificationManager
import android.app.job.JobScheduler
import android.content.ContentProvider
import android.content.ContentResolver
import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteOpenHelper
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
import java.lang.reflect.Field
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "PhantomFetchHook"
private const val TARGET_PKG = "com.android.providers.downloads"
private const val PROVIDER_CLASS = "com.android.providers.downloads.DownloadProvider"
private const val HELPERS_CLASS = "com.android.providers.downloads.Helpers"
private const val JOB_SERVICE_CLASS = "com.android.providers.downloads.DownloadJobService"
private val ALL_DOWNLOADS_URI: Uri = Uri.parse("content://downloads/all_downloads")
private val BRIDGE_URI: Uri = Uri.parse("content://io.github.neuromaniacai.phantomfetch.bridge")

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
 *  - Suppresses JobScheduler scheduling and finalizes/deletes the sentinel row directly in SQLite
 *    so stock DownloadProvider never attempts to fetch SENTINEL_URI or posts an error notification.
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
    private val inSentinelInsert = ThreadLocal<Boolean>()
    private val openHelperField = AtomicReference<Field?>(null)
    @Volatile private var openHelperSearched = false
    @Volatile private var currentProcessName: String = ""

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        currentProcessName = param.processName
        if (ChromeInterceptPolicy.ALLOWED_BROWSER_PKGS.any { currentProcessName.startsWith("$it:") }) {
            return
        }
        log(Log.INFO, TAG, "Loaded in ${param.processName} (api=$apiVersion)")
    }

    override fun onSystemServerStarting(param: SystemServerStartingParam) {
        log(Log.INFO, TAG, "onSystemServerStarting (api=$apiVersion)")
        ClipboardServiceHook.install(this, param.classLoader)
    }

    override fun onPackageReady(param: PackageReadyParam) {
        if (param.packageName in ChromeInterceptPolicy.ALLOWED_BROWSER_PKGS) {
            if (currentProcessName == param.packageName) {
                ChromeHookSpike.installBaseHooks(this, param.classLoader, param.packageName)
                WebViewDownloadHook.install(this, param.packageName)
            }
            return
        }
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
        installScheduleSuppressHooks(param.classLoader)
    }

    private fun installScheduleSuppressHooks(classLoader: ClassLoader) {
        for (clsName in listOf(HELPERS_CLASS, JOB_SERVICE_CLASS)) {
            runCatching {
                val cls = classLoader.loadClass(clsName)
                var hooked = 0
                for (method in cls.declaredMethods) {
                    if (method.name == "scheduleJob" &&
                        method.parameterTypes.isNotEmpty() &&
                        Context::class.java.isAssignableFrom(method.parameterTypes[0])
                    ) {
                        val returnsBoolean = method.returnType == java.lang.Boolean.TYPE ||
                            method.returnType == java.lang.Boolean::class.java
                        runCatching { deoptimize(method) }
                        val sig = method.parameterTypes.joinToString("_") { it.simpleName }
                        hook(method)
                            .setId("phantomfetch.suppress.$clsName.$sig")
                            .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                            .intercept { chain ->
                                if (inSentinelInsert.get() == true) {
                                    if (returnsBoolean) true else null
                                } else {
                                    chain.proceed()
                                }
                            }
                        hooked++
                    }
                }
                if (hooked > 0) {
                    log(Log.INFO, TAG, "Hooked $hooked scheduleJob method(s) in $clsName")
                }
            }.onFailure {
                log(Log.INFO, TAG, "Skip scheduleJob hook in $clsName: ${it.message}")
            }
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

            // Phase 2: write harmless sentinel row preserving caller's valid destination/hint/visibility
            // so DownloadProvider.checkInsertPermissions() and checkFileUriDestination() always pass.
            val displayTitle = intercept.title
                ?: intercept.uri.substringAfterLast('/').substringBefore('?').ifBlank { "download" }
            val sentinelValues = ContentValues(values).apply {
                val toRemove = keySet().filter {
                    it.startsWith("http_header_") ||
                        it == "cookiedata" ||
                        it == "useragent" ||
                        it == "referer" ||
                        it == "etag" ||
                        it == "_display_name" ||
                        it == "_data" ||
                        it == "local_filename"
                }
                toRemove.forEach { remove(it) }
                put("uri", DownloadInterceptPolicy.SENTINEL_URI)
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
            inSentinelInsert.set(true)
            val sentinelResult = try {
                chain.proceed(arrayOf(originalUri, sentinelValues))
            } catch (t: Throwable) {
                sentinelErr = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
                null
            } finally {
                inSentinelInsert.set(false)
            }

            val phase2Payload = Bundle().apply {
                putString("task_id", taskId)
                putBoolean("deduplicated", dedup)
            }
            if (sentinelResult != null) {
                val hideStatus = if (sentinelResult is Uri) {
                    hideSentinelRow(provider, context, resolver, sentinelResult)
                } else {
                    "non-uri"
                }
                callBridgeWithTimeout(resolver, "confirm", phase2Payload, CONFIRM_TIMEOUT_MS)
                log(Log.INFO, TAG, "Intercepted $callerLabel -> $displayTitle (dedup=$dedup, hide=$hideStatus)")
                recordEventAsync(
                    resolver,
                    "$callerLabel → перехвачен: $displayTitle [$hideStatus]" + if (dedup) " (дубль)" else "",
                )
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

    private fun hideSentinelRow(
        provider: ContentProvider,
        context: Context,
        resolver: ContentResolver,
        sentinelUri: Uri,
    ): String {
        val rowId = runCatching { ContentUris.parseId(sentinelUri) }.getOrDefault(-1L)
        val hideValues = ContentValues().apply {
            put("uri", DownloadInterceptPolicy.SENTINEL_URI)
            put("status", 200)
            put("control", 1)
            put("visibility", 2)
            put("is_visible_in_downloads_ui", 0)
            put("deleted", 1)
            putNull("hint")
        }
        val tok = Binder.clearCallingIdentity()
        return try {
            if (rowId > 0L) {
                runCatching {
                    context.getSystemService(JobScheduler::class.java)?.cancel(rowId.toInt())
                }
                runCatching {
                    val nm = context.getSystemService(NotificationManager::class.java)
                    nm?.cancel("3:$rowId", 0)
                    nm?.cancel("1:$rowId", 0)
                    nm?.cancel("2:$rowId", 0)
                    nm?.cancel(rowId.toInt())
                }
            }
            var dbErr: String? = null
            if (rowId > 0L) {
                try {
                    val db = findOpenHelper(provider)?.writableDatabase
                    if (db != null) {
                        val rows = db.update("downloads", hideValues, "_id = ?", arrayOf(rowId.toString()))
                        if (rows > 0) return "db"
                        dbErr = "db:0"
                    }
                } catch (t: Throwable) {
                    dbErr = "db:${t.javaClass.simpleName}"
                }
            }
            val targetUri = if (rowId > 0L) {
                ContentUris.withAppendedId(ALL_DOWNLOADS_URI, rowId)
            } else {
                sentinelUri
            }
            try {
                val rows = resolver.update(targetUri, hideValues, null, null)
                if (rows > 0) "res:$rows" else (dbErr ?: "res:0")
            } catch (t: Throwable) {
                val msg = "${t.javaClass.simpleName}: ${t.message ?: ""}".trim()
                if (dbErr != null) "$dbErr/$msg" else "err:$msg"
            }
        } finally {
            Binder.restoreCallingIdentity(tok)
        }
    }

    private fun findOpenHelper(provider: ContentProvider): SQLiteOpenHelper? {
        if (!openHelperSearched) {
            var found: Field? = null
            var cls: Class<*>? = provider.javaClass
            while (cls != null && cls != Any::class.java && found == null) {
                val byName = runCatching { cls.getDeclaredField("mOpenHelper") }.getOrNull()
                if (byName != null && SQLiteOpenHelper::class.java.isAssignableFrom(byName.type)) {
                    found = byName
                } else {
                    found = cls.declaredFields.firstOrNull {
                        SQLiteOpenHelper::class.java.isAssignableFrom(it.type)
                    }
                }
                cls = cls.superclass
            }
            found?.isAccessible = true
            openHelperField.set(found)
            openHelperSearched = true
        }
        return runCatching { openHelperField.get()?.get(provider) as? SQLiteOpenHelper }.getOrNull()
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
