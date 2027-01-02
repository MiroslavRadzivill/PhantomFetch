package com.neuromaniac.phantomfetch.xposed

import android.app.Activity
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.util.Log
import io.github.libxposed.api.XposedModule
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.lang.reflect.Method
import java.nio.charset.StandardCharsets
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Extracts Chromium session cookies and reduced User-Agent from inside the browser's own process
 * WITHOUT initializing android.webkit.CookieManager or locking Chromium's live SQLite DB.
 *
 * Adapted from Najip/DownRoute (ChromiumSession.java, GPL-3.0):
 * https://github.com/Najip/DownRoute
 */
internal object ChromiumSessionHelper {
    private const val TAG = "PF-ChromiumSession"
    private const val PROBE_FORMAT = "1"
    private const val COMMIT_WAIT_MS = 700L
    private const val JOURNAL_WAIT_MS = 500L

    data class SessionHeaders(
        val cookies: String? = null,
        val userAgent: String? = null,
        val cookieCount: Int = 0,
        val flushedFirst: Boolean = false,
    )

    private val probePool = Executors.newSingleThreadExecutor { r ->
        Thread(r, "pf-chrome-probe").apply { isDaemon = true }
    }
    private val probeStarted = AtomicBoolean(false)
    @Volatile private var cachedProbe: ChromiumDexProbe.ProbeResult? = null
    @Volatile private var cachedFlushMethod: Method? = null
    private val mainHandler = Handler(Looper.getMainLooper())

    fun warmUp(module: XposedModule, appContext: Context) {
        if (!probeStarted.compareAndSet(false, true)) return
        probePool.submit {
            Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND)
            try {
                cachedProbe = loadOrScan(module, appContext)
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "DEX probe failed: ${t.message}")
            } finally {
                Process.setThreadPriority(Process.THREAD_PRIORITY_DEFAULT)
            }
        }
    }

    /**
     * Must be called off the UI thread. Fail-open: never throws, never logs cookie values.
     */
    fun readSession(
        module: XposedModule,
        appContext: Context,
        activity: Activity?,
        classLoader: ClassLoader?,
        url: String,
        isIncognito: Boolean,
    ): SessionHeaders {
        return try {
            warmUp(module, appContext)
            // Wait briefly if warm-up is still running on first download.
            if (cachedProbe == null) {
                runCatching { probePool.submit(Runnable {}).get(3_000L, TimeUnit.MILLISECONDS) }
            }
            val db = cookieDatabase(appContext)
            val before = db?.lastModified() ?: 0L
            val flushed = if (!isIncognito && classLoader != null) {
                flushPendingCookiesOnUi(module, activity, classLoader)
            } else {
                false
            }
            if (flushed && db != null) {
                waitForCommit(db, before)
            }
            var cookies: String? = null
            var count = 0
            if (db != null && !isIncognito) {
                cookies = readCookiesSnapshot(appContext, db, url)
                if (!cookies.isNullOrEmpty()) {
                    count = cookies.split("; ").size
                }
            }
            val ua = ChromiumCookieRules.reducedUserAgent(cachedProbe?.major ?: 0)
            SessionHeaders(cookies = cookies, userAgent = ua, cookieCount = count, flushedFirst = flushed)
        } catch (t: Throwable) {
            module.log(Log.WARN, TAG, "readSession fallback: ${t.message}")
            SessionHeaders(userAgent = ChromiumCookieRules.reducedUserAgent(cachedProbe?.major ?: 0))
        }
    }

    private fun flushPendingCookiesOnUi(
        module: XposedModule,
        activity: Activity?,
        classLoader: ClassLoader,
    ): Boolean {
        val probe = cachedProbe ?: return false
        val clsName = probe.flushClass ?: return false
        if (probe.flushMethod.isEmpty()) return false
        val result = BooleanArray(1)
        val latch = CountDownLatch(1)
        mainHandler.post {
            try {
                val method = cachedFlushMethod ?: Class.forName(clsName, false, classLoader)
                    .getDeclaredMethod(probe.flushMethod)
                    .apply { isAccessible = true }
                    .also { cachedFlushMethod = it }
                if (probe.flushStatic) {
                    method.invoke(null)
                    result[0] = true
                } else if (activity != null && method.declaringClass.isInstance(activity)) {
                    method.invoke(activity)
                    result[0] = true
                }
            } catch (t: Throwable) {
                module.log(Log.WARN, TAG, "cookie flush skipped: ${t.message}")
            } finally {
                latch.countDown()
            }
        }
        return runCatching { latch.await(1_200L, TimeUnit.MILLISECONDS) && result[0] }.getOrDefault(false)
    }

    private fun waitForCommit(db: File, beforeModified: Long) {
        val journal = File("${db.path}-journal")
        val end = SystemClock.uptimeMillis() + COMMIT_WAIT_MS
        while (SystemClock.uptimeMillis() < end) {
            if (db.lastModified() != beforeModified && isJournalIdle(journal)) return
            Thread.sleep(50L)
        }
        val jEnd = SystemClock.uptimeMillis() + JOURNAL_WAIT_MS
        while (!isJournalIdle(journal) && SystemClock.uptimeMillis() < jEnd) {
            Thread.sleep(50L)
        }
    }

    private fun isJournalIdle(journal: File): Boolean = !journal.exists() || journal.length() == 0L

    private fun cookieDatabase(appContext: Context): File? {
        val profile = File(File(appContext.applicationInfo.dataDir, "app_chrome"), "Default")
        val candidates = listOf(File(profile, "Network/Cookies"), File(profile, "Cookies"))
        return candidates.filter { it.isFile }.maxByOrNull { it.lastModified() }
    }

    private fun readCookiesSnapshot(appContext: Context, db: File, url: String): String? {
        val host = ChromiumCookieRules.hostOf(url) ?: return null
        val tempDir = File(appContext.cacheDir, "phantomfetch/cookies-${SystemClock.elapsedRealtimeNanos()}")
        if (!tempDir.mkdirs()) return null
        return try {
            val copy = File(tempDir, "Cookies")
            copyFile(db, copy)
            for (side in listOf("-journal", "-wal", "-shm")) {
                val src = File("${db.path}$side")
                if (src.isFile) copyFile(src, File("${copy.path}$side"))
            }
            val keys = ChromiumCookieRules.hostKeys(host)
            val placeholders = keys.joinToString(",") { "?" }
            val rows = ArrayList<ChromiumCookieRules.CookieRow>()
            SQLiteDatabase.openDatabase(
                copy.path,
                null,
                SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
            ).use { sql ->
                sql.rawQuery(
                    "SELECT * FROM cookies WHERE host_key IN ($placeholders)",
                    keys.toTypedArray(),
                ).use { c ->
                    val iHost = c.getColumnIndex("host_key")
                    val iName = c.getColumnIndex("name")
                    val iVal = c.getColumnIndex("value")
                    val iEnc = c.getColumnIndex("encrypted_value")
                    val iPath = c.getColumnIndex("path")
                    val iExp = c.getColumnIndex("expires_utc")
                    val iHasExp = c.getColumnIndex("has_expires")
                    val iSec = c.getColumnIndex("is_secure").let { if (it >= 0) it else c.getColumnIndex("secure") }
                    val iSite = c.getColumnIndex("top_frame_site_key")
                    val iCreated = c.getColumnIndex("creation_utc")
                    while (c.moveToNext()) {
                        rows.add(
                            ChromiumCookieRules.CookieRow(
                                hostKey = strCol(c, iHost),
                                name = strCol(c, iName),
                                value = strCol(c, iVal),
                                encryptedValue = if (iEnc >= 0 && !c.isNull(iEnc)) c.getBlob(iEnc) else null,
                                path = if (iPath >= 0) strCol(c, iPath).ifEmpty { "/" } else "/",
                                expiresUtc = if (iExp >= 0) c.getLong(iExp) else 0L,
                                hasExpires = if (iHasExp >= 0) c.getInt(iHasExp) else -1,
                                secure = iSec >= 0 && c.getInt(iSec) != 0,
                                topFrameSiteKey = strCol(c, iSite),
                                creationUtc = if (iCreated >= 0) c.getLong(iCreated) else 0L,
                            ),
                        )
                    }
                }
            }
            ChromiumCookieRules.buildCookieHeader(rows, url, ChromiumCookieRules.nowMicros())
        } finally {
            runCatching { tempDir.deleteRecursively() }
        }
    }

    private fun strCol(c: Cursor, idx: Int): String =
        if (idx < 0 || c.isNull(idx)) "" else c.getString(idx).orEmpty()

    private fun copyFile(src: File, dst: File) {
        FileInputStream(src).channel.use { input ->
            FileOutputStream(dst).channel.use { output ->
                val size = input.size()
                var pos = 0L
                while (pos < size) {
                    pos += input.transferTo(pos, size - pos, output)
                }
            }
        }
    }

    private fun loadOrScan(module: XposedModule, appContext: Context): ChromiumDexProbe.ProbeResult {
        val ai = appContext.applicationInfo
        val pi = appContext.packageManager.getPackageInfo(appContext.packageName, 0)
        val verCode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pi.longVersionCode
        } else {
            @Suppress("DEPRECATION")
            pi.versionCode.toLong()
        }
        val key = "$PROBE_FORMAT|${ai.sourceDir}|${pi.lastUpdateTime}|$verCode"
        val cache = File(appContext.cacheDir, "phantomfetch/probe.txt")
        runCatching {
            val lines = cache.readLines(StandardCharsets.UTF_8)
            if (lines.size >= 5 && lines[0] == key) {
                return ChromiumDexProbe.ProbeResult(
                    flushClass = lines[1].ifEmpty { null },
                    flushMethod = lines[2],
                    flushStatic = lines[3].toBoolean(),
                    major = lines[4].toIntOrNull() ?: 0,
                )
            }
        }
        val start = SystemClock.uptimeMillis()
        val apks = ArrayList<String>().apply {
            add(ai.sourceDir)
            ai.splitSourceDirs?.let { addAll(it) }
        }
        val res = ChromiumDexProbe.scanApks(apks, pi.versionName)
        module.log(
            Log.INFO,
            TAG,
            "Probed ${appContext.packageName} in ${SystemClock.uptimeMillis() - start}ms: " +
                "flush=${res.flushClass != null} major=${res.major}",
        )
        runCatching {
            cache.parentFile?.mkdirs()
            cache.writeText(
                listOf(
                    key,
                    res.flushClass.orEmpty(),
                    res.flushMethod,
                    res.flushStatic.toString(),
                    res.major.toString(),
                ).joinToString("\n"),
                StandardCharsets.UTF_8,
            )
        }
        return res
    }
}
