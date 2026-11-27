package it.esempio.registratore

import android.content.Context
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Transcribes an audio file with Parakeet TDT 0.6B v3 (NVIDIA, open source, 25 European languages):
 * all on the phone, much faster than Google's service because it doesn't have to run "in real time".
 * The model files are in assets/parakeet/ (personal version) or imported with the model pack (see [ModelStore]).
 */
object Parakeet {

    private const val MODEL_FOLDER = "parakeet"
    private const val HZ = 16_000

    /** [assets] null = imported files (absolute paths), see [ModelStore]. */
    private class ModelFiles(
        val assets: android.content.res.AssetManager?,
        val encoder: String, val decoder: String, val joiner: String, val tokens: String,
    )

    private fun locate(ctx: Context): ModelFiles? {
        fun file(prefix: String, extensionOf: String): (String) -> Boolean = { it.startsWith(prefix) && it.endsWith(extensionOf) }
        val set = ModelStore.findSet(
            ctx, MODEL_FOLDER,
            listOf(file("encoder", ".onnx"), file("decoder", ".onnx"), file("joiner", ".onnx"), file("tokens", ".txt")),
        ) ?: return null
        return ModelFiles(set[0].assets, set[0].path, set[1].path, set[2].path, set[3].path)
    }

    fun available(ctx: Context): Boolean = locate(ctx) != null

    /** Loads the model (a few seconds). Must be freed with release(). */
    fun createRecognizerFor(ctx: Context, thread: Int): OfflineRecognizer {
        val modelName = locate(ctx) ?: throw Speakers.ModelMissing()
        return OfflineRecognizer(
            assetManager = modelName.assets,
            config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = HZ, featureDim = 128),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = modelName.encoder,
                        decoder = modelName.decoder,
                        joiner = modelName.joiner,
                    ),
                    tokens = modelName.tokens,
                    modelType = "nemo_transducer",
                    numThreads = thread,
                ),
                decodingMethod = "greedy_search",
            ),
        )
    }

    /** Transcribes a piece of audio (16 kHz). */
    fun recognize(recognizer: OfflineRecognizer, samplesBuf: FloatArray): String {
        val stream = recognizer.createStream()
        try {
            stream.acceptWaveform(samplesBuf, HZ)
            recognizer.decode(stream)
            return recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
    }

    /**
     * @return the sentences with their timestamps, or null if the operation was cancelled
     */
    fun transcribe(
        ctx: Context,
        wav: File,
        cancelled: () -> Boolean,
        progressCallback: (percent: Int) -> Unit,
    ): List<Speakers.Segment>? {
        val modelName = locate(ctx) ?: throw Speakers.ModelMissing()

        RandomAccessFile(wav, "r").use { raf ->
            val totalSamples = ((raf.length() - 44) / 2).coerceAtLeast(0)

            // 1) Where the sentences are: with Silero (if enabled) or from the level of every 30 ms piece.
            val frames = (totalSamples / Segmentation.FRAME_SAMPLES).toInt()
            val withSilero = if (SileroVad.enabled(ctx)) {
                try {
                    chunksWithSilero(ctx, raf, totalSamples, cancelled, progressCallback)
                } catch (e: Throwable) {
                    DebugLog.reportError("parakeet", "Silero failed: using the volume", e)
                    null
                }
            } else null
            if (cancelled()) return null
            val energyOf = FloatArray(if (withSilero == null) frames else 0)
            val frameBlock = 2000 // 60 s at a time
            var f = if (withSilero == null) 0 else frames
            while (f < frames) {
                if (cancelled()) return null
                val howManyItems = minOf(frameBlock, frames - f)
                val samplesBuf = readIn(raf, f.toLong() * Segmentation.FRAME_SAMPLES, howManyItems * Segmentation.FRAME_SAMPLES)
                Segmentation.energyOf(samplesBuf, samplesBuf.size, energyOf, f)
                f += howManyItems
                progressCallback(f * 5 / maxOf(1, frames))
            }
            val chunks = withSilero ?: Segmentation.splitAt(energyOf)
            DebugLog.writeOut(
                "parakeet",
                "file ${totalSamples / 16000} s · pieces=${chunks.size} · " +
                    (if (withSilero != null) "sentences with Silero" else "silence threshold=${Segmentation.threshold(energyOf)}") +
                    " · model=${modelName.encoder}"
            )
            val startPos = System.currentTimeMillis()

            // 2) Transcribes one piece at a time.
            val recognizer = OfflineRecognizer(
                assetManager = modelName.assets,
                config = OfflineRecognizerConfig(
                    featConfig = FeatureConfig(sampleRate = HZ, featureDim = 128),
                    modelConfig = OfflineModelConfig(
                        transducer = OfflineTransducerModelConfig(
                            encoder = modelName.encoder,
                            decoder = modelName.decoder,
                            joiner = modelName.joiner,
                        ),
                        tokens = modelName.tokens,
                        modelType = "nemo_transducer",
                        numThreads = 4,
                    ),
                    decodingMethod = "greedy_search",
                ),
            )
            DebugLog.writeOut("parakeet", "model loaded in ${System.currentTimeMillis() - startPos} ms")
            val resultValue = ArrayList<Speakers.Segment>()
            try {
                for ((i, p) in chunks.withIndex()) {
                    if (cancelled()) return null
                    val samplesBuf = readIn(
                        raf,
                        p.startPos.toLong() * Segmentation.FRAME_SAMPLES,
                        (p.endPos - p.startPos) * Segmentation.FRAME_SAMPLES,
                    )
                    val stream = recognizer.createStream()
                    try {
                        stream.acceptWaveform(samplesBuf, HZ)
                        recognizer.decode(stream)
                        val textValue = recognizer.getResult(stream).text.trim()
                        if (textValue.isNotEmpty()) {
                            resultValue.add(
                                Speakers.Segment(
                                    p.startPos.toLong() * Segmentation.FRAME_MS,
                                    p.endPos.toLong() * Segmentation.FRAME_MS,
                                    textValue,
                                )
                            )
                        }
                    } finally {
                        stream.release()
                    }
                    val base = if (withSilero != null) 10 else 5
                    progressCallback(base + (i + 1) * (100 - base) / chunks.size)
                    if ((i + 1) % 50 == 0) {
                        DebugLog.writeOut("parakeet", "${i + 1}/${chunks.size} pieces · ${(System.currentTimeMillis() - startPos) / 1000} s")
                    }
                }
            } finally {
                recognizer.release()
            }
            DebugLog.writeOut("parakeet", "done: ${resultValue.size} sentences in ${(System.currentTimeMillis() - startPos) / 1000} s")
            return resultValue
        }
    }

    /**
     * The pieces to transcribe, found by Silero: the speech stretches, merged when they are close
     * (the model works better with some context: up to ~20 s per piece), with a small margin
     * so the first and last syllables aren't cut. Takes the first 10% of the progress.
     * @return null if cancelled
     */
    private fun chunksWithSilero(
        ctx: Context,
        raf: RandomAccessFile,
        totalSamples: Long,
        cancelled: () -> Boolean,
        progressCallback: (percent: Int) -> Unit,
    ): List<Segmentation.Chunk>? {
        val speech = ArrayList<LongArray>()   // [start, end) in samples
        val vad = SileroVad.create(ctx, minSilenceS = 0.3f, maxSpeechS = 25f)
        try {
            fun drain() {
                while (!vad.empty()) {
                    val seg = vad.front()
                    vad.pop()
                    speech.add(longArrayOf(seg.start.toLong(), seg.start.toLong() + seg.samples.size))
                }
            }
            val block = HZ * 30L
            var pos = 0L
            while (pos < totalSamples) {
                if (cancelled()) return null
                val n = minOf(block, totalSamples - pos).toInt()
                vad.acceptWaveform(readIn(raf, pos, n))
                drain()
                pos += n
                progressCallback((pos * 10 / maxOf(1L, totalSamples)).toInt())
            }
            vad.flush()
            drain()
        } finally {
            vad.release()
        }
        // Merge close stretches (pause under 1.5 s) as long as the piece stays under 20 s.
        val margin = HZ / 5L          // 0.2 s
        val maxGap = HZ * 3L / 2
        val maxLength = HZ * 20L
        val merged = ArrayList<LongArray>()
        for (s in speech) {
            val last = merged.lastOrNull()
            if (last != null && s[0] - last[1] <= maxGap && s[1] - last[0] <= maxLength) last[1] = s[1]
            else merged.add(s.copyOf())
        }
        val f = Segmentation.FRAME_SAMPLES.toLong()
        return merged.map {
            val from = (it[0] - margin).coerceAtLeast(0) / f
            val to = ((it[1] + margin).coerceAtMost(totalSamples) + f - 1) / f
            Segmentation.Chunk(from.toInt(), to.toInt())
        }
    }

    private fun readIn(raf: RandomAccessFile, firstSample: Long, n: Int): FloatArray {
        if (n <= 0) return FloatArray(0)
        val byte = ByteArray(n * 2)
        raf.seek(44 + firstSample * 2)
        var readCount = 0
        while (readCount < byte.size) {
            val r = raf.read(byte, readCount, byte.size - readCount)
            if (r <= 0) break
            readCount += r
        }
        val shorts = ByteBuffer.wrap(byte, 0, readCount).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(shorts.remaining()) { shorts.get(it) / 32768f }
    }
}
