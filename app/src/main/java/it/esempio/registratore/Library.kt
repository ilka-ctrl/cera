package it.esempio.registratore

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.Properties

/**
 * The saved recordings. A recording is a group of files with the same name, for example:
 *   storia/17-11-2026 09.30 - storia.wav                 uncompressed audio (16 kHz; 48 kHz for interviews)
 *   storia/17-11-2026 09.30 - storia.opus                compressed audio (lectures and "other", after processing)
 *   storia/17-11-2026 09.30 - storia.txt                 transcript
 *   storia/17-11-2026 09.30 - storia.seg.tsv             where in the audio each sentence is
 *   storia/17-11-2026 09.30 - storia.ruoli.txt           who speaks in each sentence
 *   storia/17-11-2026 09.30 - storia_interlocutori.txt   transcript with "Docente:", "Intervento:", ...
 *   storia/17-11-2026 09.30 - storia_pulito.wav          audio without background noise
 *   storia/17-11-2026 09.30 - storia.mod.wav (.opus/.m4a) edited audio (the original stays as it is)
 *   storia/17-11-2026 09.30 - storia.prec.*              the audio from before the last edit (to undo it)
 *   storia/17-11-2026 09.30 - storia.preferito           (empty) the recording is a favorite
 *   storia/17-11-2026 09.30 - storia.note.tsv            notes written during or after the recording
 *   storia/17-11-2026 09.30 - storia.info                type (lecture, other, interview), duration, what it was transcribed with
 *   storia/.cronologia/17-11-2026 09.30 - storia/<n>/    previous transcripts (when transcribing again)
 *
 * The trash is the hidden folder ".cestino": for each deleted recording it keeps only the title and texts.
 * (File and folder names are kept in Italian on purpose: they are the app's on-disk format.)
 */
object Library {

    const val TYPE_LECTURE = "lezione"
    const val TYPE_OTHER = "altro"
    const val TYPE_INTERVIEW = "intervista"

    /** The final parts of a recording's file names. */
    private val SUFFIXES = listOf(
        ".wav", ".opus", ".m4a", ".txt", ".seg.tsv", ".ruoli.txt", "_interlocutori.txt", "_pulito.wav", ".preferito", ".info",
        ".note.tsv", ".impronte.bin", ".correzioni.tsv", ".precedente.zip",
        ".mod.wav", ".mod.opus", ".mod.m4a",
        ".prec.wav", ".prec.opus", ".prec.m4a", ".prec.mod.wav", ".prec.mod.opus", ".prec.mod.m4a", ".prec_pulito.wav",
    )

    /** Audio files that are not a recording on their own (versions and copies of a recording). */
    private val NOT_RECORDINGS = listOf(
        "_pulito.wav", ".mod.wav", ".mod.opus", ".mod.m4a", ".prec.wav", ".prec.opus", ".prec.m4a",
    )

    /** The files to copy when duplicating a recording (without the undo backups). */
    private val TO_DUPLICATE get() = SUFFIXES.filter { !it.startsWith(".prec") && it != ".precedente.zip" }
    private const val TRASH_DIR = ".cestino"
    private const val HISTORY_DIR = ".cronologia"

    /** What the transcript was made with (in the .info file, key "motore"). */
    const val ENGINE_PARAKEET = "parakeet"
    const val ENGINE_GOOGLE = "google"
    const val ENGINE_LIVE = "dal_vivo"

    /** A previous transcript, kept in the history. */
    class TranscriptVersion(val dir: File) {
        private val infoFile = File(dir, "info.properties")
        private val p = Properties().also { p ->
            try {
                if (infoFile.exists()) infoFile.inputStream().use { p.load(it) }
            } catch (_: Exception) {
            }
        }
        val textValue = File(dir, "trascrizione.txt")
        val segments = File(dir, "segmenti.tsv")
        val roles = File(dir, "ruoli.txt")
        val speakers = File(dir, "interlocutori.txt")

        /** When this transcript was made. */
        val transcribedOn: Long = p.getProperty("trascritta")?.toLongOrNull() ?: dir.lastModified()
        /** When it was replaced by the new one. */
        val replacedOn: Long = p.getProperty("sostituita")?.toLongOrNull() ?: dir.lastModified()
        val engine: String? = p.getProperty("motore")

        /** true = just replaced: it still has to be decided whether to keep or delete it. */
        val undecided: Boolean = p.getProperty("da_decidere") == "1"

        /** The text to show: with speakers, if there were any. */
        fun textToShow(): String = try {
            when {
                speakers.exists() -> speakers.readText()
                textValue.exists() -> textValue.readText()
                else -> ""
            }
        } catch (_: IOException) {
            ""
        }

        fun keep() {
            p.remove("da_decidere")
            try {
                infoFile.outputStream().use { p.store(it, null) }
            } catch (_: IOException) {
            }
        }

        fun deleteIt() {
            dir.deleteRecursively()
        }
    }

    class Recording(val base: String, val folder: String) {
        val itemName: String = File(base).name
        val wav = File("$base.wav")
        val opus = File("$base.opus")
        val m4a = File("$base.m4a")
        val textValue = File("$base.txt")
        val segments = File("$base.seg.tsv")
        val roles = File("$base.ruoli.txt")
        val speakers = File("${base}_interlocutori.txt")
        val denoised = File("${base}_pulito.wav")
        val editedWav = File("$base.mod.wav")
        val editedOpus = File("$base.mod.opus")
        val editedM4a = File("$base.mod.m4a")
        val favoriteFile = File("$base.preferito")
        val infoFile = File("$base.info")

        /** Previous transcripts live in a hidden folder next to the recording. */
        val historyDir: File
            get() = File(File(File(base).parentFile, HISTORY_DIR), itemName)

        /** The audio file that exists (WAV, or the compressed version). If there is nothing, the WAV (which doesn't exist). */
        val audio: File
            get() = listOf(wav, opus, m4a).firstOrNull { it.exists() } ?: wav

        val compressed: Boolean get() = !wav.exists() && (opus.exists() || m4a.exists())

        /** The edited audio (in "Edit audio"), if any. The original is never touched by edits. */
        val editedFile: File? get() = listOf(editedWav, editedOpus, editedM4a).firstOrNull { it.exists() }

        /**
         * The "working" version: the edited one if it exists, otherwise the original. Transcript, notes and
         * speakers follow its timings; transcription, noise reduction and edits start from here.
         */
        val current: File get() = editedFile ?: audio

        /** The noise-free copy was made from the edited version (otherwise from the original). */
        val denoisedFromEdited: Boolean get() = info().getProperty("pulitoDa") == "modificata"

        fun mimeTypeOf(f: File): String = when (f.extension.lowercase()) {
            "opus", "ogg" -> "audio/ogg"
            "m4a" -> "audio/mp4"
            else -> "audio/wav"
        }

        val mimeType: String
            get() = when (audio) {
                opus -> "audio/ogg"
                m4a -> "audio/mp4"
                else -> "audio/wav"
            }

        val favorite: Boolean get() = favoriteFile.exists()

        fun setFavorite(yes: Boolean) {
            try {
                if (yes) favoriteFile.createNewFile() else favoriteFile.delete()
            } catch (_: IOException) {
            }
        }

        fun info(): Properties = Properties().also { p ->
            try {
                if (infoFile.exists()) infoFile.inputStream().use { p.load(it) }
            } catch (_: Exception) {
            }
        }

        fun setInfo(keyOf: String, valueNum: String) {
            val p = info()
            p.setProperty(keyOf, valueNum)
            try {
                infoFile.outputStream().use { p.store(it, null) }
            } catch (_: IOException) {
            }
        }

        /** "lezione", "altro", "intervista", or null for recordings made before this feature. */
        val kind: String? get() = info().getProperty("tipo")

        /** The whole transcript (for search). */
        val notes: File get() = Notes.file(base)

        /** Transcript and notes, for search. */
        fun fullText(): String = try {
            val t = if (textValue.exists()) textValue.readText() else ""
            val n = Notes.fullText(base)
            if (n.isEmpty()) t else if (t.isEmpty()) n else "$t\n$n"
        } catch (_: IOException) {
            ""
        }

        /** When text or notes last changed (to know whether to re-read them). */
        val editedTexts: Long get() = maxOf(textValue.lastModified(), notes.lastModified())

        /**
         * Renames all the recording's files.
         * @return the recording with the new name, or null if the name is already taken or invalid
         */
        fun rename(newName: String): Recording? {
            val itemName = cleanName(newName)
            val dir = File(base).parentFile ?: return null
            if (itemName.isEmpty()) return null
            if (itemName == this.itemName) return this
            val newBase = File(dir, itemName).absolutePath
            if (SUFFIXES.any { File(newBase + it).exists() }) return null
            for (s in SUFFIXES) {
                val f = File(base + s)
                if (f.exists() && !f.renameTo(File(newBase + s))) return null
            }
            val newOne = Recording(newBase, folder)
            moveHistory(newOne)
            return newOne
        }

        /** Moves the transcript history to the recording with the new name or into the new folder. */
        internal fun moveHistory(newOne: Recording) {
            val old = historyDir
            if (!old.exists()) return
            val dest = newOne.historyDir
            dest.parentFile?.mkdirs()
            if (dest.exists()) dest.deleteRecursively()
            if (!old.renameTo(dest)) DebugLog.writeOut("history", "move failed: ${old.path}")
        }

        // ---------------- Speakers ----------------

        val hasSpeakers: Boolean get() = roles.exists() || speakers.exists()

        /** Removes the "Docente", "Intervento", ... labels. The transcript and sentence timings stay. */
        fun removeSpeakers() {
            roles.delete()
            speakers.delete()
            File(base + Speakers.CORRECTIONS_SUFFIX).delete()
        }

        // ---------------- Transcript history ----------------

        /** All previous transcripts, most recent first. */
        fun versions(): List<TranscriptVersion> =
            // (Only the numbered folders: "modifiche" holds the edit history, see Editing.)
            historyDir.listFiles { f -> f.isDirectory && f.name.all { it.isDigit() } }
                ?.map { TranscriptVersion(it) }
                ?.sortedByDescending { it.replacedOn }
                .orEmpty()

        /** The transcript just replaced, for which it still has to be decided whether to keep it. */
        fun pendingVersion(): TranscriptVersion? = versions().firstOrNull { it.undecided }

        fun keptVersions(): List<TranscriptVersion> = versions().filter { !it.undecided }

        /**
         * Copies the current transcript into the history (before replacing it with a new one).
         * Any previous version still "undecided" is kept.
         */
        fun archiveTranscript(undecided: Boolean): TranscriptVersion? {
            if (!hasTranscript()) return null
            versions().filter { it.undecided }.forEach { it.keep() }
            var dir = File(historyDir, System.currentTimeMillis().toString())
            while (dir.exists()) dir = File(historyDir, (dir.name.toLong() + 1).toString())
            return try {
                dir.mkdirs()
                val v = TranscriptVersion(dir)
                textValue.copyTo(v.textValue, overwrite = true)
                if (segments.exists()) segments.copyTo(v.segments, overwrite = true)
                if (roles.exists()) roles.copyTo(v.roles, overwrite = true)
                if (speakers.exists()) speakers.copyTo(v.speakers, overwrite = true)
                val p = Properties()
                p.setProperty("trascritta", textValue.lastModified().toString())
                p.setProperty("sostituita", System.currentTimeMillis().toString())
                info().getProperty("motore")?.let { p.setProperty("motore", it) }
                if (undecided) p.setProperty("da_decidere", "1")
                File(dir, "info.properties").outputStream().use { p.store(it, null) }
                TranscriptVersion(dir)
            } catch (e: IOException) {
                DebugLog.reportError("history", "copy failed", e)
                dir.deleteRecursively()
                null
            }
        }

        /** Puts a transcript from the history back in place of the current one (which goes into the history). */
        fun restore(v: TranscriptVersion): Boolean {
            if (!v.textValue.exists()) return false
            archiveTranscript(undecided = false)
            return try {
                for ((fromPos, a) in listOf(v.textValue to textValue, v.segments to segments, v.roles to roles, v.speakers to speakers)) {
                    if (fromPos.exists()) fromPos.copyTo(a, overwrite = true) else a.delete()
                }
                v.engine?.let { setInfo("motore", it) }
                v.deleteIt()
                true
            } catch (e: IOException) {
                DebugLog.reportError("history", "restore failed", e)
                false
            }
        }

        /** The duration of the current version (the edited one, if any). */
        val durationMs: Long
            get() = if (editedFile != null) {
                Wav.readIn(editedWav)?.durationMs ?: info().getProperty("durataMs")?.toLongOrNull() ?: 0
            } else {
                Wav.readIn(wav)?.durationMs ?: info().getProperty("durataMs")?.toLongOrNull() ?: 0
            }

        /** The duration of the original audio. */
        val originalDurationMs: Long
            get() = Wav.readIn(wav)?.durationMs
                ?: (if (editedFile != null) info().getProperty("durataOriginaleMs")?.toLongOrNull() else null)
                ?: info().getProperty("durataMs")?.toLongOrNull() ?: 0

        /** Sets the original's duration (after a compression or a conversion). */
        fun setOriginalDuration(ms: Long) {
            setInfo("durataOriginaleMs", ms.toString())
            if (editedFile == null) setInfo("durataMs", ms.toString())
        }

        val dateMs: Long
            get() = maxOf(audio.lastModified(), textValue.lastModified())

        /**
         * When the recording started (the agenda needs it to link it to the right lecture).
         * Saved in the .info file from version 1.5 on; for older ones it is derived from the automatic
         * title ("17-11-2026 09.30 - storia") or, failing that, from the file date minus the duration.
         */
        val startMs: Long
            get() {
                info().getProperty("inizio")?.toLongOrNull()?.let { return it }
                Regex("^(\\d{2}-\\d{2}-\\d{4} \\d{2}\\.\\d{2})").find(itemName)?.let { m ->
                    try {
                        java.text.SimpleDateFormat("dd-MM-yyyy HH.mm", java.util.Locale.ITALY).parse(m.value)?.let { return it.time }
                    } catch (_: Exception) {
                    }
                }
                return (audio.lastModified() - durationMs).coerceAtLeast(0)
            }

        /** true if the file was imported (not recorded with the app): the agenda doesn't link it by itself. */
        val imported: Boolean get() = info().getProperty("importata") == "1"

        /** An identifier that doesn't change if the recording is renamed or moved. */
        fun id(): String {
            info().getProperty("id")?.let { return it }
            val newValue = java.util.UUID.randomUUID().toString()
            setInfo("id", newValue)
            return newValue
        }

        fun hasTranscript() = textValue.exists() && textValue.length() > 0

        /** First characters of the transcript, for the list. */
        fun preview(): String {
            if (!textValue.exists()) return ""
            return try {
                textValue.inputStream().use { input ->
                    val b = ByteArray(400)
                    val n = input.read(b)
                    if (n <= 0) "" else String(b, 0, n, Charsets.UTF_8).trimEnd('�')
                }
            } catch (_: IOException) {
                ""
            }
        }

        /** Deletes all files (without going through the trash). */
        fun deleteIt() {
            SUFFIXES.forEach { File(base + it).delete() }
            File("$base.wav.tmp").delete()
            historyDir.deleteRecursively()
        }
    }

    // ------------------------------------------------------------------
    // Trash
    // ------------------------------------------------------------------

    /** A deleted recording: only the title and texts remain. */
    class Trashed(val dir: File) {
        private val info = Properties().also { p ->
            try {
                File(dir, "info.properties").takeIf { it.exists() }?.inputStream()?.use { p.load(it) }
            } catch (_: Exception) {
            }
        }
        val itemName: String = info.getProperty("nome") ?: dir.name
        val folder: String = info.getProperty("cartella").orEmpty()
        val deletedOn: Long = info.getProperty("eliminata")?.toLongOrNull() ?: dir.lastModified()
        val durationMs: Long = info.getProperty("durataMs")?.toLongOrNull() ?: 0
        private val textFile = File(dir, "trascrizione.txt")
        private val speakersFile = File(dir, "interlocutori.txt")

        val withSpeakers: Boolean get() = speakersFile.exists()

        /** The deleted recording's notes, ready to read ("" if there were none). */
        fun notes(): String = Notes.fullTextFile(File(dir, "note.tsv"))

        /** How many notes the deleted recording had. */
        fun noteCount(): Int = Notes.readFile(File(dir, "note.tsv")).size

        /** The transcript with speakers, if any; otherwise the plain one; otherwise "". */
        fun textValue(): String = try {
            when {
                speakersFile.exists() -> speakersFile.readText()
                textFile.exists() -> textFile.readText()
                else -> ""
            }
        } catch (_: IOException) {
            ""
        }

        fun deleteForever() {
            dir.deleteRecursively()
        }
    }

    private fun trash(ctx: Context) = File(rootDir(ctx), TRASH_DIR)

    /** Puts title and texts in the trash, then deletes all the recording's files (audio included). */
    fun moveToTrash(ctx: Context, recording: Recording) {
        val c = trash(ctx)
        var dir = File(c, cleanName(recording.itemName).ifEmpty { "registrazione" })
        var i = 2
        while (dir.exists()) {
            dir = File(c, "${recording.itemName} ($i)")
            i++
        }
        try {
            dir.mkdirs()
            if (recording.textValue.exists()) recording.textValue.copyTo(File(dir, "trascrizione.txt"), overwrite = true)
            if (recording.speakers.exists()) recording.speakers.copyTo(File(dir, "interlocutori.txt"), overwrite = true)
            if (recording.notes.exists()) recording.notes.copyTo(File(dir, "note.tsv"), overwrite = true)
            val p = Properties()
            p.setProperty("nome", recording.itemName)
            p.setProperty("cartella", recording.folder)
            p.setProperty("eliminata", System.currentTimeMillis().toString())
            p.setProperty("durataMs", recording.durationMs.toString())
            File(dir, "info.properties").outputStream().use { p.store(it, null) }
        } catch (e: IOException) {
            DebugLog.reportError("trash", "copy failed", e)
        }
        recording.deleteIt()
    }

    fun listTrash(ctx: Context): List<Trashed> =
        trash(ctx).listFiles { f -> f.isDirectory }
            ?.map { Trashed(it) }
            ?.sortedByDescending { it.deletedOn }
            .orEmpty()

    fun emptyTrash(ctx: Context) {
        trash(ctx).deleteRecursively()
    }

    // ------------------------------------------------------------------

    fun rootDir(ctx: Context): File = ctx.getExternalFilesDir(null) ?: ctx.filesDir

    /** The user's folders (those starting with "." belong to the app, like the trash). */
    fun folders(ctx: Context): List<String> =
        rootDir(ctx).listFiles { f -> f.isDirectory && !f.name.startsWith(".") }
            ?.map { it.name }
            ?.sortedBy { it.lowercase() }
            .orEmpty()

    /**
     * Identifier of a folder, in the hidden ".id" file inside it: it stays the same if the
     * folder is renamed, so the agenda keeps knowing which subject it corresponds to.
     */
    fun folderId(ctx: Context, itemName: String): String? {
        val dir = File(rootDir(ctx), itemName)
        if (!dir.isDirectory) return null
        val f = File(dir, ".id")
        try {
            if (f.exists()) f.readText().trim().takeIf { it.isNotEmpty() }?.let { return it }
            val newValue = java.util.UUID.randomUUID().toString()
            f.writeText(newValue)
            return newValue
        } catch (e: IOException) {
            DebugLog.reportError("folders", "id not saved", e)
            return null
        }
    }

    /** The current name of the folder with this identifier, or null if it no longer exists. */
    fun folderFromId(ctx: Context, id: String): String? = folders(ctx).firstOrNull { folderId(ctx, it) == id }

    /** Without recordings (the app's hidden files, like empty histories, don't count). */
    fun emptyFolder(ctx: Context, itemName: String): Boolean =
        File(rootDir(ctx), itemName).listFiles { f -> !f.name.startsWith(".") }.isNullOrEmpty()

    /** @param folder null = all folders, "" = only those outside any folder */
    fun listAll(ctx: Context, folder: String?): List<Recording> {
        val r = rootDir(ctx)
        val location = when (folder) {
            null -> listOf("" to r) + folders(ctx).map { it to File(r, it) }
            "" -> listOf("" to r)
            else -> listOf(folder to File(r, folder))
        }
        val resultValue = ArrayList<Recording>()
        for ((folderName, dir) in location) {
            val bases = LinkedHashSet<String>()
            dir.listFiles()?.forEach { f ->
                if (!f.isFile) return@forEach
                val n = f.name
                val base = when {
                    n.startsWith(".") -> null                            // temporary working files
                    NOT_RECORDINGS.any { n.endsWith(it) } -> null
                    n.endsWith(".wav") -> n.removeSuffix(".wav")
                    n.endsWith(".opus") -> n.removeSuffix(".opus")
                    n.endsWith(".m4a") -> n.removeSuffix(".m4a")
                    n.endsWith("_interlocutori.txt") || n.endsWith(".ruoli.txt") -> null
                    n.endsWith(".txt") -> n.removeSuffix(".txt")   // recordings without audio
                    else -> null
                }
                if (base != null) bases.add(File(dir, base).absolutePath)
            }
            bases.forEach { resultValue.add(Recording(it, folderName)) }
        }
        return resultValue.sortedByDescending { it.dateMs }
    }

    fun fromBase(ctx: Context, base: String): Recording {
        val dir = File(base).parentFile
        val r = rootDir(ctx)
        val folder = if (dir == null || dir.absolutePath == r.absolutePath) "" else dir.name
        return Recording(base, folder)
    }

    // ------------------------------------------------------------------
    // Moving a recording to another folder
    // ------------------------------------------------------------------

    /**
     * The title in the new folder. "17-11-2026 09.30 - storia" moved into "arte" becomes
     * "17-11-2026 09.30 - arte"; a title without the folder name at the end gets it
     * ("Review" → "Review - arte"). Outside any folder, the old folder's name is removed.
     */
    fun titleForFolder(itemName: String, old: String, newOne: String): String {
        fun finalValue(c: String) = Regex("^(.*) - " + Regex.escape(c) + "( \\(\\d+\\))?$")
        val m = if (old.isNotEmpty()) finalValue(old).matchEntire(itemName) else null
        val without = m?.groupValues?.get(1)?.trim()?.ifEmpty { null } ?: itemName
        if (newOne.isEmpty()) return without
        if (finalValue(newOne).matches(without)) return without          // it already has the right name
        val queue = " - $newOne"
        return without.take((60 - queue.length).coerceAtLeast(1)).trim() + queue
    }

    /**
     * Moves all the files of a recording (and its history) to another folder.
     * @param newOne "" = outside any folder
     * @return the moved recording, or null if it failed
     */
    fun move(ctx: Context, recording: Recording, newOne: String): Recording? {
        if (newOne == recording.folder) return recording
        val dir = if (newOne.isEmpty()) rootDir(ctx) else File(rootDir(ctx), newOne)
        dir.mkdirs()
        val titleText = cleanName(titleForFolder(recording.itemName, recording.folder, newOne)).ifEmpty { recording.itemName }
        val newBase = File(dir, freeName(dir, titleText)).absolutePath
        val processedCount = ArrayList<Pair<File, File>>()
        for (s in SUFFIXES) {
            val f = File(recording.base + s)
            if (!f.exists()) continue
            val dest = File(newBase + s)
            if (!f.renameTo(dest)) {
                processedCount.forEach { (fromPos, a) -> a.renameTo(fromPos) }      // puts back the ones already moved
                DebugLog.writeOut("move", "failed: ${f.name} → ${dest.path}")
                return null
            }
            processedCount.add(f to dest)
        }
        val movedOne = Recording(newBase, newOne)
        recording.moveHistory(movedOne)
        DebugLog.writeOut("move", "«${recording.itemName}» (${recording.folder.ifEmpty { "no folder" }}) → «${movedOne.itemName}» (${newOne.ifEmpty { "no folder" }})")
        return movedOne
    }

    /**
     * Creates a copy of the recording in the same folder ("… (copia)"), with audio, versions,
     * transcript, notes and history. Call off the main thread.
     * @return the copy
     */
    fun duplicate(ctx: Context, recording: Recording): Recording {
        val dir = File(recording.base).parentFile ?: throw IOException("cartella mancante")
        val copyWord = ctx.getString(R.string.copia_suffisso)
        val itemName = freeName(dir, cleanName("${recording.itemName} ($copyWord)").ifEmpty { copyWord })
        val newOne = Recording(File(dir, itemName).absolutePath, recording.folder)
        val processedCount = ArrayList<File>()
        try {
            for (s in TO_DUPLICATE) {
                val f = File(recording.base + s)
                if (!f.exists()) continue
                val dest = File(newOne.base + s)
                f.copyTo(dest, overwrite = false)
                processedCount.add(dest)
                // Same date: the waveform already computed is valid for the copy too.
                dest.setLastModified(f.lastModified())
            }
            // The copy is a recording on its own: its own id, and it isn't the agenda's lecture.
            val p = newOne.info()
            p.remove("id")
            p.remove("evento_agenda")
            newOne.infoFile.outputStream().use { p.store(it, null) }
            if (recording.historyDir.exists()) recording.historyDir.copyRecursively(newOne.historyDir, overwrite = true)
        } catch (e: Exception) {
            processedCount.forEach { it.delete() }
            throw e
        }
        DebugLog.writeOut("duplicate", "«${recording.itemName}» → «${newOne.itemName}»")
        return newOne
    }

    /** A free name in the folder: if "name" is taken, tries "name (2)", "name (3)", ... */
    fun freeName(dir: File, itemName: String): String {
        var n = itemName
        var i = 2
        while (listOf(".wav", ".opus", ".m4a", ".txt", ".wav.tmp").any { File(dir, n + it).exists() }) {
            n = "$itemName ($i)"
            i++
        }
        return n
    }

    /** Removes characters not allowed in file and folder names. */
    fun cleanName(itemName: String?): String =
        itemName.orEmpty()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), " ")
            .replace(Regex("\\s+"), " ")
            .trim()
            .trim('.')
            .take(60)
            .trim()

    fun formatDuration(ms: Long): String {
        val s = ms / 1000
        val h = s / 3600
        val m = (s % 3600) / 60
        val secs = s % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, secs) else "%d:%02d".format(m, secs)
    }

    /** "45 min", "1 h 20 min", "30 s" */
    fun shortDuration(ms: Long): String {
        val minutes = (ms + 30_000) / 60_000
        return when {
            ms < 60_000 -> "${ms / 1000} s"
            minutes < 60 -> "$minutes min"
            else -> "${minutes / 60} h ${minutes % 60} min"
        }
    }
}
