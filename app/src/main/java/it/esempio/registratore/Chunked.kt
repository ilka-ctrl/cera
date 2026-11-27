package it.esempio.registratore

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.max
import kotlin.math.min

/**
 * Processes a 16-bit mono WAV in chunks (usually 20 seconds), on several cores at once.
 *
 * Each chunk is read with a bit of extra audio before and after ([contextMs]): this way filters,
 * compressor and noise reduction "start" before the chunk and nothing is audible at the joins.
 * Only the actual chunk is kept from the result, written straight to its place in the output file.
 */
object Chunked {

    /** How many cores to use: all but one (the phone must stay responsive), at most 6. */
    fun threadCount(maximum: Int = 6): Int = (Runtime.getRuntime().availableProcessors() - 1).coerceIn(1, maximum)

    /**
     * @param output where to write (null = read only, to measure something)
     * @param prep creates what a thread needs (for example a model); [dispose] frees it
     * @param process works on x (the chunk with its context); the actual chunk goes from x[[startPos]] to x[[endPos]] excluded
     * @return false if cancelled
     */
    fun <S> process(
        inFile: File,
        output: File?,
        contextMs: Int,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
        chunkSeconds: Int = 20,
        thread: Int = threadCount(),
        prep: () -> S,
        dispose: (S) -> Unit = {},
        process: (stateValue: S, x: FloatArray, hz: Int, startPos: Int, endPos: Int) -> Unit,
    ): Boolean {
        val fmt = Wav.readIn(inFile) ?: throw IOException("WAV illeggibile: ${inFile.name}")
        if (fmt.channelCount != 1 || fmt.bit != 16) throw IOException("serve un WAV mono a 16 bit")
        val hz = fmt.hz
        val total = fmt.dataBytes / 2
        val chunk = chunkSeconds.toLong() * hz
        val contextSamples = contextMs.toLong() * hz / 1000
        val chunkCount = max(1L, (total + chunk - 1) / chunk).toInt()
        if (output != null) {
            RandomAccessFile(output, "rw").use {
                it.setLength(0)
                it.write(Denoiser.wavHeader(total * 2, hz))
                it.setLength(44 + total * 2)
            }
        }
        val nextIndex = AtomicInteger(0)
        val processedCount = AtomicLong(0)
        val lastProgress = AtomicInteger(-1)
        val stopped = AtomicBoolean(false)
        val reallyCancelled = AtomicBoolean(false)
        val reportError = AtomicReference<Throwable?>(null)
        val workers = (0 until min(thread, chunkCount)).map {
            Thread {
                try {
                    val stateValue = prep()
                    try {
                        WavReader(inFile).use { l ->
                            val raf = output?.let { RandomAccessFile(it, "rw") }
                            try {
                                var byte = ByteArray(0)
                                while (!stopped.get()) {
                                    val i = nextIndex.getAndIncrement()
                                    if (i >= chunkCount) break
                                    if (cancelled()) {
                                        reallyCancelled.set(true)
                                        stopped.set(true)
                                        break
                                    }
                                    val s = i * chunk
                                    val e = min(total, s + chunk)
                                    if (e <= s) continue
                                    val fromPos = max(0L, s - contextSamples)
                                    val a = min(total, e + contextSamples)
                                    val x = FloatArray((a - fromPos).toInt())
                                    l.jumpTo(fromPos)
                                    var readCount = 0
                                    while (readCount < x.size) {
                                        val n = l.readIn(x, readCount, x.size - readCount)
                                        if (n <= 0) break
                                        readCount += n
                                    }
                                    val startPos = (s - fromPos).toInt()
                                    val endPos = (e - fromPos).toInt()
                                    process(stateValue, x, hz, startPos, endPos)
                                    if (raf != null) {
                                        val q = endPos - startPos
                                        if (byte.size < q * 2) byte = ByteArray(q * 2)
                                        for (k in 0 until q) {
                                            val v = (x[startPos + k] * 32767f).toInt().coerceIn(-32768, 32767)
                                            byte[2 * k] = v.toByte()
                                            byte[2 * k + 1] = (v shr 8).toByte()
                                        }
                                        raf.seek(44 + s * 2)
                                        raf.write(byte, 0, q * 2)
                                    }
                                    val p = (processedCount.addAndGet(e - s) * 100 / max(1L, total)).toInt()
                                    // Only forward and without repeating the same value.
                                    while (true) {
                                        val firstRec = lastProgress.get()
                                        if (p <= firstRec) break
                                        if (lastProgress.compareAndSet(firstRec, p)) {
                                            progressCallback(p)
                                            break
                                        }
                                    }
                                }
                            } finally {
                                raf?.close()
                            }
                        }
                    } finally {
                        dispose(stateValue)
                    }
                } catch (t: Throwable) {
                    reportError.compareAndSet(null, t)
                    stopped.set(true)
                }
            }.apply {
                name = "pezzi-$it"
                start()
            }
        }
        workers.forEach { it.join() }
        reportError.get()?.let { throw it }
        return !reallyCancelled.get()
    }

    /** Version without per-thread state. */
    fun process(
        inFile: File,
        output: File?,
        contextMs: Int,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
        process: (x: FloatArray, hz: Int, startPos: Int, endPos: Int) -> Unit,
    ): Boolean = process<Unit>(inFile, output, contextMs, cancelled, progressCallback, prep = {}) { _, x, hz, a, b -> process(x, hz, a, b) }
}
