package it.esempio.registratore

/**
 * Groups "voiceprints" by similarity (agglomerative clustering, average linkage).
 * Pure Kotlin, no Android dependencies.
 */
object Grouping {

    /**
     * @param vectors   already normalized voiceprints (length 1)
     * @param groupCount number of people, or 0 to estimate it automatically
     * @param threshold    in automatic mode: below this similarity two groups stay separate
     * @param maxAuto   in automatic mode: maximum number of people
     * @return for each vector, its group number (0, 1, 2, ...)
     */
    fun groupItems(
        vectors: List<FloatArray>,
        groupCount: Int,
        threshold: Float = 0.5f,
        maxAuto: Int = 8,
    ): IntArray {
        val n = vectors.size
        if (n == 0) return IntArray(0)

        val similarity = Array(n) { FloatArray(n) }
        for (i in 0 until n) {
            for (j in i + 1 until n) {
                val s = product(vectors[i], vectors[j])
                similarity[i][j] = s
                similarity[j][i] = s
            }
        }

        val running = BooleanArray(n) { true }
        val sizeOf = IntArray(n) { 1 }
        val group = IntArray(n) { it }
        var leftover = n

        while (leftover > 1) {
            if (groupCount > 0 && leftover <= groupCount) break

            var a = -1
            var b = -1
            var best = Float.NEGATIVE_INFINITY
            for (i in 0 until n) {
                if (!running[i]) continue
                val row = similarity[i]
                for (j in i + 1 until n) {
                    if (running[j] && row[j] > best) {
                        best = row[j]
                        a = i
                        b = j
                    }
                }
            }
            if (a < 0) break
            if (groupCount <= 0 && best < threshold && leftover <= maxAuto) break

            // Merges b into a, updating the average similarity with all the other groups.
            val fromPos = sizeOf[a]
            val db = sizeOf[b]
            for (c in 0 until n) {
                if (!running[c] || c == a || c == b) continue
                val s = (similarity[a][c] * fromPos + similarity[b][c] * db) / (fromPos + db)
                similarity[a][c] = s
                similarity[c][a] = s
            }
            sizeOf[a] = fromPos + db
            running[b] = false
            for (i in 0 until n) if (group[i] == b) group[i] = a
            leftover--
        }

        // Renumbers the groups 0, 1, 2, ...
        val newNumber = HashMap<Int, Int>()
        return IntArray(n) { newNumber.getOrPut(group[it]) { newNumber.size } }
    }

    fun product(a: FloatArray, b: FloatArray): Float {
        var s = 0f
        for (i in a.indices) s += a[i] * b[i]
        return s
    }

    /** Scales the vector to length 1 (modifies and returns the same array). */
    fun normalizeText(v: FloatArray): FloatArray {
        var sumValue = 0.0
        for (x in v) sumValue += x * x
        val normOf = Math.sqrt(sumValue).toFloat()
        if (normOf > 0f) for (i in v.indices) v[i] /= normOf
        return v
    }
}
