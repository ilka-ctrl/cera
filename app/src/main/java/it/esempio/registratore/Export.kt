package it.esempio.registratore

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.google.android.material.progressindicator.LinearProgressIndicator
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Exports the audio to another format (Opus, M4A, WAV), with title, subject, date and transcript
 * written inside the file; if there are notes, it can also be split into parts (one part from one note to the next).
 */
object Export {

    /** Request to pick the folder to save into (see [saveToFolder]). */
    const val REQUEST_FOLDER = 4711

    /** The files of the last export, waiting for the folder. */
    private var pending: List<File> = emptyList()

    /** [selection]: a stretch chosen in Edit audio (named after its times even when it's the only piece). */
    private class Part(val fromPos: Long, val a: Long, val titleText: String, val selection: Boolean = false)

    /** Export: which version (if there is more than one), format, quality and parts, all in one dialog. */
    fun ask(a: Activity, recording: Library.Recording) = askFormat(a, recording, null)

    /**
     * Exports only [fromMs, toMs) of the version in use (the selection of Edit audio).
     * No version choice and no parts: it's a single piece, with the transcript of that stretch.
     */
    fun askSelection(a: Activity, recording: Library.Recording, fromMs: Long, toMs: Long) =
        askFormat(a, recording, fromMs until toMs)

    /**
     * Same timeline as the version in use? Notes and timed transcript refer to it:
     * only then can the export be split at the notes and carry the transcript of each part.
     */
    private fun sameTimeline(recording: Library.Recording, source: File): Boolean {
        if (source == recording.current) return true
        val edited = recording.editedFile != null
        return source == recording.denoised && recording.denoisedFromEdited == edited
    }

    private fun askFormat(a: Activity, recording: Library.Recording, selection: LongRange?) {
        val viewOf = a.layoutInflater.inflate(R.layout.dialogo_esporta, null)
        // Versions: one button each (only those that exist); the one in use is chosen at the start.
        val versionRow: View = viewOf.findViewById(R.id.rigaVersione)
        val versionGroup: MaterialButtonToggleGroup = viewOf.findViewById(R.id.gruppoVersione)
        val txtVersion: TextView = viewOf.findViewById(R.id.txtVersione)
        val buttons = mapOf(
            Versions.Kind.ORIGINAL to R.id.btnVersioneOriginale,
            Versions.Kind.EDITED to R.id.btnVersioneModificata,
            Versions.Kind.DENOISED to R.id.btnVersionePulita,
        )
        val kinds = Versions.availableVersions(recording)
        for ((t, id) in buttons) viewOf.findViewById<View>(id).visibility = if (t in kinds) View.VISIBLE else View.GONE
        versionRow.visibility = if (kinds.size > 1 && selection == null) View.VISIBLE else View.GONE
        val inUse = recording.current
        versionGroup.check(buttons[kinds.firstOrNull { Versions.file(recording, it) == inUse } ?: Versions.Kind.ORIGINAL]!!)
        fun chosenSource(): File {
            val t = buttons.entries.firstOrNull { it.value == versionGroup.checkedButtonId }?.key ?: return inUse
            return Versions.file(recording, t) ?: inUse
        }
        val fmt: MaterialButtonToggleGroup = viewOf.findViewById(R.id.gruppoFormato)
        val quality: MaterialButtonToggleGroup = viewOf.findViewById(R.id.sceltaQualitaEsporta)
        val qualityRow: View = viewOf.findViewById(R.id.rigaQualita)
        val txtFormat: TextView = viewOf.findViewById(R.id.txtFormato)
        val swParts: MaterialSwitch = viewOf.findViewById(R.id.swParti)
        // Same volume as when listening in Cera (which raises quiet recordings while playing).
        val swVolume: MaterialSwitch = viewOf.findViewById(R.id.swVolumeAscolto)
        swVolume.isChecked = a.getSharedPreferences(RecorderService.PREFS, android.content.Context.MODE_PRIVATE).getBoolean(KEY_SAME_VOLUME, true)
        val txtParts: TextView = viewOf.findViewById(R.id.txtParti)
        val prefs = a.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

        val q = prefs.getInt(Compression.KEY_QUALITY, Compression.DEFAULT_QUALITY)
        quality.check(listOf(R.id.btnQualita0, R.id.btnQualita1, R.id.btnQualita2)[q.coerceIn(0, 2)])
        fmt.check(
            when (prefs.getString("esporta_formato", "opus")) {
                "aac" -> R.id.btnM4a
                "wav" -> R.id.btnWav
                else -> R.id.btnOpus
            }
        )
        fun reveal() {
            val wav = fmt.checkedButtonId == R.id.btnWav
            Motion.reveal(qualityRow, !wav)
            txtFormat.setText(
                when (fmt.checkedButtonId) {
                    R.id.btnM4a -> R.string.formato_m4a_desc
                    R.id.btnWav -> R.string.formato_wav_desc
                    else -> R.string.formato_opus_desc
                }
            )
        }
        fmt.addOnButtonCheckedListener { _, _, yes -> if (yes) reveal() }
        qualityRow.visibility = if (fmt.checkedButtonId == R.id.btnWav) View.GONE else View.VISIBLE
        reveal()

        val notes = Notes.readIn(recording.base)
        val allParts = partsFromNotes(a, recording, notes)
        // Description of the chosen version, and parts only if it has the same timeline as the one in use.
        fun showVersion() {
            val source = chosenSource()
            val t = buttons.entries.firstOrNull { it.value == versionGroup.checkedButtonId }?.key
            val mb = source.length() / 1_048_576.0
            txtVersion.text = listOfNotNull(
                when (t) {
                    Versions.Kind.EDITED -> a.getString(R.string.esporta_versione_modificata_desc)
                    Versions.Kind.DENOISED -> a.getString(R.string.esporta_versione_pulita_desc)
                    else -> a.getString(R.string.esporta_versione_originale_desc)
                },
                if (source == inUse) a.getString(R.string.esporta_versione_in_uso) else null,
                a.getString(R.string.versione_dimensione, if (mb < 10) "%.1f".format(mb) else "%.0f".format(mb)),
            ).joinToString(" · ")
            val timeline = sameTimeline(recording, source)
            swParts.isEnabled = timeline && allParts.size > 1
            if (!swParts.isEnabled) swParts.isChecked = false
            txtParts.text = when {
                !timeline -> a.getString(R.string.esporta_parti_altra_versione)
                allParts.size > 1 -> a.getString(R.string.esporta_parti_n, allParts.size)
                else -> a.getString(R.string.esporta_parti_nessuna)
            }
        }
        versionGroup.addOnButtonCheckedListener { _, _, yes -> if (yes) showVersion() }
        showVersion()
        // Selection: the stretch chosen in Edit audio (the version in use), always one piece.
        if (selection != null) {
            swParts.isChecked = false
            swParts.visibility = View.GONE
            txtParts.visibility = View.GONE
            txtVersion.visibility = View.GONE
        }

        MaterialAlertDialogBuilder(a)
            .setTitle(if (selection != null) R.string.esporta_selezione else R.string.esporta)
            .setView(viewOf)
            .setPositiveButton(R.string.esporta) { _, _ ->
                val f = when (fmt.checkedButtonId) {
                    R.id.btnM4a -> "aac"
                    R.id.btnWav -> "wav"
                    else -> "opus"
                }
                val qualityIndex = listOf(R.id.btnQualita0, R.id.btnQualita1, R.id.btnQualita2).indexOf(quality.checkedButtonId).coerceAtLeast(0)
                prefs.edit().putString("esporta_formato", f).apply()
                // Whole: up to the end of the chosen version.
                val source = if (selection != null) inUse else chosenSource()
                val timeline = sameTimeline(recording, source)
                a.getSharedPreferences(RecorderService.PREFS, android.content.Context.MODE_PRIVATE).edit().putBoolean(KEY_SAME_VOLUME, swVolume.isChecked).apply()
                val parts = when {
                    selection != null -> listOf(
                        Part(selection.first, selection.last + 1, "${Library.formatDuration(selection.first)}-${Library.formatDuration(selection.last + 1)}".replace(':', '.'), selection = true),
                    )
                    timeline && swParts.isChecked && allParts.size > 1 -> allParts
                    else -> listOf(Part(0, WHOLE, ""))
                }
                execute(a, recording, source, timeline, swVolume.isChecked, f, qualityIndex, parts)
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** One part per note: from the note to the next one (and from the start to the first, if there is audio before it). */
    private fun partsFromNotes(ctx: Context, recording: Library.Recording, notes: List<Notes.Note>): List<Part> {
        val durationValue = recording.durationMs
        val points = notes.filter { it.ms in 1_000 until durationValue - 1_000 }.sortedBy { it.ms }.distinctBy { it.ms / 1000 }
        if (points.isEmpty()) return listOf(Part(0, durationValue, ""))
        val parts = ArrayList<Part>()
        if (points.first().ms >= 1_000) parts.add(Part(0, points.first().ms, ctx.getString(R.string.esporta_parte_inizio)))
        for ((i, n) in points.withIndex()) {
            val endPos = points.getOrNull(i + 1)?.ms ?: durationValue
            parts.add(Part(n.ms, endPos, n.textValue.lineSequence().firstOrNull().orEmpty().take(60)))
        }
        return parts
    }

    /** "Up to the end" for a single part: replaced by the real length of the exported version. */
    private const val WHOLE = -1L

    private const val KEY_SAME_VOLUME = "esporta_stesso_volume"

    private fun execute(a: Activity, recording: Library.Recording, source: File, timeline: Boolean, sameVolume: Boolean, fmt: String, quality: Int, parts: List<Part>) {
        val waitView = a.layoutInflater.inflate(R.layout.dialogo_attesa, null)
        val bar: LinearProgressIndicator = waitView.findViewById(R.id.barraAttesa)
        val cancelled = AtomicBoolean(false)
        val dialogBox = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.esportazione_in_corso)
            .setView(waitView)
            .setCancelable(false)
            .setNegativeButton(R.string.annulla) { _, _ -> cancelled.set(true) }
            .show()
        val ctx = a.applicationContext
        Thread {
            val outcome = try {
                Result.success(produce(ctx, recording, source, timeline, sameVolume, fmt, quality, parts, { cancelled.get() }) { p -> a.runOnUiThread { bar.setProgressCompat(p, true) } })
            } catch (e: Exception) {
                DebugLog.reportError("export", "failed", e)
                Result.failure(e)
            }
            a.runOnUiThread {
                if (dialogBox.isShowing) dialogBox.dismiss()
                if (a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { file -> if (file.isNotEmpty()) offerFiles(a, file) }
                    .onFailure { e -> Toast.makeText(a, a.getString(R.string.esportazione_non_riuscita, e.message ?: ""), Toast.LENGTH_LONG).show() }
            }
        }.start()
    }

    /** Creates the exported files (in the app cache). */
    private fun produce(
        ctx: Context,
        recording: Library.Recording,
        source: File,
        timeline: Boolean,
        sameVolume: Boolean,
        fmt: String,
        quality: Int,
        requestedParts: List<Part>,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): List<File> {
        val dir = File(ctx.cacheDir, "esportazioni")
        dir.deleteRecursively()
        dir.mkdirs()
        val (fullFile, tempFile) = Editing.fullWav(ctx, recording, source, cancelled) { progressCallback(it * 20 / 100) } ?: return emptyList()
        var wav = fullFile
        try {
            // The same volume heard in Cera: quiet recordings are raised (voice to about -14 dB, at most
            // +18 dB, with the soft limiter), like the playback does. Otherwise WhatsApp & co. play them quieter.
            if (sameVolume) {
                val gain = voiceGainDb(wav)
                if (gain > 0.5) {
                    val louder = File(dir, "volume.wav")
                    if (Effects.applyOn(Effects.Kind.AMPLIFY, wav, louder, gain.toFloat(), null, cancelled) {}) {
                        DebugLog.writeOut("export", "volume +%.1f dB, like in playback".format(java.util.Locale.ROOT, gain))
                        wav = louder
                    }
                }
            }
            val lengthMs = Wav.readIn(wav)?.durationMs ?: recording.durationMs
            val parts = requestedParts.map {
                when {
                    it.a == WHOLE -> Part(it.fromPos, lengthMs, it.titleText)
                    it.a > lengthMs -> Part(it.fromPos, lengthMs, it.titleText, it.selection)
                    else -> it
                }
            }
            // The transcript only if it matches this version's timeline.
            val segments = if (timeline && recording.segments.exists()) Speakers.readSegments(recording.segments) else emptyList()
            val wholeText = if (timeline && recording.textValue.exists()) recording.textValue.readText() else ""
            val info = recording.info()
            val kind = info.getProperty("tipo")
            val data = SimpleDateFormat("yyyy-MM-dd", Locale.ITALY).format(Date(recording.startMs))
            val results = ArrayList<File>()
            for ((i, p) in parts.withIndex()) {
                if (cancelled()) return emptyList()
                val portion = 20 + i * 80 / parts.size
                val step = 80 / parts.size
                val chunk = File(dir, "pezzo_$i.wav")
                if (!Editing.writeRanges(wav, chunk, listOf(p.fromPos..p.a), cancelled) { progressCallback(portion + it * step / 3 / 100) }) return emptyList()
                val number = when {
                    p.selection -> " - ${p.titleText}"
                    parts.size > 1 -> " - %02d".format(i + 1) + (if (p.titleText.isNotBlank()) " - ${p.titleText}" else "")
                    else -> ""
                }
                val itemName = Library.cleanName(recording.itemName + number).ifEmpty { ctx.getString(R.string.registrazione_senza_nome) }
                val dest: File = when (fmt) {
                    "wav" -> File(dir, "$itemName.wav").also { chunk.renameTo(it) }
                    else -> {
                        val choice = if (fmt == "aac") Compression.aac(quality) else Compression.opus(quality)
                        val f = File(dir, itemName + if (fmt == "aac") ".m4a" else ".ogg")
                        val fw = Wav.readIn(chunk) ?: throw java.io.IOException("audio illeggibile")
                        Compression.encode(chunk, fw, choice.mime, choice.bitrate, f, cancelled) { progressCallback(portion + step / 3 + it * step * 2 / 3 / 100) }
                            ?: return emptyList()
                        chunk.delete()
                        f
                    }
                }
                // Transcript of this part (from the timed sentences; otherwise the whole text, if it's a single part).
                val textValue = if (segments.isNotEmpty()) {
                    segments.filter { it.endMs > p.fromPos && it.startMs < p.a }.joinToString(" ") { it.textValue.trim() }
                } else if (parts.size == 1 && !p.selection) wholeText else ""
                Metadata.writeOut(
                    dest,
                    Metadata.Tag(
                        titleText = recording.itemName + number,
                        artist = ctx.getString(R.string.app_name),
                        album = recording.folder,
                        data = data,
                        genre = Modes.find(ctx, recording.info().getProperty("modalita"))?.name ?: when (kind) {
                            Library.TYPE_LECTURE -> ctx.getString(R.string.tipo_reg_lezione)
                            Library.TYPE_INTERVIEW -> ctx.getString(R.string.tipo_reg_intervista)
                            else -> ""
                        },
                        comment = textValue.take(8_000),
                    ),
                )
                results.add(dest)
            }
            progressCallback(100)
            DebugLog.writeOut("export", "${recording.itemName}: ${results.size} files $fmt")
            return results
        } finally {
            if (tempFile) fullFile.delete()
            dir.listFiles()?.filter { it.name.startsWith("pezzo_") }?.forEach { it.delete() }
        }
    }

    /** Share or save to a folder? */
    private fun offerFiles(a: Activity, file: List<File>) {
        val total = file.sumOf { it.length() }
        MaterialAlertDialogBuilder(a)
            .setTitle(a.resources.getQuantityString(R.plurals.esportati_n, file.size, file.size))
            .setMessage(a.getString(R.string.esportati_dimensione, maxOf(1, total / 1_048_576)))
            .setPositiveButton(R.string.condividi) { _, _ -> shareIt(a, file) }
            .setNeutralButton(R.string.salva_in_cartella) { _, _ ->
                pending = file
                @Suppress("DEPRECATION")
                a.startActivityForResult(Intent(Intent.ACTION_OPEN_DOCUMENT_TREE), REQUEST_FOLDER)
            }
            .setNegativeButton(R.string.chiudi, null)
            .show()
    }

    private fun shareIt(a: Activity, file: List<File>) {
        val uri = ArrayList(file.map { FileProvider.getUriForFile(a, "${a.packageName}.file", it) })
        val kind = when (file.first().extension) {
            "wav" -> "audio/wav"
            "m4a" -> "audio/mp4"
            else -> "audio/ogg"
        }
        val sendIntent = if (uri.size == 1) {
            Intent(Intent.ACTION_SEND).setType(kind).putExtra(Intent.EXTRA_STREAM, uri[0])
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).setType(kind).putParcelableArrayListExtra(Intent.EXTRA_STREAM, uri)
        }
        sendIntent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        a.startActivity(Intent.createChooser(sendIntent, a.getString(R.string.condividi_audio)))
    }

    /** Call when the user has picked the folder (onActivityResult). */
    fun saveToFolder(a: Activity, treeUri: Uri?) {
        val file = pending
        pending = emptyList()
        if (treeUri == null || file.isEmpty()) return
        Thread {
            var savedCount = 0
            try {
                val rootDir = DocumentsContract.buildDocumentUriUsingTree(treeUri, DocumentsContract.getTreeDocumentId(treeUri))
                for (f in file) {
                    val mime = when (f.extension) {
                        "wav" -> "audio/wav"
                        "m4a" -> "audio/mp4"
                        else -> "audio/ogg"
                    }
                    val newValue = DocumentsContract.createDocument(a.contentResolver, rootDir, mime, f.name) ?: continue
                    a.contentResolver.openOutputStream(newValue)?.use { o -> f.inputStream().use { it.copyTo(o) } }
                    savedCount++
                }
            } catch (e: Exception) {
                DebugLog.reportError("export", "saving to the folder failed", e)
            }
            a.runOnUiThread {
                Toast.makeText(a, a.resources.getQuantityString(R.plurals.salvati_n, savedCount, savedCount), Toast.LENGTH_LONG).show()
            }
        }.start()
    }

    /**
     * How much Cera raises this audio when playing it (Waveform.savedMb): the voice, the loudest 5% of
     * 20 ms stretches, is brought to about -14 dB, by at most 18 dB.
     */
    private fun voiceGainDb(wav: File): Double {
        val levels = ArrayList<Double>()
        WavReader(wav).use { r ->
            val frame = r.fmt.hz / 50
            val buf = FloatArray(frame)
            while (true) {
                val n = r.readIn(buf)
                if (n <= 0) break
                var s = 0.0
                for (i in 0 until n) s += buf[i] * buf[i]
                levels.add(10 * kotlin.math.log10(s / n + 1e-12))
            }
        }
        if (levels.isEmpty()) return 0.0
        levels.sort()
        val voiceDb = levels[((levels.size - 1) * 0.95).toInt()].coerceAtLeast(-80.0)
        return (-14 - voiceDb).coerceIn(0.0, 18.0)
    }
}
