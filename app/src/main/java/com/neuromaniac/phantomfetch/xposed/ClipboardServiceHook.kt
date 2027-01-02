package com.neuromaniac.phantomfetch.xposed

import android.content.ClipData
import android.content.ClipDescription
import android.content.Context
import android.net.Uri
import android.os.Binder
import android.os.Build
import android.os.Bundle
import android.util.Log
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Field
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

private const val TAG = "PhantomFetchClip"
private val BRIDGE_URI: Uri = Uri.parse("content://io.github.neuromaniacai.phantomfetch.bridge")

/**
 * Hooks ClipboardService.setPrimaryClip inside system_server ("android") so copying a
 * supported video/file link from ANY app surfaces a quiet 10-second "[Download] / [Dismiss]"
 * notification without breaking normal copy-and-paste and without requiring per-app LSPosed scope.
 *
 * Strict system_server safety:
 *  - Dynamic parameter-type discovery (no fragile hardcoded overload signature).
 *  - Never modifies or delays setPrimaryClip; dispatches bridge IPC asynchronously fire-and-forget.
 *  - Skips sensitive clips (passwords) and self-originated clips.
 *  - Full fail-open try/catch around everything.
 */
object ClipboardServiceHook {

    private val installed = AtomicBoolean(false)
    private val asyncPool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pf-clip-dispatch").apply { isDaemon = true }
    }
    private val lastUrl = AtomicReference<String?>(null)
    private val lastAtMs = AtomicLong(0L)

    fun install(module: XposedModule, classLoader: ClassLoader) {
        if (!installed.compareAndSet(false, true)) return
        val candidateClasses = listOf(
            "com.android.server.clipboard.ClipboardService\$ClipboardImpl",
            "com.android.server.clipboard.ClipboardService",
        )
        var hookedCount = 0
        for (clsName in candidateClasses) {
            val cls = runCatching { classLoader.loadClass(clsName) }.getOrNull() ?: continue
            val methods = cls.declaredMethods.filter { m ->
                m.name == "setPrimaryClip" &&
                    m.parameterTypes.isNotEmpty() &&
                    m.parameterTypes[0] == ClipData::class.java
            }
            for (method in methods) {
                runCatching {
                    module.hook(method)
                        .setId("phantomfetch.clipboard.${cls.simpleName}.${method.parameterCount}")
                        .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
                        .intercept { chain ->
                            val result = chain.proceed()
                            try {
                                onPrimaryClipSet(module, chain)
                            } catch (t: Throwable) {
                                module.log(Log.WARN, TAG, "onPrimaryClipSet error: ${t.message}")
                            }
                            result
                        }
                    hookedCount++
                }.onFailure {
                    module.log(Log.WARN, TAG, "Could not hook ${method.name}/${method.parameterCount}: ${it.message}")
                }
            }
        }
        if (hookedCount == 0) {
            installed.set(false)
        }
        module.log(Log.INFO, TAG, "Installed ClipboardService hooks: count=$hookedCount")
    }

    private fun onPrimaryClipSet(module: XposedModule, chain: XposedInterface.Chain) {
        val clip = chain.getArg(0) as? ClipData ?: return
        if (clip.itemCount <= 0) return

        val callingPkg = (chain.args.getOrNull(1) as? String)
        val isSensitive = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            clip.description?.extras?.getBoolean(ClipDescription.EXTRA_IS_SENSITIVE, false) == true
        } else {
            false
        }
        val text = clip.getItemAt(0)?.text ?: clip.getItemAt(0)?.uri?.toString()
        val url = ClipboardPromptPolicy.extractPromptableUrl(text, callingPkg, isSensitive) ?: return

        val now = System.currentTimeMillis()
        if (ClipboardPromptPolicy.shouldSkipDuplicate(url, lastUrl.get(), lastAtMs.get(), now)) return
        lastUrl.set(url)
        lastAtMs.set(now)

        val ctx = findServiceContext(chain.thisObject) ?: getSystemContext()
        if (ctx == null) {
            module.log(Log.WARN, TAG, "ClipboardService context not found")
            return
        }
        asyncPool.execute {
            val token = Binder.clearCallingIdentity()
            try {
                val payload = Bundle().apply {
                    putString("url", url)
                    putString("source_pkg", callingPkg)
                }
                val res = ctx.contentResolver.call(BRIDGE_URI, "clipboard_prompt", null, payload)
                module.log(Log.INFO, TAG, "clipboard_prompt sent: shown=${res?.getBoolean("shown")}")
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "clipboard_prompt IPC failed: ${t.message}")
            } finally {
                Binder.restoreCallingIdentity(token)
            }
        }
    }

    private fun getSystemContext(): Context? = runCatching {
        val atCls = Class.forName("android.app.ActivityThread")
        val current = atCls.getDeclaredMethod("currentActivityThread").invoke(null) ?: return null
        atCls.getDeclaredMethod("getSystemContext").invoke(current) as? Context
    }.getOrNull()

    private fun findServiceContext(target: Any?): Context? {
        if (target == null) return null
        // Check target itself (ClipboardService) or enclosing outer instance (ClipboardImpl.this$0).
        findContextField(target)?.let { return it }
        val outer = runCatching {
            val f = target.javaClass.getDeclaredField("this\$0")
            f.isAccessible = true
            f.get(target)
        }.getOrNull()
        return findContextField(outer)
    }

    private fun findContextField(obj: Any?): Context? {
        if (obj == null) return null
        var cls: Class<*>? = obj.javaClass
        while (cls != null && cls != Any::class.java) {
            val f: Field? = cls.declaredFields.firstOrNull { field ->
                Context::class.java.isAssignableFrom(field.type)
            }
            if (f != null) {
                val ctx = runCatching {
                    f.isAccessible = true
                    f.get(obj) as? Context
                }.getOrNull()
                if (ctx != null) return ctx
            }
            cls = cls.superclass
        }
        return null
    }
}
