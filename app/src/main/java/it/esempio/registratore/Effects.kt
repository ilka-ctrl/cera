package it.esempio.registratore

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

// ----------------------------------------------------------------------
// Reading and writing 16-bit mono WAV in chunks (lectures are too long to fit in memory)
// ----------------------------------------------------------------------

/** Reads a 16-bit mono WAV as numbers from -1 to 1. */
class WavReader(val file: File) : Closeable {
    val fmt: Wav.Format = Wav.readIn(file) ?: throw IOException("WAV illeggibile: ${file.name}")
    private val raf = RandomAccessFile(file, "r")
    private var byte = ByteArray(0)
    /** Total samples. */
    val samplesBuf: Long = fmt.dataBytes / 2
    var readCount = 0L
        private set

    init {
        if (fmt.channelCount != 1 || fmt.bit != 16) {
            raf.close()
            throw IOException("serve un WAV mono a 16 bit")
        }
        raf.seek(44)
    }

    /** Seeks to sample [n]. */
    fun jumpTo(n: Long) {
        readCount = n.coerceIn(0, samplesBuf)
        raf.seek(44 + readCount * 2)
    }

    /** @return how many samples were put into [buf] (0 at the end) */
    fun readIn(buf: FloatArray, max: Int = buf.size): Int = readIn(buf, 0, max)

    /** Like [readIn], but starting from buf[[fromPos]]. */
    fun readIn(buf: FloatArray, fromPos: Int, max: Int): Int {
        val howManyItems = min(max.toLong(), samplesBuf - readCount).toInt()
        if (howManyItems <= 0) return 0
        if (byte.size < howManyItems * 2) byte = ByteArray(howManyItems * 2)
        raf.readFully(byte, 0, howManyItems * 2)
        for (i in 0 until howManyItems) {
            buf[fromPos + i] = ((byte[2 * i + 1].toInt() shl 8) or (byte[2 * i].toInt() and 0xff)).toShort() / 32768f
        }
        readCount += howManyItems
        return howManyItems
    }

    override fun close() = raf.close()
}

/** Writes a 16-bit mono WAV; the header is completed on close. */
class WavWriter(val file: File, val hz: Int) : Closeable {
    private val out = file.outputStream().buffered(256 * 1024)
    private var byte = ByteArray(0)
    var written = 0L
        private set
    /** The highest value written (before clipping to 16 bits). */
    var peak = 0f
        private set

    init {
        out.write(ByteArray(44))
    }

    fun writeOut(buf: FloatArray, n: Int, fromPos: Int = 0) {
        if (n <= 0) return
        if (byte.size < n * 2) byte = ByteArray(n * 2)
        for (i in 0 until n) {
            val x = buf[fromPos + i]
            val a = abs(x)
            if (a > peak) peak = a
            val v = (x * 32767f).toInt().coerceIn(-32768, 32767)
            byte[2 * i] = v.toByte()
            byte[2 * i + 1] = (v shr 8).toByte()
        }
        out.write(byte, 0, n * 2)
        written += n
    }

    override fun close() {
        out.close()
        RandomAccessFile(file, "rw").use {
            it.seek(0)
            it.write(Denoiser.wavHeader(written * 2, hz))
        }
    }
}

// ----------------------------------------------------------------------
// Filters
// ----------------------------------------------------------------------

/** "Biquad" filter (R. Bristow-Johnson's cookbook). Works in place, one sample after another. */
class Biquad private constructor(private val b0: Double, private val b1: Double, private val b2: Double, private val a1: Double, private val a2: Double) {
    private var z1 = 0.0
    private var z2 = 0.0

    fun reset() {
        z1 = 0.0
        z2 = 0.0
    }

    fun process(x: Float): Float {
        val y = b0 * x + z1
        z1 = b1 * x - a1 * y + z2
        z2 = b2 * x - a2 * y
        return y.toFloat()
    }

    fun process(buf: FloatArray, n: Int) {
        for (i in 0 until n) buf[i] = process(buf[i])
    }

    companion object {
        private fun makeNew(b0: Double, b1: Double, b2: Double, a0: Double, a1: Double, a2: Double) =
            Biquad(b0 / a0, b1 / a0, b2 / a0, a1 / a0, a2 / a0)

        fun highPass(hz: Int, f: Double, q: Double = 0.7071): Biquad {
            val w = 2 * PI * f / hz
            val alphaValue = sin(w) / (2 * q)
            val c = cos(w)
            return makeNew((1 + c) / 2, -(1 + c), (1 + c) / 2, 1 + alphaValue, -2 * c, 1 - alphaValue)
        }

        fun lowPass(hz: Int, f: Double, q: Double = 0.7071): Biquad {
            val w = 2 * PI * f / hz
            val alphaValue = sin(w) / (2 * q)
            val c = cos(w)
            return makeNew((1 - c) / 2, 1 - c, (1 - c) / 2, 1 + alphaValue, -2 * c, 1 - alphaValue)
        }

        fun peak(hz: Int, f: Double, db: Double, q: Double): Biquad {
            val a = 10.0.pow(db / 40)
            val w = 2 * PI * f / hz
            val alphaValue = sin(w) / (2 * q)
            val c = cos(w)
            return makeNew(1 + alphaValue * a, -2 * c, 1 - alphaValue * a, 1 + alphaValue / a, -2 * c, 1 - alphaValue / a)
        }

        fun highShelf(hz: Int, f: Double, db: Double): Biquad {
            val a = 10.0.pow(db / 40)
            val w = 2 * PI * f / hz
            val c = cos(w)
            val alphaValue = sin(w) / 2 * sqrt(2.0)
            val r = 2 * sqrt(a) * alphaValue
            return makeNew(
                a * ((a + 1) + (a - 1) * c + r), -2 * a * ((a - 1) + (a + 1) * c), a * ((a + 1) + (a - 1) * c - r),
                (a + 1) - (a - 1) * c + r, 2 * ((a - 1) - (a + 1) * c), (a + 1) - (a - 1) * c - r,
            )
        }
    }
}

/** Gently limits peaks above 90%: no "hard" clipping if an effect raises the volume too much. */
internal fun softLimit(x: Float): Float {
    val a = abs(x)
    if (a <= 0.9f) return x
    val y = 0.9f + 0.1f * tanh((a - 0.9f) / 0.1f)
    return if (x < 0) -y else y
}

// ----------------------------------------------------------------------
// FFT (for noise reduction)
// ----------------------------------------------------------------------

/** In-place radix-2 complex FFT. [n] must be a power of 2. */
class Fft(val n: Int) {
    private val bit = IntArray(n)
    private val cosT = DoubleArray(n / 2)
    private val sinT = DoubleArray(n / 2)

    init {
        var j = 0
        for (i in 0 until n) {
            bit[i] = j
            var m = n shr 1
            while (m >= 1 && (j and m) != 0) {
                j = j xor m
                m = m shr 1
            }
            j = j or m
        }
        for (i in 0 until n / 2) {
            cosT[i] = cos(2 * PI * i / n)
            sinT[i] = -sin(2 * PI * i / n)
        }
    }

    /** @param inverse if true computes the inverse (without dividing by n) */
    fun computePeaks(re: DoubleArray, im: DoubleArray, inverse: Boolean = false) {
        for (i in 0 until n) {
            val j = bit[i]
            if (j > i) {
                var t = re[i]; re[i] = re[j]; re[j] = t
                t = im[i]; im[i] = im[j]; im[j] = t
            }
        }
        var len = 2
        while (len <= n) {
            val half = len / 2
            val step = n / len
            var i = 0
            while (i < n) {
                var k = 0
                for (j in i until i + half) {
                    val c = cosT[k]
                    val s = if (inverse) -sinT[k] else sinT[k]
                    val l = j + half
                    val tr = re[l] * c - im[l] * s
                    val ti = re[l] * s + im[l] * c
                    re[l] = re[j] - tr
                    im[l] = im[j] - ti
                    re[j] += tr
                    im[j] += ti
                    k += step
                }
                i += len
            }
            len = len shl 1
        }
    }
}

// ----------------------------------------------------------------------
// Noise profile
// ----------------------------------------------------------------------

/**
 * The "sound" of the background noise (projector, ventilation…): how strong each frequency is.
 * Created from a stretch containing only noise and used to remove it from recordings.
 */
class NoiseProfile(val hz: Int, val sizeOf: Int, val magnitudes: FloatArray, val origin: String, val durationMs: Long, val created: Long) {

    /** The noise amplitude at frequency [f] (Hz). */
    fun amount(f: Double): Float {
        val pos = f / (hz / 2.0) * (magnitudes.size - 1)
        val i = pos.toInt().coerceIn(0, magnitudes.size - 1)
        val j = min(i + 1, magnitudes.size - 1)
        val t = (pos - i).toFloat().coerceIn(0f, 1f)
        // Corrected for the window size: with larger windows the amplitudes grow.
        return magnitudes[i] * (1 - t) + magnitudes[j] * t
    }

    companion object {
        private fun file(ctx: android.content.Context) = File(ctx.filesDir, "profilo_rumore.bin")

        fun readIn(ctx: android.content.Context): NoiseProfile? = try {
            val f = file(ctx)
            if (!f.exists()) null else java.io.DataInputStream(f.inputStream().buffered()).use { i ->
                val hz = i.readInt()
                val dim = i.readInt()
                val n = i.readInt()
                val a = FloatArray(n) { i.readFloat() }
                NoiseProfile(hz, dim, a, i.readUTF(), i.readLong(), i.readLong())
            }
        } catch (e: Exception) {
            DebugLog.reportError("noise", "profile unreadable", e)
            null
        }

        fun persist(ctx: android.content.Context, p: NoiseProfile) {
            java.io.DataOutputStream(file(ctx).outputStream().buffered()).use { o ->
                o.writeInt(p.hz)
                o.writeInt(p.sizeOf)
                o.writeInt(p.magnitudes.size)
                for (x in p.magnitudes) o.writeFloat(x)
                o.writeUTF(p.origin)
                o.writeLong(p.durationMs)
                o.writeLong(p.created)
            }
        }

        fun erase(ctx: android.content.Context) = file(ctx).delete()

        /** How much to reduce the noise, in dB (Settings › Noise profile). */
        const val KEY_REDUCTION = "riduzione_rumore_db"
        const val DEFAULT_REDUCTION = 15

        /** Computes the profile from a stretch of WAV (from [fromMs] to [toMs]). */
        fun fromWav(wav: File, fromMs: Long, toMs: Long, origin: String): NoiseProfile {
            WavReader(wav).use { l ->
                val hz = l.fmt.hz
                val n = Effects.fftSize(hz)
                val fft = Fft(n)
                val hannWindow = Effects.hannWindow(n)
                val sumValue = DoubleArray(n / 2 + 1)
                var frames = 0
                l.jumpTo(fromMs * hz / 1000)
                val endPos = min(toMs * hz / 1000, l.samplesBuf)
                val buf = FloatArray(n)
                val re = DoubleArray(n)
                val im = DoubleArray(n)
                while (l.readCount + n <= endPos) {
                    val startPos = l.readCount
                    if (l.readIn(buf, n) < n) break
                    for (i in 0 until n) {
                        re[i] = buf[i] * hannWindow[i]
                        im[i] = 0.0
                    }
                    fft.computePeaks(re, im)
                    for (k in 0..n / 2) sumValue[k] += sqrt(re[k] * re[k] + im[k] * im[k])
                    frames++
                    l.jumpTo(startPos + n / 2)
                }
                if (frames < 4) throw IOException("tratto troppo corto: serve almeno mezzo secondo")
                val a = FloatArray(n / 2 + 1) { (sumValue[it] / frames).toFloat() }
                return NoiseProfile(hz, n, a, origin, toMs - fromMs, System.currentTimeMillis())
            }
        }
    }
}

// ----------------------------------------------------------------------
// The effects
// ----------------------------------------------------------------------

/**
 * Audio effects, like in Audacity. They work on a 16-bit mono WAV and write another one
 * of the same length (so transcript, notes and speakers stay in place).
 */
object Effects {

    enum class Kind { NOISE, NORMALIZE, AMPLIFY, COMPRESSOR, HIGH_PASS, VOICE_EQ, PEN, DEESS, LEVEL, DEREVERB, FADE }

    fun fftSize(hz: Int): Int {
        var n = 256
        while (n < hz * 0.04) n *= 2     // about 40 ms
        return n
    }

    /** Square root of the Hann window: used for both analysis and synthesis; with 50% overlap it sums to 1. */
    fun hannWindow(n: Int) = DoubleArray(n) { sqrt(0.5 - 0.5 * cos(2 * PI * it / n)) }

    /**
     * All effects work in chunks on several cores (see [Chunked]): an hour of lecture
     * takes seconds, not minutes.
     * @param valueNum for AMPLIFY the dB; for NOISE the dB of reduction; for FADE the seconds
     * @return false if cancelled
     */
    fun applyOn(
        kind: Kind,
        inFile: File,
        output: File,
        valueNum: Float,
        profile: NoiseProfile?,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): Boolean {
        val startPos = System.currentTimeMillis()
        val outcome = when (kind) {
            Kind.NORMALIZE -> normalizeText(inFile, output, cancelled, progressCallback)
            Kind.AMPLIFY -> {
                val g = 10f.pow(valueNum / 20f)
                Chunked.process(inFile, output, 0, cancelled, progressCallback) { x, _, a, b ->
                    for (i in a until b) x[i] = softLimit(x[i] * g)
                }
            }
            // Two filters in a row: sharp cut below 90 Hz (knocks on the desk, hum, traffic).
            Kind.HIGH_PASS -> Chunked.process(inFile, output, 300, cancelled, progressCallback) { x, hz, a, b ->
                val f1 = Biquad.highPass(hz, 90.0)
                val f2 = Biquad.highPass(hz, 90.0)
                for (i in 0 until b) x[i] = f2.process(f1.process(x[i]))
            }
            Kind.VOICE_EQ -> Chunked.process(inFile, output, 300, cancelled, progressCallback) { x, hz, a, b ->
                val filters = listOfNotNull(
                    Biquad.highPass(hz, 80.0),
                    Biquad.peak(hz, 250.0, -3.0, 0.9),     // less "boom"
                    Biquad.peak(hz, 3_000.0, 4.0, 0.9),    // more clarity (consonants)
                    if (hz >= 22_050) Biquad.highShelf(hz, 7_000.0, 2.0) else null, // more air
                )
                for (f in filters) f.process(x, b)
                for (i in a until b) x[i] = softLimit(x[i])
            }
            Kind.COMPRESSOR -> compressor(inFile, output, cancelled, progressCallback)
            Kind.NOISE -> noise(inFile, output, profile ?: throw IOException("nessun profilo del rumore"), valueNum, cancelled, progressCallback)
            Kind.PEN -> Chunked.process(inFile, output, 500, cancelled, progressCallback) { x, hz, a, b -> pen(x, hz, a, b) }
            Kind.DEESS -> Chunked.process(inFile, output, 200, cancelled, progressCallback) { x, hz, a, b -> deEss(x, hz, a, b) }
            Kind.LEVEL -> Chunked.process(inFile, output, 3000, cancelled, progressCallback) { x, hz, a, b -> level(x, hz, a, b) }
            Kind.DEREVERB -> dereverb(inFile, output, cancelled, progressCallback)
            Kind.FADE -> fade(inFile, output, valueNum, cancelled, progressCallback)
        }
        DebugLog.writeOut("effects", "$kind: ${System.currentTimeMillis() - startPos} ms with ${Chunked.threadCount()} cores")
        return outcome
    }

    /** The highest value in the file. */
    private fun peak(f: File, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Float? {
        var peak = 0f
        val block = Any()
        if (!Chunked.process(f, null, 0, cancelled, progressCallback) { x, _, a, b ->
                var m = 0f
                for (i in a until b) m = max(m, abs(x[i]))
                synchronized(block) { peak = max(peak, m) }
            }
        ) return null
        return peak
    }

    /** Brings the highest peak to -1 dB. */
    private fun normalizeText(inFile: File, output: File, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Boolean {
        val peak = peak(inFile, cancelled) { progressCallback(it * 30 / 100) } ?: return false
        val g = if (peak > 1e-4f) 0.891f / peak else 1f
        DebugLog.writeOut("effects", "normalize: peak ${"%.3f".format(java.util.Locale.ROOT, peak)}, gain ${"%.1f".format(java.util.Locale.ROOT, 20 * log10(g))} dB")
        return Chunked.process(inFile, output, 0, cancelled, { progressCallback(30 + it * 70 / 100) }) { x, _, a, b ->
            for (i in a until b) x[i] = softLimit(x[i] * g)
        }
    }

    /**
     * Compressor for lectures: brings loud voices (close to the phone) and quiet ones (far away) closer together.
     * The threshold is set from the voice level in that recording; at the end the peak goes to -1 dB.
     */
    private fun compressor(inFile: File, output: File, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Boolean {
        // 1) The voice level: the 90th percentile of levels over 50 ms stretches.
        val histogram = IntArray(120)
        if (!Chunked.process(inFile, null, 0, cancelled, { progressCallback(it * 20 / 100) }) { x, hz, a, b ->
                val localHist = IntArray(120)
                val chunk = hz / 20
                var i = a
                while (i < b) {
                    val f = min(b, i + chunk)
                    var s = 0.0
                    for (k in i until f) s += x[k] * x[k]
                    val db = 10 * log10(s / (f - i) + 1e-12)
                    localHist[(db + 120).toInt().coerceIn(0, 119)]++
                    i = f
                }
                synchronized(histogram) { for (k in 0 until 120) histogram[k] += localHist[k] }
            }
        ) return false
        val total = histogram.sum()
        var cumulative = 0
        var voice = -20.0
        for (i in 0 until 120) {
            cumulative += histogram[i]
            if (cumulative >= total * 0.9) {
                voice = i - 120.0
                break
            }
        }
        val threshold = voice - 12
        val ratio = 3.0
        val knee = 6.0
        val slope = 1 - 1 / ratio
        DebugLog.writeOut("effects", "compressor: voice ${"%.1f".format(java.util.Locale.ROOT, voice)} dB, threshold ${"%.1f".format(java.util.Locale.ROOT, threshold)} dB")

        // 2) Compression into a temporary file, measuring the peak.
        val tmp = File(output.path + ".tmp")
        var peak = 0f
        val peakLock = Any()
        try {
            if (!Chunked.process(inFile, tmp, 500, cancelled, { progressCallback(20 + it * 50 / 100) }) { x, hz, a, b ->
                    // Parts below the threshold (pauses, noise) are not raised: the compressor only lowers the loud ones.
                    val attack = exp(-1.0 / (0.005 * hz))
                    val releaseCoeff = exp(-1.0 / (0.150 * hz))
                    var envelope = 1e-6
                    var gain = 1.0
                    var m = 0f
                    for (i in 0 until b) {
                        val x2 = (x[i] * x[i]).toDouble()
                        val rising = x2 > envelope
                        val c = if (rising) attack else releaseCoeff
                        envelope = c * envelope + (1 - c) * x2
                        // The gain is recomputed on every sample when the level rises (no peaks slipping through),
                        // otherwise every 8 samples (logs and powers are costly): at 48 kHz that's every 0.17 ms.
                        if (rising || i and 7 == 0) {
                            val aboveDb = 10 * log10(envelope + 1e-12) - threshold
                            val reduction = when {
                                aboveDb <= -knee / 2 -> 0.0
                                aboveDb >= knee / 2 -> aboveDb * slope
                                else -> slope * (aboveDb + knee / 2).pow(2) / (2 * knee)
                            }
                            gain = 10.0.pow(-reduction / 20)
                        }
                        val y = (x[i] * gain).toFloat()
                        x[i] = y
                        if (i >= a) m = max(m, abs(y))
                    }
                    synchronized(peakLock) { peak = max(peak, m) }
                }
            ) return false
            // 3) The lost volume comes back up: peak at -1 dB.
            val g = if (peak > 1e-4f) 0.891f / peak else 1f
            return Chunked.process(tmp, output, 0, cancelled, { progressCallback(70 + it * 30 / 100) }) { x, _, a, b ->
                for (i in a until b) x[i] = softLimit(x[i] * g)
            }
        } finally {
            tmp.delete()
        }
    }

    /**
     * Noise reduction with a profile (spectral subtraction, like Audacity): at every instant, each frequency
     * is lowered the more it is close to the noise level. With a bit of "memory" over time,
     * to avoid the typical whistling ("musical noise").
     */
    private fun noise(
        inFile: File,
        output: File,
        profile: NoiseProfile,
        reductionDb: Float,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): Boolean {
        class ChunkState(hz: Int) {
            val n = fftSize(hz)
            val fft = Fft(n)
            val hann = hannWindow(n)
            val bin = n / 2 + 1
            // The profile, adapted to this recording's window (larger windows = larger amplitudes).
            val noise = DoubleArray(bin) { profile.amount(it.toDouble() * hz / n) * (n.toDouble() / profile.sizeOf) }
            val re = DoubleArray(n)
            val im = DoubleArray(n)
            val g = DoubleArray(bin)
            val memory = DoubleArray(bin)
        }
        val hz = Wav.readIn(inFile)?.hz ?: throw IOException("WAV illeggibile")
        val floor = 10.0.pow(-reductionDb / 20.0)
        val oversubtract = 2.0     // remove a bit more than the average noise, to cover its variations
        return Chunked.process(inFile, output, 1000, cancelled, progressCallback, prep = { ChunkState(hz) }) { st, x, _, _, _ ->
            val n = st.n
            val step = n / 2
            val y = DoubleArray(x.size + 2 * n)    // shifted by "hop": y[hop + t] = output at sample t
            st.memory.fill(1.0)
            // Windows every half hop, starting half a hop before the start (so the start is covered too).
            var p = -step
            while (p < x.size) {
                for (i in 0 until n) {
                    val t = p + i
                    st.re[i] = if (t in x.indices) x[t] * st.hann[i] else 0.0
                    st.im[i] = 0.0
                }
                st.fft.computePeaks(st.re, st.im)
                for (k in 0 until st.bin) {
                    val mag = sqrt(st.re[k] * st.re[k] + st.im[k] * st.im[k]) + 1e-12
                    var gk = max(1 - oversubtract * st.noise[k] / mag, floor)
                    // Memory: the gain falls slowly (less whistling), rises immediately (the voice isn't cut).
                    gk = max(gk, st.memory[k] * 0.55)
                    st.g[k] = gk
                }
                // A bit of smoothing between neighboring frequencies too.
                for (k in 0 until st.bin) {
                    st.memory[k] = (st.g[max(0, k - 1)] + 2 * st.g[k] + st.g[min(st.bin - 1, k + 1)]) / 4
                }
                for (k in 0 until st.bin) {
                    st.re[k] *= st.memory[k]
                    st.im[k] *= st.memory[k]
                    if (k in 1 until n / 2) {
                        st.re[n - k] = st.re[k]
                        st.im[n - k] = -st.im[k]
                    }
                }
                st.fft.computePeaks(st.re, st.im, inverse = true)
                for (i in 0 until n) y[p + step + i] += st.re[i] / n * st.hann[i]
                p += step
            }
            for (t in x.indices) x[t] = softLimit(y[t + step].toFloat())
        }
    }

    /**
     * Pen noise on the notebook: short taps and scratches, mostly in the highs.
     * The highs (above 2.5 kHz) are separated from the rest; where there is a short "hit" in the highs
     * (9 dB louder than its surroundings, and at most 80 ms long) only the highs are lowered.
     * The voice, which is mostly below, stays intact; long "s" sounds are not touched.
     * Works on a chunk in memory (with half a second of context on each side).
     */
    private fun pen(x: FloatArray, hz: Int, a: Int, b: Int) {
        // 1) The highs and their energy every 4 ms.
        val frame = max(16, hz / 250)
        val highs = FloatArray(x.size)
        run {
            val f1 = Biquad.highPass(hz, 2_500.0)
            val f2 = Biquad.highPass(hz, 2_500.0)
            for (i in x.indices) highs[i] = f2.process(f1.process(x[i]))
        }
        val m = (x.size + frame - 1) / frame
        val energies = FloatArray(m)
        for (k in 0 until m) {
            val fromPos = k * frame
            val upTo = min(x.size, fromPos + frame)
            var s = 0.0
            for (i in fromPos until upTo) s += highs[i] * highs[i]
            energies[k] = (10 * log10(s / (upTo - fromPos) + 1e-12)).toFloat()
        }
        // 2) Where the hits are: comparison with the average of the surrounding 250 ms.
        val sums = DoubleArray(m + 1)
        for (i in 0 until m) sums[i + 1] = sums[i] + energies[i]
        val radius = max(1, (0.125 * hz / frame).toInt())
        val hit = BooleanArray(m)
        for (i in 0 until m) {
            val fromPos = max(0, i - radius)
            val upTo = min(m, i + radius + 1)
            val media = (sums[upTo] - sums[fromPos]) / (upTo - fromPos)
            hit[i] = energies[i] > media + 9 && energies[i] > -65
        }
        // Only short events (at most 80 ms); then they are widened a little on each side.
        val maximum = (0.080 * hz / frame).toInt()
        val marked = BooleanArray(m)
        var i = 0
        while (i < m) {
            if (!hit[i]) {
                i++
                continue
            }
            var j = i
            while (j < m && hit[j]) j++
            if (j - i <= maximum) for (t in max(0, i - 2) until min(m, j + 2)) marked[t] = true
            i = j
        }
        // 3) The highs are lowered where there is a hit (−16 dB), with smooth transitions.
        val lowTarget = 0.15
        val coeffDown = exp(-1.0 / (0.001 * hz))
        val coeffUp = exp(-1.0 / (0.015 * hz))
        var g = 1.0
        for (t in 0 until b) {
            val target = if (marked[t / frame]) lowTarget else 1.0
            val c = if (target < g) coeffDown else coeffUp
            g = c * g + (1 - c) * target
            val h = highs[t]
            x[t] = softLimit((x[t] - h + g * h).toFloat())
        }
    }

    // ------------------------------------------------------------------
    // De-esser, even volume, reverb reduction, fades
    // ------------------------------------------------------------------

    /**
     * De-esser: the sound is split at 4.5 kHz into lows and highs (a Linkwitz-Riley crossover: the two
     * parts add back up to the same sound); where the highs are too strong compared to the whole
     * (a sibilant "s", "z", "sc"), only they are lowered, with smooth transitions. The voice stays as it was.
     */
    private fun deEss(x: FloatArray, hz: Int, a: Int, b: Int) {
        val highs = FloatArray(b)
        val lows = FloatArray(b)
        val h1 = Biquad.highPass(hz, 4_500.0)
        val h2 = Biquad.highPass(hz, 4_500.0)
        val l1 = Biquad.lowPass(hz, 4_500.0)
        val l2 = Biquad.lowPass(hz, 4_500.0)
        for (i in 0 until b) {
            highs[i] = h2.process(h1.process(x[i]))
            lows[i] = l2.process(l1.process(x[i]))
        }
        val fastUp = exp(-1.0 / (0.001 * hz))
        val slowDown = exp(-1.0 / (0.060 * hz))
        val gainDown = exp(-1.0 / (0.002 * hz))
        val gainUp = exp(-1.0 / (0.040 * hz))
        val share = 0.10          // in a normal voice the highs are a few % of the energy; a sibilant much more
        val minimum = 0.25        // never lowered by more than 12 dB
        var envHigh = 1e-9
        var envAll = 1e-9
        var g = 1.0
        for (i in 0 until b) {
            val h2 = (highs[i] * highs[i]).toDouble()
            val a2 = (x[i] * x[i]).toDouble()
            envHigh = (if (h2 > envHigh) fastUp else slowDown).let { c -> c * envHigh + (1 - c) * h2 }
            envAll = (if (a2 > envAll) fastUp else slowDown).let { c -> c * envAll + (1 - c) * a2 }
            val ratio = envHigh / (envAll + 1e-12)
            val target = if (envHigh > 1e-5 && ratio > share) (share / ratio).coerceAtLeast(minimum) else 1.0
            val c = if (target < g) gainDown else gainUp
            g = c * g + (1 - c) * target
            x[i] = softLimit((lows[i] + g * highs[i]).toFloat())
        }
    }

    /**
     * Even volume between speakers: whoever is far from the phone is raised, whoever is close is lowered.
     * The level of the voice is measured over about one second (pauses excluded) and brought towards
     * the same value, slowly (no "pumping"); quiet parts and pauses are not raised.
     */
    private fun level(x: FloatArray, hz: Int, a: Int, b: Int) {
        val frame = max(1, hz / 20)                        // 50 ms
        val m = (x.size + frame - 1) / frame
        val db = DoubleArray(m)
        for (k in 0 until m) {
            val fromPos = k * frame
            val upTo = min(x.size, fromPos + frame)
            var s = 0.0
            for (i in fromPos until upTo) s += x[i] * x[i]
            db[k] = 10 * log10(s / (upTo - fromPos) + 1e-12)
        }
        val target = -23.0                                 // dB RMS of the voice
        val silence = -50.0                                // below this it's a pause: not raised
        val radius = 10                                    // ±0.5 s around each frame
        val gainDb = DoubleArray(m)
        var last = 0.0
        for (k in 0 until m) {
            var sum = 0.0
            var n = 0
            for (j in max(0, k - radius)..min(m - 1, k + radius)) if (db[j] > silence) { sum += db[j]; n++ }
            last = if (n >= 4) (target - sum / n).coerceIn(-10.0, 15.0) else last
            gainDb[k] = last
        }
        // Smooth transitions: the gain moves by at most ~10 dB per second.
        val maxStep = 10.0 / 20
        for (k in 1 until m) gainDb[k] = gainDb[k].coerceIn(gainDb[k - 1] - maxStep, gainDb[k - 1] + maxStep)
        for (k in m - 2 downTo 0) gainDb[k] = gainDb[k].coerceIn(gainDb[k + 1] - maxStep, gainDb[k + 1] + maxStep)
        for (i in 0 until b) {
            val pos = i.toDouble() / frame - 0.5
            val k0 = pos.toInt().coerceIn(0, m - 1)
            val k1 = (k0 + 1).coerceAtMost(m - 1)
            val f = (pos - k0).coerceIn(0.0, 1.0)
            val gdb = gainDb[k0] * (1 - f) + gainDb[k1] * f
            x[i] = softLimit((x[i] * 10.0.pow(gdb / 20)).toFloat())
        }
    }

    /**
     * Reverb reduction, for large classrooms: the "tail" of each sound that keeps ringing in the room
     * is estimated from what was heard a moment before (how a room's echo fades, about 0.8 s) and taken
     * away frequency by frequency; the direct voice stays.
     */
    private fun dereverb(inFile: File, output: File, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Boolean {
        class ChunkState(hz: Int) {
            val n = fftSize(hz)
            val fft = Fft(n)
            val hann = hannWindow(n)
            val bin = n / 2 + 1
            val re = DoubleArray(n)
            val im = DoubleArray(n)
            val g = DoubleArray(bin)
            val memory = DoubleArray(bin)
            val step = n / 2
            // How many windows back the "late" part of the echo starts (about 80 ms: the direct voice
            // and the first reflections, which make it sound natural, are left alone).
            val delay = max(1, (0.080 * hz / step).toInt())
            val past = Array(delay + 1) { DoubleArray(bin) }
            // How much the echo has faded in that time, with a room of 0.8 s (T60).
            val decay = exp(-2 * (3 * ln(10.0) / 0.8) * (delay * step.toDouble() / hz))
        }
        val hz = Wav.readIn(inFile)?.hz ?: throw IOException("WAV illeggibile")
        val floor = 0.2
        return Chunked.process(inFile, output, 1500, cancelled, progressCallback, prep = { ChunkState(hz) }) { st, x, _, _, _ ->
            val n = st.n
            val step = st.step
            val y = DoubleArray(x.size + 2 * n)
            st.memory.fill(1.0)
            st.past.forEach { it.fill(0.0) }
            var frameIndex = 0
            var p = -step
            while (p < x.size) {
                for (i in 0 until n) {
                    val t = p + i
                    st.re[i] = if (t in x.indices) x[t] * st.hann[i] else 0.0
                    st.im[i] = 0.0
                }
                st.fft.computePeaks(st.re, st.im)
                val older = st.past[frameIndex % st.past.size]   // the power "delay" windows ago
                val now = st.past[(frameIndex + st.delay) % st.past.size]
                for (k in 0 until st.bin) {
                    val power = st.re[k] * st.re[k] + st.im[k] * st.im[k] + 1e-12
                    val late = 0.8 * st.decay * older[k]
                    var gk = max(1 - late / power, floor)
                    gk = max(gk, st.memory[k] * 0.6)
                    st.g[k] = gk
                    now[k] = power
                }
                for (k in 0 until st.bin) {
                    st.memory[k] = (st.g[max(0, k - 1)] + 2 * st.g[k] + st.g[min(st.bin - 1, k + 1)]) / 4
                }
                for (k in 0 until st.bin) {
                    st.re[k] *= st.memory[k]
                    st.im[k] *= st.memory[k]
                    if (k in 1 until n / 2) {
                        st.re[n - k] = st.re[k]
                        st.im[n - k] = -st.im[k]
                    }
                }
                st.fft.computePeaks(st.re, st.im, inverse = true)
                for (i in 0 until n) y[p + step + i] += st.re[i] / n * st.hann[i]
                p += step
                frameIndex++
            }
            for (t in x.indices) x[t] = softLimit(y[t + step].toFloat())
        }
    }

    /** Fade in at the start and fade out at the end, [seconds] long each (a smooth "S" curve). */
    private fun fade(inFile: File, output: File, seconds: Float, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Boolean {
        WavReader(inFile).use { r ->
            val total = r.samplesBuf
            val len = min((seconds * r.fmt.hz).toLong(), total / 2).coerceAtLeast(1)
            WavWriter(output, r.fmt.hz).use { w ->
                val buf = FloatArray(65_536)
                var pos = 0L
                while (true) {
                    if (cancelled()) return false
                    val n = r.readIn(buf)
                    if (n <= 0) break
                    for (i in 0 until n) {
                        val t = pos + i
                        val g = when {
                            t < len -> 0.5 - 0.5 * cos(PI * t / len)
                            t >= total - len -> 0.5 - 0.5 * cos(PI * (total - 1 - t) / len)
                            else -> 1.0
                        }
                        buf[i] = (buf[i] * g).toFloat()
                    }
                    w.writeOut(buf, n)
                    pos += n
                    progressCallback((pos * 100 / max(1, total)).toInt())
                }
            }
        }
        return true
    }
}
