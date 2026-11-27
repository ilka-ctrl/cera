package it.esempio.registratore

import android.content.Context
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiser
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserGtcrnModelConfig
import com.k2fsa.sherpa.onnx.OfflineSpeechDenoiserModelConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Creates a "clean" copy of a recording: removes background noise (GTCRN model, open
 * source, all on the phone) and raises the volume if the voice is quiet. The original file is not touched.
 *
 * Works in 20-second chunks on several cores at once, so even a two-hour lecture is fast
 * and doesn't fill up memory.
 */
object Denoiser {

    private const val SAMPLE_RATE = 16_000
    private const val WAV_HEADER_SIZE = 44L
    private const val TARGET_LEVEL = 16_000.0   // where to bring the loudest parts (half scale)
    private const val MAX_GAIN = 8.0         // don't amplify more than 8 times

    /** The denoising model is recognized by its file name. */
    fun isDenoiseModel(fileLabel: String): Boolean =
        fileLabel.endsWith(".onnx") && fileLabel.contains("gtcrn", ignoreCase = true)

    /**
     * @return true if the clean file was created, false if the operation was cancelled
     * @throws Speakers.ModelMissing if the gtcrn model is missing (neither in the APK nor imported)
     */
    fun denoise(
        ctx: Context,
        raw: File,
        denoised: File,
        cancelled: () -> Boolean,
        progressCallback: (percent: Int) -> Unit,
    ): Boolean {
        val modelName = ModelStore.find(ctx, "") { isDenoiseModel(it) } ?: throw Speakers.ModelMissing()
        val hz = Wav.readIn(raw)?.hz ?: throw java.io.IOException("WAV illeggibile")
        if (hz != SAMPLE_RATE) throw IllegalStateException("Il modello lavora a $SAMPLE_RATE Hz, l'audio è a $hz")
        val startPos = System.currentTimeMillis()
        val histogram = LongArray(32769) // how many times each volume level occurs
        // 1) Removes noise: 20 s chunks on several cores (one model per core), with 1 s of context on each side.
        val thread = Chunked.threadCount(4)
        val ok = Chunked.process(
            raw, denoised, 1000, cancelled, { progressCallback(it * 90 / 100) }, thread = thread,
            prep = {
                OfflineSpeechDenoiser(
                    assetManager = modelName.assets,
                    config = OfflineSpeechDenoiserConfig(
                        model = OfflineSpeechDenoiserModelConfig(
                            gtcrn = OfflineSpeechDenoiserGtcrnModelConfig(model = modelName.path),
                            numThreads = 1,
                        ),
                    ),
                )
            },
            dispose = { it.release() },
        ) { denoiser, x, sr, a, b ->
            val resultValue = denoiser.run(x, sr)
            if (resultValue.sampleRate != sr) {
                throw IllegalStateException("Il modello lavora a ${resultValue.sampleRate} Hz invece di $sr")
            }
            // The model may return a few samples more or less: bring it back to the same length.
            val o = resultValue.samples
            val localHist = LongArray(32769)
            for (i in x.indices) x[i] = if (i < o.size) o[i] else 0f
            for (i in a until b) localHist[Math.abs((x[i] * 32768f).toInt().coerceIn(-32768, 32767))]++
            synchronized(histogram) { for (k in localHist.indices) histogram[k] += localHist[k] }
        }
        if (!ok) return false
        DebugLog.writeOut("denoise", "noise removed in ${System.currentTimeMillis() - startPos} ms with $thread cores")

        // 2) Raises the volume if the voice is quiet.
        RandomAccessFile(denoised, "rw").use { output ->
            val total = (output.length() - WAV_HEADER_SIZE) / 2
            val gain = computeGain(histogram, total)
            if (gain > 1.05) {
                val buf = ByteArray(256 * 1024)
                var p = WAV_HEADER_SIZE
                val endPos = WAV_HEADER_SIZE + total * 2
                while (p < endPos) {
                    if (cancelled()) return false
                    val n = minOf(buf.size.toLong(), endPos - p).toInt()
                    output.seek(p)
                    output.readFully(buf, 0, n)
                    val bb = ByteBuffer.wrap(buf, 0, n).order(ByteOrder.LITTLE_ENDIAN)
                    var i = 0
                    while (i + 1 < n) {
                        val v = (bb.getShort(i) * gain).toInt().coerceIn(-32768, 32767)
                        bb.putShort(i, v.toShort())
                        i += 2
                    }
                    output.seek(p)
                    output.write(buf, 0, n)
                    p += n
                    progressCallback(90 + ((p - WAV_HEADER_SIZE) * 10 / maxOf(1L, endPos - WAV_HEADER_SIZE)).toInt())
                }
            }
        }
        progressCallback(100)
        return true
    }

    /** Gain that brings the loudest parts (99.9th percentile) to the target level. */
    fun computeGain(histogram: LongArray, total: Long): Double {
        if (total <= 0) return 1.0
        val toBeat = total / 1000 // the loudest 0.1% is ignored (bumps, clicks)
        var counted = 0L
        var levelOf = histogram.size - 1
        while (levelOf > 0) {
            counted += histogram[levelOf]
            if (counted > toBeat) break
            levelOf--
        }
        if (levelOf < 50) return 1.0 // practically silence: don't amplify nothing
        return (TARGET_LEVEL / levelOf).coerceIn(1.0, MAX_GAIN)
    }

    /** Header of a 16-bit mono WAV file (usually at 16,000 Hz; interviews at 48,000). */
    fun wavHeader(dataBytes: Long, hz: Int = SAMPLE_RATE): ByteArray {
        val h = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        h.put("RIFF".toByteArray(Charsets.US_ASCII))
        h.putInt((36 + dataBytes).toInt())
        h.put("WAVE".toByteArray(Charsets.US_ASCII))
        h.put("fmt ".toByteArray(Charsets.US_ASCII))
        h.putInt(16)
        h.putShort(1.toShort())          // PCM
        h.putShort(1.toShort())          // mono
        h.putInt(hz)
        h.putInt(hz * 2)
        h.putShort(2.toShort())
        h.putShort(16.toShort())
        h.put("data".toByteArray(Charsets.US_ASCII))
        h.putInt(dataBytes.toInt())
        return h.array()
    }
}
