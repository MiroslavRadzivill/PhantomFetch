package com.neuromaniac.phantomfetch.xposed

import android.app.Activity
import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.webkit.CookieManager
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Method
import java.util.Collections
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Phase 1 read-only Chrome spike-logger (libxposed API 102).
 *
 * Strict safety guarantees:
 *  - Only active when processName == "com.android.chrome" (never renderer/GPU/network processes).
 *  - Zero interception: every hook returns chain.proceed() untouched.
 *  - Zero blocking on Chrome's UI thread: events are dispatched on a single daemon thread.
 *  - Try/catch + ExceptionMode.PROTECTIVE on every hook (fail-open).
 */
object ChromeHookSpike {
    const val CHROME_PKG = "com.android.chrome"
    private const val TAG = "PF-ChromeSpike"
    private val BRIDGE_URI: Uri = Uri.parse("content://com.neuromaniac.phantomfetch.bridge")

    private const val BUNDLE_UTILS = "org.chromium.base.BundleUtils"
    private const val DOWNLOAD_INFO = "org.chromium.chrome.browser.download.DownloadInfo"
    private const val DOWNLOAD_MANAGER_SVC = "org.chromium.chrome.browser.download.DownloadManagerService"
    private const val DOWNLOAD_COLLECTION = "org.chromium.components.download.DownloadCollectionBridge"
    private const val DOWNLOAD_CONTROLLER = "org.chromium.chrome.browser.download.DownloadController"
    private const val DANGEROUS_DIALOG = "org.chromium.chrome.browser.download.DangerousDownloadDialogBridge"
    private const val DOWNLOAD_DIALOG = "org.chromium.chrome.browser.download.DownloadDialogBridge"

    private val asyncPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pf-chrome-spike").apply { isDaemon = true }
    }
    private val baseHooksInstalled = AtomicBoolean(false)
    private val splitHooksInstalled = AtomicBoolean(false)
    private val cookieChecked = AtomicBoolean(false)
    private val gurlSpecChecked = AtomicBoolean(false)
    private val seenGuidStates = Collections.newSetFromMap(java.util.concurrent.ConcurrentHashMap<String, Boolean>())
    private val resolverRef = AtomicReference<ContentResolver?>(null)

    fun installBaseHooks(module: XposedModule, baseClassLoader: ClassLoader) {
        if (!baseHooksInstalled.compareAndSet(false, true)) return
        module.log(Log.INFO, TAG, "installBaseHooks in $CHROME_PKG")

        // Path A (primary): BundleUtils.createIsolatedSplitContext(Context, String)
        runCatching {
            val buCls = baseClassLoader.loadClass(BUNDLE_UTILS)
            val m = buCls.getDeclaredMethod("createIsolatedSplitContext", Context::class.java, String::class.java)
            runCatching { module.deoptimize(m) }
            module.hook(m)
                .setId("phantomfetch.chrome.spike.bundleutils")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val res = chain.proceed()
                    try {
                        val splitName = chain.getArg(1) as? String
                        val ctx = res as? Context
                        if (ctx != null && splitName != null) {
                            resolverRef.compareAndSet(null, ctx.contentResolver)
                            if (splitName.contains("chrome", ignoreCase = true)) {
                                installSplitHooks(module, ctx, ctx.classLoader, "BundleUtils($splitName)")
                            }
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "BundleUtils hook err: ${t.message}")
                    }
                    res
                }
            module.log(Log.INFO, TAG, "Hooked $BUNDLE_UTILS.createIsolatedSplitContext")
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip $BUNDLE_UTILS: ${it.javaClass.simpleName}: ${it.message}")
        }

        // Path B (fallback): Activity.onCreate(Bundle)
        runCatching {
            val actMethod = Activity::class.java.getDeclaredMethod("onCreate", Bundle::class.java)
            module.hook(actMethod)
                .setId("phantomfetch.chrome.spike.activity")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val out = chain.proceed()
                    try {
                        val act = chain.thisObject as? Activity
                        if (act != null) {
                            resolverRef.compareAndSet(null, act.applicationContext?.contentResolver ?: act.contentResolver)
                            if (!splitHooksInstalled.get()) {
                                val cl = act.classLoader
                                val hasDI = runCatching { cl.loadClass(DOWNLOAD_INFO) }.isSuccess
                                if (hasDI) {
                                    installSplitHooks(module, act.applicationContext ?: act, cl, "Activity(${act.javaClass.simpleName})")
                                }
                            }
                        }
                    } catch (t: Throwable) {
                        module.log(Log.WARN, TAG, "Activity.onCreate hook err: ${t.message}")
                    }
                    out
                }
            module.log(Log.INFO, TAG, "Hooked Activity.onCreate fallback")
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip Activity.onCreate: ${it.message}")
        }
    }

    @Synchronized
    private fun installSplitHooks(
        module: XposedModule,
        context: Context,
        splitCl: ClassLoader,
        source: String,
    ) {
        if (splitHooksInstalled.get()) return
        val hasDI = runCatching { splitCl.loadClass(DOWNLOAD_INFO) }.isSuccess
        if (!hasDI) {
            emit(module, "chrome cl=$source NO DownloadInfo")
            return
        }
        splitHooksInstalled.set(true)

        val pkgInfo = runCatching { context.packageManager.getPackageInfo(CHROME_PKG, 0) }.getOrNull()
        val verName = pkgInfo?.versionName ?: "?"
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pkgInfo?.longVersionCode ?: -1L
        } else {
            @Suppress("DEPRECATION")
            (pkgInfo?.versionCode ?: -1).toLong()
        }
        emitMeta(module, "ATTACH v$verName ($verCode) via $source", append = false)

        // Log anchor signatures (read-only reflection).
        dumpSignatures(module, splitCl, DOWNLOAD_INFO, listOf("createDownloadInfo"))
        dumpSignatures(module, splitCl, DOWNLOAD_MANAGER_SVC, listOf("pauseDownload", "cancelDownload", "resumeDownload", "onDownloadItemCreated"))
        dumpSignatures(module, splitCl, DOWNLOAD_COLLECTION, listOf("createIntermediateUriForPublish", "publishDownload", "deleteIntermediateUri", "renameDownloadUri"))
        dumpSignatures(module, splitCl, DOWNLOAD_CONTROLLER, listOf("downloadUrl", "enqueueAndroidDownloadManagerRequest"))
        dumpSignatures(module, splitCl, DANGEROUS_DIALOG, listOf("showDialog"))
        dumpSignatures(module, splitCl, DOWNLOAD_DIALOG, listOf("showDialog"))

        // Read-only hook 1: DownloadInfo.createDownloadInfo
        hookAllByName(module, splitCl, DOWNLOAD_INFO, "createDownloadInfo") { method, chain ->
            val out = chain.proceed()
            try {
                val args = chain.args
                if (args.size >= 17) {
                    val guid = args[0] as? String ?: ""
                    val fileName = args[1] as? String ?: ""
                    val filePath = args[2] as? String ?: ""
                    val urlStr = extractGurl(module, args[3])
                    val mime = args[4] as? String ?: ""
                    val bytesRec = args[5] as? Long ?: -1L
                    val bytesTot = args[6] as? Long ?: -1L
                    val otr = args[7]
                    val state = args[8] as? Int ?: -1
                    val origStr = extractGurl(module, args[14])
                    val refStr = extractGurl(module, args[15])
                    val isTransient = if (args.size >= 22) args[21] as? Boolean else null

                    val dedupKey = "$guid:$state:$isTransient"
                    if (seenGuidStates.size > 200) seenGuidStates.clear()
                    if (seenGuidStates.add(dedupKey)) {
                        emit(
                            module,
                            "chrome DI n=${args.size} st=$state tr=$isTransient otr=${otr != null} " +
                                "name=${short(fileName, 26)} mime=$mime b=$bytesRec/$bytesTot " +
                                "url=${short(urlStr, 54)} orig=${short(origStr, 36)} ref=${short(refStr, 36)} " +
                                "fp=${short(filePath, 28)}",
                        )
                    }
                    // One-shot CookieManager check (logs presence/length only, NEVER cookie value).
                    if (urlStr.startsWith("http") && cookieChecked.compareAndSet(false, true)) {
                        val cRes = runCatching {
                            val ck = CookieManager.getInstance().getCookie(urlStr)
                            if (ck == null) "null" else "len=${ck.length}"
                        }.getOrElse { "err:${it.javaClass.simpleName}" }
                        emitMeta(module, "CookieManager=$cRes")
                    }
                } else {
                    emit(module, "chrome DI unexpected argc=${args.size} sig=${sig(method)}")
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "DI spike err: ${t.message}")
            }
            out
        }

        // Read-only hook 2: DownloadCollectionBridge.createIntermediateUriForPublish
        hookAllByName(module, splitCl, DOWNLOAD_COLLECTION, "createIntermediateUriForPublish") { _, chain ->
            val res = chain.proceed()
            try {
                val a = chain.args
                val name = a.getOrNull(0) as? String ?: ""
                val mime = a.getOrNull(1) as? String ?: ""
                val orig = a.getOrNull(2) as? String ?: ""
                emit(module, "chrome createURI name=${short(name, 26)} mime=$mime url=${short(orig, 40)} -> ${res ?: "null"}")
            } catch (_: Throwable) {
            }
            res
        }

        // Read-only hook 3: DownloadCollectionBridge.publishDownload
        hookAllByName(module, splitCl, DOWNLOAD_COLLECTION, "publishDownload") { _, chain ->
            val res = chain.proceed()
            try {
                emit(module, "chrome publish ${chain.args.getOrNull(0)} -> ${res ?: "null"}")
            } catch (_: Throwable) {
            }
            res
        }

        // Read-only hook 4: DownloadController.enqueueAndroidDownloadManagerRequest (OMA)
        hookAllByName(module, splitCl, DOWNLOAD_CONTROLLER, "enqueueAndroidDownloadManagerRequest") { _, chain ->
            val res = chain.proceed()
            try {
                val a = chain.args
                val url = extractGurl(module, a.getOrNull(0))
                val ua = a.getOrNull(1) as? String
                val name = a.getOrNull(2) as? String ?: ""
                val mime = a.getOrNull(3) as? String ?: ""
                val cookie = a.getOrNull(4) as? String
                emit(module, "chrome OMA name=${short(name, 24)} mime=$mime ua=${!ua.isNullOrEmpty()} ckLen=${cookie?.length ?: -1} url=${short(url, 40)}")
            } catch (_: Throwable) {
            }
            res
        }

        // Read-only hook 5: DownloadController.downloadUrl
        hookAllByName(module, splitCl, DOWNLOAD_CONTROLLER, "downloadUrl") { _, chain ->
            val res = chain.proceed()
            try {
                val url = chain.args.getOrNull(0) as? String ?: ""
                emit(module, "chrome downloadUrl url=${short(url, 60)}")
            } catch (_: Throwable) {
            }
            res
        }

        // Read-only hook 6: DownloadManagerService.onDownloadItemCreated
        hookAllByName(module, splitCl, DOWNLOAD_MANAGER_SVC, "onDownloadItemCreated") { _, chain ->
            val res = chain.proceed()
            try {
                val item = chain.args.getOrNull(0)
                emit(module, "chrome itemCreated cls=${item?.javaClass?.simpleName ?: "null"}")
            } catch (_: Throwable) {
            }
            res
        }
    }

    private val cachedGurlGetter = AtomicReference<Method?>(null)
    private val gurlFieldsLogged = AtomicBoolean(false)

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
        for (mn in methodNames) {
            val found = cls.declaredMethods.filter { it.name == mn }
            if (found.isEmpty()) {
                emitMeta(module, "MISS $shortCls.$mn")
            } else {
                found.forEach { m ->
                    emitMeta(module, "SIG $shortCls.$mn(${sig(m)})")
                }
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
                    .setId("phantomfetch.chrome.spike.$shortCls.$methodName.${sig(method).hashCode()}")
                    .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                    .intercept { chain -> handler(method, chain) }
            }
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip hook $className.$methodName: ${it.message}")
        }
    }

    private fun extractGurl(module: XposedModule, obj: Any?): String {
        if (obj == null) return ""
        if (obj is String) return obj
        val cls = obj.javaClass

        // Fast path: cached method discovered on first GURL call.
        cachedGurlGetter.get()?.let { getter ->
            val v = runCatching { getter.invoke(obj) as? String }.getOrNull()
            if (v != null) return v
        }

        // Log GURL's zero-arg String methods & String fields once (survives R8 renaming!).
        if (gurlFieldsLogged.compareAndSet(false, true)) {
            val strMethods = (cls.declaredMethods.toList() + cls.methods.toList())
                .filter { it.parameterCount == 0 && it.returnType == String::class.java && it.name != "toString" }
                .map { it.name }
                .distinct()
            val strFields = cls.declaredFields
                .filter { it.type == String::class.java }
                .map { it.name }
            emitMeta(module, "GURL cls=${cls.name} strM=$strMethods strF=$strFields")
        }

        // Probe all ()->String methods returning a URL scheme; pick the LONGEST match
        // (preferring getSpec on ties) so getOrigin() cannot shadow getSpec() after R8 shuffle.
        val candidates = (
            listOfNotNull(runCatching { cls.getMethod("getSpec") }.getOrNull()) +
                cls.declaredMethods.filter { it.parameterCount == 0 && it.returnType == String::class.java && it.name != "toString" } +
                cls.methods.filter { it.parameterCount == 0 && it.returnType == String::class.java && it.name != "toString" }
            ).distinctBy { it.name }
        var bestMethod: Method? = null
        var bestMethodVal = ""
        for (m in candidates) {
            val v = runCatching {
                m.isAccessible = true
                m.invoke(obj) as? String
            }.getOrNull().orEmpty()
            if (isUrlLike(v) && (v.length > bestMethodVal.length || (v.length == bestMethodVal.length && m.name == "getSpec"))) {
                bestMethod = m
                bestMethodVal = v
            }
        }
        if (bestMethod != null) {
            if (cachedGurlGetter.compareAndSet(null, bestMethod)) {
                emitMeta(module, "GURL_GETTER=${bestMethod.name}() len=${bestMethodVal.length}")
            }
            return bestMethodVal
        }
        // Fallback: probe declared String fields (also pick longest URL-like match).
        var bestFieldName: String? = null
        var bestFieldVal = ""
        for (f in cls.declaredFields.filter { it.type == String::class.java }) {
            val v = runCatching {
                f.isAccessible = true
                f.get(obj) as? String
            }.getOrNull().orEmpty()
            if (isUrlLike(v) && v.length > bestFieldVal.length) {
                bestFieldName = f.name
                bestFieldVal = v
            }
        }
        if (bestFieldName != null) {
            if (gurlSpecChecked.compareAndSet(false, true)) {
                emitMeta(module, "GURL_FIELD=$bestFieldName len=${bestFieldVal.length}")
            }
            return bestFieldVal
        }
        return obj.toString()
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
