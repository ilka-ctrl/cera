package it.esempio.registratore

import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/**
 * The audio versions of a recording:
 *  - original: the recorded one (never changed by edits);
 *  - edited: the one from "Edit audio" (cuts, effects…);
 *  - noise-free: the copy made by "Reduce noise", from the original or from the edited one.
 *
 * Transcript, notes and speakers follow the timings of the current version (the edited one, if any).
 * If cuts changed the timings, the "map" tells which stretches of the original remain:
 * it's needed to play the original while staying at the right point in the transcript.
 */
object Versions {

    enum class Kind { ORIGINAL, EDITED, DENOISED }

    // ------------------------------------------------------------------
    // Time map: the stretches of the original (in ms) kept in the edited version, in order
    // ------------------------------------------------------------------

    /** null = same timings as the original (no cuts). */
    fun timeMap(recording: Library.Recording): List<LongRange>? {
        if (recording.editedFile == null) return null
        val s = recording.info().getProperty("mappa")?.takeIf { it.isNotBlank() } ?: return null
        return try {
            s.split(';').map { t ->
                val (a, b) = t.split('-')
                a.toLong()..b.toLong()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun writeTimeMap(recording: Library.Recording, m: List<LongRange>?) {
        val p = recording.info()
        if (m == null) p.remove("mappa") else p.setProperty("mappa", m.joinToString(";") { "${it.first}-${it.last}" })
        try {
            recording.infoFile.outputStream().use { p.store(it, null) }
        } catch (e: IOException) {
            DebugLog.reportError("versions", "map not saved", e)
        }
    }

    /**
     * The map after a new cut: [kept] are the stretches kept, in the timings of the current version.
     * @param old the current map (null = same timings as the original)
     */
    fun compose(old: List<LongRange>?, kept: List<LongRange>): List<LongRange> {
        if (old == null) return mergeContiguous(kept)
        val resultValue = ArrayList<LongRange>()
        for (t in kept) {
            var offset = 0L
            for (r in old) {
                val lengthOf = r.last - r.first
                val a = max(t.first, offset)
                val b = min(t.last, offset + lengthOf)
                if (b > a) resultValue.add((r.first + a - offset)..(r.first + b - offset))
                offset += lengthOf
            }
        }
        return mergeContiguous(resultValue)
    }

    private fun mergeContiguous(l: List<LongRange>): List<LongRange> {
        val r = ArrayList<LongRange>()
        for (x in l) {
            if (x.last <= x.first) continue
            val lastOne = r.lastOrNull()
            if (lastOne != null && x.first <= lastOne.last + 1 && x.first >= lastOne.first) r[r.size - 1] = lastOne.first..max(lastOne.last, x.last)
            else r.add(x)
        }
        return r
    }

    /** A time of the original in the edited version's timings (if it falls in a removed stretch: the cut point). */
    fun toEditedTime(m: List<LongRange>, ms: Long): Long {
        var offset = 0L
        for (r in m) {
            if (ms < r.first) return offset
            if (ms <= r.last) return offset + (ms - r.first)
            offset += r.last - r.first
        }
        return offset
    }

    /** A time of the edited version in the original's timings. */
    fun toOriginalTime(m: List<LongRange>, ms: Long): Long {
        var offset = 0L
        for (r in m) {
            val lengthOf = r.last - r.first
            if (ms <= offset + lengthOf) return r.first + (ms - offset).coerceAtLeast(0)
            offset += lengthOf
        }
        return m.lastOrNull()?.last ?: ms
    }

    // ------------------------------------------------------------------
    // Deleting a version (to save space)
    // ------------------------------------------------------------------

    fun file(recording: Library.Recording, t: Kind): File? = when (t) {
        Kind.ORIGINAL -> recording.audio.takeIf { it.exists() }
        Kind.EDITED -> recording.editedFile
        Kind.DENOISED -> recording.denoised.takeIf { it.exists() }
    }

    fun availableVersions(recording: Library.Recording): List<Kind> = Kind.values().filter { file(recording, it) != null }

    /** Can it be deleted? The original only if the edited one exists (otherwise the recording would be deleted). */
    fun deletable(recording: Library.Recording, t: Kind): Boolean = when (t) {
        Kind.ORIGINAL -> recording.audio.exists() && recording.editedFile != null
        Kind.EDITED -> recording.editedFile != null
        Kind.DENOISED -> recording.denoised.exists()
    }

    /** Does deleting this version also remove the noise-free one (because it would no longer have the same timings)? */
    fun alsoDeletesDenoised(recording: Library.Recording, t: Kind): Boolean {
        if (!recording.denoised.exists()) return false
        return when (t) {
            Kind.EDITED -> recording.denoisedFromEdited
            Kind.ORIGINAL -> !recording.denoisedFromEdited && timeMap(recording) != null
            Kind.DENOISED -> false
        }
    }

    /** Call off the main thread. */
    fun deleteIt(recording: Library.Recording, t: Kind) {
        if (!deletable(recording, t)) throw IOException("questa versione non si può eliminare")
        val alsoDenoised = alsoDeletesDenoised(recording, t)
        when (t) {
            Kind.DENOISED -> {
                recording.denoised.delete()
                removeInfo(recording, "pulitoDa")
            }
            Kind.EDITED -> {
                // Transcript and notes go back to the original's timings.
                val m = timeMap(recording)
                if (m != null) remapTexts(recording) { toOriginalTime(m, it) }
                val durationValue = recording.originalDurationMs
                listOf(recording.editedWav, recording.editedOpus, recording.editedM4a).forEach { it.delete() }
                forgetUndo(recording)
                if (alsoDenoised) recording.denoised.delete()
                if (alsoDenoised || recording.denoisedFromEdited) removeInfo(recording, "pulitoDa")
                removeInfo(recording, "mappa", "durataOriginaleMs")
                recording.setInfo("durataMs", durationValue.toString())
            }
            Kind.ORIGINAL -> {
                // The edited one becomes the original (the texts already have its timings).
                val edited = recording.editedFile ?: return
                val durationValue = recording.durationMs
                listOf(recording.wav, recording.opus, recording.m4a).forEach { it.delete() }
                val dest = File(recording.base + "." + edited.extension)
                if (!edited.renameTo(dest)) throw IOException("non riesco a rinominare ${edited.name}")
                forgetUndo(recording)
                if (alsoDenoised) recording.denoised.delete()
                removeInfo(recording, "pulitoDa", "mappa", "durataOriginaleMs")
                recording.setInfo("durataMs", durationValue.toString())
            }
        }
        DebugLog.writeOut("versions", "${recording.itemName}: deleted the $t version" + if (alsoDenoised) " (and the noise-free one)" else "")
    }

    /** After a merge or a split: only the (new) original remains, without the other versions. */
    fun forgetOthers(recording: Library.Recording) {
        forgetOthersKeepUndo(recording)
        forgetUndo(recording)
    }

    /** Like [forgetOthers], but keeps the undo backups. */
    fun forgetOthersKeepUndo(recording: Library.Recording) {
        listOf(recording.editedWav, recording.editedOpus, recording.editedM4a, recording.denoised).forEach { it.delete() }
        removeInfo(recording, "pulitoDa", "mappa", "durataOriginaleMs")
    }

    /** Removes the ability to undo the edits (the previous backups and the older steps). */
    fun forgetUndo(recording: Library.Recording) {
        File(recording.base + Editing.BACKUP_SUFFIX).delete()
        Editing.deleteAudioBackups(recording)
        Editing.forgetHistory(recording)
    }

    private fun removeInfo(recording: Library.Recording, vararg keyList: String) {
        val p = recording.info()
        keyList.forEach { p.remove(it) }
        try {
            recording.infoFile.outputStream().use { p.store(it, null) }
        } catch (e: IOException) {
            DebugLog.reportError("versions", "info not saved", e)
        }
    }

    /** Shifts sentences, notes and corrections in time (the function must preserve order). */
    internal fun remapTexts(recording: Library.Recording, f: (Long) -> Long) {
        if (recording.segments.exists()) {
            val seg = Speakers.readSegments(recording.segments)
            val newItems = seg.map { s ->
                val a = f(s.startMs)
                Speakers.Segment(a, max(a + 1, f(s.endMs)), s.textValue)
            }
            Speakers.writeSegments(recording.segments, newItems)
            val correctionsFile = File(recording.base + Speakers.CORRECTIONS_SUFFIX)
            val corrMap = Speakers.readCorrections(correctionsFile)
            if (corrMap.isNotEmpty()) Speakers.writeCorrections(correctionsFile, corrMap.mapKeys { f(it.key) })
        }
        val notes = Notes.readIn(recording.base)
        if (notes.isNotEmpty()) Notes.writeOut(recording.base, notes.map { Notes.Note(f(it.ms), it.textValue) })
    }
}
