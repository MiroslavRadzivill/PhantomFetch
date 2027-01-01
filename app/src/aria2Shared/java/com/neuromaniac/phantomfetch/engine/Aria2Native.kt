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
    @Volatile private var initialized = false
    @Volatile private var cachedVersion: String? = null
    @Volatile var lastError: String? = null
        private set

    @Synchronized
    fun ensureReady(context: Context, maxThreads: Int = 16): Boolean {
        if (initialized) return true
        return runCatching {
            if (!loaded) {
                System.loadLibrary("phantom_aria2")
                loaded = true
            }
            val stateDir = File(context.filesDir, "aria2-next").apply { mkdirs() }
            val caBundle = buildCaBundle(stateDir)
            // Required minimal global options (same as DLManagerEnhance).
            call(
                "aria2.changeGlobalOption",
                JSONArray().put(
                    JSONObject()
                        .put("state-dir", stateDir.absolutePath)
                        .put("ca-certificate", caBundle.absolutePath),
                ),
            )
            // Apply verified optional defaults individually so one unsupported key never aborts init.
            val threads = maxThreads.coerceIn(1, 32).toString()
            val optionalDefaults = listOf(
                "continue" to "true",
                "dynamic-split" to "true",
                "auto-save-session" to "true",
                "auto-file-renaming" to "true",
                "enable-dht" to "true",
                "enable-peer-exchange" to "true",
                "bt-enable-lpd" to "true",
                "seed-time" to "0",
                "max-connection-per-server" to threads,
                "split" to threads,
                "min-split-size" to "512K",
                "connect-timeout" to "15",
                "timeout" to "30",
                "max-tries" to "5",
                "retry-wait" to "3",
            )
            for ((k, v) in optionalDefaults) {
                runCatching {
                    call("aria2.changeGlobalOption", JSONArray().put(JSONObject().put(k, v)))
                }.onFailure { err ->
                    Log.w(TAG, "Skipping optional global option $k=$v: ${err.message}")
                }
            }
            val ver = (call("aria2.getVersion") as JSONObject).optString("version", "3.1.3")
            cachedVersion = ver
            lastError = null
            Log.i(TAG, "aria2-next ready: $ver")
            true
        }.onFailure { err ->
            val msg = "${err.javaClass.simpleName}: ${err.message ?: "unknown"}"
            lastError = msg
            Log.e(TAG, "aria2-next initialization failed: $msg", err)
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

    fun cachedVersionOrNull(): String? = cachedVersion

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
