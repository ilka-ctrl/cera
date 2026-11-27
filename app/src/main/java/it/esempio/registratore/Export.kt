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

    private class Part(val fromPos: Long, val a: Long, val titleText: String)

    fun ask(a: Activity, recording: Library.Recording) {
        val viewOf = a.layoutInflater.inflate(R.layout.dialogo_esporta, null)
        val fmt: MaterialButtonToggleGroup = viewOf.findViewById(R.id.gruppoFormato)
        val quality: MaterialButtonToggleGroup = viewOf.findViewById(R.id.sceltaQualitaEsporta)
        val qualityRow: View = viewOf.findViewById(R.id.rigaQualita)
        val txtFormat: TextView = viewOf.findViewById(R.id.txtFormato)
        val swParts: MaterialSwitch = viewOf.findViewById(R.id.swParti)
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
        val parts = partsFromNotes(recording, notes)
        swParts.isEnabled = parts.size > 1
        txtParts.text = if (parts.size > 1) a.getString(R.string.esporta_parti_n, parts.size) else a.getString(R.string.esporta_parti_nessuna)

        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.esporta)
            .setView(viewOf)
            .setPositiveButton(R.string.esporta) { _, _ ->
                val f = when (fmt.checkedButtonId) {
                    R.id.btnM4a -> "aac"
                    R.id.btnWav -> "wav"
                    else -> "opus"
                }
                val qualityIndex = listOf(R.id.btnQualita0, R.id.btnQualita1, R.id.btnQualita2).indexOf(quality.checkedButtonId).coerceAtLeast(0)
                prefs.edit().putString("esporta_formato", f).apply()
                execute(a, recording, f, qualityIndex, if (swParts.isChecked && parts.size > 1) parts else listOf(Part(0, recording.durationMs, "")))
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** One part per note: from the note to the next one (and from the start to the first, if there is audio before it). */
    private fun partsFromNotes(recording: Library.Recording, notes: List<Notes.Note>): List<Part> {
        val durationValue = recording.durationMs
        val points = notes.filter { it.ms in 1_000 until durationValue - 1_000 }.sortedBy { it.ms }.distinctBy { it.ms / 1000 }
        if (points.isEmpty()) return listOf(Part(0, durationValue, ""))
        val parts = ArrayList<Part>()
        if (points.first().ms >= 1_000) parts.add(Part(0, points.first().ms, "Inizio"))
        for ((i, n) in points.withIndex()) {
            val endPos = points.getOrNull(i + 1)?.ms ?: durationValue
            parts.add(Part(n.ms, endPos, n.textValue.lineSequence().firstOrNull().orEmpty().take(60)))
        }
        return parts
    }

    private fun execute(a: Activity, recording: Library.Recording, fmt: String, quality: Int, parts: List<Part>) {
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
                Result.success(produce(ctx, recording, fmt, quality, parts, { cancelled.get() }) { p -> a.runOnUiThread { bar.setProgressCompat(p, true) } })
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
        fmt: String,
        quality: Int,
        parts: List<Part>,
        cancelled: () -> Boolean,
        progressCallback: (Int) -> Unit,
    ): List<File> {
        val dir = File(ctx.cacheDir, "esportazioni")
        dir.deleteRecursively()
        dir.mkdirs()
        val (wav, tempFile) = Editing.fullWav(ctx, recording, cancelled) { progressCallback(it * 20 / 100) } ?: return emptyList()
        try {
            val segments = if (recording.segments.exists()) Speakers.readSegments(recording.segments) else emptyList()
            val wholeText = if (recording.textValue.exists()) recording.textValue.readText() else ""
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
                val number = if (parts.size > 1) " - %02d".format(i + 1) + (if (p.titleText.isNotBlank()) " - ${p.titleText}" else "") else ""
                val itemName = Library.cleanName(recording.itemName + number).ifEmpty { "Registrazione" }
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
                } else if (parts.size == 1) wholeText else ""
                Metadata.writeOut(
                    dest,
                    Metadata.Tag(
                        titleText = recording.itemName + number,
                        artist = ctx.getString(R.string.app_name),
                        album = recording.folder,
                        data = data,
                        genre = when (kind) {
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
            if (tempFile) wav.delete()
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
}
