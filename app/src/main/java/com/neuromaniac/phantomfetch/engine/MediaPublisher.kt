package com.neuromaniac.phantomfetch.engine

import android.content.ContentValues
import android.content.Context
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import java.io.File
import java.io.FileInputStream

/**
 * Publishes completed downloads into MediaStore using IS_PENDING=1 -> 0 and DATE_TAKEN
 * so videos appear immediately at the top of HyperOS Gallery without MANAGE_EXTERNAL_STORAGE.
 */
object MediaPublisher {

    fun publish(
        context: Context,
        sourceFile: File,
        fileName: String,
        mimeType: String?,
        subDir: String,
    ): Uri {
        val resolvedMime = mimeType?.takeIf { it.isNotBlank() } ?: guessMime(fileName)
        val nowMs = System.currentTimeMillis()
        val relPath = "${Environment.DIRECTORY_DOWNLOADS}/PhantomFetch/$subDir"

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val resolver = context.contentResolver
            val isVideo = resolvedMime.startsWith("video/")
            val collection = if (isVideo) {
                MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            } else {
                MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                put(MediaStore.MediaColumns.MIME_TYPE, resolvedMime)
                put(
                    MediaStore.MediaColumns.RELATIVE_PATH,
                    if (isVideo) "${Environment.DIRECTORY_MOVIES}/PhantomFetch" else relPath,
                )
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                if (isVideo) {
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

        val targetDir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), "PhantomFetch/$subDir")
        targetDir.mkdirs()
        val target = File(targetDir, fileName)
        sourceFile.copyTo(target, overwrite = true)
        MediaScannerConnection.scanFile(context, arrayOf(target.absolutePath), arrayOf(resolvedMime), null)
        return Uri.fromFile(target)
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
