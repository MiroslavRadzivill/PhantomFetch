package com.neuromaniac.phantomfetch.engine

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.neuromaniac.phantomfetch.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app variant switcher/updater backed by signed GitHub Releases + SHA-256 verification.
 *
 * On Android 14–16 (targetSdk 36), executing downloaded native binaries (Python/FFmpeg) from
 * app-private writable data storage violates W^X/SELinux policies. Upgrading in-place to the
 * matching signed APK (`full` from `lite`, or `max` from `aria2`) keeps Room history, settings,
 * and LSPosed hooks intact while staying compliant and verifiable.
 */
object VariantUpdater {
    private const val RELEASES_LATEST_API =
        "https://api.github.com/repos/MiroslavRadzivill/PhantomFetch/releases/latest"

    enum class Variant(
        val id: String,
        val label: String,
        val approxSize: String,
        val summary: String,
    ) {
        LITE("lite", "lite", "~13 МБ", "Лёгкий • HTTP/HLS + прямые экстракторы"),
        ARIA2("aria2", "aria2", "~22 МБ", "aria2-next • торренты, magnet, SFTP, eD2k"),
        FULL("full", "full", "~68 МБ", "yt-dlp + FFmpeg • 1000+ видеосайтов"),
        MAX("max", "max", "~77 МБ", "aria2-next + yt-dlp + FFmpeg • всё сразу"),
    }

    data class ReleaseAsset(
        val tag: String,
        val variant: Variant,
        val apkName: String,
        val downloadUrl: String,
        val sizeBytes: Long,
        val expectedSha256: String?,
    )

    fun currentVariant(): Variant = when {
        BuildConfig.HAS_ARIA2 && BuildConfig.HAS_YTDLP -> Variant.MAX
        BuildConfig.HAS_ARIA2 -> Variant.ARIA2
        BuildConfig.HAS_YTDLP -> Variant.FULL
        else -> Variant.LITE
    }

    fun recommendedYtDlpTarget(): Variant = when (currentVariant()) {
        Variant.ARIA2, Variant.MAX -> Variant.MAX
        Variant.LITE, Variant.FULL -> Variant.FULL
    }

    private fun buildClient(): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    suspend fun fetchLatestVariantAsset(
        target: Variant = recommendedYtDlpTarget(),
        client: OkHttpClient = buildClient(),
    ): Result<ReleaseAsset> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(RELEASES_LATEST_API)
                .header("Accept", "application/vnd.github+json")
                .header("User-Agent", "PhantomFetch/${BuildConfig.VERSION_NAME}")
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub API вернул HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val root = JSONObject(body)
            val tag = root.optString("tag_name").ifBlank { "latest" }
            val assets = root.optJSONArray("assets") ?: error("В релизе $tag нет файлов")

            val apkMatches = mutableMapOf<Variant, Triple<String, String, Long>>()
            val checksumUrls = mutableListOf<String>()
            for (i in 0 until assets.length()) {
                val a = assets.optJSONObject(i) ?: continue
                val name = a.optString("name")
                val url = a.optString("browser_download_url")
                val size = a.optLong("size", -1L)
                if (name.endsWith("SHA256SUMS", ignoreCase = true) && url.startsWith("http")) {
                    checksumUrls.add(url)
                }
                if (name.endsWith(".apk", ignoreCase = true) && url.startsWith("http")) {
                    Variant.entries.firstOrNull { v ->
                        name.startsWith("PhantomFetch-${v.id}-", ignoreCase = true)
                    }?.let { v ->
                        apkMatches[v] = Triple(name, url, size)
                    }
                }
            }

            // Prefer exact target (`max` for `aria2`, `full` for `lite`); gracefully fall back to `full`.
            val chosenVariant = when {
                apkMatches.containsKey(target) -> target
                target == Variant.MAX && apkMatches.containsKey(Variant.FULL) -> Variant.FULL
                else -> error("В релизе $tag не найдена сборка ${target.id}")
            }
            val (apkName, downloadUrl, sizeBytes) = apkMatches.getValue(chosenVariant)

            var expectedHash: String? = null
            for (sumUrl in checksumUrls) {
                val text = runCatching {
                    val sumReq = Request.Builder()
                        .url(sumUrl)
                        .header("User-Agent", "PhantomFetch/${BuildConfig.VERSION_NAME}")
                        .build()
                    client.newCall(sumReq).execute().use { r ->
                        if (r.isSuccessful) r.body?.string() else null
                    }
                }.getOrNull()
                if (!text.isNullOrBlank()) {
                    expectedHash = parseSha256ForFile(text, apkName)
                    if (expectedHash != null) break
                }
            }

            ReleaseAsset(
                tag = tag,
                variant = chosenVariant,
                apkName = apkName,
                downloadUrl = downloadUrl,
                sizeBytes = sizeBytes,
                expectedSha256 = expectedHash,
            )
        }
    }

    suspend fun downloadAndVerify(
        context: Context,
        asset: ReleaseAsset,
        client: OkHttpClient = buildClient(),
        onProgress: (downloaded: Long, total: Long) -> Unit,
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            updatesDir.listFiles()?.forEach { old ->
                if (old.isFile && old.name != asset.apkName) old.delete()
            }
            val dest = File(updatesDir, asset.apkName)
            val tmp = File(updatesDir, "${asset.apkName}.tmp")

            val req = Request.Builder()
                .url(asset.downloadUrl)
                .header("User-Agent", "PhantomFetch/${BuildConfig.VERSION_NAME}")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Ошибка загрузки APK: HTTP ${resp.code}")
                val body = resp.body ?: error("Пустой ответ сервера")
                val total = if (body.contentLength() > 0L) body.contentLength() else asset.sizeBytes
                var downloaded = 0L
                var lastReportAt = 0L
                body.byteStream().use { input ->
                    tmp.outputStream().use { output ->
                        val buf = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buf)
                            if (n <= 0) break
                            output.write(buf, 0, n)
                            downloaded += n
                            val now = System.currentTimeMillis()
                            if (now - lastReportAt >= 120L || (total > 0L && downloaded >= total)) {
                                lastReportAt = now
                                onProgress(downloaded, total)
                            }
                        }
                    }
                }
            }

            if (tmp.length() < 1_000_000L) {
                tmp.delete()
                error("Скачанный файл слишком мал — попробуй ещё раз")
            }

            val expected = asset.expectedSha256
            if (!expected.isNullOrBlank()) {
                val actual = sha256Hex(tmp)
                if (!actual.equals(expected, ignoreCase = true)) {
                    tmp.delete()
                    error("Не совпал SHA-256: файл повреждён или подменён")
                }
            }

            if (dest.exists()) dest.delete()
            if (!tmp.renameTo(dest)) {
                tmp.copyTo(dest, overwrite = true)
                tmp.delete()
            }
            dest
        }
    }

    /**
     * Launches Android's system package installer for a verified APK in `cacheDir/updates`.
     * Returns a user-facing status string when unknown-sources permission must be enabled first.
     */
    fun launchInstall(context: Context, apkFile: File): Result<String?> = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
            val permIntent = Intent(
                Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                Uri.parse("package:${context.packageName}"),
            ).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(permIntent)
            return@runCatching "Разреши установку из PhantomFetch и нажми «Установить»"
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(installIntent)
        null
    }

    internal fun parseSha256ForFile(sumsText: String, fileName: String): String? {
        for (rawLine in sumsText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            val parts = line.split(Regex("""\s+"""), limit = 2)
            if (parts.size != 2) continue
            val hash = parts[0].trim()
            val candidateName = parts[1].trim().removePrefix("*").substringAfterLast('/')
            if (hash.length == 64 && hash.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' } &&
                candidateName.equals(fileName, ignoreCase = true)
            ) {
                return hash.lowercase()
            }
        }
        return null
    }

    private fun sha256Hex(file: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { inp ->
            val buf = ByteArray(32 * 1024)
            while (true) {
                val n = inp.read(buf)
                if (n <= 0) break
                md.update(buf, 0, n)
            }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }
}
