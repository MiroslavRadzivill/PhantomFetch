package com.neuromaniac.phantomfetch.engine

import android.content.Context
import android.util.Base64
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLException
import com.yausername.youtubedl_android.YoutubeDLRequest
import java.io.File
import java.security.KeyStore
import java.security.cert.X509Certificate
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Full-flavor yt-dlp engine backed by youtubedl-android (Python + yt-dlp + FFmpeg, arm64-v8a).
 * - Lazily initialized on first use.
 * - Syncs AndroidCAStore (system + user CAs, e.g. ADBlocker MITM root) into bundled certifi
 *   PEM files so HTTPS works cleanly without disabling TLS verification.
 * - Extracts actual ERROR: lines instead of surfacing outdated-version WARNING lines.
 */
object YtDlpEngine {
    const val isAvailable: Boolean = true
    private val initialized = AtomicBoolean(false)
    private val caSynced = AtomicBoolean(false)

    @Synchronized
    private fun ensureInit(context: Context) {
        val appCtx = context.applicationContext
        if (!initialized.get()) {
            YoutubeDL.getInstance().init(appCtx)
            runCatching { FFmpeg.getInstance().init(appCtx) }
            initialized.set(true)
        }
        if (!caSynced.get()) {
            runCatching { syncAndroidCaBundle(appCtx) }
            caSynced.set(true)
        }
    }

    /**
     * Exports trusted X509 certificates from AndroidCAStore and writes/merges them into
     * certifi/cacert.pem inside youtubedl-android's extracted Python runtime.
     */
    private fun syncAndroidCaBundle(context: Context) {
        val ks = KeyStore.getInstance("AndroidCAStore").apply { load(null) }
        val pemBuilder = StringBuilder()
        val aliases = ks.aliases()
        while (aliases.hasMoreElements()) {
            val alias = aliases.nextElement()
            val cert = ks.getCertificate(alias) as? X509Certificate ?: continue
            val b64 = Base64.encodeToString(cert.encoded, Base64.NO_WRAP)
            pemBuilder.append("-----BEGIN CERTIFICATE-----\n")
            for (i in b64.indices step 64) {
                pemBuilder.append(b64.substring(i, minOf(i + 64, b64.length))).append('\n')
            }
            pemBuilder.append("-----END CERTIFICATE-----\n")
        }
        val androidPem = pemBuilder.toString()
        if (androidPem.isBlank()) return

        val marker = "# PHANTOMFETCH_ANDROID_CA_SYNCED"
        val roots = listOfNotNull(context.noBackupFilesDir, context.filesDir)
        for (root in roots) {
            val ytDir = File(root, "youtubedl-android")
            if (!ytDir.exists()) continue

            // YoutubeDL.kt sets ENV_SSL_CERT_FILE to packages/python/usr/etc/tls/cert.pem
            val envCert = File(ytDir, "packages/python/usr/etc/tls/cert.pem")
            if (envCert.parentFile?.exists() == true || root == context.noBackupFilesDir) {
                runCatching {
                    envCert.parentFile?.mkdirs()
                    if (!envCert.exists() || !envCert.canRead()) {
                        if (envCert.exists()) envCert.delete()
                        envCert.writeText("$marker\n$androidPem")
                    }
                }
            }

            ytDir.walkTopDown()
                .filter { it.isFile && (it.name == "cacert.pem" || it.name == "cert.pem") }
                .forEach { pemFile ->
                    val existing = runCatching { pemFile.readText() }.getOrDefault("")
                    if (!existing.contains(marker)) {
                        runCatching {
                            pemFile.appendText("\n$marker\n$androidPem")
                        }
                    }
                }
        }
    }

    private fun extractErrorMessage(raw: String?): String {
        val lines = raw.orEmpty().lines().map { it.trim() }.filter { it.isNotEmpty() }
        return (lines.firstOrNull { it.startsWith("ERROR:") }
            ?: lines.lastOrNull { !it.startsWith("WARNING:") }
            ?: lines.lastOrNull()
            ?: "yt-dlp не создал выходной файл").take(400)
    }

    fun version(context: Context): String? = runCatching {
        ensureInit(context)
        YoutubeDL.getInstance().version(context.applicationContext)
    }.getOrNull()

    fun download(
        context: Context,
        url: String,
        outputDir: File,
        preferredQuality: String,
        processId: String,
        ignoreSslErrors: Boolean = false,
        onProgress: (percent: Float, line: String) -> Unit,
    ): Result<File> = runCatching {
        ensureInit(context)
        outputDir.mkdirs()
        val maxHeight = preferredQuality.filter { it.isDigit() }.toIntOrNull() ?: 1080
        val request = YoutubeDLRequest(url).apply {
            addOption("-f", "bestvideo[height<=$maxHeight]+bestaudio/best[height<=$maxHeight]/best")
            addOption("--merge-output-format", "mp4")
            addOption("--no-playlist")
            addOption("--no-mtime")
            if (ignoreSslErrors) {
                addOption("--no-check-certificates")
            }
            addOption("-o", File(outputDir, "%(title).80s.%(ext)s").absolutePath)
        }
        val response = try {
            YoutubeDL.getInstance().execute(request, processId) { progress, _, line ->
                onProgress(progress, line)
            }
        } catch (e: YoutubeDLException) {
            error(extractErrorMessage(e.message))
        }
        val produced = outputDir.listFiles()
            ?.filter { it.isFile && it.length() > 0L && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.maxByOrNull { it.lastModified() }
        if (produced == null) {
            error(extractErrorMessage(response.err))
        }
        produced
    }

    fun cancel(processId: String) {
        runCatching { YoutubeDL.getInstance().destroyProcessById(processId) }
    }

    fun update(context: Context, nightly: Boolean): Result<String> = runCatching {
        ensureInit(context)
        val channel = if (nightly) YoutubeDL.UpdateChannel.NIGHTLY else YoutubeDL.UpdateChannel.STABLE
        val status = YoutubeDL.getInstance().updateYoutubeDL(context.applicationContext, channel)
        // Re-sync AndroidCAStore into updated certifi/yt-dlp bundle if replaced.
        caSynced.set(false)
        runCatching { syncAndroidCaBundle(context.applicationContext) }
        caSynced.set(true)
        val ver = YoutubeDL.getInstance().version(context.applicationContext)
        when (status) {
            YoutubeDL.UpdateStatus.DONE -> "Обновлено: ${ver ?: "ok"}"
            YoutubeDL.UpdateStatus.ALREADY_UP_TO_DATE -> "Уже актуально: ${ver ?: "ok"}"
            else -> "Статус: $status"
        }
    }
}
