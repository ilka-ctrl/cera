package it.esempio.registratore

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.util.AttributeSet
import android.view.GestureDetector
import android.view.MotionEvent
import android.view.View
import com.google.android.material.color.MaterialColors
import java.io.File
import java.io.IOException
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sqrt

/**
 * The audio waveform: the average level (RMS, in decibels) every 20 ms
 * (50 values per second, from 0 to 255: 0 = -80 dB or less, 255 = maximum level).
 * Computed only once and kept in the app cache (recomputed automatically if the file changes).
 */
object Waveform {

    /** Values per second. */
    const val PER_SECOND = 50
    const val MS_PER_VALUE = 1000 / PER_SECOND

    /**
     * The detailed waveform (for editing): every 5 ms the peak and the RMS, on a linear scale
     * like Audacity's. Each one is a byte: sqrt(amplitude) × 255, so quiet parts keep some precision.
     */
    const val DETAIL_PER_SECOND = 200
    const val MS_PER_DETAIL = 1000 / DETAIL_PER_SECOND

    fun compand(a: Float): Int = (sqrt(a.coerceIn(0f, 1f)) * 255).roundToInt()

    /** From a detail byte back to the amplitude (0..1). */
    fun expand(b: Byte): Float {
        val v = (b.toInt() and 0xff) / 255f
        return v * v
    }

    /** [expand] for every byte value (faster while drawing). */
    val AMPLITUDE = FloatArray(256) { (it / 255f) * (it / 255f) }

    /** The normal waveform's values (dB, 0..255) as linear amplitude. */
    val COARSE_AMPLITUDE = FloatArray(256) { Math.pow(10.0, (it / 255.0 * 80 - 80) / 20).toFloat() }

    // --- The height scale ----------------------------------------------------------------------
    // What fills the height is decided by the voice, not by the loudest noises:
    //  1. the saturated stretches (wind on the microphone, and the 0.5 s around each saturated moment,
    //     still very loud) are left out entirely;
    //  2. the scale is the lower of two levels: the loudest peaks (99.9th percentile) and the voice's
    //     average volume (99th percentile of the RMS of the moments that aren't silence) × [VOICE_HEADROOM].
    //     With normal speech the first is lower and nothing changes; a loud noise that doesn't saturate
    //     (a horn, light wind, a slammed door that lasts) raises the peaks but barely moves the average
    //     volume of the voice, so the second one keeps the voice tall.
    // The bars louder than the scale are drawn full height; the saturated ones in the clipping color.

    /** Detail byte (5 ms peak) from which the audio counts as saturated: about -0.5 dBFS. */
    val SATURATED_DETAIL = compand(0.89f)
    /** Normal waveform byte (20 ms RMS) from which it counts as saturated: -6 dBFS, only distortion gets there. */
    const val SATURATED_COARSE = 236
    /** Peaks of speech in 5 ms are about 1.5–2.5 × its RMS: room for them above the voice level. */
    const val VOICE_HEADROOM = 2.5f
    /** Below this (-50 dBFS) a moment is silence and doesn't count for the voice level. */
    private val SILENT_DETAIL = compand(0.00316f)

    /** Histograms of the 5 ms peaks and RMS for the height scale, fed one moment at a time (also while recording). */
    class Scale {
        private val peaks = LongArray(256)
        private val voice = LongArray(256)
        private var total = 0L
        private var voiceTotal = 0L
        /** The last moments counted (peak << 8 | rms): if saturation arrives, they are taken back out. */
        private val recent = IntArray(GUARD)
        private var recentCount = 0
        private var recentStart = 0
        /** Moments still to leave out after a saturated one. */
        private var skip = 0

        fun reset() {
            peaks.fill(0)
            voice.fill(0)
            total = 0
            voiceTotal = 0
            recentCount = 0
            recentStart = 0
            skip = 0
        }

        private fun count(packed: Int, sign: Int) {
            val p = packed shr 8
            val r = packed and 0xff
            peaks[p] += sign.toLong()
            total += sign
            if (p >= SILENT_DETAIL) {
                voice[r] += sign.toLong()
                voiceTotal += sign
            }
        }

        fun add(peakByte: Int, rmsByte: Int) {
            if (peakByte >= SATURATED_DETAIL) {
                // Saturated: out, and so are the ~0.5 s before it (already counted) and after it.
                for (k in 0 until recentCount) count(recent[(recentStart + k) % GUARD], -1)
                recentCount = 0
                skip = GUARD
                return
            }
            if (skip > 0) {
                skip--
                return
            }
            val packed = (peakByte shl 8) or rmsByte
            count(packed, 1)
            if (recentCount == GUARD) {
                recentStart = (recentStart + 1) % GUARD
                recentCount--
            }
            recent[(recentStart + recentCount) % GUARD] = packed
            recentCount++
        }

        /** The amplitude that fills the height; never less than -40 dB. Everything saturated: full scale. */
        fun reference(): Float {
            if (total <= 0) return 1f
            val loudest = AMPLITUDE[percentileOf(peaks, total, 0.999)]
            val byVoice = if (voiceTotal > 0) AMPLITUDE[percentileOf(voice, voiceTotal, 0.99)] * VOICE_HEADROOM else loudest
            return minOf(loudest, byVoice).coerceIn(0.01f, 1f)
        }

        private fun percentileOf(h: LongArray, n: Long, portion: Double): Int {
            val target = (n * portion).toLong()
            var cum = 0L
            for (k in 0 until 256) {
                cum += h[k]
                if (cum >= target) return k
            }
            return 255
        }

        private companion object {
            /** 100 × 5 ms = 0.5 s */
            const val GUARD = 100
        }
    }

    /**
     * Like [Scale], for the normal waveform (RMS every 20 ms, in dB): the byte that fills the height.
     * Saturated stretches out; then the lower of the 99.9th percentile and the voice level (99th
     * percentile of the moments that aren't silence) plus 2 dB.
     */
    fun coarseReferenceByte(values: ByteArray): Int {
        val guard = 25          // 25 × 20 ms = 0.5 s
        val excluded = BooleanArray(values.size)
        for (i in values.indices) {
            if ((values[i].toInt() and 0xff) >= SATURATED_COARSE) {
                for (j in maxOf(0, i - guard)..minOf(values.size - 1, i + guard)) excluded[j] = true
            }
        }
        val all = IntArray(256)
        val voiced = IntArray(256)
        var n = 0
        var nv = 0
        val silent = (( -50.0 + 80) / 80 * 255).toInt()
        for (i in values.indices) if (!excluded[i]) {
            val v = values[i].toInt() and 0xff
            all[v]++
            n++
            if (v >= silent) {
                voiced[v]++
                nv++
            }
        }
        if (n == 0) return 255
        fun pct(h: IntArray, count: Int, portion: Double): Int {
            val threshold = count * portion
            var cum = 0
            for (v in 0 until 256) {
                cum += h[v]
                if (cum >= threshold) return v
            }
            return 255
        }
        val loudest = pct(all, n, 0.999)
        if (nv == 0) return loudest
        // These bars are themselves average volumes (no peaks to make room for): 2 dB of margin is enough,
        // in this scale (80 dB over 255) about 6 steps.
        val byVoice = (pct(voiced, nv, 0.99) + 6).coerceAtMost(255)
        return minOf(loudest, byVoice)
    }


    /** Caches an already computed detailed waveform (for example the one made while recording). */
    fun persistDetail(ctx: Context, audio: File, detail: ByteArray) {
        if (detail.isEmpty()) return
        try {
            val f = detailCacheFile(ctx, audio)
            f.parentFile?.mkdirs()
            f.writeBytes(detail)
        } catch (_: IOException) {
        }
    }

    /** The detailed waveform, if already computed (no reading of the audio). */
    fun cachedDetail(ctx: Context, audio: File): ByteArray? = try {
        detailCacheFile(ctx, audio).takeIf { it.exists() }?.readBytes()?.takeIf { it.isNotEmpty() }
    } catch (_: IOException) {
        null
    }

    private fun detailCacheFile(ctx: Context, audio: File): File {
        val keyOf = ("d1|" + audio.length() + "|" + audio.lastModified()).hashCode()
        return File(File(ctx.cacheDir, "onde"), "%08x.dettaglio".format(keyOf))
    }

    /**
     * The detailed waveform of [audio] (see [DETAIL_PER_SECOND]); also caches the normal one.
     * Call off the main thread. @return null if cancelled or if the file can't be read
     */
    fun computeDetail(ctx: Context, audio: File, cancelled: () -> Boolean): ByteArray? {
        val f = detailCacheFile(ctx, audio)
        try {
            f.takeIf { it.exists() }?.readBytes()?.takeIf { it.isNotEmpty() }?.let { return it }
        } catch (_: IOException) {
        }
        fun read(source: File): Pair<ByteArray, ByteArray>? {
            val r = Collector(detailed = true)
            val p = (if (source.name.endsWith(".wav")) fromWav(source, cancelled, r) else decodeAudio(source, cancelled, r)) ?: return null
            return p to r.detail()
        }
        var res = try {
            read(audio)
        } catch (e: Exception) {
            DebugLog.reportError("waveform", "detail not computed for ${audio.name}", e)
            null
        }
        if (cancelled()) return null
        if (res == null || res.second.isEmpty() || flat(res.first)) {
            // Plan B, as for the normal waveform: through the converter.
            val tmp = File(ctx.cacheDir, "onda-" + System.nanoTime() + ".wav")
            res = try {
                Importer.convert(ctx, android.net.Uri.fromFile(audio), tmp, cancelled, {}, 48_000) ?: return null
                read(tmp)
            } catch (e: Exception) {
                DebugLog.reportError("waveform", "detail not computed even with the conversion", e)
                null
            } finally {
                tmp.delete()
            }
        }
        val (peaks, detail) = res ?: return null
        if (detail.isEmpty()) return null
        if (cached(ctx, audio) == null) persist(ctx, audio, peaks)
        try {
            f.parentFile?.mkdirs()
            f.writeBytes(detail)
        } catch (_: IOException) {
        }
        return detail
    }

    private fun cacheFile(ctx: Context, audio: File): File {
        // Without the path: renaming or moving a recording doesn't change its waveform.
        val keyOf = ("v3|" + audio.length() + "|" + audio.lastModified()).hashCode()
        return File(File(ctx.cacheDir, "onde"), "%08x.onda".format(keyOf))
    }

    fun cached(ctx: Context, audio: File): ByteArray? = try {
        cacheFile(ctx, audio).takeIf { it.exists() }?.readBytes()
    } catch (_: IOException) {
        null
    }

    /** Caches an already computed waveform (for example during recording). */
    fun persist(ctx: Context, audio: File, peaks: ByteArray) {
        if (peaks.isEmpty()) return
        try {
            val f = cacheFile(ctx, audio)
            f.parentFile?.mkdirs()
            f.writeBytes(peaks)
        } catch (_: IOException) {
        }
    }

    /**
     * When the audio is compressed the waveform stays the same: it's carried over to the new file
     * instead of being recomputed (for hours of recording that would be a long wait).
     * From the WAV, if not already cached, the computation is fast anyway (no decoding needed).
     */
    fun carryTo(ctx: Context, fromPos: File, a: File) {
        try {
            val p = computePeaks(ctx, fromPos) { false } ?: return
            persist(ctx, a, p)
            // The detailed one too (from the WAV it's quick): the detail screen won't have to decode the compressed file.
            computeDetail(ctx, fromPos) { false }?.let { persistDetail(ctx, a, it) }
        } catch (e: Exception) {
            DebugLog.reportError("waveform", "pass failed", e)
        }
    }

    /** Call off the main thread. @return null if cancelled or if the file can't be read */
    fun computePeaks(ctx: Context, audio: File, cancelled: () -> Boolean): ByteArray? {
        cached(ctx, audio)?.takeIf { it.isNotEmpty() }?.let { return it }
        var peaks = try {
            if (audio.name.endsWith(".wav")) fromWav(audio, cancelled) else decodeAudio(audio, cancelled)
        } catch (e: Exception) {
            DebugLog.reportError("waveform", "computation failed for ${audio.name}", e)
            null
        }
        if (cancelled()) return null
        // Plan B: the same converter used to transcribe imported files (slower, but reliable).
        if (peaks == null || peaks.isEmpty() || Waveform.flat(peaks)) {
            DebugLog.writeOut("waveform", "${audio.name}: trying with the conversion to WAV")
            val tmp = File(ctx.cacheDir, "onda-" + System.nanoTime() + ".wav")
            peaks = try {
                Importer.convert(ctx, android.net.Uri.fromFile(audio), tmp, cancelled, {}) ?: return null
                fromWav(tmp, cancelled)
            } catch (e: Exception) {
                DebugLog.reportError("waveform", "the conversion failed too for ${audio.name}", e)
                null
            } finally {
                tmp.delete()
            }
        }
        if (peaks == null) return null
        DebugLog.writeOut("waveform", "${audio.name}: ${peaks.size} values, reference ${reference(peaks)}")
        if (peaks.isEmpty()) return null
        try {
            val f = cacheFile(ctx, audio)
            f.parentFile?.mkdirs()
            f.writeBytes(peaks)
        } catch (_: IOException) {
        }
        return peaks
    }

    /**
     * Collects the samples (from -1 to 1) and computes the level of each 20 ms interval.
     * Also used while recording (one thread adds, the UI reads with [snapshot]).
     */
    class Collector(hz: Int = 16_000, private val detailed: Boolean = false) {
        private val out = java.io.ByteArrayOutputStream()
        private var sumValue = 0.0
        private var nell = 0L
        private var perValue = (hz / PER_SECOND).toLong().coerceAtLeast(1)

        // Detail (only if [detailed]): peak and RMS every 5 ms, for the editing waveform.
        private var fine = ByteArray(if (detailed) 64 * 1024 else 0)
        private var fineLength = 0
        private var fineSum = 0.0
        private var fineMax = 0f
        private var fineCount = 0L
        private var finePer = (hz / DETAIL_PER_SECOND).toLong().coerceAtLeast(1)

        fun hz(hz: Int) {
            perValue = (hz / PER_SECOND).toLong().coerceAtLeast(1)
            finePer = (hz / DETAIL_PER_SECOND).toLong().coerceAtLeast(1)
        }

        fun addItem(v: Float) {
            sumValue += v * v
            if (++nell >= perValue) dispose()
            if (detailed) {
                val a = abs(v)
                if (a > fineMax) fineMax = a
                fineSum += v * v
                if (++fineCount >= finePer) disposeFine()
            }
        }

        @Synchronized
        private fun disposeFine() {
            if (fineLength + 2 > fine.size) fine = fine.copyOf(fine.size * 2)
            fine[fineLength++] = compand(fineMax).toByte()
            fine[fineLength++] = compand(sqrt(fineSum / fineCount).toFloat()).toByte()
            fineSum = 0.0
            fineMax = 0f
            fineCount = 0
        }

        /** The detail: pairs (peak, RMS) every 5 ms, see [compand]. */
        fun detail(): ByteArray {
            if (fineCount > 0) disposeFine()
            return detailSince(0)
        }

        /** The detail bytes added after the first [from] (while recording: only the new ones). */
        @Synchronized
        fun detailSince(from: Int): ByteArray = if (from >= fineLength) ByteArray(0) else fine.copyOfRange(from, fineLength)

        /** 16-bit little-endian PCM samples, mono. */
        fun addPcm(b: ByteArray, n: Int) {
            var i = 0
            while (i + 1 < n) {
                addItem(((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort() / 32768f)
                i += 2
            }
        }

        private fun dispose() {
            val rms = sqrt(sumValue / nell)
            val db = 20 * log10(rms + 1e-9)
            out.write((((db + 80) / 80).coerceIn(0.0, 1.0) * 255).roundToInt())
            sumValue = 0.0
            nell = 0
        }

        fun snapshot(): ByteArray = out.toByteArray()

        fun endPos(): ByteArray {
            if (nell > 0) dispose()
            return out.toByteArray()
        }
    }

    private fun fromWav(f: File, cancelled: () -> Boolean, r: Collector = Collector()): ByteArray? {
        val fmt = Wav.readIn(f) ?: throw IOException("WAV illeggibile")
        if (fmt.bit != 16) throw IOException("WAV a ${fmt.bit} bit")
        r.hz(fmt.hz)
        val channelCount = fmt.channelCount.coerceAtLeast(1)
        f.inputStream().buffered(256 * 1024).use { input ->
            input.skip(44)
            val b = ByteArray(64 * 1024)
            var rest = -1
            var countOf = 0
            var maxFrame = 0f
            while (true) {
                if (cancelled()) return null
                val n = input.read(b)
                if (n <= 0) break
                var i = 0
                // A byte left over from the previous round.
                if (rest >= 0) {
                    val v = ((b[0].toInt() shl 8) or (rest and 0xff)).toShort() / 32768f
                    maxFrame += v / channelCount
                    if (++countOf == channelCount) { r.addItem(maxFrame); countOf = 0; maxFrame = 0f }
                    i = 1
                    rest = -1
                }
                while (i + 1 < n) {
                    val v = ((b[i + 1].toInt() shl 8) or (b[i].toInt() and 0xff)).toShort() / 32768f
                    maxFrame += v / channelCount
                    if (++countOf == channelCount) { r.addItem(maxFrame); countOf = 0; maxFrame = 0f }
                    i += 2
                }
                if (i < n) rest = b[i].toInt()
            }
        }
        return r.endPos()
    }

    /** Opus or AAC: with Android's decoders. */
    private fun decodeAudio(f: File, cancelled: () -> Boolean, r: Collector = Collector()): ByteArray? {
        val extractor = MediaExtractor()
        var dec: MediaCodec? = null
        try {
            extractor.setDataSource(f.absolutePath)
            val track = (0 until extractor.trackCount).firstOrNull {
                extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IOException("nessuna traccia audio")
            extractor.selectTrack(track)
            val fmt = extractor.getTrackFormat(track)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            var hz = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channelCount = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
            var inFloat = false
            r.hz(hz)
            val d = MediaCodec.createDecoderByType(mime)
            dec = d
            d.configure(fmt, null, null, 0)
            d.start()
            val info = MediaCodec.BufferInfo()
            var inputEnded = false
            while (true) {
                if (cancelled()) return null
                if (!inputEnded) {
                    val i = d.dequeueInputBuffer(5_000)
                    if (i >= 0) {
                        val b = d.getInputBuffer(i)!!
                        val n = extractor.readSampleData(b, 0)
                        if (n < 0) {
                            d.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                            inputEnded = true
                        } else {
                            d.queueInputBuffer(i, 0, n, extractor.sampleTime, 0)
                            extractor.advance()
                        }
                    }
                }
                val o = d.dequeueOutputBuffer(info, 5_000)
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val nf = d.outputFormat
                    hz = nf.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channelCount = nf.getInteger(MediaFormat.KEY_CHANNEL_COUNT)
                    inFloat = nf.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                        nf.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
                    r.hz(hz)
                } else if (o >= 0) {
                    val b = d.getOutputBuffer(o)!!.order(ByteOrder.LITTLE_ENDIAN)
                    b.position(info.offset)
                    b.limit(info.offset + info.size)
                    val c = channelCount.coerceAtLeast(1)
                    if (inFloat) {
                        val fb = b.asFloatBuffer()
                        while (fb.remaining() >= c) {
                            var m = 0f
                            repeat(c) { m += fb.get() / c }
                            r.addItem(m)
                        }
                    } else {
                        val sb = b.asShortBuffer()
                        while (sb.remaining() >= c) {
                            var m = 0f
                            repeat(c) { m += sb.get() / 32768f / c }
                            r.addItem(m)
                        }
                    }
                    d.releaseOutputBuffer(o, false)
                    if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) break
                }
            }
            return r.endPos()
        } finally {
            try {
                dec?.stop()
            } catch (_: Exception) {
            }
            dec?.release()
            extractor.release()
        }
    }

    /** All values almost equal: almost certainly something went wrong while reading. */
    fun flat(peaks: ByteArray): Boolean = percentile(peaks, 0.99) - percentile(peaks, 0.01) < 6

    /** The value (0..255) below which the fraction [portion] of the values lies. */
    fun percentile(peaks: ByteArray, portion: Double): Int {
        if (peaks.isEmpty()) return 0
        val countOf = IntArray(256)
        for (b in peaks) countOf[b.toInt() and 0xff]++
        val threshold = peaks.size * portion
        var sumValue = 0
        for (v in 0 until 256) {
            sumValue += countOf[v]
            if (sumValue >= threshold) return v
        }
        return 255
    }

    /** For the log: the voice level in dB. */
    fun reference(peaks: ByteArray): String =
        if (peaks.isEmpty()) "-" else "%.0f dB".format(java.util.Locale.ROOT, percentile(peaks, 0.95) / 255.0 * 80 - 80)

    /**
     * How much to boost the playback volume, in millibels: brings the voice (the loudest parts) to about -14 dB,
     * without exceeding +18 dB (beyond that you mostly hear the noise).
     */
    fun savedMb(peaks: ByteArray?): Int {
        if (peaks == null || peaks.isEmpty()) return 900
        val voiceDb = percentile(peaks, 0.95) / 255.0 * 80 - 80
        return ((-14 - voiceDb).coerceIn(0.0, 18.0) * 100).roundToInt()
    }
}

/** Common parts of the two waveform views. */
abstract class WaveformBase(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {

    protected val dens = resources.displayMetrics.density
    protected val rectF = RectF()

    // ------------------------------------------------------------------
    // The data: the detailed waveform (peak and RMS every 5 ms) or, until it's ready, the normal one
    // (RMS every 20 ms). Drawn on a linear scale, like Audacity, but with Material bars:
    // the body is the average volume, the halo around it the peaks.
    // ------------------------------------------------------------------

    /** The normal waveform (dB every 20 ms): used while the detailed one isn't there. */
    var peaks: ByteArray? = null
        set(v) {
            val wasEmpty = !hasData()
            field = v
            if (v != null && v.isNotEmpty()) {
                // The level that fills the height: the loudest moments (99.9%), not a single click.
                val ref = Waveform.coarseReferenceByte(v)
                coarseLoudest = Waveform.COARSE_AMPLITUDE[ref].coerceAtLeast(MIN_REFERENCE)
                if (wasEmpty) startAppear()
            }
            invalidate()
        }
    private var coarseLoudest = 1f

    /** Detail: pairs (peak, RMS) in [Waveform.compand] form, and the same grouped by 16 (80 ms) for wide views. */
    private var detailBytes = ByteArray(0)
    private var detailCount = 0
    private var groupPeak = FloatArray(0)
    private var groupSquare = FloatArray(0)
    private var groupCount = 0
    private var accPeak = 0f
    private var accSquare = 0f
    private var accN = 0
    private val scale = Waveform.Scale()
    /** The level that fills the height (see [updateReference]). */
    private var loudest = 1f

    /** The detailed waveform ([Waveform.computeDetail]). */
    var detail: ByteArray? = null
        set(v) {
            val wasEmpty = !hasData()
            field = v
            detailCount = 0
            groupCount = 0
            accN = 0
            accPeak = 0f
            accSquare = 0f
            scale.reset()
            if (v != null) appendDetail(v)
            if (wasEmpty && detailCount > 0) startAppear()
            invalidate()
        }

    /** How many detail bytes there are (while recording: to ask only for the new ones). */
    val detailSize: Int get() = detailCount * 2

    /** Adds detail at the end (while recording). */
    fun appendDetail(b: ByteArray) {
        if (b.size < 2) return
        val needed = detailCount * 2 + b.size
        if (needed > detailBytes.size) detailBytes = detailBytes.copyOf(maxOf(needed, detailBytes.size * 2, 64 * 1024))
        val groupsNeeded = (detailCount + b.size / 2) / GROUP + 1
        if (groupsNeeded > groupPeak.size) {
            val n = maxOf(groupsNeeded, groupPeak.size * 2, 1024)
            groupPeak = groupPeak.copyOf(n)
            groupSquare = groupSquare.copyOf(n)
        }
        var i = 0
        while (i + 1 < b.size) {
            val pb = b[i].toInt() and 0xff
            val rb = b[i + 1].toInt() and 0xff
            detailBytes[detailCount * 2] = b[i]
            detailBytes[detailCount * 2 + 1] = b[i + 1]
            detailCount++
            scale.add(pb, rb)
            val p = Waveform.AMPLITUDE[pb]
            val r = Waveform.AMPLITUDE[rb]
            if (p > accPeak) accPeak = p
            accSquare += r * r
            if (++accN == GROUP) {
                groupPeak[groupCount] = accPeak
                groupSquare[groupCount] = accSquare / GROUP
                groupCount++
                accN = 0
                accPeak = 0f
                accSquare = 0f
            }
            i += 2
        }
        updateReference()
        invalidate()
    }

    /** The loudest moments fill the height, leaving out the saturated stretches (see [Waveform.Scale]). */
    private fun updateReference() {
        loudest = scale.reference().coerceAtLeast(MIN_REFERENCE)
    }

    protected fun hasData() = detailCount > 0 || (peaks?.isNotEmpty() == true)

    // The level of a stretch, computed by [measureStretch].
    /** Peak and RMS of the stretch, 0..1 of the height. */
    protected var levelPeak = 0f
    protected var levelRms = 0f
    /** Below -50 dBFS: true silence (drawn as a dot). */
    protected var levelSilent = false
    /** The peak touches the maximum: the top of the bar in the error color. */
    protected var levelClipped = false
    /** There are peaks (with only the normal waveform there's no halo). */
    protected var levelHasPeak = false

    /** Computes the level of [fromMs, toMs). @return false if there's no data there */
    protected fun measureStretch(fromMs: Double, toMs: Double): Boolean {
        if (detailCount > 0) {
            val from = (fromMs / Waveform.MS_PER_DETAIL).toInt().coerceAtLeast(0)
            if (from >= detailCount) return false
            val to = kotlin.math.ceil(toMs / Waveform.MS_PER_DETAIL).toInt().coerceIn(from + 1, detailCount)
            var peak = 0f
            var square = 0f
            var i = from
            // Many values: the 80 ms groups in the middle (much faster with long recordings).
            if (to - from > GROUP * 2) {
                val firstGroup = (from + GROUP - 1) / GROUP
                val lastGroup = minOf(to / GROUP, groupCount)
                while (i < firstGroup * GROUP) {
                    val p = Waveform.AMPLITUDE[detailBytes[2 * i].toInt() and 0xff]
                    val r = Waveform.AMPLITUDE[detailBytes[2 * i + 1].toInt() and 0xff]
                    if (p > peak) peak = p
                    square += r * r
                    i++
                }
                for (g in firstGroup until lastGroup) {
                    if (groupPeak[g] > peak) peak = groupPeak[g]
                    square += groupSquare[g] * GROUP
                }
                i = maxOf(i, lastGroup * GROUP)
            }
            while (i < to) {
                val p = Waveform.AMPLITUDE[detailBytes[2 * i].toInt() and 0xff]
                val r = Waveform.AMPLITUDE[detailBytes[2 * i + 1].toInt() and 0xff]
                if (p > peak) peak = p
                square += r * r
                i++
            }
            val rms = sqrt(square / (to - from))
            levelSilent = peak < SILENCE
            // Same threshold as the height scale: from about -0.5 dBFS it's saturated (wind reaches 0.9–1).
            levelClipped = peak >= SATURATED
            levelHasPeak = true
            levelPeak = (peak / loudest).coerceAtMost(1f)
            levelRms = (rms / loudest).coerceAtMost(levelPeak)
            return true
        }
        val p = peaks ?: return false
        if (p.isEmpty()) return false
        val from = (fromMs / Waveform.MS_PER_VALUE).toInt().coerceAtLeast(0)
        if (from >= p.size) return false
        val to = kotlin.math.ceil(toMs / Waveform.MS_PER_VALUE).toInt().coerceIn(from + 1, p.size)
        var square = 0f
        var saturated = false
        for (i in from until to) {
            val b = p[i].toInt() and 0xff
            val a = Waveform.COARSE_AMPLITUDE[b]
            square += a * a
            if (b >= Waveform.SATURATED_COARSE) saturated = true
        }
        val rms = sqrt(square / (to - from))
        levelSilent = rms < SILENCE / 2
        levelClipped = saturated
        levelHasPeak = false
        levelRms = (rms / coarseLoudest).coerceAtMost(1f)
        levelPeak = levelRms
        return true
    }

    private companion object {
        /** Detail values per group (16 × 5 ms = 80 ms). */
        const val GROUP = 16
        /** -50 dBFS: below this it's silence. */
        const val SILENCE = 0.00316f
        /** The amplitude of [Waveform.SATURATED_DETAIL]: from here the bar is drawn as saturated. */
        val SATURATED = Waveform.AMPLITUDE[Waveform.SATURATED_DETAIL]
        /** -40 dBFS: a nearly silent file isn't blown up to full height. */
        const val MIN_REFERENCE = 0.01f
        /** How far a screen-reader swipe moves (like the ±10 buttons). */
        const val ACCESSIBILITY_STEP_MS = 10_000L
    }

    // ------------------------------------------------------------------
    // Appearing: when the waveform arrives, the bars grow from the center, from left to right
    // ------------------------------------------------------------------

    private var appear = 1f
    private var appearAnimator: android.animation.ValueAnimator? = null
    /** While recording the bars arrive one by one: no appearing animation. */
    var live = false

    private fun startAppear() {
        if (live) return
        appearAnimator?.cancel()
        appearAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 600
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener {
                appear = it.animatedValue as Float
                invalidate()
            }
            start()
        }
    }

    /** How grown the bar at [xFraction] (0..1 of the width) is, during the appearing. */
    protected fun growAt(xFraction: Float): Float {
        if (appear >= 1f) return 1f
        val g = ((appear * 1.4f - xFraction * 0.4f)).coerceIn(0f, 1f)
        return 1f - (1f - g) * (1f - g)
    }

    var durationMs = 0L
        set(v) {
            field = v
            invalidate()
        }
    var positionMs = 0L
        set(v) {
            if (field != v) {
                field = v
                invalidate()
            }
        }

    /** While the finger moves (only to show the time). */
    var drag: ((Long) -> Unit)? = null
    /** When the finger is lifted or on tap: go there. */
    var go: ((Long) -> Unit)? = null

    /** The text shown instead of the bars (for example while computing). */
    var statusMessage: String? = null
        set(v) {
            field = v
            invalidate()
        }
    private val pMessage = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformBase, com.google.android.material.R.attr.colorOnSurfaceVariant)
        textSize = 13 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    /** If the data isn't there yet, draws the message and returns true. */
    protected fun drawMessage(c: Canvas): Boolean {
        if (hasData()) return false
        val m = statusMessage ?: return false
        c.drawText(m, width / 2f, height / 2f - (pMessage.ascent() + pMessage.descent()) / 2, pMessage)
        return true
    }

    // ------------------------------------------------------------------
    // Accessibility: for screen readers (TalkBack) the waveform behaves like a seek bar.
    // Swiping up/down (or the volume keys) moves 10 seconds; the position is read as "1:20 of 45:00".
    // ------------------------------------------------------------------

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        isScreenReaderFocusable = true
    }

    /** Extra text read after the position (for example the selection). */
    protected open fun accessibilityExtra(): String? = null

    private fun accessibilityState(): String {
        if (durationMs <= 0 || (peaks == null && statusMessage != null)) return statusMessage.orEmpty()
        val state = context.getString(R.string.a11y_posizione, Library.formatDuration(positionMs), Library.formatDuration(durationMs))
        return accessibilityExtra()?.let { "$state. $it" } ?: state
    }

    override fun getAccessibilityClassName(): CharSequence = android.widget.SeekBar::class.java.name

    override fun onInitializeAccessibilityNodeInfo(info: android.view.accessibility.AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        if (contentDescription.isNullOrEmpty()) info.contentDescription = context.getString(R.string.posizione_audio)
        info.stateDescription = accessibilityState()
        if (durationMs <= 0) return
        info.rangeInfo = android.view.accessibility.AccessibilityNodeInfo.RangeInfo(
            android.view.accessibility.AccessibilityNodeInfo.RangeInfo.RANGE_TYPE_FLOAT,
            0f, durationMs / 1000f, positionMs.coerceIn(0, durationMs) / 1000f,
        )
        if (go != null && isEnabled) {
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_FORWARD)
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_BACKWARD)
            info.addAction(android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction.ACTION_SET_PROGRESS)
        }
    }

    override fun performAccessibilityAction(action: Int, arguments: android.os.Bundle?): Boolean {
        val target = go
        if (target != null && isEnabled && durationMs > 0) {
            val ms = when (action) {
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_FORWARD -> positionMs + ACCESSIBILITY_STEP_MS
                android.view.accessibility.AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD -> positionMs - ACCESSIBILITY_STEP_MS
                android.R.id.accessibilityActionSetProgress ->
                    arguments?.let { (it.getFloat(android.view.accessibility.AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE) * 1000).toLong() }
                else -> null
            }
            if (ms != null) {
                positionMs = ms.coerceIn(0, durationMs)
                target(positionMs)
                // Setting the state description makes the screen reader read the new position.
                stateDescription = accessibilityState()
                return true
            }
        }
        return super.performAccessibilityAction(action, arguments)
    }

    // ------------------------------------------------------------------
    // Drawing a bar: halo (peaks), body (average volume), dot (silence), red top (saturation)
    // ------------------------------------------------------------------

    private val pBodyPlayed = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformBase, androidx.appcompat.R.attr.colorPrimary)
    }
    private val pHaloPlayed = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pBodyPlayed.color; alpha = 85 }
    private val pBodyToPlay = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformBase, com.google.android.material.R.attr.colorOnSurfaceVariant)
        alpha = 170
    }
    private val pHaloToPlay = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = pBodyToPlay.color; alpha = 60 }
    // Saturated audio: the whole bar in the error color (body full, peak halo lighter).
    private val pClipped = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformBase, androidx.appcompat.R.attr.colorError)
    }
    private val pClippedHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = pClipped.color
        alpha = 110
    }
    private val minBar = 4 * dens

    /** The usable height (a small margin at the top and bottom). */
    protected open val fullHeight: Float get() = height - 4 * dens

    /**
     * Draws a bar centered on [cx] with the given level (0..1 of the height).
     * @param grow 0..1, to make it grow (appearing, newest bar while recording)
     */
    protected fun drawBar(
        c: Canvas, cx: Float, widthPx: Float,
        peak: Float, rms: Float, silent: Boolean, clipped: Boolean, hasPeak: Boolean,
        played: Boolean, grow: Float = 1f,
    ) {
        val cy = height / 2f
        if (silent) {
            // True silence: a small dot, so it's clear it's not a quiet part.
            if (grow > 0.5f) c.drawCircle(cx, cy, min(widthPx / 2, 1.2f * dens), if (played) pBodyPlayed else pBodyToPlay)
            return
        }
        val radius = widthPx / 2
        val hp = max(minBar, peak * fullHeight) * grow
        val hr = min(hp, max(minBar, rms * fullHeight) * grow)
        if (hasPeak && hp > hr + 1f) {
            rectF.set(cx - radius, cy - hp / 2, cx + radius, cy + hp / 2)
            c.drawRoundRect(rectF, radius, radius, if (clipped) pClippedHalo else if (played) pHaloPlayed else pHaloToPlay)
        }
        rectF.set(cx - radius, cy - hr / 2, cx + radius, cy + hr / 2)
        c.drawRoundRect(rectF, radius, radius, if (clipped) pClipped else if (played) pBodyPlayed else pBodyToPlay)
    }

    /** Measures [fromMs, toMs) and draws its bar; nothing if there is no data. */
    protected fun drawStretch(c: Canvas, cx: Float, widthPx: Float, fromMs: Double, toMs: Double, played: Boolean, grow: Float = 1f) {
        if (!measureStretch(fromMs, toMs)) return
        drawBar(c, cx, widthPx, levelPeak, levelRms, levelSilent, levelClipped, levelHasPeak, played, grow)
    }

    // Silhouette (very zoomed in, less than 5 ms per pixel): a continuous shape instead of bars.
    private val pathPeak = android.graphics.Path()
    private val pathRms = android.graphics.Path()

    /**
     * Draws [fromMs, fromMs + msPerPx × width) as a smooth silhouette: peaks (halo) and RMS (body),
     * interpolated between the 5 ms values. The part before [xPlayed] in the "played" color.
     */
    protected fun drawSilhouette(c: Canvas, fromMs: Double, msPerPx: Double, xPlayed: Float) {
        if (detailCount == 0) return
        val cy = height / 2f
        val half = fullHeight / 2
        val w = width
        val tops = FloatArray(w + 1)
        val bodies = FloatArray(w + 1)
        for (x in 0..w) {
            val pos = (fromMs + x * msPerPx) / Waveform.MS_PER_DETAIL - 0.5
            val i0 = kotlin.math.floor(pos).toInt().coerceIn(0, detailCount - 1)
            val i1 = (i0 + 1).coerceAtMost(detailCount - 1)
            val t = (pos - i0).toFloat().coerceIn(0f, 1f)
            val p = Waveform.AMPLITUDE[detailBytes[2 * i0].toInt() and 0xff] * (1 - t) + Waveform.AMPLITUDE[detailBytes[2 * i1].toInt() and 0xff] * t
            val r = Waveform.AMPLITUDE[detailBytes[2 * i0 + 1].toInt() and 0xff] * (1 - t) + Waveform.AMPLITUDE[detailBytes[2 * i1 + 1].toInt() and 0xff] * t
            tops[x] = max(0.5f, (p / loudest).coerceAtMost(1f) * half)
            bodies[x] = min(tops[x], (r / loudest).coerceAtMost(1f) * half)
        }
        fun build(path: android.graphics.Path, h: FloatArray) {
            path.reset()
            path.moveTo(0f, cy - h[0])
            for (x in 1..w) path.lineTo(x.toFloat(), cy - h[x])
            for (x in w downTo 0) path.lineTo(x.toFloat(), cy + h[x])
            path.close()
        }
        build(pathPeak, tops)
        build(pathRms, bodies)
        val split = xPlayed.coerceIn(0f, w.toFloat())
        c.save()
        c.clipRect(0f, 0f, split, height.toFloat())
        c.drawPath(pathPeak, pHaloPlayed)
        c.drawPath(pathRms, pBodyPlayed)
        c.restore()
        c.save()
        c.clipRect(split, 0f, w.toFloat(), height.toFloat())
        c.drawPath(pathPeak, pHaloToPlay)
        c.drawPath(pathRms, pBodyToPlay)
        c.restore()
    }
}

/** The zoomed waveform: it scrolls under the playback position line, in the center. Drag it with a finger. */
class WaveformZoom(ctx: Context, attrs: AttributeSet?) : WaveformBase(ctx, attrs) {

    /** Each bar: 100 ms. */
    private val msPerBar = 100
    private val step = 5 * dens
    private val barWidth = 3 * dens
    private val pLine = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformZoom, androidx.appcompat.R.attr.colorPrimary)
        strokeWidth = 2 * dens
    }
    private val pText = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformZoom, com.google.android.material.R.attr.colorOnSurfaceVariant)
        textSize = 11 * resources.displayMetrics.scaledDensity
        textAlign = Paint.Align.CENTER
    }

    /** How many ms fit in the view's width (the overview needs it for its box). */
    val visibleMs: Long get() = if (width == 0) 0L else (width / step * msPerBar).toLong()

    private var dragging = false
    private var draggedPosition = 0L

    private val gestures = GestureDetector(ctx, object : GestureDetector.SimpleOnGestureListener() {
        override fun onDown(e: MotionEvent): Boolean {
            draggedPosition = positionMs
            return true
        }

        override fun onScroll(e1: MotionEvent?, e2: MotionEvent, dx: Float, dy: Float): Boolean {
            dragging = true
            parent?.requestDisallowInterceptTouchEvent(true)
            draggedPosition = (draggedPosition + (dx / step * msPerBar).toLong()).coerceIn(0, durationMs)
            positionMs = draggedPosition
            drag?.invoke(draggedPosition)
            return true
        }

        override fun onSingleTapUp(e: MotionEvent): Boolean {
            // A tap: go to the tapped point.
            val ms = (positionMs + ((e.x - width / 2f) / step * msPerBar).toLong()).coerceIn(0, durationMs)
            positionMs = ms
            go?.invoke(ms)
            return true
        }
    })

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (!isEnabled) return false
        val r = gestures.onTouchEvent(e)
        if ((e.action == MotionEvent.ACTION_UP || e.action == MotionEvent.ACTION_CANCEL) && dragging) {
            dragging = false
            go?.invoke(draggedPosition)
        }
        return r || super.onTouchEvent(e)
    }

    override fun onDraw(c: Canvas) {
        if (drawMessage(c)) return
        val center = width / 2f
        // The bar the position falls in and the offset within it (for smooth scrolling).
        val currentBar = positionMs / msPerBar
        val fraction = (positionMs % msPerBar).toFloat() / msPerBar
        val halfBars = (width / step / 2).toInt() + 2
        val lastItem = durationMs / msPerBar
        for (k in -halfBars..halfBars) {
            val indexValue = currentBar + k
            if (indexValue < 0 || indexValue > lastItem) continue
            val x = center + (k - fraction) * step + step / 2
            val barStart = indexValue * msPerBar
            // While recording, the newest bar grows as its audio arrives.
            val grow = if (live) ((positionMs - barStart).toFloat() / msPerBar).coerceIn(0.15f, 1f) else growAt(x / width)
            drawStretch(c, x, barWidth, barStart.toDouble(), (barStart + msPerBar).toDouble(), k < 0, grow)
        }
        // A label every 5 seconds, at the bottom.
        val startMs = positionMs - (center / step * msPerBar).toLong()
        val endMs = positionMs + (center / step * msPerBar).toLong()
        var t = (max(0, startMs) / 5000 + 1) * 5000
        while (t <= min(endMs, durationMs)) {
            val x = center + (t - positionMs).toFloat() / msPerBar * step
            c.drawText(Library.formatDuration(t), x, height - 2 * dens, pText)
            t += 5000
        }
        c.drawLine(center, 0f, center, height.toFloat(), pLine)
    }
}

/** The whole recording in small: the box shows the zoomed part above; tap or drag to move. */
class WaveformOverview(ctx: Context, attrs: AttributeSet?) : WaveformBase(ctx, attrs) {

    private val step = 3 * dens
    private val barWidth = 2 * dens
    private val edgeMargin = 8 * dens
    private val pBox = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformOverview, androidx.appcompat.R.attr.colorPrimary)
        alpha = 40
    }
    private val pBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformOverview, androidx.appcompat.R.attr.colorPrimary)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dens
    }

    /** How wide the part shown by the zoomed view is. */
    var visibleMs = 0L
        set(v) {
            field = v
            invalidate()
        }

    private fun msFromX(x: Float): Long {
        val useful = width - 2 * edgeMargin
        if (useful <= 0 || durationMs <= 0) return 0
        return (((x - edgeMargin) / useful).coerceIn(0f, 1f) * durationMs).toLong()
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                positionMs = msFromX(e.x)
                drag?.invoke(positionMs)
            }
            MotionEvent.ACTION_MOVE -> {
                positionMs = msFromX(e.x)
                drag?.invoke(positionMs)
            }
            MotionEvent.ACTION_UP -> go?.invoke(msFromX(e.x))
            MotionEvent.ACTION_CANCEL -> go?.invoke(positionMs)
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (drawMessage(c)) return
        val useful = width - 2 * edgeMargin
        if (useful <= 0) return
        val bars = (useful / step).toInt().coerceAtLeast(1)
        val xPosition = edgeMargin + if (durationMs > 0) positionMs.toFloat() / durationMs * useful else 0f
        if (durationMs > 0) for (k in 0 until bars) {
            val x = edgeMargin + k * step + step / 2
            val from = k.toDouble() * durationMs / bars
            val to = (k + 1).toDouble() * durationMs / bars
            drawStretch(c, x, barWidth, from, to, x <= xPosition, growAt(x / width))
        }
        // The box of the zoomed part.
        if (durationMs > 0 && visibleMs > 0) {
            val half = visibleMs / 2f / durationMs * useful
            rectF.set(
                (xPosition - half).coerceAtLeast(edgeMargin / 2), 1 * dens,
                (xPosition + half).coerceAtMost(width - edgeMargin / 2), height - 1 * dens,
            )
            val radius = 8 * dens
            c.drawRoundRect(rectF, radius, radius, pBox)
            c.drawRoundRect(rectF, radius, radius, pBorder)
        }
    }
}

/**
 * Waveform for editing: tap to move the playback position, drag with one finger
 * to select a stretch, drag the two handles to adjust it.
 * With two fingers, zoom (pinch) and scroll.
 */
class WaveformSelection(ctx: Context, attrs: AttributeSet?) : WaveformBase(ctx, attrs) {

    private val pSelection = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformSelection, androidx.appcompat.R.attr.colorPrimary)
        alpha = 50
    }
    private val pHandle = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformSelection, androidx.appcompat.R.attr.colorPrimary)
        strokeWidth = 3 * dens
    }
    private val pHead = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformSelection, com.google.android.material.R.attr.colorOnSurface)
        strokeWidth = 2 * dens
    }
    private val pTime = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@WaveformSelection, com.google.android.material.R.attr.colorOnSurfaceVariant)
        textSize = 11 * resources.displayMetrics.scaledDensity
    }
    private val step = 3 * dens
    private val barWidth = 2 * dens

    // Zoom with the buttons: for a moment the bars move from the old heights to the new ones.
    private var morph = 1f
    private var oldStart = 0L
    private var oldMs = 0L
    private var morphAnimator: android.animation.ValueAnimator? = null

    /** The selection in ms (-1 = none). */
    var selFrom = -1L
        private set
    var selTo = -1L
        private set

    /** The visible stretch: [viewStart, viewStart + viewMs). */
    private var viewStart = 0L
    private var viewMs = 0L

    override fun accessibilityExtra(): String? =
        if (selFrom >= 0 && selTo > selFrom) context.getString(R.string.a11y_selezione, Library.formatDuration(selFrom), Library.formatDuration(selTo))
        else null

    /** Changes the selection (also from outside, for example "Start here"). */
    var onSelectionChanged: ((Long, Long) -> Unit)? = null

    fun setRange(fromPos: Long, a: Long) {
        if (fromPos < 0 || a < 0) {
            selFrom = -1
            selTo = -1
        } else {
            selFrom = minOf(fromPos, a).coerceIn(0, durationMs)
            selTo = maxOf(fromPos, a).coerceIn(0, durationMs)
        }
        onSelectionChanged?.invoke(selFrom, selTo)
        invalidate()
    }

    private fun ensureVisible() {
        if (viewMs <= 0 || viewMs > durationMs) {
            viewMs = durationMs
            viewStart = 0
        }
        viewStart = viewStart.coerceIn(0, maxOf(0, durationMs - viewMs))
    }

    private fun xFromMs(ms: Long): Float = if (viewMs <= 0) 0f else (ms - viewStart).toFloat() / viewMs * width
    private fun msFromX(x: Float): Long = (viewStart + (x / width.coerceAtLeast(1)) * viewMs).toLong().coerceIn(0, durationMs)

    /** Zooms in (or out) around the playback position. */
    fun zoom(factor: Float) {
        ensureVisible()
        oldStart = viewStart
        oldMs = viewMs
        morphAnimator?.cancel()
        morphAnimator = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 150
            interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener {
                morph = it.animatedValue as Float
                invalidate()
            }
            start()
        }
        val center = if (positionMs in viewStart..(viewStart + viewMs)) positionMs else viewStart + viewMs / 2
        val newValue = (viewMs / factor).toLong().coerceIn(2_000L.coerceAtMost(durationMs), durationMs)
        viewStart = center - (center - viewStart) * newValue / maxOf(1, viewMs)
        viewMs = newValue
        ensureVisible()
        invalidate()
    }

    private enum class Gesture { NOBODY, START_MARK, END_MARK, NEW_ITEM, PINCH }

    private var gesture = Gesture.NOBODY
    private var xDown = 0f
    private var msDown = 0L
    private var moved = false
    private var pinchDistance = 0f
    private var pinchViewMs = 0L
    private var pinchCenter = 0L

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (durationMs <= 0) return false
        ensureVisible()
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                parent?.requestDisallowInterceptTouchEvent(true)
                xDown = e.x
                msDown = msFromX(e.x)
                moved = false
                val nearby = 24 * dens
                gesture = when {
                    selFrom >= 0 && kotlin.math.abs(e.x - xFromMs(selFrom)) < nearby -> Gesture.START_MARK
                    selTo >= 0 && kotlin.math.abs(e.x - xFromMs(selTo)) < nearby -> Gesture.END_MARK
                    else -> Gesture.NEW_ITEM
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> if (e.pointerCount == 2) {
                gesture = Gesture.PINCH
                pinchDistance = kotlin.math.abs(e.getX(0) - e.getX(1)).coerceAtLeast(1f)
                pinchViewMs = viewMs
                pinchCenter = msFromX((e.getX(0) + e.getX(1)) / 2)
            }
            MotionEvent.ACTION_MOVE -> {
                if (kotlin.math.abs(e.x - xDown) > 8 * dens) moved = true
                when (gesture) {
                    Gesture.START_MARK -> setRange(msFromX(e.x), selTo)
                    Gesture.END_MARK -> setRange(selFrom, msFromX(e.x))
                    Gesture.NEW_ITEM -> if (moved) setRange(msDown, msFromX(e.x))
                    Gesture.PINCH -> if (e.pointerCount >= 2) {
                        val d = kotlin.math.abs(e.getX(0) - e.getX(1)).coerceAtLeast(1f)
                        val newValue = (pinchViewMs * pinchDistance / d).toLong()
                            .coerceIn(2_000L.coerceAtMost(durationMs), durationMs)
                        val xc = (e.getX(0) + e.getX(1)) / 2
                        viewMs = newValue
                        viewStart = pinchCenter - (xc / width * newValue).toLong()
                        ensureVisible()
                        invalidate()
                    }
                    Gesture.NOBODY -> {}
                }
            }
            MotionEvent.ACTION_UP -> {
                if (!moved && gesture != Gesture.PINCH) {
                    val ms = msFromX(e.x)
                    positionMs = ms
                    go?.invoke(ms)
                }
                gesture = Gesture.NOBODY
            }
            MotionEvent.ACTION_CANCEL -> gesture = Gesture.NOBODY
        }
        return true
    }

    override fun onDraw(c: Canvas) {
        if (drawMessage(c)) return
        ensureVisible()
        if (viewMs <= 0) return
        val bars = (width / step).toInt().coerceAtLeast(1)
        val xPos = xFromMs(positionMs)
        // Selection: a tonal background behind the bars.
        val hasSelection = selFrom >= 0 && selTo > selFrom
        if (hasSelection) {
            rectF.set(xFromMs(selFrom), 0f, xFromMs(selTo), height.toFloat())
            c.drawRect(rectF, pSelection)
        }
        val msPerBar = viewMs.toDouble() / bars
        if (msPerBar < Waveform.MS_PER_DETAIL && detail != null) {
            // Very zoomed in: a continuous silhouette, the real shape of the sound.
            drawSilhouette(c, viewStart.toDouble(), viewMs.toDouble() / width, xPos)
        } else for (k in 0 until bars) {
            val x = k * step + step / 2
            val from = viewStart + k * msPerBar
            if (!measureStretch(from, from + msPerBar)) continue
            var peak = levelPeak
            var rms = levelRms
            val silent = levelSilent
            val clipped = levelClipped
            val hasPeak = levelHasPeak
            if (morph < 1f && oldMs > 0) {
                // The same point of the screen with the old zoom: heights in between.
                val oldFrom = oldStart + x.toDouble() / width * oldMs
                val oldPerBar = oldMs.toDouble() / bars
                if (measureStretch(oldFrom, oldFrom + oldPerBar)) {
                    peak = levelPeak + (peak - levelPeak) * morph
                    rms = levelRms + (rms - levelRms) * morph
                }
            }
            drawBar(c, x, barWidth, peak, rms, silent, clipped, hasPeak, x <= xPos, growAt(x / width))
        }
        // The handles of the selection.
        if (hasSelection) {
            for (x in listOf(xFromMs(selFrom), xFromMs(selTo))) {
                c.drawLine(x, 0f, x, height.toFloat(), pHandle)
                c.drawCircle(x, 6 * dens, 6 * dens, pHandle)
                c.drawCircle(x, height - 6 * dens, 6 * dens, pHandle)
            }
        }
        // Playback position.
        if (xPos in 0f..width.toFloat()) c.drawLine(xPos, 0f, xPos, height.toFloat(), pHead)
        // Start and end of the visible stretch (useful when zoomed in).
        if (viewMs < durationMs) {
            c.drawText(Library.formatDuration(viewStart), 4 * dens, height - 4 * dens, pTime)
            val endPos = Library.formatDuration(viewStart + viewMs)
            c.drawText(endPos, width - pTime.measureText(endPos) - 4 * dens, height - 4 * dens, pTime)
        }
    }
}

/**
 * Notes as marks above the small waveform (or above the bar when there is no waveform):
 * a small bookmark at each note's point. Tapping it goes there. Other touches pass through.
 */
class NoteMarkers(ctx: Context, attrs: AttributeSet?) : View(ctx, attrs) {

    private val dens = resources.displayMetrics.density
    private val edgeMargin = 8 * dens
    private val pMark = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@NoteMarkers, com.google.android.material.R.attr.colorTertiary)
    }
    private val pBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = MaterialColors.getColor(this@NoteMarkers, com.google.android.material.R.attr.colorSurface)
        style = Paint.Style.STROKE
        strokeWidth = 1.5f * dens
    }
    private val shapeKind = android.graphics.Path()

    var notes: List<Notes.Note> = emptyList()
        set(v) {
            field = v
            invalidate()
        }
    var durationMs = 0L
        set(v) {
            field = v
            invalidate()
        }

    init {
        // Screen readers reach the notes from the notes card (each with its own "play from here" button).
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    /** Tap on a mark: the tapped note. */
    var onTap: ((Notes.Note) -> Unit)? = null

    private fun x(ms: Long) = edgeMargin + (width - 2 * edgeMargin) * (ms.toFloat() / durationMs.coerceAtLeast(1)).coerceIn(0f, 1f)

    override fun onDraw(c: Canvas) {
        if (durationMs <= 0) return
        val w = 5 * dens
        val h = 9 * dens
        for (n in notes) {
            val cx = x(n.ms)
            // A small bookmark at the top, with a thin line down to the bottom.
            shapeKind.reset()
            shapeKind.moveTo(cx - w, 0f)
            shapeKind.lineTo(cx + w, 0f)
            shapeKind.lineTo(cx + w, h)
            shapeKind.lineTo(cx, h - 3 * dens)
            shapeKind.lineTo(cx - w, h)
            shapeKind.close()
            c.drawPath(shapeKind, pMark)
            c.drawPath(shapeKind, pBorder)
            c.drawRect(cx - 0.75f * dens, h, cx + 0.75f * dens, height.toFloat(), pMark)
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(e: MotionEvent): Boolean {
        if (notes.isEmpty() || durationMs <= 0) return false
        // Only touches near a mark (in the top part): the others go to the waveform below.
        val near = notes.minByOrNull { kotlin.math.abs(x(it.ms) - e.x) } ?: return false
        if (kotlin.math.abs(x(near.ms) - e.x) > 14 * dens || e.y > height * 0.6f) return false
        if (e.actionMasked == MotionEvent.ACTION_UP) onTap?.invoke(near)
        return true
    }
}
