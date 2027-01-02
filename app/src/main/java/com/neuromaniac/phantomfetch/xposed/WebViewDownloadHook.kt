package com.neuromaniac.phantomfetch.xposed

import android.content.Context
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebView
import android.widget.Toast
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import org.json.JSONObject
import java.lang.ref.WeakReference
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Intercepts downloads inside WebView-based browsers (DuckDuckGo, Via, FOSS Browser, etc.)
 * by wrapping WebView.setDownloadListener BEFORE any transfer begins.
 * Automatically stays dormant when ChromiumEngine is active in the same process.
 *
 * Adapted from Najip/DownRoute (WebViewEngine.java, GPL-3.0):
 * https://github.com/Najip/DownRoute
 */
internal object WebViewDownloadHook {
    private const val TAG = "PF-WebViewHook"
    private val BRIDGE_URI: Uri = Uri.parse("content://io.github.neuromaniacai.phantomfetch.bridge")
    private const val CONFIG_TTL_MS = 3_000L

    private val installed = AtomicBoolean(false)
    private val asyncPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pf-webview-ipc").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private val cachedConfig = AtomicReference(ChromeInterceptPolicy.ChromeConfig())
    private val cachedConfigAtMs = AtomicLong(0L)

    fun install(module: XposedModule, packageName: String) {
        if (!installed.compareAndSet(false, true)) return
        runCatching {
            val method = WebView::class.java.getDeclaredMethod("setDownloadListener", DownloadListener::class.java)
            module.hook(method)
                .setId("phantomfetch.webview.setDownloadListener")
                .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                .intercept { chain ->
                    val listener = chain.getArg(0) as? DownloadListener
                    if (listener == null || listener is WrappedListener) {
                        return@intercept chain.proceed()
                    }
                    val webView = chain.thisObject as? WebView
                    val wrapped = WrappedListener(module, packageName, listener, WeakReference(webView))
                    chain.proceed(arrayOf(wrapped))
                }
            module.log(Log.INFO, TAG, "Installed WebView hook in $packageName")
        }.onFailure {
            module.log(Log.WARN, TAG, "Skip WebView hook in $packageName: ${it.message}")
        }
    }

    private class WrappedListener(
        private val module: XposedModule,
        private val packageName: String,
        private val original: DownloadListener,
        private val viewRef: WeakReference<WebView>,
    ) : DownloadListener {
        override fun onDownloadStart(
            url: String?,
            userAgent: String?,
            contentDisposition: String?,
            mimeType: String?,
            contentLength: Long,
        ) {
            val keep = {
                mainHandler.post {
                    runCatching {
                        original.onDownloadStart(url, userAgent, contentDisposition, mimeType, contentLength)
                    }
                }
            }
            if (url.isNullOrBlank() || !ChromiumCookieRules.isHttpUrl(url) || ChromeHookSpike.isSplitActive()) {
                keep()
                return
            }
            val webView = viewRef.get()
            val ctx = webView?.context?.applicationContext ?: webView?.context
            if (ctx == null) {
                keep()
                return
            }
            val referer = runCatching { webView?.url }.getOrNull().orEmpty()
            val cookies = runCatching { CookieManager.getInstance().getCookie(url) }.getOrNull().orEmpty()
            val fileName = if (!contentDisposition.isNullOrBlank()) {
                runCatching { URLUtil.guessFileName(url, contentDisposition, mimeType) }.getOrDefault("")
            } else {
                ""
            }
            asyncPool.submit {
                try {
                    val cfg = getConfig(ctx)
                    val now = System.currentTimeMillis()
                    if (!cfg.interceptEnabled || !cfg.chromeEnabled || cfg.pauseUntilMs > now) {
                        keep()
                        return@submit
                    }
                    val headers = JSONObject().apply {
                        if (referer.startsWith("http://") || referer.startsWith("https://")) put("Referer", referer)
                        if (!userAgent.isNullOrBlank()) put("User-Agent", userAgent)
                        if (cookies.isNotBlank()) put("Cookie", cookies)
                    }
                    val resp = ctx.contentResolver.call(
                        BRIDGE_URI,
                        "enqueue",
                        null,
                        Bundle().apply {
                            putString("uri", url)
                            putString("original_url", url)
                            putString("title", fileName)
                            putString("mime_type", mimeType.orEmpty())
                            putString("source_pkg", packageName)
                            putString("headers_json", headers.toString())
                        },
                    )
                    if (resp?.getBoolean("accepted", false) == true) {
                        mainHandler.post {
                            runCatching { Toast.makeText(ctx, "PhantomFetch", Toast.LENGTH_SHORT).show() }
                        }
                        runCatching {
                            ctx.contentResolver.call(
                                BRIDGE_URI,
                                "record_hook_event",
                                null,
                                Bundle().apply {
                                    putString("msg", "webview handoff pkg=$packageName cookies=${if (cookies.isNotBlank()) 1 else 0}")
                                },
                            )
                        }
                    } else {
                        keep()
                    }
                } catch (t: Throwable) {
                    module.log(Log.WARN, TAG, "WebView handoff err: ${t.message}")
                    keep()
                }
            }
        }
    }

    private fun getConfig(ctx: Context): ChromeInterceptPolicy.ChromeConfig {
        val now = System.currentTimeMillis()
        if (now - cachedConfigAtMs.get() <= CONFIG_TTL_MS) return cachedConfig.get()
        val b = runCatching { ctx.contentResolver.call(BRIDGE_URI, "get_config", null, null) }.getOrNull()
            ?: return cachedConfig.get()
        val cfg = ChromeInterceptPolicy.ChromeConfig(
            interceptEnabled = b.getBoolean("enabled", false),
            chromeEnabled = b.getBoolean("chrome_enabled", false),
            chromeAdoptEnabled = b.getBoolean("chrome_adopt_enabled", true),
            pauseUntilMs = b.getLong("pause_until_ms", 0L),
            minSizeBytes = b.getLong("min_size_bytes", 128L * 1024L),
        )
        cachedConfig.set(cfg)
        cachedConfigAtMs.set(now)
        return cfg
    }
}
