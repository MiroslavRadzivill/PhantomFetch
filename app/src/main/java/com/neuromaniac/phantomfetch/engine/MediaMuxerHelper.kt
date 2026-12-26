package com.neuromaniac.phantomfetch.engine

import android.media.MediaExtractor
import android.media.MediaFormat
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.Mp4Muxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

/**
 * Container remux helper backed by Media3 Mp4Muxer (supports H.264/HEVC/AV1/VP9 + AAC/Opus
 * in MP4 without re-encoding). Does NOT encode MP3.
 */
object MediaMuxerHelper {

    @OptIn(UnstableApi::class)
    fun remuxToMp4(inputFiles: List<File>, outputMp4: File): Result<File> = runCatching {
        require(inputFiles.isNotEmpty()) { "No input tracks" }
        outputMp4.parentFile?.mkdirs()
        val fos = FileOutputStream(outputMp4)
        val muxer = Mp4Muxer.Builder(fos).build()
        try {
            val buffer = ByteBuffer.allocateDirect(1024 * 1024)
            for (input in inputFiles) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(input.absolutePath)
                    for (t in 0 until extractor.trackCount) {
                        val mf = extractor.getTrackFormat(t)
                        val mime = mf.getString(MediaFormat.KEY_MIME) ?: continue
                        if (!mime.startsWith("video/") && !mime.startsWith("audio/")) continue
                        val format = toMedia3Format(mf, mime)
                        val trackToken = muxer.addTrack(format)
                        extractor.selectTrack(t)
                        while (true) {
                            buffer.clear()
                            val sampleSize = extractor.readSampleData(buffer, 0)
                            if (sampleSize < 0) break
                            val info = BufferInfo(
                                extractor.sampleTime,
                                sampleSize,
                                extractor.sampleFlags,
                            )
                            buffer.position(0)
                            buffer.limit(sampleSize)
                            muxer.writeSampleData(trackToken, buffer, info)
                            extractor.advance()
                        }
                        extractor.unselectTrack(t)
                    }
                } finally {
                    extractor.release()
                }
            }
        } finally {
            runCatching { muxer.close() }
            runCatching { fos.close() }
        }
        outputMp4
    }

    @OptIn(UnstableApi::class)
    private fun toMedia3Format(mf: MediaFormat, mime: String): Format {
        val builder = Format.Builder().setSampleMimeType(mime)
        if (mime.startsWith("video/")) {
            if (mf.containsKey(MediaFormat.KEY_WIDTH)) builder.setWidth(mf.getInteger(MediaFormat.KEY_WIDTH))
            if (mf.containsKey(MediaFormat.KEY_HEIGHT)) builder.setHeight(mf.getInteger(MediaFormat.KEY_HEIGHT))
            if (mf.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                builder.setFrameRate(mf.getInteger(MediaFormat.KEY_FRAME_RATE).toFloat())
            }
        } else if (mime.startsWith("audio/")) {
            if (mf.containsKey(MediaFormat.KEY_SAMPLE_RATE)) builder.setSampleRate(mf.getInteger(MediaFormat.KEY_SAMPLE_RATE))
            if (mf.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) builder.setChannelCount(mf.getInteger(MediaFormat.KEY_CHANNEL_COUNT))
        }
        val csd = mutableListOf<ByteArray>()
        for (i in 0..2) {
            val key = "csd-$i"
            if (mf.containsKey(key)) {
                val bb = mf.getByteBuffer(key) ?: continue
                val bytes = ByteArray(bb.remaining())
                bb.duplicate().get(bytes)
                csd.add(bytes)
            }
        }
        if (csd.isNotEmpty()) builder.setInitializationData(csd)
        if (mime == MimeTypes.AUDIO_RAW) builder.setPcmEncoding(2)
        return builder.build()
    }
}
