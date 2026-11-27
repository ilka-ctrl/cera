package it.esempio.registratore

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import android.provider.OpenableColumns
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.ByteOrder

/**
 * Imports any audio file (m4a, mp3, ogg, opus, wav, ...) converting it to the app's format:
 * WAV, 16,000 Hz, mono, 16 bit. Decoding is done by Android, all on the phone.
 *
 * Tricks for "difficult" files (like those from Google Recorder, in HE-AAC with several tracks):
 *  - if there are several audio tracks, it listens to a piece of each and picks the one with the most sound;
 *  - asks the AAC decoder to always output mono (otherwise it keeps switching between mono and stereo);
 *  - follows the timestamp of each decoded chunk: if the decoder skips something, it fills with silence,
 *    so duration and timings stay those of the original.
 */
object Importer {

    private const val HZ = 16_000
    private const val PROBE_US = 90_000_000L     // to pick the track: the first 90 seconds
    private const val TOLERANCE = HZ / 2        // gaps shorter than half a second don't count

    /** The name of the chosen file, without extension (e.g. "Lecture 3"). */
    fun originalName(ctx: Context, uri: Uri): String {
        var itemName: String? = null
        try {
            ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) itemName = c.getString(0)
            }
        } catch (_: Exception) {
        }
        val n = itemName ?: uri.lastPathSegment ?: "Importata"
        return n.substringAfterLast('/').let { if (it.contains('.')) it.substringBeforeLast('.') else it }
    }

    /** What the file was like and what the converted audio is like (helps figure out if something is wrong). */
    class Info(
        val fmt: String,
        val hz: Int,
        val channelCount: Int,
        val peak: Float,
        val durationMs: Long,
        val originalDurationMs: Long,
        /** Fraction of the converted audio that isn't silence (0-1). */
        val sound: Float,
    ) {
        val silent: Boolean get() = peak < 0.001f || sound < 0.001f
        fun jobDescription(): String =
            "$fmt, $hz Hz, $channelCount canali, volume massimo ${(peak * 100).toInt()}%, " +
                "durata ${Library.formatDuration(durationMs)} (originale ${Library.formatDuration(originalDurationMs)})"
    }

    /** What the decoder produced, collected while converting. */
    private class VolumeStats {
        var peak = 0f
        var samplesBuf = 0L
        var framesWithSound = 0L
        var frames = 0L
        var gaps = 0
        var addedSilence = 0L
        var maxExcess = 0L
        var formatChanges = 0
        var buffer = 0L
        var hz = 0
        var channelCount = 0
        // to count the 30 ms frames with sound
        private var accumulator = 0.0
        private var nAccumulated = 0

        fun addItem(x: Float) {
            val a = Math.abs(x)
            if (a > peak) peak = a
            accumulator += x * x
            nAccumulated++
            samplesBuf++
            if (nAccumulated == 480) {
                frames++
                if (Math.sqrt(accumulator / 480) > 0.002) framesWithSound++
                accumulator = 0.0
                nAccumulated = 0
            }
        }
    }

    /**
     * @return information about the converted file, or null if the conversion was cancelled
     * @throws IOException if the file contains no audio or can't be read
     */
    fun convert(
        ctx: Context,
        uri: Uri,
        destination: File,
        cancelled: () -> Boolean,
        progressCallback: (percent: Int) -> Unit,
        /** The sample rate of the produced WAV: 16 kHz for transcribing, 48 kHz (or the original's) to keep the quality. */
        outHz: Int = HZ,
    ): Info? {
        // 1) Which tracks are there?
        val audioTracks = ArrayList<Int>()
        val formats = ArrayList<MediaFormat>()
        val extractor = MediaExtractor()
        try {
            extractor.setDataSource(ctx, uri, null)
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                formats.add(f)
                DebugLog.writeOut("import", "track $i: $f")
                if (f.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true) audioTracks.add(i)
            }
        } finally {
            extractor.release()
        }
        if (audioTracks.isEmpty()) throw IOException("il file non contiene audio")

        // 2) If there are several audio tracks, pick the one with the most sound.
        val track = if (audioTracks.size == 1) {
            audioTracks[0]
        } else {
            var best = audioTracks[0]
            var bestEnergy = -1.0
            for (t in audioTracks) {
                if (cancelled()) return null
                var sumValue = 0.0
                var n = 0L
                try {
                    decodeAudio(ctx, uri, t, PROBE_US, cancelled, {}, VolumeStats()) { samplesBuf, howManyItems ->
                        for (k in 0 until howManyItems) sumValue += samplesBuf[k] * samplesBuf[k]
                        n += howManyItems
                    }
                } catch (e: Exception) {
                    DebugLog.reportError("import", "test of track $t failed", e)
                }
                val energyOf = if (n > 0) sumValue / n else 0.0
                DebugLog.writeOut("import", "track test $t: average energy $energyOf over ${n / HZ} s")
                if (energyOf > bestEnergy) {
                    bestEnergy = energyOf
                    best = t
                }
            }
            best
        }
        val fmt = formats[track]
        val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
        val durationUs = if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L
        DebugLog.writeOut("import", "using track $track ($mime)")

        // 3) Full conversion.
        val statsValue = VolumeStats()
        val startPos = System.currentTimeMillis()
        var dataBytes = 0L
        FileOutputStream(destination).buffered(256 * 1024).use { out ->
            out.write(ByteArray(44)) // provisional header
            var outBytes = ByteArray(8192)
            val isFinished = decodeAudio(ctx, uri, track, Long.MAX_VALUE, cancelled, progressCallback, statsValue, outHz) { samplesBuf, n ->
                if (outBytes.size < n * 2) outBytes = ByteArray(n * 2)
                for (i in 0 until n) {
                    statsValue.addItem(samplesBuf[i])
                    val v = (samplesBuf[i] * 32768f).toInt().coerceIn(-32768, 32767)
                    outBytes[2 * i] = v.toByte()
                    outBytes[2 * i + 1] = (v shr 8).toByte()
                }
                out.write(outBytes, 0, n * 2)
                dataBytes += n * 2
            }
            if (!isFinished) return null
        }
        RandomAccessFile(destination, "rw").use {
            it.seek(0)
            it.write(Denoiser.wavHeader(dataBytes, outHz))
        }

        val sound = if (statsValue.frames > 0) statsValue.framesWithSound.toFloat() / statsValue.frames else 0f
        DebugLog.writeOut(
            "import",
            "done: ${System.currentTimeMillis() - startPos} ms · buffers=${statsValue.buffer} · audio=${dataBytes / 32000} s " +
                "(original ${durationUs / 1_000_000} s) · max volume=${statsValue.peak} · part with sound=${(sound * 100).toInt()}% · " +
                "format changes=${statsValue.formatChanges} · gaps filled=${statsValue.gaps} (${statsValue.addedSilence / HZ} s) · " +
                "max excess=${statsValue.maxExcess / HZ} s"
        )
        progressCallback(100)
        return Info(mime, statsValue.hz, statsValue.channelCount, minOf(statsValue.peak, 1f), dataBytes * 1000 / (outHz * 2L), durationUs / 1000, sound)
    }

    /**
     * Decodes a track and delivers the audio as 16 kHz mono, in chunks.
     * @param limitUs how far to go (for track sampling)
     * @return false if cancelled
     */
    private fun decodeAudio(
        ctx: Context,
        uri: Uri,
        track: Int,
        limitUs: Long,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
        statsValue: VolumeStats,
        outHz: Int = HZ,
        deliver: (FloatArray, Int) -> Unit,
    ): Boolean {
        val extractor = MediaExtractor()
        var decoder: MediaCodec? = null
        try {
            extractor.setDataSource(ctx, uri, null)
            extractor.selectTrack(track)
            val fmt = extractor.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val durationUs = minOf(limitUs, if (fmt.containsKey(MediaFormat.KEY_DURATION)) fmt.getLong(MediaFormat.KEY_DURATION) else 0L)

            // AAC: always mono output, so the format doesn't change halfway.
            if (mime == MediaFormat.MIMETYPE_AUDIO_AAC) {
                fmt.setInteger(MediaFormat.KEY_AAC_MAX_OUTPUT_CHANNEL_COUNT, 1)
            }

            var hz = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var encode = AudioFormat.ENCODING_PCM_16BIT
            var resampler = Resampler(hz, outHz)

            val dec = MediaCodec.createDecoderByType(mime)
            decoder = dec
            dec.configure(fmt, null, null, 0)
            dec.start()
            if (limitUs == Long.MAX_VALUE) DebugLog.writeOut("import", "decoder: ${dec.name}")

            // How many samples (at 16 kHz) have been delivered: used to fill any gaps.
            var delivered = 0L
            val countOf: (FloatArray, Int) -> Unit = { c, n ->
                delivered += n
                deliver(c, n)
            }
            var firstTimeUs = -1L

            var mono = FloatArray(8192)
            var shorts = ShortArray(16384)
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            var outputEnded = false
            var lastPercent = -1

            while (!outputEnded) {
                if (cancelled()) return false
                var onDone = false

                // 1) Feed the decoder all the file chunks it can accept right now, without waiting.
                while (!inputEnded) {
                    val i = dec.dequeueInputBuffer(0)
                    if (i < 0) break
                    val b = dec.getInputBuffer(i)!!
                    val n = extractor.readSampleData(b, 0)
                    val timeValue = extractor.sampleTime
                    if (n < 0 || timeValue > limitUs) {
                        dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                        inputEnded = true
                    } else {
                        dec.queueInputBuffer(i, 0, n, timeValue, 0)
                        extractor.advance()
                        if (durationUs > 0) {
                            val p = (timeValue * 100 / durationUs).toInt().coerceIn(0, 99)
                            if (p != lastPercent) {
                                lastPercent = p
                                progressCallback(p)
                            }
                        }
                    }
                    onDone = true
                }

                // 2) Take all the audio already decoded. Wait (briefly) only if there was nothing to do.
                while (!outputEnded) {
                    val o = dec.dequeueOutputBuffer(info, if (onDone) 0L else 5_000L)
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                        val f = dec.outputFormat
                        val newHz = f.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                        val newChannels = f.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                        val newEncoding = if (f.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                            f.getInteger(MediaFormat.KEY_PCM_ENCODING)
                        } else {
                            AudioFormat.ENCODING_PCM_16BIT
                        }
                        if (newHz != hz || newChannels != channelCount || newEncoding != encode || statsValue.formatChanges == 0) {
                            statsValue.formatChanges++
                            if (statsValue.formatChanges <= 5 && limitUs == Long.MAX_VALUE) {
                                DebugLog.writeOut("import", "output format: $newHz Hz, $newChannels channels, encoding $newEncoding")
                            }
                        }
                        channelCount = newChannels
                        encode = newEncoding
                        if (newHz != hz) {
                            hz = newHz
                            resampler = Resampler(hz, outHz)
                        }
                        continue
                    }
                    if (o < 0) continue
                    val b = dec.getOutputBuffer(o)
                    statsValue.buffer++
                    if (b != null && info.size > 0) {
                        // If the decoder skipped a chunk, put silence in its place.
                        if (firstTimeUs < 0) firstTimeUs = info.presentationTimeUs
                        val expected = (info.presentationTimeUs - firstTimeUs) * outHz / 1_000_000
                        val discarded = expected - delivered
                        if (discarded > outHz / 2 && discarded < outHz * 600L) {
                            statsValue.gaps++
                            statsValue.addedSilence += discarded
                            if (statsValue.gaps <= 5 && limitUs == Long.MAX_VALUE) {
                                DebugLog.writeOut("import", "gap of ${discarded * 1000 / outHz} ms at ${expected / outHz} s: filled with silence")
                            }
                            var rest = discarded
                            val zeros = FloatArray(4096)
                            while (rest > 0) {
                                val q = minOf(rest, zeros.size.toLong()).toInt()
                                countOf(zeros, q)
                                rest -= q
                            }
                        } else if (-discarded > statsValue.maxExcess) {
                            statsValue.maxExcess = -discarded
                        }

                        b.position(info.offset)
                        b.limit(info.offset + info.size)
                        val sortedOne = b.slice().order(ByteOrder.nativeOrder())
                        val c = maxOf(1, channelCount)
                        val frames: Int
                        if (encode == AudioFormat.ENCODING_PCM_FLOAT) {
                            val fb = sortedOne.asFloatBuffer()
                            frames = fb.remaining() / c
                            if (mono.size < frames) mono = FloatArray(frames)
                            if (c == 1) {
                                fb.get(mono, 0, frames)
                            } else {
                                for (k in 0 until frames) {
                                    var s = 0f
                                    for (ch in 0 until c) s += fb.get(k * c + ch)
                                    mono[k] = s / c
                                }
                            }
                        } else {
                            val sb = sortedOne.asShortBuffer()
                            frames = sb.remaining() / c
                            if (mono.size < frames) mono = FloatArray(frames)
                            if (shorts.size < frames * c) shorts = ShortArray(frames * c)
                            sb.get(shorts, 0, frames * c)
                            val scaleOf = 1f / (32768f * c)
                            for (k in 0 until frames) {
                                var s = 0
                                for (ch in 0 until c) s += shorts[k * c + ch]
                                mono[k] = s * scaleOf
                            }
                        }
                        resampler.addItem(mono, frames, countOf)
                    }
                    dec.releaseOutputBuffer(o, false)
                    onDone = true
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outputEnded = true
                }
            }
            resampler.endPos(countOf)
            statsValue.hz = hz
            statsValue.channelCount = channelCount
            return true
        } finally {
            try {
                decoder?.stop()
            } catch (_: Exception) {
            }
            decoder?.release()
            extractor.release()
        }
    }
}

/** The sample rate of a file's first audio track (0 if it can't be read). */
fun audioSampleRate(f: File): Int {
    Wav.readIn(f)?.let { return it.hz }
    val e = MediaExtractor()
    return try {
        e.setDataSource(f.absolutePath)
        (0 until e.trackCount).map { e.getTrackFormat(it) }
            .firstOrNull { it.getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true }
            ?.getInteger(MediaFormat.KEY_SAMPLE_RATE) ?: 0
    } catch (_: Exception) {
        0
    } finally {
        e.release()
    }
}
