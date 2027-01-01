package com.neuromaniac.phantomfetch.ui.util

import android.net.Uri
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Android
import androidx.compose.material.icons.rounded.Archive
import androidx.compose.material.icons.rounded.AudioFile
import androidx.compose.material.icons.rounded.FolderZip
import androidx.compose.material.icons.rounded.InsertDriveFile
import androidx.compose.material.icons.rounded.Language
import androidx.compose.material.icons.rounded.Layers
import androidx.compose.material.icons.rounded.VideoFile
import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import com.neuromaniac.phantomfetch.ui.theme.FetchColors
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Immutable
data class HumanizedName(
    val title: String,
    val detail: String?,
)

object DisplayFormatters {
    private val bracketPrefixRegex = Regex("""^\s*\[([^\]]{2,32})]\s*""")
    private val torrentExtRegex = Regex("""\.torrent$""", RegexOption.IGNORE_CASE)
    private val knownReleaseRegex = Regex(
        """(?i)(?:^|[\s._-])(fitgirl[\s._-]*repack?|dodi[\s._-]*repack?|repack|xatab|decepticon|igruha|gog|steam-?rip|portable)(?:$|[\s._-])""",
    )
    private val multiSpaceRegex = Regex("""\s{2,}""")
    private val dashSepRegex = Regex("""\s*-\s*""")

    fun humanize(rawName: String, url: String = "", mime: String? = null): HumanizedName {
        val original = rawName.trim()
        if (original.isEmpty()) return HumanizedName("Download", null)

        val lower = original.lowercase()
        val isTorrent = lower.endsWith(".torrent") ||
            mime?.contains("bittorrent", ignoreCase = true) == true ||
            url.lowercase().startsWith("magnet:") ||
            url.lowercase().endsWith(".torrent")

        if (!isTorrent) {
            val host = extractHost(url)
            return HumanizedName(original, host)
        }

        var working = torrentExtRegex.replace(original, "")
        var tracker: String? = null
        bracketPrefixRegex.find(working)?.let { m ->
            tracker = m.groupValues[1].trim()
            working = working.removeRange(m.range)
        }

        var releaseTag: String? = null
        knownReleaseRegex.find(working)?.let { m ->
            val rawTag = m.groupValues[1]
                .replace('_', ' ')
                .replace('.', ' ')
                .replace('-', ' ')
                .trim()
            releaseTag = when {
                rawTag.startsWith("fitgirl", true) -> "FitGirl Repack"
                rawTag.startsWith("dodi", true) -> "DODI Repack"
                else -> rawTag.replaceFirstChar { if (it.isLowerCase()) it.titlecase(Locale.getDefault()) else it.toString() }
            }
            working = working.replaceRange(m.range, " ").trim()
        }

        working = working
            .replace('_', ' ')
            .replace(" - ", " — ")
            .let { text ->
                if (!text.contains("—") && text.count { it == '-' } == 1) {
                    dashSepRegex.replaceFirst(text, " — ")
                } else {
                    text
                }
            }
            .replace(Regex("""[._\s-]+$"""), "")
            .replace(multiSpaceRegex, " ")
            .trim()

        val display = working.ifBlank { original }
        val meta = listOfNotNull(releaseTag, tracker).joinToString(" • ").ifBlank { null }
        return HumanizedName(display, meta)
    }

    fun protocolLabel(url: String): String {
        val l = url.trim().lowercase()
        return when {
            l.startsWith("magnet:") -> "MAGNET"
            l.endsWith(".torrent") || l.contains(".torrent?") || (l.startsWith("file://") && l.contains("torrent")) -> "TORRENT"
            l.startsWith("ed2k://") -> "ED2K"
            l.startsWith("sftp://") -> "SFTP"
            l.contains(".m3u8") -> "HLS"
            l.contains(".mpd") -> "DASH"
            l.endsWith(".metalink") || l.endsWith(".meta4") -> "META4"
            l.startsWith("https://") -> "HTTPS"
            l.startsWith("http://") -> "HTTP"
            else -> "FILE"
        }
    }

    fun extractHost(url: String): String? {
        val lower = url.trim().lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://") && !lower.startsWith("sftp://")) {
            return null
        }
        return runCatching {
            Uri.parse(url).host?.removePrefix("www.")?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    fun fileIconAndTint(
        fileName: String,
        mime: String?,
        url: String,
        colors: FetchColors,
    ): Pair<ImageVector, Color> {
        val l = fileName.lowercase()
        val m = mime?.lowercase().orEmpty()
        val u = url.lowercase()
        return when {
            l.endsWith(".apk") || m.contains("package-archive") -> Icons.Rounded.Android to colors.success
            u.startsWith("magnet:") || l.endsWith(".torrent") || m.contains("bittorrent") -> Icons.Rounded.Layers to colors.accent
            m.startsWith("video/") || l.endsWith(".mp4") || l.endsWith(".mkv") || l.endsWith(".webm") -> Icons.Rounded.VideoFile to colors.accent
            m.startsWith("audio/") || l.endsWith(".mp3") || l.endsWith(".m4a") || l.endsWith(".flac") -> Icons.Rounded.AudioFile to colors.warning
            l.endsWith(".zip") || l.endsWith(".7z") || l.endsWith(".rar") || l.endsWith(".tar") || l.endsWith(".gz") -> Icons.Rounded.FolderZip to colors.textPrimary
            u.startsWith("sftp://") -> Icons.Rounded.Language to colors.accent
            l.endsWith(".iso") || l.endsWith(".img") -> Icons.Rounded.Archive to colors.textSecondary
            else -> Icons.Rounded.InsertDriveFile to colors.textSecondary
        }
    }

    fun formatBytes(bytes: Long): String {
        if (bytes < 0L) return "—"
        val kb = bytes / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> "%.2f GB".format(Locale.US, gb)
            mb >= 10.0 -> "%.0f MB".format(Locale.US, mb)
            mb >= 1.0 -> "%.1f MB".format(Locale.US, mb)
            kb >= 1.0 -> "%.0f KB".format(Locale.US, kb)
            else -> "$bytes B"
        }
    }

    fun formatSpeed(bps: Long): String = if (bps <= 0L) "0 B/s" else "${formatBytes(bps)}/s"

    fun formatEta(downloaded: Long, total: Long, speedBps: Long): String? {
        if (total <= 0L || speedBps <= 0L || downloaded >= total) return null
        val sec = ((total - downloaded) / speedBps).coerceAtLeast(1L)
        return when {
            sec < 60L -> "${sec}s"
            sec < 600L -> "${sec / 60L}m ${sec % 60L}s"
            sec < 3600L -> "${sec / 60L}m"
            else -> "${sec / 3600L}h ${(sec % 3600L) / 60L}m"
        }
    }

    fun formatTimestamp(ms: Long): String =
        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(ms))

    fun formatFullDateTime(ms: Long): String =
        SimpleDateFormat("dd MMM yyyy, HH:mm", Locale.getDefault()).format(Date(ms))

    enum class DateGroup { TODAY, YESTERDAY, WEEK, EARLIER }

    fun dateGroup(ms: Long, nowMs: Long = System.currentTimeMillis()): DateGroup {
        val nowCal = Calendar.getInstance().apply { timeInMillis = nowMs }
        val itemCal = Calendar.getInstance().apply { timeInMillis = ms }
        val dayNow = nowCal.get(Calendar.DAY_OF_YEAR) + nowCal.get(Calendar.YEAR) * 1000
        val dayItem = itemCal.get(Calendar.DAY_OF_YEAR) + itemCal.get(Calendar.YEAR) * 1000
        val diff = dayNow - dayItem
        return when {
            diff <= 0 -> DateGroup.TODAY
            diff == 1 -> DateGroup.YESTERDAY
            diff in 2..6 -> DateGroup.WEEK
            else -> DateGroup.EARLIER
        }
    }

    fun dateGroupLabel(ms: Long, nowMs: Long = System.currentTimeMillis()): String = when (dateGroup(ms, nowMs)) {
        DateGroup.TODAY -> "TODAY"
        DateGroup.YESTERDAY -> "YESTERDAY"
        DateGroup.WEEK -> "THIS WEEK"
        DateGroup.EARLIER -> "EARLIER"
    }

    fun clipSupported(text: String): Boolean {
        val l = text.trim().lowercase()
        return l.startsWith("http://") ||
            l.startsWith("https://") ||
            l.startsWith("magnet:?") ||
            l.startsWith("ed2k://") ||
            l.startsWith("sftp://")
    }
}
