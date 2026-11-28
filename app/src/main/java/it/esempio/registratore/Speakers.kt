package it.esempio.registratore

import android.content.Context
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractor
import com.k2fsa.sherpa.onnx.SpeakerEmbeddingExtractorConfig
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Tells apart the speakers of an already transcribed recording.
 *
 * For each transcript piece it computes a "voiceprint" of the matching audio
 * (open source model, all on the phone), then groups similar voiceprints: each group
 * is a person. Only the audio where someone is speaking is analyzed, with a single small model:
 * it's the approach that uses the least power.
 */
object Speakers {

    class Segment(val startMs: Long, val endMs: Long, val textValue: String)

    /** The speakers model: any .onnx at the top level that isn't the noise or the voice-detection one. */
    fun isSpeakerModel(fileName: String) =
        fileName.endsWith(".onnx") && !Denoiser.isDenoiseModel(fileName) && !SileroVad.isSileroModel(fileName)

    fun available(ctx: Context): Boolean = ModelStore.find(ctx, "") { isSpeakerModel(it) } != null

    /** The model is missing (neither in the APK nor imported). */
    class ModelMissing : Exception()

    private const val SAMPLE_RATE = 16_000
    private const val SAMPLES_PER_MS = SAMPLE_RATE / 1000
    private const val WAV_HEADER_SIZE = 44L
    private const val MIN_MS = 500L            // below half a second the voiceprint isn't reliable
    private const val MIN_RELIABLE_MS = 1500L // groups are formed only from pieces long enough
    private const val MAX_MS = 20_000L         // 20 seconds of a long piece are enough
    private const val MAX_TO_GROUP = 1500

    fun writeSegments(file: File, segments: List<Segment>) {
        file.bufferedWriter().use { w ->
            for (s in segments) {
                val textValue = s.textValue.replace('\t', ' ').replace('\n', ' ')
                w.write("${s.startMs}\t${s.endMs}\t$textValue\n")
            }
        }
    }

    fun readSegments(file: File): List<Segment> =
        file.readLines().mapNotNull { row ->
            val p = row.split('\t', limit = 3)
            val startPos = p.getOrNull(0)?.toLongOrNull()
            val endPos = p.getOrNull(1)?.toLongOrNull()
            if (p.size == 3 && startPos != null && endPos != null) Segment(startPos, endPos, p[2]) else null
        }

    /**
     * @param peopleCount how many people speak, 0 to estimate it, -1 for lecture mode
     *                   (lecturer + contributions, without counting people)
     * @return for each piece its label ("Docente", "Intervento", "Persona 1", ...),
     *         or null if the analysis was cancelled
     */
    fun analyze(
        ctx: Context,
        base: String,
        folderDir: File?,
        wav: File,
        segments: List<Segment>,
        peopleCount: Int,
        cancelled: () -> Boolean,
        progressCallback: (processedCount: Int, total: Int) -> Unit,
    ): List<String>? {
        if (segments.isEmpty()) return emptyList()
        val modelName = ModelStore.find(ctx, "") { isSpeakerModel(it) } ?: throw ModelMissing()

        // 1) A voiceprint for each transcript piece.
        val embeddings = arrayOfNulls<FloatArray>(segments.size)
        val extractor = SpeakerEmbeddingExtractor(
            assetManager = modelName.assets,
            config = SpeakerEmbeddingExtractorConfig(model = modelName.path, numThreads = 2),
        )
        try {
            RandomAccessFile(wav, "r").use { raf ->
                val totalSamples = (raf.length() - WAV_HEADER_SIZE) / 2
                for ((i, s) in segments.withIndex()) {
                    if (cancelled()) return null
                    val samplesBuf = readSamples(raf, totalSamples, s)
                    if (samplesBuf != null) {
                        val stream = extractor.createStream()
                        try {
                            stream.acceptWaveform(samplesBuf, SAMPLE_RATE)
                            stream.inputFinished()
                            if (extractor.isReady(stream)) {
                                embeddings[i] = Grouping.normalizeText(extractor.compute(stream))
                            }
                        } finally {
                            stream.release()
                        }
                    }
                    progressCallback(i + 1, segments.size)
                }
            }
        } finally {
            extractor.release()
        }

        // They are kept: correcting by hand later doesn't require redoing the analysis.
        try {
            writeEmbeddings(File("$base$EMBEDDINGS_SUFFIX"), embeddings)
        } catch (e: Exception) {
            DebugLog.reportError("speakers", "voiceprints not saved", e)
        }

        // 2) Groups the voiceprints: each group is a person.
        return if (peopleCount < 0) {
            val corrections = correctionIndexes(segments, readCorrections(File("$base$CORRECTIONS_SUFFIX")))
            val outcome = assignLecture(segments, embeddings, corrections, folderDir?.let { readVoice(it) })
            if (folderDir != null) rememberVoice(folderDir, segments, embeddings, outcome)
            outcome.roles.map { if (it == 0) TEACHER else QUESTION }
        } else {
            assignPeople(segments, embeddings, peopleCount).map { "Persona ${it + 1}" }
        }
    }

    const val TEACHER = "Docente"
    const val QUESTION = "Intervento"

    /**
     * The labels are saved in Italian ("Docente", "Intervento", "Persona 2"): they are also the keys
     * of the corrections. On screen and in shared text they are shown in the app's language;
     * names typed by the user stay as they are.
     */
    fun displayName(ctx: android.content.Context, label: String): String = when {
        label == TEACHER -> ctx.getString(R.string.chi_docente)
        label == QUESTION -> ctx.getString(R.string.chi_intervento)
        label.startsWith("Persona ") && label.removePrefix("Persona ").toIntOrNull() != null ->
            ctx.getString(R.string.chi_persona_n, label.removePrefix("Persona ").toInt())
        else -> label
    }

    /** A transcript with labels ("Docente:\n…"), with the labels in the app's language. */
    fun localizeText(ctx: android.content.Context, text: String): String =
        text.lines().joinToString("\n") { line ->
            // A label line is short and ends with ":" (names typed by the user are left as they are).
            if (line.endsWith(":") && line.length < 40) displayName(ctx, line.removeSuffix(":")) + ":" else line
        }

    /** Text with labels, merging consecutive pieces from the same person. */
    fun labeledText(segments: List<Segment>, labels: List<String>): String {
        val sb = StringBuilder()
        var previous: String? = null
        for ((i, s) in segments.withIndex()) {
            val e = labels.getOrNull(i)
            if (e != previous) {
                if (sb.isNotEmpty()) sb.append("\n\n")
                if (e != null) sb.append(e).append(":\n")
                previous = e
            } else {
                sb.append(' ')
            }
            sb.append(s.textValue)
        }
        return sb.toString()
    }

    fun writeLabels(file: File, labels: List<String>) {
        file.writeText(labels.joinToString("\n"))
    }

    fun readLabels(file: File): List<String> =
        if (file.exists()) file.readLines().filter { it.isNotBlank() } else emptyList()

    /** Reads a piece's audio from the WAV file (at most the central part of MAX_MS). */
    private fun readSamples(raf: RandomAccessFile, totalSamples: Long, s: Segment): FloatArray? {
        var fromPos = (s.startMs * SAMPLES_PER_MS).coerceIn(0, totalSamples)
        var a = (s.endMs * SAMPLES_PER_MS).coerceIn(0, totalSamples)
        if (a - fromPos < MIN_MS * SAMPLES_PER_MS) return null
        val max = MAX_MS * SAMPLES_PER_MS
        if (a - fromPos > max) {
            fromPos += (a - fromPos - max) / 2
            a = fromPos + max
        }
        val n = (a - fromPos).toInt()
        val byte = ByteArray(n * 2)
        raf.seek(WAV_HEADER_SIZE + fromPos * 2)
        raf.readFully(byte)
        val shorts = ByteBuffer.wrap(byte).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return FloatArray(n) { shorts.get(it) / 32768f }
    }

    // ------------------------------------------------------------------
    // Lecture mode
    // ------------------------------------------------------------------

    /** Voiceprints saved next to the recording (one per transcript piece). */
    const val EMBEDDINGS_SUFFIX = ".impronte.bin"
    /** Manual corrections: "piece start in ms <TAB> D (lecturer) or I (contribution)". */
    const val CORRECTIONS_SUFFIX = ".correzioni.tsv"
    /** In the subject's folder: the lecturer's voice, learned lecture after lecture. */
    private const val VOICE = ".voce_docente"

    /** The threshold when one suited to the recording can't be computed. */
    private const val TEACHER_THRESHOLD = 0.40f
    /** For short pieces (less reliable) the threshold is lowered by this much. */
    private const val SHORT_DISCOUNT = 0.12f
    /** How much a piece's score counts compared to its neighbors (higher = neighbors matter less). */
    private const val SHARPNESS = 20.0
    /** Probability of switching from lecturer to contribution between one piece and the next, and vice versa. */
    private const val SWITCH_TEACHER_TO_QUESTION = 0.10
    private const val SWITCH_QUESTION_TO_TEACHER = 0.30

    class Lecture(
        /** For each piece: 0 = lecturer, 1 = contribution. */
        val roles: IntArray,
        /** The lecturer's voice found in this recording. */
        val teacher: FloatArray?,
        val threshold: Float,
    )

    /**
     * Lecture mode: there's no need to know how many people there are.
     *
     * 1. Start from the lecturer's voice: the one marked by hand, if any; otherwise the one remembered
     *    for the subject; otherwise the average voice of all pieces (in a lecture it's dominated by the lecturer).
     * 2. The voice is refined at each round keeping only the pieces that resemble it. The threshold isn't fixed:
     *    it is placed in the "gap" between very similar pieces (lecturer) and less similar ones (contributions),
     *    so it adapts to the room, the distance from the phone and the noise.
     * 3. Each piece gets a score; then the most likely sequence is chosen taking the
     *    neighbors into account: an isolated, uncertain "Contribution" in the middle of the lecturer goes back
     *    to the lecturer (and vice versa), while a clear contribution stays.
     *
     * @param corrections piece index -> 0 (lecturer) or 1 (contribution), marked by hand
     * @param noteItem the lecturer's voice remembered for this subject
     */
    fun assignLecture(
        segments: List<Segment>,
        embeddings: Array<FloatArray?>,
        corrections: Map<Int, Int> = emptyMap(),
        noteItem: FloatArray? = null,
    ): Lecture {
        val n = segments.size
        val withEmbedding = (0 until n).filter { embeddings[it] != null }
        if (withEmbedding.isEmpty()) return Lecture(IntArray(n) { corrections[it] ?: 0 }, null, TEACHER_THRESHOLD)
        val dim = embeddings[withEmbedding[0]]!!.size
        fun isLong(i: Int) = segments[i].endMs - segments[i].startMs >= MIN_RELIABLE_MS
        fun similarity(i: Int, v: FloatArray) = Grouping.product(embeddings[i]!!, v)
        val reliable = withEmbedding.filter { isLong(it) }.ifEmpty { withEmbedding }
        val teacherSamples = corrections.filter { it.value == 0 && embeddings[it.key] != null }.keys
        val questionSamples = corrections.filter { it.value == 1 && embeddings[it.key] != null }.keys

        fun media(indexes: Collection<Int>, extraValue: FloatArray?, extraWeight: Float): FloatArray {
            val c = FloatArray(dim)
            for (i in indexes) {
                val v = embeddings[i]!!
                for (d in 0 until dim) c[d] += v[d]
            }
            if (extraValue != null && extraWeight > 0f) for (d in 0 until dim) c[d] += extraValue[d] * extraWeight
            return Grouping.normalizeText(c)
        }

        // The remembered voice counts only if it's from the same model and someone in this lecture resembles it
        // (the subject might have another lecturer).
        var voice = noteItem?.takeIf { it.size == dim }
        if (voice != null && teacherSamples.isEmpty()) {
            val v = voice
            val similar = reliable.count { similarity(it, v) >= 0.35f }
            if (similar < reliable.size * 0.2) {
                DebugLog.writeOut("speakers", "the remembered voice doesn't match anyone: not using it")
                voice = null
            }
        }

        // 1) Starting point.
        var teacher = when {
            teacherSamples.isNotEmpty() -> media(teacherSamples, voice, 1f)
            voice != null -> voice.copyOf()
            else -> media(reliable, null, 0f)
        }

        // 2) Refined lecturer voice, with the threshold suited to this recording.
        var threshold = TEACHER_THRESHOLD
        repeat(6) {
            threshold = adaptiveThreshold(reliable.map { similarity(it, teacher) })
            val chosenItems = (reliable.filter { similarity(it, teacher) >= threshold && it !in questionSamples } + teacherSamples).distinct()
            if (chosenItems.isEmpty()) return@repeat
            // The remembered voice weighs a bit (keeps the "right" lecturer) but lets the voice adapt to today's room.
            teacher = media(chosenItems, voice, chosenItems.size * 0.2f)
        }

        // 3) Score of each piece: positive = lecturer, negative = contribution.
        val score = DoubleArray(n)
        for (i in 0 until n) {
            score[i] = when {
                corrections[i] == 0 -> 12.0
                corrections[i] == 1 -> -12.0
                embeddings[i] == null -> 0.0
                else -> {
                    val s = similarity(i, teacher)
                    val k = if (isLong(i)) SHARPNESS else SHARPNESS / 2
                    val t = if (isLong(i)) threshold else threshold - SHORT_DISCOUNT
                    var l = k * (s - t)
                    // Very similar to a contribution marked by hand: it's a contribution (for example the same student).
                    if (questionSamples.isNotEmpty()) {
                        val m = questionSamples.maxOf { similarity(i, embeddings[it]!!) }
                        if (m > s + 0.05f) l = minOf(l, -k * (m - s))
                    }
                    l.coerceIn(-12.0, 12.0)
                }
            }
        }
        val roles = mostLikelySequence(score)
        DebugLog.writeOut(
            "speakers",
            "lecture: threshold %.2f, %d lecturer pieces out of %d%s".format(
                java.util.Locale.ROOT, threshold, roles.count { it == 0 }, n, if (voice != null) ", with the remembered voice" else "",
            ),
        )
        return Lecture(roles, teacher, threshold)
    }

    /**
     * The threshold between "lecturer" and "contribution": the point that best separates the two clusters of similarities
     * (Otsu's method). If the clusters aren't separated, i.e. almost everything is the lecturer, a cautious threshold.
     */
    fun adaptiveThreshold(similarities: List<Float>): Float {
        if (similarities.size < 8) return TEACHER_THRESHOLD
        val bins = 200
        val countOf = IntArray(bins)
        fun bin(x: Float) = (((x + 1f) / 2f) * bins).toInt().coerceIn(0, bins - 1)
        for (x in similarities) countOf[bin(x)]++
        val total = similarities.size.toDouble()
        var totalSum = 0.0
        for (b in 0 until bins) totalSum += b * countOf[b].toDouble()
        var lowWeight = 0.0
        var lowSum = 0.0
        var best = -1.0
        var cutPoint = bin(TEACHER_THRESHOLD)
        for (b in 0 until bins) {
            lowWeight += countOf[b]
            if (lowWeight == 0.0) continue
            val highWeight = total - lowWeight
            if (highWeight == 0.0) break
            lowSum += b * countOf[b].toDouble()
            val meanLow = lowSum / lowWeight
            val meanHigh = (totalSum - lowSum) / highWeight
            val variance = lowWeight * highWeight * (meanLow - meanHigh) * (meanLow - meanHigh)
            if (variance > best) {
                best = variance
                cutPoint = b
            }
        }
        val t = (cutPoint + 1).toFloat() / bins * 2f - 1f
        val lows = similarities.filter { it < t }
        val highFreqs = similarities.filter { it >= t }
        if (lows.isEmpty() || highFreqs.isEmpty()) return TEACHER_THRESHOLD
        val mb = lows.average()
        val ma = highFreqs.average()
        // Clusters not separated (even the "low" ones resemble the lecturer quite a lot): almost no contributions.
        if (ma - mb < 0.15 || mb > 0.45) return 0.30f
        return t.coerceIn(0.25f, 0.55f)
    }

    /** Viterbi over two states (lecturer / contribution): the most likely sequence given the scores and the switches. */
    private fun mostLikelySequence(score: DoubleArray): IntArray {
        val n = score.size
        if (n == 0) return IntArray(0)
        fun logSig(x: Double) = -kotlin.math.ln(1 + kotlin.math.exp(-x))
        val remainingT = kotlin.math.ln(1 - SWITCH_TEACHER_TO_QUESTION)
        val tToQ = kotlin.math.ln(SWITCH_TEACHER_TO_QUESTION)
        val remainingQ = kotlin.math.ln(1 - SWITCH_QUESTION_TO_TEACHER)
        val qToT = kotlin.math.ln(SWITCH_QUESTION_TO_TEACHER)
        val fromPos = Array(n) { IntArray(2) }
        var pT = logSig(score[0])
        var pQ = logSig(-score[0])
        for (i in 1 until n) {
            val eT = logSig(score[i])
            val eQ = logSig(-score[i])
            val towardT0 = pT + remainingT
            val towardT1 = pQ + qToT
            val towardQ0 = pT + tToQ
            val towardQ1 = pQ + remainingQ
            fromPos[i][0] = if (towardT0 >= towardT1) 0 else 1
            fromPos[i][1] = if (towardQ0 >= towardQ1) 0 else 1
            val nT = maxOf(towardT0, towardT1) + eT
            val nQ = maxOf(towardQ0, towardQ1) + eQ
            pT = nT
            pQ = nQ
        }
        val roles = IntArray(n)
        roles[n - 1] = if (pT >= pQ) 0 else 1
        for (i in n - 1 downTo 1) roles[i - 1] = fromPos[i][roles[i]]
        return roles
    }

    // ---------------- Saved voiceprints ----------------

    fun writeEmbeddings(f: File, embeddings: Array<FloatArray?>) {
        val dim = embeddings.firstOrNull { it != null }?.size ?: 0
        java.io.DataOutputStream(f.outputStream().buffered()).use { o ->
            o.writeInt(embeddings.size)
            o.writeInt(dim)
            for (v in embeddings) {
                if (v == null || v.size != dim) {
                    o.writeByte(0)
                } else {
                    o.writeByte(1)
                    for (x in v) o.writeFloat(x)
                }
            }
        }
    }

    fun readEmbeddings(f: File): Array<FloatArray?>? = try {
        if (!f.exists()) null else java.io.DataInputStream(f.inputStream().buffered()).use { i ->
            val n = i.readInt()
            val dim = i.readInt()
            if (n < 0 || n > 1_000_000 || dim < 0 || dim > 4096) null
            else Array(n) { if (i.readByte().toInt() == 1) FloatArray(dim) { i.readFloat() } else null }
        }
    } catch (e: Exception) {
        DebugLog.reportError("speakers", "voiceprints unreadable", e)
        null
    }

    // ---------------- Manual corrections ----------------

    /** piece start (ms) -> 0 lecturer, 1 contribution. The start is used rather than the index: it survives changes. */
    fun readCorrections(f: File): Map<Long, Int> =
        if (!f.exists()) emptyMap() else f.readLines().mapNotNull { row ->
            val p = row.split('\t')
            val ms = p.getOrNull(0)?.toLongOrNull() ?: return@mapNotNull null
            when (p.getOrNull(1)) {
                "D" -> ms to 0
                "I" -> ms to 1
                else -> null
            }
        }.toMap()

    fun writeCorrections(f: File, c: Map<Long, Int>) {
        if (c.isEmpty()) f.delete()
        else f.writeText(c.entries.sortedBy { it.key }.joinToString("") { "${it.key}\t${if (it.value == 0) "D" else "I"}\n" })
    }

    private fun correctionIndexes(segments: List<Segment>, c: Map<Long, Int>): Map<Int, Int> {
        if (c.isEmpty()) return emptyMap()
        val r = HashMap<Int, Int>()
        for ((i, s) in segments.withIndex()) c[s.startMs]?.let { r[i] = it }
        return r
    }

    /**
     * Corrects by hand the pieces from [firstOne] to [lastOne] and, if the voiceprints exist, redoes the assignment
     * learning from the correction (a few moments: no need to re-analyze the audio).
     * Call off the main thread.
     * @return true if it could learn from the correction, false if it only changed those pieces
     */
    fun fix(recording: Library.Recording, firstOne: Int, lastOne: Int, role: Int): Boolean {
        val segments = readSegments(recording.segments)
        if (segments.isEmpty()) return false
        val correctionsFile2 = File(recording.base + CORRECTIONS_SUFFIX)
        val corrections = readCorrections(correctionsFile2).toMutableMap()
        for (i in firstOne.coerceAtLeast(0)..lastOne.coerceAtMost(segments.size - 1)) corrections[segments[i].startMs] = role
        writeCorrections(correctionsFile2, corrections)

        val embeddings = readEmbeddings(File(recording.base + EMBEDDINGS_SUFFIX))?.takeIf { it.size == segments.size }
        val labels: List<String>
        val learned: Boolean
        if (embeddings != null) {
            val folderDir = folderOf(recording)
            val outcome = assignLecture(segments, embeddings, correctionIndexes(segments, corrections), folderDir?.let { readVoice(it) })
            if (folderDir != null) rememberVoice(folderDir, segments, embeddings, outcome)
            labels = outcome.roles.map { if (it == 0) TEACHER else QUESTION }
            learned = true
        } else {
            // Analysis done with an old version (without saved voiceprints): only those pieces are changed.
            val oldItems = readLabels(recording.roles).takeIf { it.size == segments.size } ?: List(segments.size) { TEACHER }
            labels = oldItems.mapIndexed { i, e -> if (i in firstOne..lastOne) (if (role == 0) TEACHER else QUESTION) else e }
            learned = false
        }
        writeLabels(recording.roles, labels)
        recording.speakers.writeText(labeledText(segments, labels))
        return learned
    }

    // ---------------- Voice of the subject's lecturer ----------------

    /** The subject's folder, or null if the recording isn't in a folder. */
    fun folderOf(recording: Library.Recording): File? =
        if (recording.folder.isEmpty()) null else File(recording.base).parentFile

    fun readVoice(folder: File): FloatArray? = try {
        val f = File(folder, VOICE)
        if (!f.exists()) null else java.io.DataInputStream(f.inputStream().buffered()).use { i ->
            i.readInt() // how many lectures
            val dim = i.readInt()
            if (dim <= 0 || dim > 4096) null else FloatArray(dim) { i.readFloat() }
        }
    } catch (_: Exception) {
        null
    }

    fun hasVoice(folder: File) = File(folder, VOICE).exists()

    fun forgetVoice(folder: File) = File(folder, VOICE).delete()

    /**
     * Updates the subject's lecturer voice with this lecture's (average with the previous ones,
     * where the latest lectures count more). Only if the lecture has enough lecturer speech.
     */
    private fun rememberVoice(folder: File, segments: List<Segment>, embeddings: Array<FloatArray?>, outcome: Lecture) {
        try {
            val its = segments.indices.filter {
                outcome.roles[it] == 0 && embeddings[it] != null && segments[it].endMs - segments[it].startMs >= MIN_RELIABLE_MS
            }
            if (its.size < 8) return
            val dim = embeddings[its[0]]!!.size
            val newOne = FloatArray(dim)
            for (i in its) {
                val v = embeddings[i]!!
                for (d in 0 until dim) newOne[d] += v[d]
            }
            Grouping.normalizeText(newOne)
            val f = File(folder, VOICE)
            var times = 0
            val old = if (f.exists()) java.io.DataInputStream(f.inputStream().buffered()).use { i ->
                times = i.readInt()
                val d = i.readInt()
                if (d == dim) FloatArray(d) { i.readFloat() } else null
            } else null
            val resultValue = if (old == null) {
                times = 0
                newOne
            } else {
                val weight = minOf(times, 4).toFloat()
                Grouping.normalizeText(FloatArray(dim) { old[it] * weight + newOne[it] })
            }
            java.io.DataOutputStream(f.outputStream().buffered()).use { o ->
                o.writeInt(times + 1)
                o.writeInt(dim)
                for (x in resultValue) o.writeFloat(x)
            }
        } catch (e: Exception) {
            DebugLog.reportError("speakers", "lecturer voice not saved", e)
        }
    }

    /** Returns for each piece the person's number (0, 1, ...), in order of appearance. */
    fun assignPeople(
        segments: List<Segment>,
        embeddings: Array<FloatArray?>,
        peopleCount: Int,
    ): IntArray {
        val n = segments.size
        val withEmbedding = (0 until n).filter { embeddings[it] != null }
        if (withEmbedding.isEmpty()) return IntArray(n)

        val reliable = withEmbedding.filter { segments[it].endMs - segments[it].startMs >= MIN_RELIABLE_MS }
        var base = if (reliable.size >= maxOf(2, peopleCount)) reliable else withEmbedding
        if (base.size > MAX_TO_GROUP) {
            val step = base.size.toDouble() / MAX_TO_GROUP
            base = List(MAX_TO_GROUP) { base[(it * step).toInt()] }
        }

        val groups = Grouping.groupItems(base.map { embeddings[it]!! }, peopleCount)
        val groupCount = (groups.maxOrNull() ?: 0) + 1

        // "Average" voice of each group.
        val dim = embeddings[base[0]]!!.size
        val centroids = Array(groupCount) { FloatArray(dim) }
        for ((k, indexValue) in base.withIndex()) {
            val v = embeddings[indexValue]!!
            val c = centroids[groups[k]]
            for (d in 0 until dim) c[d] += v[d]
        }
        centroids.forEach { Grouping.normalizeText(it) }

        // Each piece goes to the most similar average voice; the too-short ones follow the neighboring piece.
        val person = IntArray(n) { -1 }
        for (i in withEmbedding) {
            val v = embeddings[i]!!
            var best = 0
            var bestSimilarity = Float.NEGATIVE_INFINITY
            for (g in 0 until groupCount) {
                val s = Grouping.product(v, centroids[g])
                if (s > bestSimilarity) {
                    bestSimilarity = s
                    best = g
                }
            }
            person[i] = best
        }
        for (i in 0 until n) if (person[i] < 0 && i > 0) person[i] = person[i - 1]
        for (i in n - 1 downTo 0) if (person[i] < 0) person[i] = if (i < n - 1) person[i + 1] else 0

        // Numbers the people in order of appearance.
        val newNumber = HashMap<Int, Int>()
        return IntArray(n) { newNumber.getOrPut(person[it]) { newNumber.size } }
    }
}
