package it.esempio.registratore

/**
 * Splits a long audio into pieces to transcribe one at a time, cutting at pauses.
 * Works on the energy of each 30 ms "frame". Pure Kotlin, no Android dependencies.
 */
object Segmentation {

    const val FRAME_SAMPLES = 480          // 30 ms at 16 kHz
    const val FRAME_MS = 30

    private const val MIN_FRAMES = 200        // 6 s: no cutting below this (the model works better with some context)
    private const val MAX_FRAMES = 900        // 27 s: beyond this it's cut anyway, at the quietest point
    private const val PAUSE_FRAMES = 10       // 0.3 s of silence is enough to cut
    private const val SEARCH_FRAMES = 200      // where to look for the quietest point, if a cut is needed anyway
    private const val MIN_SPEECH = 5             // pieces with less than 0.15 s of speech are skipped

    /** A piece to transcribe, in frames: [start, end). */
    class Chunk(val startPos: Int, val endPos: Int)

    /** Level (RMS) of each frame. */
    fun energyOf(samplesBuf: FloatArray, n: Int, output: FloatArray, firstOne: Int) {
        var f = 0
        while ((f + 1) * FRAME_SAMPLES <= n && firstOne + f < output.size) {
            var s = 0.0
            val base = f * FRAME_SAMPLES
            for (i in 0 until FRAME_SAMPLES) {
                val x = samplesBuf[base + i]
                s += x * x
            }
            output[firstOne + f] = Math.sqrt(s / FRAME_SAMPLES).toFloat()
            f++
        }
    }

    /** Threshold below which a frame is "silence", estimated from the recording's background noise. */
    fun threshold(e: FloatArray): Float {
        if (e.isEmpty()) return 0f
        val sortedItems = e.copyOf().also { it.sort() }
        val bottomColor = sortedItems[(sortedItems.size * 0.15).toInt().coerceAtMost(sortedItems.size - 1)]
        val median = sortedItems[sortedItems.size / 2]
        val upper = sortedItems[(sortedItems.size * 0.9).toInt().coerceAtMost(sortedItems.size - 1)]
        // If someone is speaking almost all the time, the "floor" is already speech: the median avoids mistaking it for silence.
        // The absolute minimum is lowered for very quiet recordings (voice far from the phone).
        val minimum = maxOf(minOf(0.002f, upper * 0.3f), 0.0003f)
        return maxOf(minOf(bottomColor * 2.0f, median * 0.5f), minimum)
    }

    fun splitAt(e: FloatArray): List<Chunk> {
        val n = e.size
        if (n == 0) return emptyList()
        val threshold = threshold(e)
        val silence = BooleanArray(n) { e[it] < threshold }

        val cuts = ArrayList<Int>()
        var startPos = 0
        var pauseNow = 0
        for (i in 0 until n) {
            pauseNow = if (silence[i]) pauseNow + 1 else 0
            val lengthOf = i - startPos + 1
            if (lengthOf >= MIN_FRAMES && pauseNow >= PAUSE_FRAMES) {
                val cutPoint = i - pauseNow / 2
                cuts.add(cutPoint)
                startPos = cutPoint
                pauseNow = 0
            } else if (lengthOf >= MAX_FRAMES) {
                var cutPoint = i
                for (j in maxOf(startPos + 1, i - SEARCH_FRAMES)..i) if (e[j] < e[cutPoint]) cutPoint = j
                cuts.add(cutPoint)
                startPos = cutPoint
                pauseNow = 0
            }
        }

        val chunks = ArrayList<Chunk>()
        var fromPos = 0
        for (t in cuts + n) {
            if (t <= fromPos) continue
            // Trim the silence at the start and end: so the sentence's timestamp is accurate.
            var a = fromPos
            var b = t
            while (a < b && silence[a]) a++
            while (b > a && silence[b - 1]) b--
            var speechFrames = 0
            for (k in a until b) if (!silence[k]) speechFrames++
            if (speechFrames >= MIN_SPEECH) {
                // A small margin (0.15 s) so the start and tail of words aren't cut.
                chunks.add(Chunk(maxOf(fromPos, a - 5), minOf(t, b + 5)))
            }
            fromPos = t
        }
        return chunks
    }
}
