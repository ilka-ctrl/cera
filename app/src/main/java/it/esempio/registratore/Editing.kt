package it.esempio.registratore

import android.content.Context
import android.net.Uri
import java.io.File
import java.io.IOException
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import kotlin.math.max
import kotlin.math.min

/**
 * Edits to a recording's audio, like in Audacity: remove or keep a part, split in two,
 * shorten silences, apply an effect. Transcript, notes and speakers follow the cuts.
 *
 * The original is never touched: edits go into the "edited" version (see [Versions]),
 * which stays a WAV while working (nothing to decode and re-compress on every edit: that's what
 * makes edits fast) and is compressed later, when leaving the recording.
 *
 * Before each edit a backup is saved for "Undo": the texts in a (small) zip and the previous audio
 * just moved aside (instant). The latest one sits next to the recording (".precedente.zip", ".prec.*");
 * the older ones (up to [MAX_STEPS] in all) are kept in the recording's history folder, "modifiche/<n>",
 * and come back one at a time when undoing.
 * Everything must be called off the main thread.
 */
object Editing {

    /** The texts from before the last edit (moved and renamed together with the recording). */
    const val BACKUP_SUFFIX = ".precedente.zip"

    /** The text files an edit can change. */
    private val TEXT_SUFFIXES = listOf(
        ".txt", ".seg.tsv", ".ruoli.txt", "_interlocutori.txt", ".note.tsv", ".impronte.bin", ".correzioni.tsv", ".info",
    )
    private val ORIGINAL_AUDIO = listOf(".wav", ".opus", ".m4a")
    private val AUDIO_BACKUPS = listOf(".prec.wav", ".prec.opus", ".prec.m4a", ".prec.mod.wav", ".prec.mod.opus", ".prec.mod.m4a", ".prec_pulito.wav")
    private const val MANIFEST_ENTRY = "_elenco"

    /** At cut points the audio fades for 6 ms: no "clicks". */
    private const val FADE_MS = 6

    // ------------------------------------------------------------------
    // Backup for undo, with a history of several steps
    // ------------------------------------------------------------------

    /** How many edits can be undone. Each step keeps the previous audio: space is the limit. */
    const val MAX_STEPS = 5

    /** What the next edit is (set by RecorderService before calling): shown in the history. */
    @Volatile var nextLabel: String = ""

    fun hasBackup(recording: Library.Recording) = File(recording.base + BACKUP_SUFFIX).exists()

    /** One edit that can be undone: what it was ([operation], a RecorderService.OP_* code) and when. */
    class Step(val operation: String, val timeMs: Long)

    private fun stepsDir(recording: Library.Recording) = File(recording.historyDir, "modifiche")

    /** The older steps (beyond the latest), most recent first. */
    private fun olderSlots(recording: Library.Recording): List<File> =
        stepsDir(recording).listFiles { f -> f.isDirectory }?.sortedByDescending { it.name.toLongOrNull() ?: 0 }.orEmpty()

    private fun readStep(zip: File): Step? = try {
        val p = java.util.Properties()
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                if (e.name == MANIFEST_ENTRY) { p.load(z); break }
            }
        }
        Step(p.getProperty("operazione").orEmpty(), p.getProperty("quando")?.toLongOrNull() ?: zip.lastModified())
    } catch (_: Exception) {
        null
    }

    /** All the edits that can be undone, the most recent first (the first one is "Undo"). */
    fun history(recording: Library.Recording): List<Step> {
        val latest = File(recording.base + BACKUP_SUFFIX)
        if (!latest.exists()) return emptyList()
        return listOfNotNull(readStep(latest)) + olderSlots(recording).mapNotNull { readStep(File(it, "precedente.zip")) }
    }

    /** Moves the latest backup into the history (before saving a new one), keeping at most [MAX_STEPS] - 1 there. */
    private fun pushLatest(recording: Library.Recording) {
        val latest = File(recording.base + BACKUP_SUFFIX)
        if (!latest.exists()) return
        val dir = stepsDir(recording)
        var slot = File(dir, System.currentTimeMillis().toString())
        while (slot.exists()) slot = File(dir, ((slot.name.toLongOrNull() ?: 0) + 1).toString())
        if (!slot.mkdirs()) throw IOException("cronologia delle modifiche non salvata")
        if (!latest.renameTo(File(slot, "precedente.zip"))) throw IOException("cronologia delle modifiche non salvata")
        for (s in AUDIO_BACKUPS) {
            val f = File(recording.base + s)
            if (f.exists() && !f.renameTo(File(slot, s.removePrefix(".")))) throw IOException("cronologia delle modifiche non salvata")
        }
        olderSlots(recording).drop(MAX_STEPS - 1).forEach { it.deleteRecursively() }
    }

    /** After undoing: the most recent older step becomes the latest backup again. */
    private fun popOlder(recording: Library.Recording) {
        val slot = olderSlots(recording).firstOrNull() ?: return
        File(slot, "precedente.zip").renameTo(File(recording.base + BACKUP_SUFFIX))
        for (s in AUDIO_BACKUPS) {
            val f = File(slot, s.removePrefix("."))
            if (f.exists()) f.renameTo(File(recording.base + s))
        }
        slot.deleteRecursively()
    }

    /** Removes the whole history (the older steps; the latest backup is removed by the caller). */
    fun forgetHistory(recording: Library.Recording) {
        stepsDir(recording).deleteRecursively()
    }

    fun deleteAudioBackups(recording: Library.Recording) {
        AUDIO_BACKUPS.forEach { File(recording.base + it).delete() }
    }

    /**
     * Saves the recording as it is now, so the upcoming edit can be undone.
     * @param withOriginal the original audio too (for operations that replace it, like splitting)
     */
    private fun saveBackup(recording: Library.Recording, withOriginal: Boolean) {
        pushLatest(recording)
        deleteAudioBackups(recording)
        val manifestProps = java.util.Properties()
        manifestProps.setProperty("operazione", nextLabel)
        manifestProps.setProperty("quando", System.currentTimeMillis().toString())
        val edited = recording.editedFile
        if (edited != null) manifestProps.setProperty("mod", edited.extension)
        val moveDenoised = recording.denoised.exists() && (recording.denoisedFromEdited || withOriginal)
        if (moveDenoised) manifestProps.setProperty("pulito", "1")
        if (withOriginal) manifestProps.setProperty("originale", "1")
        // 1) The (small) texts in a zip.
        val dest = File(recording.base + BACKUP_SUFFIX)
        val tmp = File(dest.path + ".tmp")
        ZipOutputStream(tmp.outputStream().buffered(64 * 1024)).use { z ->
            for (s in TEXT_SUFFIXES) {
                val f = File(recording.base + s)
                if (!f.exists()) continue
                z.putNextEntry(ZipEntry(s))
                f.inputStream().use { it.copyTo(z) }
                z.closeEntry()
            }
            z.putNextEntry(ZipEntry(MANIFEST_ENTRY))
            manifestProps.store(z, null)
            z.closeEntry()
        }
        dest.delete()
        if (!tmp.renameTo(dest)) throw IOException("copia di sicurezza non salvata")
        // 2) The audio: just moved aside.
        fun move(fromPos: File, a: File) {
            if (fromPos.exists() && !fromPos.renameTo(a)) throw IOException("non riesco a mettere da parte ${fromPos.name}")
        }
        if (edited != null) move(edited, File(recording.base + ".prec.mod." + edited.extension))
        if (moveDenoised) move(recording.denoised, File(recording.base + ".prec_pulito.wav"))
        if (withOriginal) for (s in ORIGINAL_AUDIO) move(File(recording.base + s), File(recording.base + ".prec" + s))
    }

    /** Puts the recording back the way it was before the last edit. */
    fun restore(recording: Library.Recording) {
        val copyFile = File(recording.base + BACKUP_SUFFIX)
        if (!copyFile.exists()) throw IOException("nessuna copia")
        // Extract alongside first, then replace: if something goes wrong, the recording stays as it is.
        val extracted = ArrayList<Pair<String, File>>()
        val manifestProps = java.util.Properties()
        try {
            ZipInputStream(copyFile.inputStream().buffered(64 * 1024)).use { z ->
                while (true) {
                    val e = z.nextEntry ?: break
                    when (e.name) {
                        MANIFEST_ENTRY -> manifestProps.load(z)
                        // Backups from version 1.18 also contained the audio (back then edits changed the original).
                        in TEXT_SUFFIXES, in ORIGINAL_AUDIO -> {
                            val f = File(recording.base + e.name + ".ripristino")
                            f.outputStream().use { z.copyTo(it) }
                            extracted.add(e.name to f)
                        }
                    }
                }
            }
            val denoisedBefore = File(recording.base + ".prec_pulito.wav")
            // Audio: the current edited version goes away, the previous one comes back (if there was one).
            listOf(recording.editedWav, recording.editedOpus, recording.editedM4a).forEach { it.delete() }
            if (denoisedBefore.exists() || recording.denoisedFromEdited) recording.denoised.delete()
            if (manifestProps.getProperty("originale") == "1") {
                for (s in ORIGINAL_AUDIO) {
                    val oldValue = File(recording.base + ".prec" + s)
                    if (oldValue.exists()) {
                        ORIGINAL_AUDIO.forEach { File(recording.base + it).delete() }
                        break
                    }
                }
                for (s in ORIGINAL_AUDIO) File(recording.base + ".prec" + s).renameTo(File(recording.base + s))
            }
            if (manifestProps.getProperty("mod") != null) {
                // It may have been compressed in the meantime: look for it with any extension.
                listOf("wav", "opus", "m4a").map { File(recording.base + ".prec.mod.$it") }.firstOrNull { it.exists() }
                    ?.let { it.renameTo(File(recording.base + ".mod." + it.extension)) }
            }
            if (denoisedBefore.exists()) denoisedBefore.renameTo(recording.denoised)
            if (extracted.any { it.first in ORIGINAL_AUDIO }) {
                ORIGINAL_AUDIO.forEach { File(recording.base + it).delete() }
                recording.denoised.delete()
            }
            // Texts.
            for (s in TEXT_SUFFIXES) File(recording.base + s).delete()
            for ((s, f) in extracted) f.renameTo(File(recording.base + s))
            copyFile.delete()
            deleteAudioBackups(recording)
            // The step before becomes the one "Undo" goes back to.
            popOlder(recording)
            DebugLog.writeOut("editing", "${recording.itemName}: previous version restored")
        } finally {
            extracted.forEach { (_, f) -> if (f.exists()) f.delete() }
        }
    }

    // ------------------------------------------------------------------
    // Audio
    // ------------------------------------------------------------------

    /** A temporary file in the recording's folder (so at the end it only needs renaming). */
    private fun tempFile(recording: Library.Recording, itemName: String): File =
        File(File(recording.base).parentFile, ".lavoro-$itemName-${System.nanoTime()}.wav")

    /**
     * The full WAV of the current version (the edited one, if any), at its sample rate (usually 48 kHz):
     * the one already there, or decoded from the compressed audio into a temporary file.
     * @return the file and "is temporary", or null if cancelled
     */
    fun fullWav(ctx: Context, recording: Library.Recording, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Pair<File, Boolean>? =
        fullWav(ctx, recording, recording.current, cancelled, progressCallback)

    /** Like the one above, from a chosen version ([source]: original, edited or without noise). */
    fun fullWav(ctx: Context, recording: Library.Recording, source: File, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Pair<File, Boolean>? {
        val sourceFile = source.takeIf { it.exists() } ?: throw IOException("audio mancante")
        Wav.readIn(sourceFile)?.let { if (it.channelCount == 1 && it.bit == 16) return sourceFile to false }
        val hz = audioSampleRate(sourceFile).takeIf { it in 8_000..48_000 } ?: 48_000
        val tmp = tempFile(recording, "decodifica")
        val startPos = System.currentTimeMillis()
        val info = Importer.convert(ctx, Uri.fromFile(sourceFile), tmp, cancelled, progressCallback, hz)
        if (info == null) {
            tmp.delete()
            return null
        }
        DebugLog.writeOut("editing", "decoded ${sourceFile.name} in ${System.currentTimeMillis() - startPos} ms")
        return tmp to true
    }

    /**
     * Sets [newValue] (a temporary WAV next to the recording) as the edited version.
     * Call after [saveBackup]. [newValue] is consumed.
     */
    private fun putEdited(ctx: Context, recording: Library.Recording, newValue: File, timeMap: List<LongRange>?, cancelled: () -> Boolean) {
        val fmt = Wav.readIn(newValue) ?: throw IOException("audio modificato illeggibile")
        if (recording.info().getProperty("durataOriginaleMs") == null) recording.setInfo("durataOriginaleMs", recording.originalDurationMs.toString())
        listOf(recording.editedWav, recording.editedOpus, recording.editedM4a).forEach { it.delete() }
        if (!newValue.renameTo(recording.editedWav)) {
            newValue.copyTo(recording.editedWav, overwrite = true)
            newValue.delete()
        }
        recording.setInfo("durataMs", fmt.durationMs.toString())
        Versions.writeTimeMap(recording, timeMap)
        if (!recording.denoised.exists() && recording.denoisedFromEdited) {
            val p = recording.info()
            p.remove("pulitoDa")
            recording.infoFile.outputStream().use { p.store(it, null) }
        }
        // The waveform right away (fast from the WAV): so replaying doesn't have to wait.
        Waveform.computeDetail(ctx, recording.editedWav, cancelled)
        Waveform.computePeaks(ctx, recording.editedWav, cancelled)
    }

    /** Sets [newValue] (temporary WAV) as the original audio of [recording] (splitting). */
    private fun putOriginal(ctx: Context, recording: Library.Recording, newValue: File, cancelled: () -> Boolean) {
        val fmt = Wav.readIn(newValue) ?: throw IOException("audio illeggibile")
        listOf(recording.wav, recording.opus, recording.m4a).forEach { it.delete() }
        if (!newValue.renameTo(recording.wav)) {
            newValue.copyTo(recording.wav, overwrite = true)
            newValue.delete()
        }
        Versions.forgetOthersKeepUndo(recording)
        recording.setInfo("durataMs", fmt.durationMs.toString())
        Waveform.computeDetail(ctx, recording.wav, cancelled)
        Waveform.computePeaks(ctx, recording.wav, cancelled)
    }

    /** Writes into [output] only the stretches [kept] (in ms) of [wav], with a short fade at each join. */
    fun writeRanges(wav: File, output: File, kept: List<LongRange>, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Boolean {
        WavReader(wav).use { l ->
            val hz = l.fmt.hz
            val fade = hz * FADE_MS / 1000
            val total = kept.sumOf { it.last - it.first }.coerceAtLeast(1)
            var processedCount = 0L
            WavWriter(output, hz).use { s ->
                val b = FloatArray(16_384)
                for ((i, t) in kept.withIndex()) {
                    val fromPos = t.first * hz / 1000
                    val a = min(t.last * hz / 1000, l.samplesBuf)
                    l.jumpTo(fromPos)
                    var pos = fromPos
                    while (pos < a) {
                        if (cancelled()) return false
                        val n = l.readIn(b, min(b.size.toLong(), a - pos).toInt())
                        if (n <= 0) break
                        for (k in 0 until n) {
                            val p = pos + k
                            var g = 1f
                            if (i > 0 || fromPos > 0) g = min(g, ((p - fromPos).toFloat() / fade).coerceIn(0f, 1f))
                            if (i < kept.size - 1 || a < l.samplesBuf) g = min(g, ((a - p).toFloat() / fade).coerceIn(0f, 1f))
                            b[k] *= g
                        }
                        s.writeOut(b, n)
                        pos += n
                        processedCount += n * 1000L / hz
                        progressCallback((processedCount * 100 / total).toInt().coerceAtMost(100))
                    }
                }
            }
        }
        return true
    }

    // ------------------------------------------------------------------
    // Texts: transcript, speakers, notes, voiceprints and corrections follow the cuts
    // ------------------------------------------------------------------

    /** Where time [t] (ms) ends up after the cut, or null if it falls in a removed part. */
    private fun newTime(kept: List<LongRange>, t: Long): Long? {
        var offset = 0L
        for (r in kept) {
            if (t >= r.first && t <= r.last) return offset + (t - r.first)
            offset += r.last - r.first
        }
        return null
    }

    /** The first valid time after [t] (for notes that fall in a removed part). */
    private fun timeAfter(kept: List<LongRange>, t: Long): Long {
        var offset = 0L
        for (r in kept) {
            if (t < r.first) return offset
            if (t <= r.last) return offset + (t - r.first)
            offset += r.last - r.first
        }
        return offset
    }

    private class Texts(
        val textValue: String?,
        val segments: List<Speakers.Segment>,
        val labels: List<String>,
        val embeddings: Array<FloatArray?>?,
        val corrections: Map<Long, Int>,
        val notes: List<Notes.Note>,
    )

    private fun readTexts(recording: Library.Recording): Texts {
        val segments = if (recording.segments.exists()) Speakers.readSegments(recording.segments) else emptyList()
        return Texts(
            textValue = if (recording.textValue.exists()) recording.textValue.readText() else null,
            segments = segments,
            labels = Speakers.readLabels(recording.roles).takeIf { it.size == segments.size } ?: emptyList(),
            embeddings = Speakers.readEmbeddings(File(recording.base + Speakers.EMBEDDINGS_SUFFIX))?.takeIf { it.size == segments.size },
            corrections = Speakers.readCorrections(File(recording.base + Speakers.CORRECTIONS_SUFFIX)),
            notes = Notes.readIn(recording.base),
        )
    }

    /**
     * Writes into [dest] the texts of [t] moved onto the new timeline.
     * @param notesOutside what to do with notes in removed parts: true = move them to the cut point, false = remove them
     */
    private fun writeTexts(dest: Library.Recording, t: Texts, kept: List<LongRange>, notesOutside: Boolean) {
        val newSegments = ArrayList<Speakers.Segment>()
        val indexes = ArrayList<Int>()
        for ((i, s) in t.segments.withIndex()) {
            val parts = kept.mapNotNull { r ->
                val a = max(s.startMs, r.first)
                val b = min(s.endMs, r.last)
                if (b > a) a to b else null
            }
            if (parts.isEmpty()) continue
            val remainingOne = parts.sumOf { it.second - it.first }
            val durationValue = (s.endMs - s.startMs).coerceAtLeast(1)
            // If little of the sentence is left (less than a third and less than 300 ms), the sentence goes with the cut.
            if (remainingOne * 3 < durationValue && remainingOne < 300) continue
            val a = newTime(kept, parts.first().first) ?: continue
            val b = newTime(kept, parts.last().second) ?: continue
            newSegments.add(Speakers.Segment(a, max(b, a + 1), s.textValue))
            indexes.add(i)
        }
        val changedItems = newSegments.size != t.segments.size || t.segments.isEmpty()

        if (t.segments.isNotEmpty()) {
            if (newSegments.isEmpty()) {
                dest.segments.delete()
                dest.textValue.delete()
            } else {
                Speakers.writeSegments(dest.segments, newSegments)
                // The text is rebuilt from the remaining sentences (if none was removed, the previous one stays).
                if (changedItems || t.textValue == null) dest.textValue.writeText(newSegments.joinToString(" ") { it.textValue.trim() })
                else dest.textValue.writeText(t.textValue)
            }
        } else if (t.textValue != null) {
            // Without sentence timings we can't know what to cut: the text stays as it is.
            dest.textValue.writeText(t.textValue)
        }

        // Speakers
        val labels = if (t.labels.isNotEmpty()) indexes.map { t.labels[it] } else emptyList()
        if (labels.isNotEmpty() && labels.size == newSegments.size) {
            Speakers.writeLabels(dest.roles, labels)
            dest.speakers.writeText(Speakers.labeledText(newSegments, labels))
        } else {
            dest.roles.delete()
            dest.speakers.delete()
        }
        val embeddingsFile = File(dest.base + Speakers.EMBEDDINGS_SUFFIX)
        val imp = t.embeddings
        if (imp != null && newSegments.isNotEmpty()) Speakers.writeEmbeddings(embeddingsFile, Array(indexes.size) { imp[indexes[it]] })
        else embeddingsFile.delete()
        val corrMap = HashMap<Long, Int>()
        for ((k, i) in indexes.withIndex()) t.corrections[t.segments[i].startMs]?.let { corrMap[newSegments[k].startMs] = it }
        Speakers.writeCorrections(File(dest.base + Speakers.CORRECTIONS_SUFFIX), corrMap)

        // Notes
        val notes = t.notes.mapNotNull { n ->
            val m = newTime(kept, n.ms)
            when {
                m != null -> Notes.Note(m, n.textValue)
                notesOutside -> Notes.Note(timeAfter(kept, n.ms), n.textValue)
                else -> null
            }
        }
        Notes.writeOut(dest.base, notes)
    }

    // ------------------------------------------------------------------
    // Operations
    // ------------------------------------------------------------------

    /**
     * Keeps only the stretches [kept] (in ms, in order and non-overlapping) of the current version.
     * @param notesOutside true if notes in removed parts should be moved to the cut point
     * @return the message to show, or null if cancelled
     */
    fun cut(
        ctx: Context,
        recording: Library.Recording,
        kept: List<LongRange>,
        notesOutside: Boolean,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): String? {
        if (kept.isEmpty()) throw IOException("non resterebbe niente")
        val durationBefore = recording.durationMs
        val texts = readTexts(recording)
        val timeMap = Versions.compose(Versions.timeMap(recording), kept)
        val (wav, tempFlag) = fullWav(ctx, recording, cancelled) { progressCallback(it * 40 / 100) } ?: return null
        val cutFile = tempFile(recording, "taglio")
        try {
            if (!writeRanges(wav, cutFile, kept, cancelled) { progressCallback(40 + it * 50 / 100) }) return null
            if (tempFlag) wav.delete()
            saveBackup(recording, withOriginal = false)
            putEdited(ctx, recording, cutFile, timeMap, cancelled)
            writeTexts(recording, texts, kept, notesOutside)
            progressCallback(100)
            val later = kept.sumOf { it.last - it.first }
            DebugLog.writeOut("editing", "${recording.itemName}: from ${durationBefore / 1000} s to ${later / 1000} s")
            return ctx.getString(R.string.modifica_fatta, Library.shortDuration(later))
        } finally {
            if (tempFlag) wav.delete()
            cutFile.delete()
        }
    }

    /**
     * Splits in two at point [pointMs] of the current version: the first part keeps this name,
     * the second becomes a new recording in the same folder ("… (2)").
     * The two parts become the new "originals" (undo with "Undo last edit").
     * @return the message and the new recording, or null if cancelled
     */
    fun splitAt(ctx: Context, recording: Library.Recording, pointMs: Long, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): Pair<String, String>? {
        val durationValue = recording.durationMs
        if (pointMs <= 500 || pointMs >= durationValue - 500) throw IOException("scegli un punto non troppo vicino all'inizio o alla fine")
        val texts = readTexts(recording)
        val infoBefore = recording.info()
        val dir = File(recording.base).parentFile ?: throw IOException("cartella mancante")
        val nameB = Library.freeName(dir, recording.itemName + " (2)")
        val recB = Library.fromBase(ctx, File(dir, nameB).path)
        val (wav, tempFlag) = fullWav(ctx, recording, cancelled) { progressCallback(it * 30 / 100) } ?: return null
        val partA = tempFile(recording, "parteA")
        val partB = tempFile(recording, "parteB")
        try {
            val firstOne = listOf(0L..pointMs)
            val secondOne = listOf(pointMs..max(durationValue, pointMs + 1))
            if (!writeRanges(wav, partA, firstOne, cancelled) { progressCallback(30 + it * 30 / 100) }) return null
            if (!writeRanges(wav, partB, secondOne, cancelled) { progressCallback(60 + it * 30 / 100) }) return null
            if (tempFlag) wav.delete()
            // The second part: a new recording with the same information (but its own id).
            val info = java.util.Properties()
            val notToCopy = setOf("id", "mappa", "pulitoDa", "durataOriginaleMs", "evento_agenda")
            for (k in infoBefore.stringPropertyNames()) if (k !in notToCopy) info.setProperty(k, infoBefore.getProperty(k))
            info.setProperty("inizio", (recording.startMs + pointMs).toString())
            recB.infoFile.outputStream().use { info.store(it, null) }
            putOriginal(ctx, recB, partB, cancelled)
            writeTexts(recB, texts, secondOne, notesOutside = false)
            // The first part.
            saveBackup(recording, withOriginal = true)
            putOriginal(ctx, recording, partA, cancelled)
            writeTexts(recording, texts, firstOne, notesOutside = false)
            progressCallback(100)
            DebugLog.writeOut("editing", "${recording.itemName}: split at ${pointMs / 1000} s, second part «$nameB»")
            return ctx.getString(R.string.divisione_fatta, nameB) to recB.base
        } finally {
            if (tempFlag) wav.delete()
            partA.delete()
            partB.delete()
        }
    }

    /**
     * The parts to keep when removing long silences: where the volume stays 30 dB below the voice
     * for at least [minimumMs], only [marginMs] are kept at the start and end of the pause.
     */
    fun keptWithoutSilences(peaks: ByteArray, durationMs: Long, minimumMs: Long = 1_500, marginMs: Long = 250): List<LongRange> {
        val voice = Waveform.percentile(peaks, 0.95)
        val threshold = voice - 96   // 30 dB on the value scale (80 dB = 255)
        val step = Waveform.MS_PER_VALUE.toLong()
        val kept = ArrayList<LongRange>()
        var keptStart = 0L
        var i = 0
        while (i < peaks.size) {
            if ((peaks[i].toInt() and 0xff) >= threshold) {
                i++
                continue
            }
            var j = i
            while (j < peaks.size && (peaks[j].toInt() and 0xff) < threshold) j++
            val fromPos = i * step
            val a = min(j * step, durationMs)
            if (a - fromPos >= minimumMs) {
                kept.add(keptStart..(fromPos + marginMs))
                keptStart = a - marginMs
            }
            i = j
        }
        kept.add(keptStart..durationMs)
        return kept.filter { it.last > it.first }
    }

    /**
     * Applies an effect to the current version (same duration: the texts don't change).
     * @return the message, or null if cancelled
     */
    fun effect(
        ctx: Context,
        recording: Library.Recording,
        kind: Effects.Kind,
        valueNum: Float,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): String? {
        val profile = if (kind == Effects.Kind.NOISE) NoiseProfile.readIn(ctx) ?: throw IOException(ctx.getString(R.string.profilo_mancante)) else null
        val timeMap = Versions.timeMap(recording)
        val (wav, tempFlag) = fullWav(ctx, recording, cancelled) { progressCallback(it * 30 / 100) } ?: return null
        val processedFile = tempFile(recording, "effetto")
        try {
            if (!Effects.applyOn(kind, wav, processedFile, valueNum, profile, cancelled) { progressCallback(30 + it * 65 / 100) }) return null
            if (tempFlag) wav.delete()
            saveBackup(recording, withOriginal = false)
            putEdited(ctx, recording, processedFile, timeMap, cancelled)
            progressCallback(100)
            DebugLog.writeOut("editing", "${recording.itemName}: effect $kind ($valueNum)")
            return ctx.getString(R.string.effetto_fatto)
        } finally {
            if (tempFlag) wav.delete()
            processedFile.delete()
        }
    }

    /**
     * The noise-free version is to be edited: it becomes the edited version (can be undone).
     * If it was made from the original and the edited one had cuts, transcript and notes go back to the original's timings.
     */
    fun startFromDenoised(ctx: Context, recording: Library.Recording, cancelled: () -> Boolean) {
        if (!recording.denoised.exists()) throw IOException("versione senza rumore mancante")
        val fromEdited = recording.denoisedFromEdited
        val oldMap = Versions.timeMap(recording)
        val copyFile = tempFile(recording, "pulito")
        try {
            recording.denoised.copyTo(copyFile, overwrite = true)
            saveBackup(recording, withOriginal = false)
            if (!fromEdited && oldMap != null) Versions.remapTexts(recording) { Versions.toOriginalTime(oldMap, it) }
            putEdited(ctx, recording, copyFile, if (fromEdited) oldMap else null, cancelled)
            DebugLog.writeOut("editing", "${recording.itemName}: editing the noise-free version")
        } finally {
            copyFile.delete()
        }
    }

    /**
     * Compresses the edited version (and its undo backup), if the original is compressed.
     * Done when leaving the recording: while editing it stays a WAV (faster).
     * @return the message, or null if cancelled
     */
    fun compressEdited(ctx: Context, recording: Library.Recording, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): String? {
        if (recording.wav.exists() || !recording.editedWav.exists()) return ""
        val firstRec = recording.editedWav.length()
        val c = Compression.compress(recording.editedWav, recording.base + ".mod", cancelled, { progressCallback(it * 80 / 100) }, Compression.choices(ctx))
            ?: return null
        Waveform.carryTo(ctx, recording.editedWav, c)
        recording.editedWav.delete()
        val copyFile = File(recording.base + ".prec.mod.wav")
        if (copyFile.exists()) {
            val cc = Compression.compress(copyFile, recording.base + ".prec.mod", cancelled, { progressCallback(80 + it * 20 / 100) }, Compression.choices(ctx))
            if (cc != null) copyFile.delete()
        }
        return ctx.getString(R.string.compressione_riuscita, firstRec / 1_048_576, maxOf(1, c.length() / 1_048_576))
    }

    /** Creates the noise profile from the stretch [fromMs]–[toMs] of a recording. */
    fun createProfile(ctx: Context, recording: Library.Recording, fromMs: Long, toMs: Long, cancelled: () -> Boolean, progressCallback: (Int) -> Unit): String? {
        val (wav, tempFile) = fullWav(ctx, recording, cancelled, progressCallback) ?: return null
        try {
            val p = NoiseProfile.fromWav(wav, fromMs, toMs, recording.itemName)
            NoiseProfile.persist(ctx, p)
            DebugLog.writeOut("noise", "profile from ${recording.itemName}: ${(toMs - fromMs) / 1000.0} s at ${p.hz} Hz")
            return ctx.getString(R.string.profilo_creato)
        } finally {
            if (tempFile) wav.delete()
        }
    }
}
