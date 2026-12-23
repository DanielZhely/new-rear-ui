package com.newrearui.launcher.ui.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File

/**
 * The panel's clip played backwards, as a clip of its own: what Yoyo's return and
 * Ping-pong play, since a video cannot be decoded backwards — each picture is built from
 * the ones before it.
 *
 * Stretch by stretch from the end: from a key frame to the next, the stretch is decoded
 * whole into memory (a quarter to a half second at the panel's size: a few MB), then fed to
 * the encoder last frame first, each at the time it has backwards. Silent, H.264, the
 * clip's own size. Runs on the thread it is called on; [cancelled] is checked throughout scanning and codec loops.
 * Per-stretch memory and stalled-progress limits retain the forward clip on failure.
 */
object ReverseExport {
    fun reversedUs(ptsUs: Long, lastUs: Long): Long = lastUs - ptsUs

    /** From each key frame to the next, the last stretch first. */
    fun stretchesBackwards(keyStartsUs: List<Long>): List<Pair<Long, Long>> =
        keyStartsUs.indices.reversed().map { i -> keyStartsUs[i] to (keyStartsUs.getOrNull(i + 1) ?: Long.MAX_VALUE) }

    /** True when [out] holds the reversed clip; on false it holds nothing worth keeping. */
    fun run(source: File, out: File, onProgress: (Int) -> Unit, cancelled: () -> Boolean): Boolean {
        val ex = MediaExtractor()
        val guard = ExportGuard(cancelled)
        var decoder: MediaCodec? = null
        var encoder: MediaCodec? = null
        var muxer: MediaMuxer? = null
        try {
            guard.check()
            ex.setDataSource(source.path)
            val track = (0 until ex.trackCount).first {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("video/") == true
            }
            ex.selectTrack(track)
            val format = ex.getTrackFormat(track)
            val w = format.getInteger(MediaFormat.KEY_WIDTH)
            val h = format.getInteger(MediaFormat.KEY_HEIGHT)

            // Where each stretch starts, how many frames there are, and when the last one is.
            val keys = mutableListOf<Long>()
            var lastUs = 0L
            var frames = 0
            while (true) {
                guard.check()
                val t = ex.sampleTime
                if (t < 0) break
                if (ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0) keys += t
                lastUs = maxOf(lastUs, t)
                frames++
                ex.advance()
                guard.progress()
            }
            if (keys.isEmpty() || frames == 0) return false
            val fps = if (format.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                val rawFps = runCatching {
                    when (format.getValueTypeForKey(MediaFormat.KEY_FRAME_RATE)) {
                        MediaFormat.TYPE_FLOAT -> kotlin.math.round(format.getFloat(MediaFormat.KEY_FRAME_RATE)).toInt()
                        else -> format.getInteger(MediaFormat.KEY_FRAME_RATE)
                    }
                }.getOrNull() ?: 30
                maxOf(1, rawFps)
            } else {
                maxOf(1, (frames * 1_000_000L / maxOf(1L, lastUs)).toInt())
            }

            format.setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            val dec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME)!!).also { decoder = it }
            dec.configure(format, null, null, 0)
            dec.start()

            val encFormat = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, w, h).apply {
                setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
                setInteger(MediaFormat.KEY_BIT_RATE, maxOf(2_000_000, w * h * fps / 4))
                setInteger(MediaFormat.KEY_FRAME_RATE, fps)
                setFloat(MediaFormat.KEY_I_FRAME_INTERVAL, 0.5f)
            }
            val enc = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC).also { encoder = it }
            enc.configure(encFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            enc.start()
            val mux = MediaMuxer(out.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).also { muxer = it }
            val sink = Sink(enc, mux, guard)

            val info = MediaCodec.BufferInfo()
            var done = 0
            for ((from, to) in stretchesBackwards(keys)) {
                guard.check()
                guard.beginStretch()
                dec.flush()
                ex.seekTo(from, MediaExtractor.SEEK_TO_CLOSEST_SYNC)
                val stretch = ArrayList<Pair<Long, ByteArray>>()
                var fed = false
                var drained = false
                while (!drained) {
                    guard.check()
                    if (!fed) {
                        val i = dec.dequeueInputBuffer(TICK_US)
                        if (i >= 0) {
                            guard.progress()
                            val t = ex.sampleTime
                            val nextKey = t >= 0 && t != from && ex.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
                            if (t < 0 || nextKey) {
                                dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                fed = true
                            } else {
                                val buf = dec.getInputBuffer(i)
                                val n = if (buf != null) ex.readSampleData(buf, 0) else -1
                                if (n < 0) {
                                    dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                                    fed = true
                                } else {
                                    dec.queueInputBuffer(i, 0, n, t, 0)
                                    ex.advance()
                                }
                            }
                        }
                    }
                    val o = dec.dequeueOutputBuffer(info, TICK_US)
                    if (o < 0) continue
                    guard.progress()
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) drained = true
                    if (info.size > 0 && info.presentationTimeUs >= from && info.presentationTimeUs < to) {
                        dec.getOutputImage(o)?.use { img ->
                            val size = Yuv.size(w, h)
                            guard.reserve(size)
                            val bytes = ByteArray(size)
                            Yuv.pack(img.planes.map { Yuv.Plane(it.buffer, it.rowStride, it.pixelStride) }, w, h, bytes)
                            stretch += info.presentationTimeUs to bytes
                        }
                    }
                    dec.releaseOutputBuffer(o, false)
                }
                for ((pts, bytes) in stretch.sortedByDescending { it.first }) {
                    sink.encode(bytes, w, h, reversedUs(pts, lastUs))
                    done++
                }
                onProgress((100 * done / frames).coerceIn(0, 100))
            }
            sink.finish(lastUs + 1)
            return true
        } catch (_: Exception) {
            return false
        } finally {
            runCatching { decoder?.stop() }; runCatching { decoder?.release() }
            runCatching { encoder?.stop() }; runCatching { encoder?.release() }
            runCatching { muxer?.stop() }; runCatching { muxer?.release() }
            ex.release()
        }
    }

    /** The encoder and the file it writes, fed one frame at a time and drained as it goes. */
    private class Sink(private val enc: MediaCodec, private val mux: MediaMuxer, private val guard: ExportGuard) {
        private val info = MediaCodec.BufferInfo()
        private var track = -1

        fun encode(bytes: ByteArray, w: Int, h: Int, ptsUs: Long) {
            while (true) {
                guard.check()
                val i = enc.dequeueInputBuffer(TICK_US)
                if (i >= 0) {
                    guard.progress()
                    val img = enc.getInputImage(i)
                    if (img == null) {
                        enc.queueInputBuffer(i, 0, 0, ptsUs, 0)
                        drain(false)
                        return
                    }
                    img.use {
                        Yuv.unpack(bytes, w, h, it.planes.map { p -> Yuv.Plane(p.buffer, p.rowStride, p.pixelStride) })
                    }
                    enc.queueInputBuffer(i, 0, Yuv.size(w, h), ptsUs, 0)
                    drain(false)
                    return
                }
                drain(false)
            }
        }

        fun finish(ptsUs: Long) {
            while (true) {
                guard.check()
                val i = enc.dequeueInputBuffer(TICK_US)
                if (i >= 0) { guard.progress(); enc.queueInputBuffer(i, 0, 0, ptsUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM); break }
                drain(false)
            }
            drain(true)
        }

        private fun drain(toEnd: Boolean) {
            while (true) {
                guard.check()
                val o = enc.dequeueOutputBuffer(info, if (toEnd) TICK_US else 0)
                when {
                    o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> { guard.progress(); track = mux.addTrack(enc.outputFormat); mux.start() }
                    o >= 0 -> {
                        guard.progress()
                        val eos = info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                        if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && info.size > 0 && track >= 0) {
                            mux.writeSampleData(track, enc.getOutputBuffer(o)!!, info)
                        }
                        enc.releaseOutputBuffer(o, false)
                        if (eos) return
                    }
                    !toEnd -> return
                }
            }
        }
    }

    private const val TICK_US = 10_000L
}
