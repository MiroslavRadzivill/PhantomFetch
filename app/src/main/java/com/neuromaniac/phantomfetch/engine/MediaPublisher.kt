package com.neuromaniac.phantomfetch.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.DocumentsContract
import android.provider.MediaStore
import com.neuromaniac.phantomfetch.data.DownloadFolderMode
import com.neuromaniac.phantomfetch.data.FetchSettings
import java.io.File
import java.io.FileInputStream

/**
 * Publishes completed downloads into MediaStore (or a user-selected SAF folder) using
 * IS_PENDING=1 -> 0 and DATE_TAKEN so files appear immediately without MANAGE_EXTERNAL_STORAGE.
 */
object MediaPublisher {

    /**
     * Sanitizes a relative subfolder path under Download/.
     * Rejects traversal segments ("..", "."), backslashes, and control characters.
     */
    fun sanitizeCustomSubdir(raw: String): String {
        return raw.replace('\\', '/')
            .split('/')
            .map { seg -> seg.trim().filter { ch -> ch.code >= 0x20 && ch != ':' && ch != '*' && ch != '?' && ch != '"' && ch != '<' && ch != '>' && ch != '|' } }
            .filter { seg -> seg.isNotEmpty() && seg != "." && seg != ".." }
            .joinToString("/")
    }

    /** Human-readable target folder string shown in Settings and download detail sheets. */
    fun describeFolder(settings: FetchSettings, subDir: String): String = when (settings.folderMode) {
        DownloadFolderMode.DOWNLOADS -> "Download/"
        DownloadFolderMode.CUSTOM -> {
            if (settings.customTreeUri.isNotBlank()) {
                settings.customTreeLabel.ifBlank { decodeTreeLabel(settings.customTreeUri) }
            } else {
                val clean = sanitizeCustomSubdir(settings.customSubdir)
                if (clean.isEmpty()) "Download/" else "Download/$clean/"
            }
        }
        DownloadFolderMode.DEFAULT -> "Download/PhantomFetch/$subDir"
    }

    fun decodeTreeLabel(treeUriString: String): String {
        val decoded = Uri.decode(treeUriString)
        val afterTree = decoded.substringAfter("/tree/", decoded)
        return afterTree.replace("primary:", "Internal/").ifBlank { afterTree }
    }

    fun publish(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String?,
        subDir: String,
        settings: FetchSettings = FetchSettings(),
    ): Uri {
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: guessMime(fileName)
        val nowMs = System.currentTimeMillis()

        // 1. User-selected SAF document tree (any folder on phone or SD card)
        if (settings.folderMode == DownloadFolderMode.CUSTOM && settings.customTreeUri.isNotBlank()) {
            val safUri = runCatching {
                publishToSafTree(context, Uri.parse(settings.customTreeUri), sourceFile, fileName, resolvedMime)
            }.getOrNull()
            if (safUri != null) return safUri
            // Graceful fallback to Download/ if SAF permission was revoked or folder deleted.
        }

        val cleanCustom = sanitizeCustomSubdir(settings.customSubdir)
        val useLegacyDefault = settings.folderMode == DownloadFolderMode.DEFAULT
        val targetRelPath = when (settings.folderMode) {
            DownloadFolderMode.DOWNLOADS -> Environment.DIRECTORY_DOWNLOADS
            DownloadFolderMode.CUSTOM -> {
                if (cleanCustom.isEmpty()) Environment.DIRECTORY_DOWNLOADS
                else "${Environment.DIRECTORY_DOWNLOADS}/$cleanCustom"
            }
            DownloadFolderMode.DEFAULT -> "${Environment.DIRECTORY_DOWNLOADS}/PhantomFetch/$subDir"
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val isVideo = resolvedMime.startsWith("video/")
            val useMovies = useLegacyDefault && isVideo
            val collection = if (useMovies) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (useMovies) "${Environment.DIRECTORY_MOVIES}/PhantomFetch" else targetRelPath,
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (useMovies) {
                    put(MediaStore.Video.Media.DATE_TAKEN, nowMs)
                }
            }
            val uri = resolver.insert(collection, values)
            if (uri != null) {
                resolver.openOutputStream(uri)?.use { out ->
                    FileInputStream(sourceFile).use { inp -> inp.copyTo(out, 64 * 1024) }
                }
                val doneValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(uri, doneValues, null, null)
                return uri
            }
        }

        val subPath = when (settings.folderMode) {
            DownloadFolderMode.DOWNLOADS -> ""
            DownloadFolderMode.CUSTOM -> cleanCustom
            DownloadFolderMode.DEFAULT -> "PhantomFetch/$subDir"
        }
        val downloadsRoot = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val targetDir = if (subPath.isEmpty()) downloadsRoot else File(downloadsRoot, subPath)
        targetDir.mkdirs()
        val target = File(targetDir, fileName)
        sourceFile.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(resolvedMime), null)
        return Uri.fromFile(target)
    }

    private fun publishToSafTree(
        context: Context,
        treeUri: Uri,
        sourceFile: File,
        fileName: String,
        mimeType: String,
    ): Uri? {
        val resolver = context.contentResolver
        val docId = DocumentsContract.getTreeDocumentId(treeUri)
        val parentUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, docId)
        val docUri = DocumentsContract.createDocument(resolver, parentUri, mimeType, fileName) ?: return null
        val out = resolver.openOutputStream(docUri) ?: return null
        out.use { stream ->
            FileInputStream(sourceFile).use { inp -> inp.copyTo(stream, 64 * 1024) }
        }
        return docUri
    }

    private fun guessMime(fileName: String): String = when (fileName.substringAfterLast('.').lowercase()) {
        "mp4" -> "video/mp4"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        "mp3" -> "audio/mpeg"
        "m4a" -> "audio/mp4"
        "apk" -> "application/vnd.android.package-archive"
        "zip" -> "application/zip"
        "pdf" -> "application/pdf"
        "jpg", "jpeg" -> "image/jpeg"
        "png" -> "image/png"
        else -> "application/octet-stream"
    }
}
