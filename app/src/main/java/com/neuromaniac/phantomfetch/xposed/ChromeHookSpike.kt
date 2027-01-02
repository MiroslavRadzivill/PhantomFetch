package com.neuromaniac.phantomfetch.xposed

import android.app.Activity
import android.app.AlertDialog
import android.app.Notification
import android.app.NotificationManager
import android.content.ComponentName
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.TextUtils
import android.util.Log
import android.util.TypedValue
import android.view.Gravity
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Chrome Phase 1 + Phase 2 Xposed hook (libxposed API 102).
 *
 * Strict safety guarantees:
 *  - Only active when processName == "com.android.chrome" (never renderer/GPU/network processes).
 *  - Never initializes android.webkit.CookieManager or WebView inside Chrome.
 *  - Reads GURL via pure non-static String field access (never invokes arbitrary R8-renamed methods).
 *  - Uses Chrome's manifest-declared DownloadBroadcastManager service (R8-proof) for PAUSE/RESUME/CANCEL.
 *  - Pure programmatic Android Views for the confirmation dialog (no Compose or foreign R.* resources).
 *  - Zero blocking on Chrome's UI thread; all bridge IPC runs on daemon background executors.
 *  - Fail-open on every error, missing Activity, timeout, or HTTP 401/403 auth-protected link.
 */
object ChromeHookSpike {
    const val CHROME_PKG = "com.android.chrome"
    private const val TAG = "PF-ChromeHook"
    private val BRIDGE_URI: Uri = Uri.parse("content://io.github.neuromaniacai.phantomfetch.bridge")

    private const val BUNDLE_UTILS = "org.chromium.base.BundleUtils"
    private const val DOWNLOAD_INFO = "org.chromium.chrome.browser.download.DownloadInfo"
    private const val DOWNLOAD_MANAGER_SVC = "org.chromium.chrome.browser.download.DownloadManagerService"
    private const val DOWNLOAD_COLLECTION = "org.chromium.components.download.DownloadCollectionBridge"
    private const val DOWNLOAD_CONTROLLER = "org.chromium.chrome.browser.download.DownloadController"
    private const val DANGEROUS_DIALOG = "org.chromium.chrome.browser.download.DangerousDownloadDialogBridge"
    private const val DOWNLOAD_DIALOG = "org.chromium.chrome.browser.download.DownloadDialogBridge"
    private const val DUPLICATE_DIALOG = "org.chromium.chrome.browser.download.DuplicateDownloadDialogBridge"
    private const val NAVIGATION_HANDLE = "org.chromium.content_public.browser.NavigationHandle"
    private const val DOWNLOAD_BROADCAST_MGR = "org.chromium.chrome.browser.download.DownloadBroadcastManager"
    private const val DOWNLOAD_OPEN_SOURCE_EXTERNAL_APP = 15
    private const val POST_MEMORY_MS = 120_000L

    // Verified literals from Chromium DownloadNotificationService.java & LegacyHelpers.java
    private const val ACTION_CHROME_PAUSE = "org.chromium.chrome.browser.download.DOWNLOAD_PAUSE"
    private const val ACTION_CHROME_CANCEL = "org.chromium.chrome.browser.download.DOWNLOAD_CANCEL"
    private const val ACTION_CHROME_RESUME = "org.chromium.chrome.browser.download.DOWNLOAD_RESUME"
    private const val EXTRA_CONTENTID_ID = "org.chromium.chrome.browser.download.DownloadContentId_Id"
    private const val EXTRA_CONTENTID_NS = "org.chromium.chrome.browser.download.DownloadContentId_Namespace"
    private const val EXTRA_IS_OTR = "org.chromium.chrome.browser.download.IS_OFF_THE_RECORD"
    private const val LEGACY_DOWNLOAD_NS = "LEGACY_DOWNLOAD"

    private const val CONFIG_TTL_MS = 3_000L
    private const val PAUSE_CONFIRM_WAIT_MS = 550L
    private const val DIALOG_TIMEOUT_MS = 20_000L
    private const val FALLBACK_CHECK_EARLY_MS = 2_200L
    private const val FALLBACK_CHECK_LATE_MS = 4_800L

    private data class PendingPrompt(
        val candidateRef: AtomicReference<ChromeInterceptPolicy.DownloadCandidate>,
        val decidedOrShown: AtomicBoolean = AtomicBoolean(false),
    )

    private data class OpenDialog(
        val guid: String,
        val url: String,
        val originalUrl: String,
        val decided: AtomicBoolean,
        val dialog: AlertDialog,
        val titleView: TextView,
        val latestFileName: AtomicReference<String>,
        val activityRef: WeakReference<Activity>,
    )

    private val asyncPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pf-chrome-ipc").apply { isDaemon = true }
    }
    private val scheduler = Executors.newSingleThreadScheduledExecutor { r ->
        Thread(r, "pf-chrome-timer").apply { isDaemon = true }
    }

    private val baseHooksInstalled = AtomicBoolean(false)
    private val splitHooksInstalled = AtomicBoolean(false)
    private val gurlSpecChecked = AtomicBoolean(false)
    private val gurlFieldsLogged = AtomicBoolean(false)
    private val cachedGurlField = AtomicReference<Field?>(null)

    private data class DeferredDialog(
        val bridgeRef: WeakReference<Any>,
        val method: Method,
        val args: Array<Any?>,
    )

    private data class PublishedMeta(
        val name: String,
        val mime: String,
        val origUrl: String,
    )

    private val seenGuidStates = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val promptedGuids = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val completedGuids = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val pendingPrompts = ConcurrentHashMap<String, PendingPrompt>()
    private val pendingNamesByUrl = ConcurrentHashMap<String, String>()
    private val pendingPublishedByUri = ConcurrentHashMap<String, PublishedMeta>()
    private val bytesTotalByUrl = ConcurrentHashMap<String, Long>()
    private val adoptedUris = Collections.newSetFromMap(ConcurrentHashMap<String, Boolean>())
    private val openDialogs = ConcurrentHashMap<String, OpenDialog>()
    private val deferredDownloadDialogs = java.util.concurrent.ConcurrentLinkedQueue<DeferredDialog>()
    private val promptInFlightUntilMs = AtomicLong(0L)
    private val replayingDownloadDialog = object : ThreadLocal<Boolean>() {
        override fun initialValue(): Boolean = false
    }
    private val mutedGuids = ConcurrentHashMap<String, Long>()
    private val mutedNamesByGuid = ConcurrentHashMap<String, String>()
    private val loggedMutedNotifIds = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val pauseBurstUntilMs = AtomicLong(0L)

    private val resolverRef = AtomicReference<ContentResolver?>(null)
    private val appContextRef = AtomicReference<Context?>(null)
    private val activeActivityRef = AtomicReference<WeakReference<Activity>?>(null)

    private val cachedConfig = AtomicReference(ChromeInterceptPolicy.ChromeConfig())
    private val cachedConfigAtMs = AtomicLong(0L)
    @Volatile private var targetPkg: String = CHROME_PKG
    @Volatile private var splitClassLoaderRef: ClassLoader? = null
    private val navHandleUrls = Collections.synchronizedMap(java.util.WeakHashMap<Any, String>())
    private val recentPostUrls = object : LinkedHashMap<String, Long>(16, 0.75f, true) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, Long>?): Boolean = size > 32
    }

    fun isSplitActive(): Boolean = splitHooksInstalled.get()

    fun installBaseHooks(module: XposedModule, baseClassLoader: ClassLoader, packageName: String = CHROME_PKG) {
        if (!baseHooksInstalled.compareAndSet(false, true)) return
        targetPkg = packageName
        module.log(Log.INFO, TAG, "installBaseHooks in $targetPkg")

        // Path A (primary): BundleUtils.createIsolatedSplitContext(Context, String)
        runCatching {
            val buCls = baseClassLoader.loadClass(BUNDLE_UTILS)
            val m = buCls.getDeclaredMethod("createIsolatedSplitContext", Context::class.java, String::class.java)
            runCatching { module.deoptimize(m) }
            module.hook(m)
                .setId("phantomfetch.chrome.bundleutils")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    try {
                        val splitName = chain.getArg(1) as? String
                        val ctx = res as? Context
                        if (ctx != null) {
                            captureContext(ctx)
                            if (splitName != null && splitName.contains("chrome", ignoreCase = true)) {
                                installSplitHooks(module, ctx, ctx.classLoader, "BundleUtils($splitName)")
                            }
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "BundleUtils hook err: ${t.message}")
                    }
                    res
                }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip $BUNDLE_UTILS: ${it.javaClass.simpleName}: ${it.message}")
        }

        // Track foreground Activity in onCreate and onResume (WeakReference, never leaks).
        runCatching {
            val onCreate = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
            module.hook(onCreate)
                .setId("phantomfetch.chrome.activity.create")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val out = chain.proceed()
                    try {
                        val act = chain.thisObject as? Activity
                        if (act != null && !act.isFinishing && !act.isDestroyed) {
                            captureContext(act)
                            activeActivityRef.set(WeakReference(act))
                            if (!splitHooksInstalled.get()) {
                                val cl = act.classLoader
                                if (runCatching { cl.loadClass(DOWNLOAD_INFO) }.isSuccess) {
                                    installSplitHooks(module, act.applicationContext ?: act, cl, "Activity(${act.javaClass.simpleName})")
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "Activity.onCreate err: ${t.message}")
                    }
                    out
                }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip Activity.onCreate: ${it.message}")
        }

        runCatching {
            val onResume = Activity::class.java.getDeclaredMethod("onResume")
            module.hook(onResume)
                .setId("phantomfetch.chrome.activity.resume")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val out = chain.proceed()
                    try {
                        val act = chain.thisObject as? Activity
                        if (act != null && !act.isFinishing && !act.isDestroyed) {
                            captureContext(act)
                            activeActivityRef.set(WeakReference(act))
                        }
                    } catch (_: Throwable) {
                    }
                    out
                }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip Activity.onResume: ${it.message}")
        }

        // Suppress Chrome's transient "Download paused" notification while our dialog/handoff is active.
        runCatching {
            val notifyMethod = NotificationManager::class.java.getDeclaredMethod(
                "notify",
                String::class.java,
                Int::class.javaPrimitiveType,
                Notification::class.java,
            )
            runCatching {
                module.deoptimize(
                    NotificationManager::class.java.getDeclaredMethod(
                        "notify",
                        Int::class.javaPrimitiveType,
                        Notification::class.java,
                    ),
                )
            }
            module.hook(notifyMethod)
                .setId("phantomfetch.chrome.notif.suppress")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    try {
                        if (shouldSuppressDownloadNotif(module, chain)) {
                            return@intercept null
                        }
                    } catch (_: Throwable) {
                    }
                    chain.proceed()
                }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip NotificationManager.notify: ${it.message}")
        }
    }

    private fun shouldSuppressDownloadNotif(module: XposedModule, chain: XposedInterface.Chain): Boolean {
        if (mutedGuids.isEmpty()) return false
        val now = System.currentTimeMillis()
        mutedGuids.entries.removeIf { it.value < now }
        if (mutedGuids.isEmpty()) {
            mutedNamesByGuid.clear()
            return false
        }
        val tag = chain.getArg(0) as? String
        val id = chain.getArg(1) as? Int ?: return false
        val notif = chain.getArg(2) as? Notification ?: return false
        if (tag != null || id < 1_000_000) return false
        val ch = notif.channelId.orEmpty()
        if (!ch.contains("download", ignoreCase = true)) return false

        val extras = notif.extras
        val title = extras?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().lowercase()
        val text = extras?.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().lowercase()
        val sub = extras?.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString().orEmpty().lowercase()
        val combined = "$title $text $sub"

        val isPausedLike = combined.contains("приостан") ||
            combined.contains("пауз") ||
            combined.contains("paused") ||
            combined.contains("ожида") ||
            combined.contains("pending")
        val matchesMutedName = mutedNamesByGuid.values.any { name ->
            val key = name.lowercase().take(16)
            key.length >= 4 && title.contains(key)
        }
        val inPauseBurst = now < pauseBurstUntilMs.get()
        if (!isPausedLike && !matchesMutedName && !inPauseBurst) return false

        if (loggedMutedNotifIds.size > 100) loggedMutedNotifIds.clear()
        if (loggedMutedNotifIds.add(id)) {
            runCatching { (chain.thisObject as? NotificationManager)?.cancel(id) }
            emit(module, "chrome notif_muted id=$id ch=$ch")
        }
        return true
    }

    private fun captureContext(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        appContextRef.compareAndSet(null, app)
        resolverRef.compareAndSet(null, app.contentResolver)
    }

    @Synchronized
    private fun installSplitHooks(
        module: XposedModule,
        context: Context,
        splitCl: ClassLoader,
        source: String,
    ) {
        if (splitHooksInstalled.get()) return
        if (runCatching { splitCl.loadClass(DOWNLOAD_INFO) }.isFailure) {
            emitMeta(module, "cl=$source NO DownloadInfo", append = false)
            return
        }
        splitHooksInstalled.set(true)
        splitClassLoaderRef = splitCl
        captureContext(context)
        ChromiumSessionHelper.warmUp(module, context)

        val pkgInfo = runCatching { context.packageManager.getPackageInfo(targetPkg, 0) }.getOrNull()
        val verName = pkgInfo?.versionName ?: "?"
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: -1L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: -1).toLong()
        }
        emitMeta(module, "ATTACH v$verName ($verCode) via $source phase=2", append = false)

        // Warm config cache once asynchronously so the first download has zero IPC delay.
        asyncPool.submit { refreshConfigNow(module) }

        // Hook 1: DownloadInfo.createDownloadInfo (23 params, @CalledByNative)
        hookAllByName(module, splitCl, DOWNLOAD_INFO, "createDownloadInfo") { method, chain ->
            val out = chain.proceed()
            try {
                val args = chain.args
                if (args.size >= 22) {
                    val guid = args[0] as? String ?: ""
                    val fileName = args[1] as? String ?: ""
                    val filePath = args[2] as? String ?: ""
                    val urlStr = extractGurl(module, args[3])
                    val mime = args[4] as? String ?: ""
                    val bytesRec = args[5] as? Long ?: -1L
                    val bytesTot = args[6] as? Long ?: -1L
                    val isIncognito = args[7] != null
                    val state = args[8] as? Int ?: -1
                    val isPaused = args[10] as? Boolean ?: false
                    val origStr = extractGurl(module, args[14])
                    val refStr = extractGurl(module, args[15])
                    val isTransient = args[21] as? Boolean ?: false

                    if (bytesTot > 0L) {
                        if (bytesTotalByUrl.size > 64) bytesTotalByUrl.clear()
                        if (urlStr.isNotBlank()) bytesTotalByUrl[urlStr] = bytesTot
                        if (origStr.isNotBlank()) bytesTotalByUrl[origStr] = bytesTot
                    }

                    val dedupKey = "$guid:$state:$isPaused:$isTransient"
                    if (seenGuidStates.size > 300) seenGuidStates.clear()
                    val firstTime = seenGuidStates.add(dedupKey)

                    if (state in 1..3 && guid.isNotBlank()) {
                        // Cancel any waiting prompt immediately so tiny files never flash a dialog over "Downloaded".
                        pendingPrompts.remove(guid)?.let { pending ->
                            if (pending.decidedOrShown.compareAndSet(false, true)) {
                                mutedGuids.remove(guid)
                                mutedNamesByGuid.remove(guid)
                                emit(module, "chrome skip=finished_fast st=$state mime=$mime url=${short(urlStr, 36)}")
                            }
                        }
                        if (state == 1) {
                            if (completedGuids.size > 200) completedGuids.clear()
                            completedGuids.add(guid)
                            dismissCompletedDialog(module, guid)
                            // Enrich byte size / filename ONLY on rows already adopted via publishDownload
                            // (never inserts replayed history items on Chrome startup).
                            if (!isIncognito && !isTransient &&
                                filePath.startsWith("content://media/external/downloads/") &&
                                bytesRec > 0L && filePath in adoptedUris
                            ) {
                                adoptChromeDownload(
                                    module = module,
                                    contentUri = filePath,
                                    meta = PublishedMeta(fileName, mime, urlStr.ifBlank { origStr }),
                                    bytesTotal = bytesRec,
                                    updateOnly = true,
                                )
                            }
                        }
                    }

                    if (state == 0 && !isTransient && !isIncognito && guid.isNotBlank()) {
                        if (isPaused) {
                            // Chrome confirmed PAUSE -> show dialog immediately!
                            pendingPrompts.remove(guid)?.let { pending ->
                                showPendingPrompt(module, guid, pending, via = "paused")
                            }
                        } else if (firstTime && bytesRec == 0L) {
                            val candidate = ChromeInterceptPolicy.DownloadCandidate(
                                guid = guid,
                                url = urlStr,
                                originalUrl = origStr,
                                referrer = refStr,
                                fileName = fileName.ifBlank { pendingNamesByUrl[urlStr] ?: pendingNamesByUrl[origStr].orEmpty() },
                                mimeType = mime,
                                bytesReceived = bytesRec,
                                bytesTotal = bytesTot,
                                state = state,
                                isIncognito = isIncognito,
                                isTransient = isTransient,
                                isPost = wasFormPost(urlStr) || wasFormPost(origStr),
                            )
                            handleFreshDownload(module, candidate)
                        }
                    }
                } else {
                    parseCreateDownloadInfoFallback(module, method, args)?.let { candidate ->
                        if (candidate.state == 0 && !candidate.isTransient && !candidate.isIncognito &&
                            candidate.guid.isNotBlank() && candidate.bytesReceived == 0L
                        ) {
                            val dedupKey = "${candidate.guid}:${candidate.state}:false:false"
                            if (seenGuidStates.size > 300) seenGuidStates.clear()
                            if (seenGuidStates.add(dedupKey)) {
                                handleFreshDownload(module, candidate)
                            }
                        }
                    } ?: emit(module, "chrome DI unexpected argc=${args.size} sig=${sig(method)}")
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "DI hook err: ${t.message}")
            }
            out
        }

        // Hook 2: DownloadCollectionBridge.createIntermediateUriForPublish (clean String filename/mime/url!)
        hookAllByName(module, splitCl, DOWNLOAD_COLLECTION, "createIntermediateUriForPublish") { _, chain ->
            val res = chain.proceed()
            try {
                val a = chain.args
                val name = a.getOrNull(0) as? String ?: ""
                val mime = a.getOrNull(1) as? String ?: ""
                val orig = a.getOrNull(2) as? String ?: ""
                val uriStr = res?.toString().orEmpty()
                if (uriStr.startsWith("content://media/external/downloads/")) {
                    if (pendingPublishedByUri.size > 64) pendingPublishedByUri.clear()
                    pendingPublishedByUri[uriStr] = PublishedMeta(name = name, mime = mime, origUrl = orig)
                }
                if (name.isNotBlank() && orig.isNotBlank()) {
                    if (pendingNamesByUrl.size > 64) pendingNamesByUrl.clear()
                    pendingNamesByUrl[orig] = name
                    updateOpenDialogFileName(orig, name)
                }
            } catch (_: Throwable) {
            }
            res
        }

        // Defer Chrome's duplicate/location dialog while our PhantomFetch prompt is active
        // so the user never sees two stacked dialogs.
        hookAllByName(module, splitCl, DOWNLOAD_DIALOG, "showDialog") { method, chain ->
            val shouldDefer = replayingDownloadDialog.get() != true && (
                pendingPrompts.isNotEmpty() ||
                    openDialogs.isNotEmpty() ||
                    System.currentTimeMillis() < promptInFlightUntilMs.get()
                )
            if (shouldDefer) {
                val bridge = chain.thisObject
                if (bridge != null) {
                    deferredDownloadDialogs.add(
                        DeferredDialog(
                            bridgeRef = WeakReference(bridge),
                            method = method,
                            args = chain.args.toTypedArray(),
                        ),
                    )
                    emit(module, "chrome dlg=DownloadDialog deferred")
                    return@hookAllByName null
                }
            }
            emit(module, "chrome dlg=DownloadDialog")
            chain.proceed()
        }
        hookAllByName(module, splitCl, DUPLICATE_DIALOG, "showDialog") { method, chain ->
            val shouldDefer = replayingDownloadDialog.get() != true && (
                pendingPrompts.isNotEmpty() ||
                    openDialogs.isNotEmpty() ||
                    System.currentTimeMillis() < promptInFlightUntilMs.get()
                )
            if (shouldDefer) {
                val bridge = chain.thisObject
                if (bridge != null) {
                    deferredDownloadDialogs.add(
                        DeferredDialog(
                            bridgeRef = WeakReference(bridge),
                            method = method,
                            args = chain.args.toTypedArray(),
                        ),
                    )
                    emit(module, "chrome dlg=DuplicateDialog deferred")
                    return@hookAllByName null
                }
            }
            emit(module, "chrome dlg=DuplicateDialog")
            chain.proceed()
        }
        hookAllByName(module, splitCl, DOWNLOAD_MANAGER_SVC, "openDownloadsPage") { method, chain ->
            val params = method.parameterTypes
            val src = chain.args.lastOrNull() as? Int
            val handling = pendingPrompts.isNotEmpty() || openDialogs.isNotEmpty() ||
                System.currentTimeMillis() < promptInFlightUntilMs.get()
            if (params.isNotEmpty() && params.last() == Int::class.javaPrimitiveType &&
                src == DOWNLOAD_OPEN_SOURCE_EXTERNAL_APP && handling
            ) {
                emit(module, "chrome openDownloadsPage suppressed")
                return@hookAllByName null
            }
            chain.proceed()
        }
        hookAllByName(module, splitCl, DANGEROUS_DIALOG, "showDialog") { _, chain ->
            emit(module, "chrome dlg=DangerousDialog")
            chain.proceed()
        }
        installPostNavigationGuard(module, splitCl)
        hookAllByName(module, splitCl, DOWNLOAD_COLLECTION, "publishDownload") { _, chain ->
            val res = chain.proceed()
            try {
                val intermediateUri = chain.args.getOrNull(0)?.toString().orEmpty()
                val finalUri = res?.toString().orEmpty()
                if (finalUri.startsWith("content://media/external/downloads/")) {
                    val meta = pendingPublishedByUri.remove(intermediateUri) ?: pendingPublishedByUri.remove(finalUri)
                    val knownBytes = meta?.let { bytesTotalByUrl[it.origUrl] } ?: -1L
                    adoptChromeDownload(module, finalUri, meta, bytesTotal = knownBytes, updateOnly = false)
                } else {
                    emit(module, "chrome publish=${short(finalUri, 42)}")
                }
            } catch (_: Throwable) {
            }
            res
        }

        // Log presence of key anchors once into chrome_meta (no invocation).
        dumpSignatures(module, splitCl, DOWNLOAD_BROADCAST_MGR, listOf("onStartCommand"))
        dumpSignatures(module, splitCl, DOWNLOAD_MANAGER_SVC, listOf("onDownloadItemCreated"))
        runCatching {
            val ddb = splitCl.loadClass(DOWNLOAD_DIALOG)
            val info = ddb.declaredMethods.joinToString(" ") { "${it.name}(${sig(it)}):${it.returnType.simpleName}" }
            emitMeta(module, "DDB $info")
        }
    }

    private fun handleFreshDownload(module: XposedModule, c: ChromeInterceptPolicy.DownloadCandidate) {
        if (promptedGuids.size > 200) promptedGuids.clear()
        if (!promptedGuids.add(c.guid)) return

        asyncPool.submit {
            try {
                val now = System.currentTimeMillis()
                if (now - cachedConfigAtMs.get() > CONFIG_TTL_MS) {
                    refreshConfigNow(module)
                }
                val cfg = cachedConfig.get()
                val skip = ChromeInterceptPolicy.skipReason(c, cfg, System.currentTimeMillis())
                if (skip != null) {
                    emit(module, "chrome skip=$skip mime=${c.mimeType} b=${c.bytesTotal} url=${short(c.url, 44)}")
                    return@submit
                }
                if (c.guid in completedGuids) {
                    emit(module, "chrome skip=already_completed url=${short(c.url, 44)}")
                    return@submit
                }
                val act = activeActivityRef.get()?.get()
                if (act == null || act.isFinishing || act.isDestroyed) {
                    emit(module, "chrome skip=no_activity url=${short(c.url, 44)}")
                    return@submit
                }

                // Register pending prompt BEFORE sending PAUSE so we never miss the isPaused=true callback.
                val pending = PendingPrompt(AtomicReference(c))
                pendingPrompts[c.guid] = pending
                promptInFlightUntilMs.set(System.currentTimeMillis() + 2_500L)
                if (c.fileName.isNotBlank()) {
                    mutedNamesByGuid[c.guid] = c.fileName
                }
                val pausedOk = sendChromeDownloadCommand(module, ACTION_CHROME_PAUSE, c.guid)
                if (!pausedOk) {
                    pendingPrompts.remove(c.guid)
                    pending.decidedOrShown.set(true)
                    promptInFlightUntilMs.set(0L)
                    replayDeferredDownloadDialogs(module)
                    emit(module, "chrome skip=pause_failed url=${short(c.url, 44)}")
                    return@submit
                }

                // Fallback timer in case Chrome pauses without re-emitting createDownloadInfo(isPaused=true).
                scheduler.schedule({
                    if (pendingPrompts.remove(c.guid) != null) {
                        showPendingPrompt(module, c.guid, pending, via = "timer")
                    }
                }, PAUSE_CONFIRM_WAIT_MS, TimeUnit.MILLISECONDS)
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "handleFreshDownload err: ${t.message}")
            }
        }
    }

    private fun showPendingPrompt(
        module: XposedModule,
        guid: String,
        pending: PendingPrompt,
        via: String,
    ) {
        if (!pending.decidedOrShown.compareAndSet(false, true)) return
        val c = pending.candidateRef.get()
        if (guid in completedGuids) {
            mutedGuids.remove(guid)
            mutedNamesByGuid.remove(guid)
            emit(module, "chrome skip=completed_before_show via=$via")
            return
        }
        val act = activeActivityRef.get()?.get()
        if (act == null || act.isFinishing || act.isDestroyed) {
            sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, guid)
            emit(module, "chrome skip=no_activity_at_show via=$via")
            return
        }
        emit(module, "chrome prompt via=$via mime=${c.mimeType} b=${c.bytesTotal} url=${short(c.url, 40)}")
        act.runOnUiThread {
            if (act.isFinishing || act.isDestroyed || guid in completedGuids) {
                if (guid !in completedGuids) {
                    sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, guid)
                } else {
                    mutedGuids.remove(guid)
                    mutedNamesByGuid.remove(guid)
                }
                return@runOnUiThread
            }
            showInterceptDialog(module, act, pending.candidateRef.get())
        }
    }

    private fun showInterceptDialog(
        module: XposedModule,
        activity: Activity,
        c: ChromeInterceptPolicy.DownloadCandidate,
    ) {
        val isDark = (activity.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES
        val bgColor = if (isDark) Color.parseColor("#1C1E26") else Color.parseColor("#FFFFFF")
        val primaryText = if (isDark) Color.parseColor("#F2F4F8") else Color.parseColor("#12141A")
        val secondaryText = if (isDark) Color.parseColor("#9BA3B4") else Color.parseColor("#5A6270")
        val accentColor = if (isDark) Color.parseColor("#76D1FF") else Color.parseColor("#0A66C2")
        val badgeBg = if (isDark) Color.parseColor("#253646") else Color.parseColor("#E6F2FF")

        fun dp(v: Int): Int = TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_DIP,
            v.toFloat(),
            activity.resources.displayMetrics,
        ).toInt()

        val initialName = ChromeInterceptPolicy.displayTitle(c.fileName, c.url, c.mimeType, c.originalUrl)
        val latestFileName = AtomicReference(
            if (com.neuromaniac.phantomfetch.data.FilenameSanitizer.hasMeaningfulName(c.fileName, c.url, c.originalUrl)) {
                initialName
            } else {
                ""
            },
        )
        val decided = AtomicBoolean(false)

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(22), dp(20), dp(22), dp(12))
            background = GradientDrawable().apply {
                setColor(bgColor)
                cornerRadius = dp(20).toFloat()
            }
        }

        val headerRow = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        val heading = TextView(activity).apply {
            text = "Скачать в PhantomFetch?"
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 17f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        val badge = TextView(activity).apply {
            text = ChromeInterceptPolicy.mimeBadge(initialName, c.mimeType)
            setTextColor(accentColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setPadding(dp(8), dp(3), dp(8), dp(3))
            background = GradientDrawable().apply {
                setColor(badgeBg)
                cornerRadius = dp(8).toFloat()
            }
        }
        headerRow.addView(heading)
        headerRow.addView(badge)
        root.addView(headerRow)

        val titleView = TextView(activity).apply {
            text = initialName
            setTextColor(primaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            maxLines = 2
            ellipsize = TextUtils.TruncateAt.MIDDLE
            setPadding(0, dp(12), 0, dp(4))
        }
        root.addView(titleView)

        val host = ChromeInterceptPolicy.hostOf(c.url).ifBlank { "ссылка" }
        val sizeText = ChromeInterceptPolicy.formatBytesRu(c.bytesTotal)
        val metaView = TextView(activity).apply {
            text = "$host • $sizeText"
            setTextColor(secondaryText)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 12.5f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
        }
        root.addView(metaView)

        val dangerColor = if (isDark) Color.parseColor("#FF8080") else Color.parseColor("#C62828")
        val dialogTheme = if (isDark) android.R.style.Theme_DeviceDefault_Dialog_Alert else android.R.style.Theme_DeviceDefault_Light_Dialog_Alert
        val dialog = AlertDialog.Builder(activity, dialogTheme)
            .setView(root)
            .setCancelable(true)
            .setPositiveButton("PhantomFetch") { _, _ ->
                if (decided.compareAndSet(false, true)) {
                    openDialogs.remove(c.guid)
                    promptInFlightUntilMs.set(0L)
                    deferredDownloadDialogs.clear()
                    val chosenName = latestFileName.get()
                    handoffToPhantomFetch(module, c.copy(fileName = chosenName))
                }
            }
            .setNegativeButton("В Chrome") { _, _ ->
                if (decided.compareAndSet(false, true)) {
                    openDialogs.remove(c.guid)
                    promptInFlightUntilMs.set(0L)
                    if (c.guid !in completedGuids) {
                        sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, c.guid)
                    }
                    replayDeferredDownloadDialogs(module)
                    emit(module, "chrome choice=keep_chrome url=${short(c.url, 40)}")
                }
            }
            .setNeutralButton("Отмена") { _, _ ->
                if (decided.compareAndSet(false, true)) {
                    openDialogs.remove(c.guid)
                    promptInFlightUntilMs.set(0L)
                    deferredDownloadDialogs.clear()
                    if (c.guid !in completedGuids) {
                        sendChromeDownloadCommand(module, ACTION_CHROME_CANCEL, c.guid)
                    } else {
                        mutedGuids.remove(c.guid)
                        mutedNamesByGuid.remove(c.guid)
                    }
                    emit(module, "chrome choice=cancel_all url=${short(c.url, 40)}")
                }
            }
            .create()
        dialog.setCanceledOnTouchOutside(false)

        // Android Back button -> full cancel (same as "Отмена"), never resume silently in Chrome.
        dialog.setOnCancelListener {
            openDialogs.remove(c.guid)
            if (decided.compareAndSet(false, true)) {
                promptInFlightUntilMs.set(0L)
                deferredDownloadDialogs.clear()
                if (c.guid !in completedGuids) {
                    sendChromeDownloadCommand(module, ACTION_CHROME_CANCEL, c.guid)
                } else {
                    mutedGuids.remove(c.guid)
                    mutedNamesByGuid.remove(c.guid)
                }
                emit(module, "chrome choice=back_cancel url=${short(c.url, 40)}")
            }
        }

        dialog.setOnDismissListener {
            openDialogs.remove(c.guid)
            if (decided.compareAndSet(false, true)) {
                promptInFlightUntilMs.set(0L)
                if (c.guid !in completedGuids) {
                    sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, c.guid)
                }
                replayDeferredDownloadDialogs(module)
                emit(module, "chrome choice=dismiss_resume url=${short(c.url, 40)}")
            }
        }

        openDialogs[c.guid] = OpenDialog(
            guid = c.guid,
            url = c.url,
            originalUrl = c.originalUrl,
            decided = decided,
            dialog = dialog,
            titleView = titleView,
            latestFileName = latestFileName,
            activityRef = WeakReference(activity),
        )

        runCatching {
            dialog.show()
            dialog.window?.setBackgroundDrawable(
                GradientDrawable().apply {
                    setColor(bgColor)
                    cornerRadius = dp(20).toFloat()
                },
            )
            listOf(
                AlertDialog.BUTTON_POSITIVE to accentColor,
                AlertDialog.BUTTON_NEGATIVE to primaryText,
                AlertDialog.BUTTON_NEUTRAL to dangerColor,
            ).forEach { (which, color) ->
                dialog.getButton(which)?.apply {
                    setTextColor(color)
                    isAllCaps = false
                    setTextSize(TypedValue.COMPLEX_UNIT_SP, 13.5f)
                    maxLines = 1
                }
            }
        }.onFailure { err ->
            openDialogs.remove(c.guid)
            promptInFlightUntilMs.set(0L)
            if (decided.compareAndSet(false, true) && c.guid !in completedGuids) {
                sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, c.guid)
            }
            replayDeferredDownloadDialogs(module)
            module.log(Log.WARN, TAG, "dialog show err: ${err.message}")
            return
        }

        // Auto-resume Chrome if user ignores the dialog for 20s.
        scheduler.schedule({
            if (decided.compareAndSet(false, true)) {
                openDialogs.remove(c.guid)
                promptInFlightUntilMs.set(0L)
                activity.runOnUiThread { runCatching { dialog.dismiss() } }
                if (c.guid !in completedGuids) {
                    sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, c.guid)
                }
                replayDeferredDownloadDialogs(module)
                emit(module, "chrome choice=timeout_resume url=${short(c.url, 40)}")
            }
        }, DIALOG_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    }

    private fun replayDeferredDownloadDialogs(module: XposedModule) {
        val act = activeActivityRef.get()?.get() ?: run {
            deferredDownloadDialogs.clear()
            return
        }
        while (true) {
            val d = deferredDownloadDialogs.poll() ?: break
            val bridge = d.bridgeRef.get() ?: continue
            act.runOnUiThread {
                replayingDownloadDialog.set(true)
                try {
                    d.method.invoke(bridge, *d.args)
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "replay DownloadDialog err: ${t.message}")
                } finally {
                    replayingDownloadDialog.set(false)
                }
            }
        }
    }

    private fun updateOpenDialogFileName(matchUrl: String, newName: String) {
        pendingPrompts.forEach { (guid, pending) ->
            val cur = pending.candidateRef.get()
            if (cur.url == matchUrl || cur.originalUrl == matchUrl) {
                pending.candidateRef.set(cur.copy(fileName = newName))
                mutedNamesByGuid[guid] = newName
            }
        }
        if (openDialogs.isEmpty()) return
        openDialogs.values.forEach { entry ->
            if (entry.url == matchUrl || entry.originalUrl == matchUrl) {
                val curName = entry.latestFileName.get()
                val newIsOpaque = com.neuromaniac.phantomfetch.data.FilenameSanitizer.looksLikeOpaqueId(newName)
                val curIsGood = curName.isNotBlank() && !com.neuromaniac.phantomfetch.data.FilenameSanitizer.looksLikeOpaqueId(curName)
                if (newIsOpaque && curIsGood) return@forEach
                entry.latestFileName.set(newName)
                mutedNamesByGuid[entry.guid] = newName
                entry.activityRef.get()?.runOnUiThread {
                    runCatching { entry.titleView.text = newName }
                }
            }
        }
    }

    private fun dismissCompletedDialog(module: XposedModule, guid: String) {
        mutedGuids.remove(guid)
        mutedNamesByGuid.remove(guid)
        val entry = openDialogs.remove(guid) ?: return
        if (entry.decided.compareAndSet(false, true)) {
            entry.activityRef.get()?.runOnUiThread {
                runCatching { entry.dialog.dismiss() }
            }
            emit(module, "chrome race=completed_before_choice")
        }
    }

    private fun handoffToPhantomFetch(module: XposedModule, c: ChromeInterceptPolicy.DownloadCandidate) {
        asyncPool.submit {
            val resolver = resolverRef.get()
            if (resolver == null) {
                resumeWithToast(module, c.guid, "PhantomFetch недоступен — качаю в Chrome")
                return@submit
            }
            val session = appContextRef.get()?.let { appCtx ->
                ChromiumSessionHelper.readSession(
                    module = module,
                    appContext = appCtx,
                    activity = activeActivityRef.get()?.get(),
                    classLoader = splitClassLoaderRef,
                    url = c.url,
                    isIncognito = c.isIncognito,
                )
            }
            val headers = JSONObject().apply {
                if (c.referrer.startsWith("http://") || c.referrer.startsWith("https://")) {
                    put("Referer", c.referrer)
                }
                session?.userAgent?.takeIf { it.isNotBlank() }?.let { put("User-Agent", it) }
                session?.cookies?.takeIf { it.isNotBlank() }?.let { put("Cookie", it) }
            }
            val resp = runCatching {
                resolver.call(
                    BRIDGE_URI,
                    "enqueue",
                    null,
                    Bundle().apply {
                        putString("uri", c.url)
                        putString("original_url", c.originalUrl)
                        putString("title", c.fileName)
                        putString("mime_type", c.mimeType)
                        putString("source_pkg", targetPkg)
                        putString("headers_json", headers.toString())
                    },
                )
            }.getOrNull()

            val accepted = resp?.getBoolean("accepted", false) == true
            val taskId = resp?.getString("task_id").orEmpty()
            if (!accepted || taskId.isBlank()) {
                val reason = resp?.getString("reason") ?: "bridge_err"
                emit(module, "chrome enqueue FAIL reason=$reason")
                resumeWithToast(module, c.guid, "Не удалось передать — качаю в Chrome")
                return@submit
            }

            showToast("Передано в PhantomFetch")
            emit(module, "chrome handoff ok id=${taskId.take(8)} pkg=$targetPkg ck=${session?.cookieCount ?: 0} ua=${if (!session?.userAgent.isNullOrBlank()) 1 else 0} name=${short(c.fileName, 22)}")

            // Keep Chrome paused briefly and verify task didn't immediately hit HTTP 401/403.
            scheduler.schedule({
                checkHandoffHealth(module, c.guid, taskId, isFinalCheck = false)
            }, FALLBACK_CHECK_EARLY_MS, TimeUnit.MILLISECONDS)
        }
    }

    private fun checkHandoffHealth(
        module: XposedModule,
        guid: String,
        taskId: String,
        isFinalCheck: Boolean,
    ) {
        asyncPool.submit {
            val resolver = resolverRef.get() ?: run {
                if (guid !in completedGuids) sendChromeDownloadCommand(module, ACTION_CHROME_CANCEL, guid)
                return@submit
            }
            val resp = runCatching {
                resolver.call(
                    BRIDGE_URI,
                    "get_task_state",
                    null,
                    Bundle().apply { putString("task_id", taskId) },
                )
            }.getOrNull()

            val status = resp?.getString("status").orEmpty()
            val downloaded = resp?.getLong("downloaded_bytes", 0L) ?: 0L
            val fallback = resp?.getBoolean("fallback_to_chrome", false) == true
            val errMsg = resp?.getString("error_message").orEmpty()

            if (fallback) {
                if (guid !in completedGuids) {
                    resumeWithToast(module, guid, "Нужна авторизация сайта — качаю в Chrome")
                }
                emit(module, "chrome fallback=resume err=${short(errMsg, 44)}")
                return@submit
            }

            if (!isFinalCheck && (status == "QUEUED" || status == "RUNNING") && downloaded <= 0L) {
                scheduler.schedule({
                    checkHandoffHealth(module, guid, taskId, isFinalCheck = true)
                }, FALLBACK_CHECK_LATE_MS - FALLBACK_CHECK_EARLY_MS, TimeUnit.MILLISECONDS)
                return@submit
            }

            if (guid !in completedGuids) {
                sendChromeDownloadCommand(module, ACTION_CHROME_CANCEL, guid)
            }
            emit(module, "chrome handoff confirmed status=$status bytes=$downloaded")
        }
    }

    private fun resumeWithToast(module: XposedModule, guid: String, toast: String) {
        if (guid !in completedGuids) {
            sendChromeDownloadCommand(module, ACTION_CHROME_RESUME, guid)
        }
        showToast(toast)
    }

    private fun showToast(msg: String) {
        val ctx = activeActivityRef.get()?.get() ?: appContextRef.get() ?: return
        val act = activeActivityRef.get()?.get()
        if (act != null && !act.isFinishing && !act.isDestroyed) {
            act.runOnUiThread {
                runCatching { Toast.makeText(act, msg, Toast.LENGTH_SHORT).show() }
            }
        } else {
            runCatching {
                android.os.Handler(android.os.Looper.getMainLooper()).post {
                    runCatching { Toast.makeText(ctx, msg, Toast.LENGTH_SHORT).show() }
                }
            }
        }
    }

    private fun sendChromeDownloadCommand(module: XposedModule, action: String, guid: String): Boolean {
        val ctx = appContextRef.get() ?: activeActivityRef.get()?.get()?.applicationContext ?: return false
        val shortAction = action.substringAfterLast('.')
        val now = System.currentTimeMillis()
        when (action) {
            ACTION_CHROME_PAUSE -> {
                mutedGuids[guid] = now + 35_000L
                pauseBurstUntilMs.set(now + 4_000L)
            }
            ACTION_CHROME_RESUME -> {
                mutedGuids.remove(guid)
                mutedNamesByGuid.remove(guid)
                pauseBurstUntilMs.set(0L)
            }
            ACTION_CHROME_CANCEL -> {
                mutedGuids[guid] = now + 1_500L
                pauseBurstUntilMs.set(now + 1_500L)
            }
        }
        val ok = runCatching {
            val intent = Intent(action).apply {
                component = ComponentName(targetPkg, DOWNLOAD_BROADCAST_MGR)
                putExtra(EXTRA_CONTENTID_NS, LEGACY_DOWNLOAD_NS)
                putExtra(EXTRA_CONTENTID_ID, guid)
                putExtra(EXTRA_IS_OTR, false)
            }
            val comp = ctx.startService(intent)
            module.log(Log.INFO, TAG, "cmd=$shortAction ok=${comp != null} guid=${guid.take(8)}")
            comp != null
        }.getOrElse { err ->
            emit(module, "chrome cmd=$shortAction err=${err.javaClass.simpleName}:${err.message}")
            false
        }
        if (!ok && action == ACTION_CHROME_PAUSE) {
            mutedGuids.remove(guid)
            mutedNamesByGuid.remove(guid)
        }
        return ok
    }

    private fun adoptChromeDownload(
        module: XposedModule,
        contentUri: String,
        meta: PublishedMeta?,
        bytesTotal: Long,
        updateOnly: Boolean,
    ) {
        if (!updateOnly) {
            if (adoptedUris.size > 200) adoptedUris.clear()
            if (!adoptedUris.add(contentUri)) return
        }
        asyncPool.submit {
            val resolver = resolverRef.get() ?: return@submit
            if (!updateOnly && System.currentTimeMillis() - cachedConfigAtMs.get() > CONFIG_TTL_MS) {
                refreshConfigNow(module)
            }
            if (!cachedConfig.get().chromeAdoptEnabled) return@submit
            val resp = runCatching {
                resolver.call(
                    BRIDGE_URI,
                    "adopt_chrome_download",
                    null,
                    Bundle().apply {
                        putString("content_uri", contentUri)
                        putString("title", meta?.name.orEmpty())
                        putString("mime_type", meta?.mime.orEmpty())
                        putString("url", meta?.origUrl.orEmpty())
                        putString("source_pkg", targetPkg)
                        putLong("bytes_total", bytesTotal)
                        putBoolean("update_only", updateOnly)
                    },
                )
            }.getOrNull()
            if (!updateOnly) {
                val adopted = resp?.getBoolean("adopted", false) == true
                val name = resp?.getString("file_name").orEmpty().ifBlank { meta?.name.orEmpty() }
                val bytes = resp?.getLong("bytes", -1L) ?: -1L
                val reason = resp?.getString("reason").orEmpty()
                if (adopted) {
                    emit(module, "chrome adopted name=${short(name, 28)} b=$bytes")
                } else {
                    emit(module, "chrome adopt_skip=$reason uri=${short(contentUri, 38)}")
                }
            }
        }
    }

    private fun refreshConfigNow(module: XposedModule) {
        val resolver = resolverRef.get() ?: return
        runCatching {
            val b = resolver.call(BRIDGE_URI, "get_config", null, null) ?: return
            cachedConfig.set(
                ChromeInterceptPolicy.ChromeConfig(
                    interceptEnabled = b.getBoolean("enabled", false),
                    chromeEnabled = b.getBoolean("chrome_enabled", false),
                    chromeAdoptEnabled = b.getBoolean("chrome_adopt_enabled", true),
                    pauseUntilMs = b.getLong("pause_until_ms", 0L),
                    minSizeBytes = b.getLong("min_size_bytes", 128L * 1024L),
                ),
            )
            cachedConfigAtMs.set(System.currentTimeMillis())
        }.onFailure {
            module.log(Log.WARN, TAG, "get_config err: ${it.message}")
            cachedConfig.set(ChromeInterceptPolicy.ChromeConfig())
        }
    }

    private fun dumpSignatures(
        module: XposedModule,
        cl: ClassLoader,
        className: String,
        methodNames: List<String>,
    ) {
        val cls = runCatching { cl.loadClass(className) }.getOrNull()
        if (cls == null) {
            emitMeta(module, "MISS ${className.substringAfterLast('.')}")
            return
        }
        val shortCls = className.substringAfterLast('.')
        val methods = runCatching { cls.declaredMethods.toList() }.getOrElse {
            emitMeta(module, "ERR $shortCls.declaredMethods:${it.javaClass.simpleName}")
            return
        }
        for (mn in methodNames) {
            val found = methods.filter { it.name == mn }
            if (found.isEmpty()) {
                emitMeta(module, "MISS $shortCls.$mn")
            } else {
                found.forEach { m -> emitMeta(module, "SIG $shortCls.$mn(${sig(m)})") }
            }
        }
    }

    private fun hookAllByName(
        module: XposedModule,
        cl: ClassLoader,
        className: String,
        methodName: String,
        handler: (Method, XposedInterface.Chain) -> Any?,
    ) {
        runCatching {
            val cls = cl.loadClass(className)
            val shortCls = className.substringAfterLast('.')
            cls.declaredMethods.filter { it.name == methodName }.forEach { method ->
                runCatching { module.deoptimize(method) }
                module.hook(method)
                    .setId("phantomfetch.chrome.$shortCls.$methodName.${sig(method).hashCode()}")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain -> handler(method, chain) }
            }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip hook $className.$methodName: ${it.message}")
        }
    }

    /**
     * Read-only GURL extractor: ONLY reads non-static Java String fields (pure memory read).
     * Never invokes arbitrary R8-renamed methods on GURL to avoid native CHECK/SIGABRT crashes.
     */
    private fun extractGurl(module: XposedModule, obj: Any?): String {
        if (obj == null) return ""
        if (obj is String) return obj
        val cls = obj.javaClass

        cachedGurlField.get()?.let { field ->
            val v = runCatching { field.get(obj) as? String }.getOrNull()
            if (v != null) return v
        }

        val strFields = runCatching {
            generateSequence<Class<*>>(cls) { it.superclass }
                .takeWhile { it != Any::class.java }
                .flatMap { it.declaredFields.asSequence() }
                .filter { it.type == String::class.java && !Modifier.isStatic(it.modifiers) }
                .toList()
        }.getOrDefault(emptyList())

        if (gurlFieldsLogged.compareAndSet(false, true)) {
            emitMeta(module, "GURL cls=${cls.name} strF=${strFields.map { it.name }}")
        }

        var bestField: Field? = null
        var bestVal = ""
        for (f in strFields) {
            val v = runCatching {
                f.isAccessible = true
                f.get(obj) as? String
            }.getOrNull().orEmpty()
            if (isUrlLike(v) && v.length > bestVal.length) {
                bestField = f
                bestVal = v
            }
        }
        if (bestField != null) {
            if (cachedGurlField.compareAndSet(null, bestField) && gurlSpecChecked.compareAndSet(false, true)) {
                emitMeta(module, "GURL_FIELD=${bestField.name}")
            }
            return bestVal
        }
        return ""
    }

    /**
     * Tracks POST navigations via NavigationHandle (adapted from Najip/DownRoute, GPL-3.0).
     * Downloads returned from form submissions cannot be re-fetched with GET.
     */
    private fun installPostNavigationGuard(module: XposedModule, cl: ClassLoader) {
        runCatching {
            val handleCls = cl.loadClass(NAVIGATION_HANDLE)
            val startMethod = handleCls.declaredMethods.filter { it.name == "didStart" }
                .maxByOrNull { it.parameterTypes.size }
                ?: handleCls.declaredMethods.filter { it.name == "initialize" }
                    .maxByOrNull { it.parameterTypes.size }
                ?: return
            val urlInStart = startMethod.name == "initialize"
            val types = startMethod.parameterTypes
            val postIdx = ChromiumCookieRules.postFlagIndex(types.map { it.simpleName })
            if (postIdx < 0) return
            val gurlIdx = types.indexOfFirst { it.simpleName == "GURL" }
            if (!urlInStart) {
                for (ctor in handleCls.declaredConstructors) {
                    val cg = ctor.parameterTypes.indexOfFirst { it.simpleName == "GURL" }
                    if (cg < 0) continue
                    module.hook(ctor)
                        .setId("phantomfetch.chrome.navhandle.ctor.${ctor.parameterTypes.size}")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val out = chain.proceed()
                            runCatching {
                                val u = extractGurl(module, chain.args.getOrNull(cg))
                                val self = chain.thisObject
                                if (u.isNotBlank() && self != null) navHandleUrls[self] = u
                            }
                            out
                        }
                }
            }
            module.hook(startMethod)
                .setId("phantomfetch.chrome.navhandle.${startMethod.name}")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    runCatching {
                        val isPost = chain.args.getOrNull(postIdx) == true
                        if (isPost) {
                            val u = if (urlInStart && gurlIdx >= 0) {
                                extractGurl(module, chain.args.getOrNull(gurlIdx))
                            } else {
                                chain.thisObject?.let { navHandleUrls[it] }.orEmpty()
                            }
                            if (u.isNotBlank()) {
                                synchronized(recentPostUrls) {
                                    recentPostUrls[u] = System.currentTimeMillis()
                                }
                            }
                        }
                    }
                    chain.proceed()
                }
            emitMeta(module, "POST_GUARD OK via ${startMethod.name} postIdx=$postIdx")
        }.onFailure {
            module.log(Log.INFO, TAG, "POST guard unavailable: ${it.message}")
        }
    }

    private fun wasFormPost(url: String): Boolean {
        if (url.isBlank()) return false
        synchronized(recentPostUrls) {
            val t = recentPostUrls[url] ?: return false
            return System.currentTimeMillis() - t < POST_MEMORY_MS
        }
    }

    /**
     * Type-and-order fallback for createDownloadInfo across Chromium/Brave/Cromite versions
     * (adapted from Najip/DownRoute ChromiumEngine.parse, GPL-3.0).
     */
    private fun parseCreateDownloadInfoFallback(
        module: XposedModule,
        method: Method,
        args: List<Any?>,
    ): ChromeInterceptPolicy.DownloadCandidate? {
        val types = method.parameterTypes
        if (types.isEmpty() || args.isEmpty()) return null
        val strings = ArrayList<String>()
        val urls = ArrayList<String>()
        val longs = ArrayList<Long>()
        var firstInt = -1
        var hasOtr = false
        for (i in 0 until minOf(types.size, args.size)) {
            val t = types[i]
            val v = args[i]
            val simple = t.simpleName
            when {
                t == String::class.java -> strings.add(v as? String ?: "")
                simple == "GURL" -> urls.add(extractGurl(module, v))
                t == Long::class.javaPrimitiveType -> longs.add(v as? Long ?: -1L)
                t == Int::class.javaPrimitiveType && firstInt == -1 -> firstInt = v as? Int ?: -1
                simple.equals("OtrProfileId", ignoreCase = true) -> if (v != null) hasOtr = true
            }
        }
        val guid = strings.getOrNull(0).orEmpty()
        val fileName = strings.getOrNull(1).orEmpty()
        val mime: String
        val url: String
        val origUrl: String
        val refUrl: String
        if (urls.isNotEmpty()) {
            mime = strings.getOrNull(3).orEmpty()
            url = urls.getOrNull(0).orEmpty()
            origUrl = urls.getOrNull(1).orEmpty()
            refUrl = urls.getOrNull(2).orEmpty()
        } else {
            url = strings.getOrNull(3).orEmpty()
            mime = strings.getOrNull(4).orEmpty()
            origUrl = strings.getOrNull(5).orEmpty()
            refUrl = strings.getOrNull(6).orEmpty()
        }
        if (guid.isBlank() || url.isBlank()) return null
        return ChromeInterceptPolicy.DownloadCandidate(
            guid = guid,
            url = url,
            originalUrl = origUrl,
            referrer = refUrl,
            fileName = fileName.ifBlank { pendingNamesByUrl[url] ?: pendingNamesByUrl[origUrl].orEmpty() },
            mimeType = mime,
            bytesReceived = longs.getOrNull(0) ?: -1L,
            bytesTotal = longs.getOrNull(1) ?: -1L,
            state = firstInt,
            isIncognito = hasOtr,
            isTransient = false,
            isPost = wasFormPost(url) || wasFormPost(origUrl),
        )
    }

    private fun isUrlLike(v: String): Boolean =
        v.startsWith("http://") || v.startsWith("https://") ||
            v.startsWith("blob:") || v.startsWith("data:") || v.startsWith("magnet:")

    private fun sig(method: Method): String =
        method.parameterTypes.joinToString(",") { it.simpleName }

    private fun short(s: String, max: Int): String =
        if (s.length <= max) s else s.take(max - 1) + "…"

    private fun emitMeta(module: XposedModule, msg: String, append: Boolean = true) {
        module.log(Log.INFO, TAG, "META: $msg")
        val resolver = resolverRef.get() ?: return
        asyncPool.submit {
            try {
                resolver.call(
                    BRIDGE_URI,
                    "record_chrome_meta",
                    null,
                    Bundle().apply {
                        putString("text", msg)
                        putBoolean("append", append)
                    },
                )
            } catch (_: Throwable) {
            }
        }
    }

    private fun emit(module: XposedModule, msg: String) {
        module.log(Log.INFO, TAG, msg)
        val resolver = resolverRef.get() ?: return
        asyncPool.submit {
            try {
                resolver.call(BRIDGE_URI, "record_hook_event", null, Bundle().apply { putString("msg", msg) })
            } catch (_: Throwable) {
            }
        }
    }
}
