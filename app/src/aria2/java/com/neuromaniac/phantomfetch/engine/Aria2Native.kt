package com.neuromaniac.phantomfetch.engine

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * In-process JNI calling surface for embedded aria2-next 3.1.3.
 * Adapted from peacegm365/DLManagerEnhance (MIT). No child process or TCP RPC port.
 */
internal object Aria2Native {
    private const val TAG = "PF-Aria2"

    @Volatile private var loaded = false
    @Volatile private var attempted = false
    @Volatile private var initialized = false
    @Volatile private var cachedVersion: String? = null

    @Synchronized
    fun ensureReady(context: Context, maxThreads: Int = 16): Boolean {
        if (attempted && initialized) return true
        attempted = true
        return runCatching {
            if (!loaded) {
                System.loadLibrary("phantom_aria2")
                loaded = true
            }
            val stateDir = File(context.filesDir, "aria2-next").apply { mkdirs() }
            val caBundle = buildCaBundle(stateDir)
            val threads = maxThreads.coerceIn(1, 32).toString()
            val opts = JSONObject()
                .put("state-dir", stateDir.absolutePath)
                .put("ca-certificate", caBundle.absolutePath)
                .put("continue", "true")
                .put("dynamic-split", "true")
                .put("auto-save-session", "true")
                .put("auto-file-renaming", "true")
                .put("enable-dht", "true")
                .put("enable-peer-exchange", "true")
                .put("bt-enable-lpd", "true")
                .put("seed-time", "0")
                .put("check-integrity", "true")
                .put("max-connection-per-server", threads)
                .put("split", threads)
                .put("min-split-size", "512K")
                .put("connect-timeout", "15")
                .put("timeout", "30")
                .put("max-tries", "5")
                .put("retry-wait", "3")
                .put("follow-torrent", "true")
                .put("follow-metalink", "true")
            call("aria2.changeGlobalOption", JSONArray().put(opts))
            val ver = (call("aria2.getVersion") as JSONObject).optString("version", "3.1.3")
            cachedVersion = ver
            Log.i(TAG, "aria2-next ready: $ver")
            true
        }.onFailure {
            Log.e(TAG, "aria2-next initialization failed", it)
        }.getOrDefault(false).also { initialized = it }
    }

    fun updateGlobalThreads(maxThreads: Int) {
        if (!initialized) return
        val t = maxThreads.coerceIn(1, 32).toString()
        runCatching {
            call(
                "aria2.changeGlobalOption",
                JSONArray().put(
                    JSONObject()
                        .put("max-connection-per-server", t)
                        .put("split", t),
                ),
            )
        }
    }

    fun version(context: Context): String? {
        if (cachedVersion != null) return cachedVersion
        if (ensureReady(context)) return cachedVersion
        return null
    }

    fun call(method: String, params: JSONArray = JSONArray()): Any {
        check(loaded) { "libphantom_aria2.so не загружена" }
        val request = JSONObject()
            .put("jsonrpc", "2.0")
            .put("id", 1)
            .put("method", method)
            .put("params", params)
        val output = dispatch(request.toString().encodeToByteArray())
        val response = JSONObject(output.decodeToString())
        response.optJSONObject("error")?.let {
            throw IllegalStateException(it.optString("message", "aria2-next request failed"))
        }
        return response.get("result")
    }

    private fun buildCaBundle(stateDir: File): File {
        val trust = File(stateDir, "android-ca.pem")
        val roots = listOf(
            File("/apex/com.android.conscrypt/cacerts"),
            File("/system/etc/security/cacerts"),
        ).firstNotNullOfOrNull { dir ->
            dir.listFiles()?.filter(File::isFile)?.takeIf(List<File>::isNotEmpty)
        } ?: error("Android system CA certificates unavailable")
        val temp = File(stateDir, "android-ca.pem.tmp")
        temp.outputStream().buffered().use { out ->
            roots.sortedBy(File::getName).forEach { root ->
                root.inputStream().use { it.copyTo(out) }
                out.write('\n'.code)
            }
        }
        if (trust.exists()) trust.delete()
        check(temp.renameTo(trust)) { "Cannot publish Android CA bundle" }
        return trust
    }

    private external fun dispatch(request: ByteArray): ByteArray
}
