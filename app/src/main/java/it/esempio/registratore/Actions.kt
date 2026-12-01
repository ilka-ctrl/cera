package it.esempio.registratore

import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.app.Activity
import android.content.Intent
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.io.File

/** Actions on a recording, used both by the list (long press) and by the detail screen. */
object Actions {

    fun shareText(a: Activity, recording: Library.Recording) {
        val file = if (recording.speakers.exists()) recording.speakers else recording.textValue
        val transcription = if (file.exists()) Speakers.localizeText(a, file.readText()) else ""
        val notes = Notes.fullText(recording.base)
        if (transcription.isBlank() && notes.isEmpty()) {
            Toast.makeText(a, R.string.niente_testo, Toast.LENGTH_SHORT).show()
            return
        }
        val textValue = when {
            notes.isEmpty() -> transcription
            transcription.isBlank() -> a.getString(R.string.note) + ":\n" + notes
            else -> transcription + "\n\n" + a.getString(R.string.note) + ":\n" + notes
        }
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, recording.itemName)
            .putExtra(Intent.EXTRA_TEXT, textValue)
        a.startActivity(Intent.createChooser(sendIntent, a.getString(R.string.condividi_testo)))
    }

    fun shareAudio(a: Activity, recording: Library.Recording, file: File = recording.current) {
        val f = file.takeIf { it.exists() } ?: recording.current
        if (!f.exists()) {
            Toast.makeText(a, R.string.audio_mancante, Toast.LENGTH_SHORT).show()
            return
        }
        val uri = FileProvider.getUriForFile(a, "${a.packageName}.file", f)
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType(recording.mimeTypeOf(f))
            .putExtra(Intent.EXTRA_STREAM, uri)
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        a.startActivity(Intent.createChooser(sendIntent, a.getString(R.string.condividi_audio)))
    }

    /**
     * Renaming or moving is always allowed, even while recording or with jobs in the queue;
     * just not while a processing job is using those very files.
     */
    private fun locked(a: Activity, recording: Library.Recording, service: RecorderService?): Boolean {
        if (service?.isBusy(recording.base) != true) return false
        Toast.makeText(a, R.string.in_elaborazione_aspetta, Toast.LENGTH_LONG).show()
        return true
    }

    /** @param onDone receives the recording with its new name */
    fun askRename(a: Activity, recording: Library.Recording, service: RecorderService?, onDone: (Library.Recording) -> Unit) {
        if (locked(a, recording, service)) return
        val inputField = EditText(a).apply {
            setText(recording.itemName)
            setSelectAllOnFocus(true)
            setSingleLine(true)
        }
        val container = FrameLayout(a).apply {
            val m = (20 * a.resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0)
            addView(inputField)
        }
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.modifica_titolo)
            .setView(container)
            .setPositiveButton(R.string.salva) { _, _ ->
                // Checked again: a processing job might have started in the meantime.
                if (locked(a, recording, service)) return@setPositiveButton
                val newOne = recording.rename(inputField.text?.toString().orEmpty())
                if (newOne == null) {
                    Toast.makeText(a, R.string.nome_non_valido, Toast.LENGTH_LONG).show()
                } else {
                    if (newOne.base != recording.base) service?.pathChanged(recording.base, newOne.base)
                    onDone(newOne)
                }
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
        inputField.requestFocus()
    }

    fun askDelete(a: Activity, recording: Library.Recording, busy: Boolean, onDone: () -> Unit) {
        if (busy) {
            Toast.makeText(a, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(a)
            .setTitle(a.getString(R.string.elimina_titolo, recording.itemName))
            .setMessage(R.string.elimina_spiegazione)
            .setPositiveButton(R.string.elimina) { _, _ ->
                Library.moveToTrash(a, recording)
                onDone()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /**
     * Moves to another folder. The folder name at the end of the title changes accordingly.
     * @param onDone receives the moved recording
     */
    fun askMove(a: Activity, recording: Library.Recording, service: RecorderService?, onDone: (Library.Recording) -> Unit) {
        if (locked(a, recording, service)) return
        fun execute(folder: String) {
            if (locked(a, recording, service)) return
            val movedOne = Library.move(a, recording, folder)
            if (movedOne == null) {
                Toast.makeText(a, R.string.spostamento_non_riuscito, Toast.LENGTH_LONG).show()
                return
            }
            val location = if (folder.isEmpty()) a.getString(R.string.nessuna_cartella) else Folders.tagLabel(a, folder)
            Toast.makeText(a, a.getString(R.string.spostata_in, location, movedOne.itemName), Toast.LENGTH_LONG).show()
            if (movedOne.base != recording.base) service?.pathChanged(recording.base, movedOne.base)
            onDone(movedOne)
        }

        val menuItems = ArrayList<Sheet.Item>()
        for (c in Library.folders(a)) {
            val currentOne = c == recording.folder
            menuItems.add(
                Sheet.Item(
                    R.drawable.ic_cartella, c,
                    if (currentOne) a.getString(R.string.cartella_attuale) else null,
                    enabledFlag = !currentOne,
                    emoji = Folders.emoji(a, c),
                ) { execute(c) }
            )
        }
        menuItems.add(
            Sheet.Item(
                R.drawable.ic_chiudi, a.getString(R.string.nessuna_cartella),
                if (recording.folder.isEmpty()) a.getString(R.string.cartella_attuale) else a.getString(R.string.nessuna_cartella_desc),
                enabledFlag = recording.folder.isNotEmpty(),
            ) { execute("") }
        )
        menuItems.add(
            Sheet.Item(R.drawable.ic_aggiungi, a.getString(R.string.nuova_cartella)) {
                askName(a, R.string.nuova_cartella, "", R.string.crea) { itemName ->
                    val n = Library.cleanName(itemName)
                    if (n.isEmpty() || n.startsWith(".")) {
                        Toast.makeText(a, R.string.nome_non_valido, Toast.LENGTH_LONG).show()
                        return@askName
                    }
                    // If it already exists (even with different capitalization) that one is used.
                    execute(Library.folders(a).firstOrNull { it.equals(n, ignoreCase = true) } ?: n)
                }
            }
        )
        Sheet.reveal(a, a.getString(R.string.sposta_in), a.getString(R.string.sposta_sottotitolo, recording.itemName), menuItems)
    }

    /**
     * Renames a folder. Allowed even while recording (the ongoing recording follows the folder);
     * not while a processing job is using files in that folder.
     */
    fun askRenameFolder(a: Activity, oldValue: String, service: RecorderService?, onDone: (String) -> Unit) {
        fun locked(): Boolean {
            if (service?.folderBusy(File(Library.rootDir(a), oldValue)) != true) return false
            Toast.makeText(a, R.string.cartella_in_elaborazione, Toast.LENGTH_LONG).show()
            return true
        }
        if (locked()) return
        askName(a, R.string.rinomina_cartella, oldValue, R.string.salva, a.getString(R.string.rinomina_cartella_spiegazione, oldValue)) { textValue ->
            if (locked()) return@askName
            val newValue = Folders.rename(a, oldValue, textValue) { v, n -> service?.pathChanged(v, n) }
            if (newValue == null) {
                Toast.makeText(a, R.string.nome_cartella_non_valido, Toast.LENGTH_LONG).show()
            } else {
                service?.renamedFolder(oldValue, newValue)
                onDone(newValue)
            }
        }
    }

    /** Removes all speaker labels (Lecturer, Contribution, ...). */
    fun askRemoveSpeakers(a: Activity, recording: Library.Recording, busy: Boolean, onDone: () -> Unit) {
        if (busy) {
            Toast.makeText(a, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.togli_interlocutori)
            .setMessage(R.string.togli_interlocutori_spiegazione)
            .setPositiveButton(R.string.togli) { _, _ ->
                recording.removeSpeakers()
                DebugLog.writeOut("speakers", "removed from «${recording.itemName}»")
                onDone()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** A dialog with a text field. */
    fun askName(a: Activity, titleText: Int, initial: String, onConfirm: Int, statusMessage: String? = null, onDone: (String) -> Unit) {
        val inputField = EditText(a).apply {
            setText(initial)
            setSelectAllOnFocus(true)
            setSingleLine(true)
        }
        val container = FrameLayout(a).apply {
            val m = (20 * a.resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0)
            addView(inputField)
        }
        val dialogBox = MaterialAlertDialogBuilder(a)
            .setTitle(titleText)
            .setView(container)
        if (statusMessage != null) dialogBox.setMessage(statusMessage)
        dialogBox
            .setPositiveButton(onConfirm) { _, _ -> onDone(inputField.text?.toString().orEmpty()) }
            .setNegativeButton(R.string.annulla, null)
            .show()
        inputField.requestFocus()
    }

    /**
     * The bottom sheet with the actions (long press on a recording).
     * @param onChanged called after a change (favorite, name, deletion)
     */
    fun showSheet(a: Activity, recording: Library.Recording, service: RecorderService?, onChanged: () -> Unit) {
        val busy = service?.busy(recording.base) == true
        val locked = service?.isBusy(recording.base) == true
        val menuItems = listOf(
            Sheet.Item(
                if (recording.favorite) R.drawable.ic_stella_piena else R.drawable.ic_stella,
                a.getString(if (recording.favorite) R.string.togli_preferiti else R.string.aggiungi_preferiti),
            ) {
                recording.setFavorite(!recording.favorite)
                onChanged()
            },
            // Same as Export in the recording screen: format, quality, version, volume, parts.
            Sheet.Item(R.drawable.ic_esporta, a.getString(R.string.esporta), enabledFlag = recording.audio.exists()) {
                Export.ask(a, recording)
            },
            Sheet.Item(R.drawable.ic_testo, a.getString(R.string.condividi_testo), enabledFlag = recording.hasTranscript()) {
                shareText(a, recording)
            },
            Sheet.Item(R.drawable.ic_note, a.getString(R.string.aggiungi_nota)) {
                Notes.ask(a, { recording.base }, -1, null) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_modifica, a.getString(R.string.modifica_titolo), enabledFlag = !locked) {
                askRename(a, recording, service) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_cartella, a.getString(R.string.sposta_in), enabledFlag = !locked) {
                askMove(a, recording, service) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_persone, a.getString(R.string.togli_interlocutori), enabledFlag = !busy && recording.hasSpeakers) {
                askRemoveSpeakers(a, recording, busy) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_tipo, a.getString(R.string.cambia_tipo), enabledFlag = !busy && recording.audio.exists()) {
                askType(a, recording, service) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_duplica, a.getString(R.string.duplica), enabledFlag = !locked) {
                duplicate(a, recording) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_unisci, a.getString(R.string.unisci), enabledFlag = !busy && recording.audio.exists()) {
                askMerge(a, recording, service) { onChanged() }
            },
            Sheet.Item(R.drawable.ic_elimina, a.getString(R.string.elimina), dangerous = true, enabledFlag = !busy) {
                askDelete(a, recording, busy) { onChanged() }
            },
        )
        Sheet.reveal(a, recording.itemName, null, menuItems)
    }

    // ------------------------------------------------------------------
    // Duplicating and audio versions
    // ------------------------------------------------------------------

    /** Makes a copy of the recording (with a progress wait, since the audio can be large). */
    fun duplicate(a: Activity, recording: Library.Recording, onDone: (Library.Recording) -> Unit) {
        val viewOf = a.layoutInflater.inflate(R.layout.dialogo_attesa, null)
        viewOf.findViewById<View>(R.id.barraAttesa).visibility = View.GONE
        val dialogBox = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.duplicazione_in_corso)
            .setView(viewOf)
            .setCancelable(false)
            .show()
        val ctx = a.applicationContext
        Thread {
            val outcome = try {
                Result.success(Library.duplicate(ctx, recording))
            } catch (e: Exception) {
                DebugLog.reportError("duplicate", "failed", e)
                Result.failure(e)
            }
            a.runOnUiThread {
                if (dialogBox.isShowing) dialogBox.dismiss()
                if (a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { copyFile ->
                    Toast.makeText(a, a.getString(R.string.duplicata, copyFile.itemName), Toast.LENGTH_LONG).show()
                    onDone(copyFile)
                }.onFailure { e ->
                    Toast.makeText(a, a.getString(R.string.errore_generico, e.message ?: e.toString()), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    fun versionLabel(a: Activity, t: Versions.Kind): String = a.getString(
        when (t) {
            Versions.Kind.ORIGINAL -> R.string.audio_originale
            Versions.Kind.EDITED -> R.string.audio_modificata
            Versions.Kind.DENOISED -> R.string.audio_pulito
        }
    )

    /** The audio versions and how much space they take: the ones not needed can be deleted. */
    fun showVersions(a: Activity, recording: Library.Recording, busy: Boolean, onChanged: () -> Unit) {
        val kinds = Versions.availableVersions(recording)
        val menuItems = kinds.map { t ->
            val f = Versions.file(recording, t)
            val mb = (f?.length() ?: 0) / 1_048_576.0
            val detailText = a.getString(R.string.versione_dimensione, if (mb < 10) "%.1f".format(mb) else "%.0f".format(mb)) +
                if (t == Versions.Kind.DENOISED) " · " + a.getString(if (recording.denoisedFromEdited) R.string.pulita_da_modificata else R.string.pulita_da_originale) else ""
            Sheet.Item(
                R.drawable.ic_elimina,
                a.getString(R.string.elimina_versione, versionLabel(a, t)),
                detailText,
                dangerous = true,
                enabledFlag = !busy && Versions.deletable(recording, t),
            ) { askDeleteVersion(a, recording, t, onChanged) }
        }
        val explanation = if (recording.editedFile == null) a.getString(R.string.versioni_solo_originale) else a.getString(R.string.versioni_spiegazione)
        Sheet.reveal(a, a.getString(R.string.versioni_audio), explanation, menuItems)
    }

    private fun askDeleteVersion(a: Activity, recording: Library.Recording, t: Versions.Kind, onChanged: () -> Unit) {
        val statusMessage = buildString {
            append(
                a.getString(
                    when (t) {
                        Versions.Kind.ORIGINAL -> R.string.elimina_originale_spiegazione
                        Versions.Kind.EDITED -> R.string.elimina_modificata_spiegazione
                        Versions.Kind.DENOISED -> R.string.elimina_pulita_spiegazione
                    }
                )
            )
            if (Versions.alsoDeletesDenoised(recording, t)) append("\n\n").append(a.getString(R.string.elimina_anche_pulita))
        }
        MaterialAlertDialogBuilder(a)
            .setTitle(a.getString(R.string.elimina_versione, versionLabel(a, t)))
            .setMessage(statusMessage)
            .setPositiveButton(R.string.elimina) { _, _ ->
                Thread {
                    val reportError = try {
                        Versions.deleteIt(recording, t)
                        null
                    } catch (e: Exception) {
                        DebugLog.reportError("versions", "deletion failed", e)
                        e
                    }
                    a.runOnUiThread {
                        if (a.isDestroyed) return@runOnUiThread
                        if (reportError != null) {
                            Toast.makeText(a, a.getString(R.string.errore_generico, reportError.message ?: reportError.toString()), Toast.LENGTH_LONG).show()
                        } else {
                            Toast.makeText(a, a.getString(R.string.versione_eliminata, versionLabel(a, t)), Toast.LENGTH_SHORT).show()
                        }
                        onChanged()
                    }
                }.start()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    // ------------------------------------------------------------------
    // Merging two recordings
    // ------------------------------------------------------------------

    /**
     * Picks which recording to merge this one with, asks for confirmation and merges them in time order.
     * @param onDone receives the merged recording (it takes the name of the earlier one)
     */
    fun askMerge(a: Activity, recording: Library.Recording, service: RecorderService?, onDone: (Library.Recording) -> Unit) {
        if (service?.busy(recording.base) == true) {
            Toast.makeText(a, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        // First the ones in the same folder, then the others; within each, the closest in time.
        val startPos = recording.startMs
        val candidate = Library.listAll(a, null)
            .filter { it.base != recording.base && it.audio.exists() && service?.busy(it.base) != true }
            .sortedBy { kotlin.math.abs(it.startMs - startPos) }
        if (candidate.isEmpty()) {
            Toast.makeText(a, R.string.unisci_nessuna, Toast.LENGTH_LONG).show()
            return
        }
        val same = candidate.filter { it.folder == recording.folder }
        val others = candidate.filter { it.folder != recording.folder }.take(30)

        val sheet = com.google.android.material.bottomsheet.BottomSheetDialog(a)
        val viewOf = a.layoutInflater.inflate(R.layout.foglio_azioni, null)
        viewOf.findViewById<TextView>(R.id.txtTitoloFoglio).text = a.getString(R.string.unisci_con_titolo, recording.itemName)
        viewOf.findViewById<TextView>(R.id.txtSottotitoloFoglio).text = a.getString(R.string.unisci_con_spiegazione)
        val itemsList: LinearLayout = viewOf.findViewById(R.id.listaVoci)

        fun section(titleText: String, manifestProps: List<Library.Recording>) {
            if (manifestProps.isEmpty()) return
            itemsList.addView(TextView(a).apply {
                text = titleText
                setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
                setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
                val d = a.resources.displayMetrics.density
                setPadding((12 * d).toInt(), (16 * d).toInt(), 0, (8 * d).toInt())
            })
            manifestProps.forEachIndexed { i, c ->
                val row = a.layoutInflater.inflate(R.layout.riga_unisci, itemsList, false)
                Motion.pressable(row)
                Groups.bgColor(row, i, manifestProps.size)
                row.findViewById<TextView>(R.id.titoloUnisci).text = c.itemName
                row.findViewById<TextView>(R.id.dettagliUnisci).text = listOfNotNull(
                    mergeDateTime(c.startMs),
                    Library.shortDuration(c.durationMs),
                    c.folder.takeIf { it.isNotEmpty() && it != recording.folder }?.let { Folders.tagLabel(a, it) },
                ).joinToString(" · ")
                // Same icon as the main list: the recording type.
                row.findViewById<android.widget.ImageView>(R.id.iconaUnisci).setImageResource(Setup.iconOf(a, c))
                row.findViewById<TextView>(R.id.ordineUnisci).text =
                    a.getString(if (c.startMs < startPos) R.string.unisci_prima else R.string.unisci_dopo)
                row.setOnClickListener {
                    sheet.dismiss()
                    confirmMerge(a, recording, c, service, onDone)
                }
                itemsList.addView(row)
            }
        }
        section(a.getString(R.string.unisci_stessa_cartella), same)
        section(a.getString(if (same.isEmpty()) R.string.unisci_tutte else R.string.unisci_altre), others)

        sheet.setContentView(viewOf)
        sheet.behavior.state = com.google.android.material.bottomsheet.BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        sheet.show()
    }

    private fun mergeDateTime(ms: Long): String =
        java.text.SimpleDateFormat("d MMM · HH:mm", java.util.Locale.getDefault()).format(java.util.Date(ms))

    private fun confirmMerge(
        a: Activity,
        x: Library.Recording,
        y: Library.Recording,
        service: RecorderService?,
        onDone: (Library.Recording) -> Unit,
    ) {
        val (firstRec, secondRec) = if (x.startMs <= y.startMs) x to y else y to x
        val viewOf = a.layoutInflater.inflate(R.layout.dialogo_unisci, null)
        fun part(id: Int, number: String, itemName: String, details: String, resultValue: Boolean = false) {
            val v = viewOf.findViewById<View>(id)
            v.findViewById<TextView>(R.id.numeroParte).apply {
                text = number
                if (resultValue) {
                    backgroundTintList = android.content.res.ColorStateList.valueOf(
                        MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
                    setTextColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorOnPrimary))
                }
            }
            v.findViewById<TextView>(R.id.nomeParte).text = itemName
            v.findViewById<TextView>(R.id.dettagliParte).text = details
        }
        part(R.id.parte1, "1", firstRec.itemName, mergeDateTime(firstRec.startMs) + " · " + Library.shortDuration(firstRec.durationMs))
        part(R.id.parte2, "2", secondRec.itemName, mergeDateTime(secondRec.startMs) + " · " + Library.shortDuration(secondRec.durationMs))
        part(R.id.risultato, "✓", firstRec.itemName, a.getString(R.string.unisci_risultato, Library.shortDuration(firstRec.durationMs + secondRec.durationMs)), resultValue = true)
        viewOf.findViewById<TextView>(R.id.txtCestinoUnisci).text = a.getString(R.string.unisci_cestino, secondRec.itemName)
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.unisci_titolo)
            .setView(viewOf)
            .setPositiveButton(R.string.unisci_conferma) { _, _ -> execute(a, firstRec, secondRec, service, onDone) }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun execute(
        a: Activity,
        firstRec: Library.Recording,
        secondRec: Library.Recording,
        service: RecorderService?,
        onDone: (Library.Recording) -> Unit,
    ) {
        // Checked again: a job might have started in the meantime.
        if (service?.busy(firstRec.base) == true || service?.busy(secondRec.base) == true) {
            Toast.makeText(a, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        val waitView = a.layoutInflater.inflate(R.layout.dialogo_attesa, null)
        val bar: com.google.android.material.progressindicator.LinearProgressIndicator = waitView.findViewById(R.id.barraAttesa)
        val container = waitView
        val cancelled = java.util.concurrent.atomic.AtomicBoolean(false)
        val dialogBox = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.unione_in_corso)
            .setView(container)
            .setCancelable(false)
            .setNegativeButton(R.string.annulla) { _, _ -> cancelled.set(true) }
            .show()
        Thread {
            val outcome = try {
                Result.success(Merge.merge(a.applicationContext, firstRec, secondRec, { cancelled.get() }) { p ->
                    a.runOnUiThread { bar.setProgressCompat(p, true) }
                })
            } catch (e: Exception) {
                DebugLog.reportError("merge", "failed", e)
                Result.failure(e)
            }
            a.runOnUiThread {
                if (dialogBox.isShowing) dialogBox.dismiss()
                if (a.isDestroyed) return@runOnUiThread
                outcome.onSuccess { merged ->
                    if (merged != null) {
                        Toast.makeText(a, R.string.unione_fatta, Toast.LENGTH_SHORT).show()
                        onDone(merged)
                    }
                }.onFailure { e ->
                    Toast.makeText(a, a.getString(R.string.unione_non_riuscita, e.message ?: e.toString()), Toast.LENGTH_LONG).show()
                }
            }
        }.start()
    }

    // ------------------------------------------------------------------
    // Recording type
    // ------------------------------------------------------------------

    /**
     * Interview: how many people are speaking. "No distinction" = speakers are not detected.
     * @param choice receives [RecorderService.PEOPLE_NONE], 0 (automatic) or the number of people
     */
    fun askPeople(a: Activity, choice: (Int) -> Unit) {
        val prefs = a.getSharedPreferences(RecorderService.PREFS, android.content.Context.MODE_PRIVATE)
        val viewOf = a.layoutInflater.inflate(R.layout.dialogo_persone, null)
        val tabs = listOf<MaterialCardView>(
            viewOf.findViewById(R.id.sceltaNessuna), viewOf.findViewById(R.id.sceltaAutomatico), viewOf.findViewById(R.id.sceltaNumero),
        )
        val payload = listOf(
            Triple(R.drawable.ic_testo, R.string.persone_nessuna, R.string.persone_nessuna_desc),
            Triple(R.drawable.ic_auto, R.string.persone_automatico, R.string.persone_automatico_desc),
            Triple(R.drawable.ic_persone, R.string.persone_numero, R.string.persone_numero_desc),
        )
        val numberRow: View = viewOf.findViewById(R.id.rigaNumero)
        val txtNumber: TextView = viewOf.findViewById(R.id.txtNumero)
        // The last choice made (first time: "Detect automatically").
        val lastItem = prefs.getInt("ultime_persone", 0)
        var number = if (lastItem >= 2) lastItem else 2
        var chosen = when {
            lastItem == RecorderService.PEOPLE_NONE -> 0
            lastItem >= 2 -> 2
            else -> 1
        }
        val primaryColor = MaterialColors.getColor(viewOf, androidx.appcompat.R.attr.colorPrimary)
        val container = MaterialColors.getColor(viewOf, com.google.android.material.R.attr.colorSecondaryContainer)
        val border = MaterialColors.getColor(viewOf, com.google.android.material.R.attr.colorOutlineVariant)
        val surface = MaterialColors.getColor(viewOf, com.google.android.material.R.attr.colorSurfaceContainerHigh)
        fun refresh() {
            tabs.forEachIndexed { i, c ->
                val yes = i == chosen
                c.strokeColor = if (yes) primaryColor else border
                c.strokeWidth = ((if (yes) 2 else 1) * a.resources.displayMetrics.density).toInt()
                c.setCardBackgroundColor(if (yes) container else surface)
                c.findViewById<View>(R.id.spuntaScelta).let { Motion.reveal(it, yes) }
            }
            Motion.reveal(numberRow, chosen == 2)
            txtNumber.text = number.toString()
        }
        tabs.forEachIndexed { i, c ->
            val (iconView, titleText, desc) = payload[i]
            c.findViewById<android.widget.ImageView>(R.id.iconaScelta).setImageResource(iconView)
            c.findViewById<TextView>(R.id.titoloScelta).setText(titleText)
            c.findViewById<TextView>(R.id.descScelta).setText(desc)
            c.findViewById<View>(R.id.spuntaScelta).visibility = if (i == chosen) View.VISIBLE else View.GONE
            Motion.pressable(c)
            c.setOnClickListener {
                chosen = i
                refresh()
            }
        }
        numberRow.visibility = if (chosen == 2) View.VISIBLE else View.GONE
        viewOf.findViewById<View>(R.id.btnMeno).setOnClickListener {
            if (number > 2) number--
            txtNumber.text = number.toString()
            txtNumber.animate().scaleX(1.15f).scaleY(1.15f).setDuration(80).withEndAction {
                txtNumber.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            }.start()
        }
        viewOf.findViewById<View>(R.id.btnPiu).setOnClickListener {
            if (number < 8) number++
            txtNumber.text = number.toString()
            txtNumber.animate().scaleX(1.15f).scaleY(1.15f).setDuration(80).withEndAction {
                txtNumber.animate().scaleX(1f).scaleY(1f).setDuration(200).start()
            }.start()
        }
        Motion.applyTo(viewOf)
        refresh()
        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.quante_persone)
            .setView(viewOf)
            .setPositiveButton(R.string.continua) { _, _ ->
                val valueNum = when (chosen) {
                    0 -> RecorderService.PEOPLE_NONE
                    1 -> 0
                    else -> number
                }
                prefs.edit().putInt("ultime_persone", valueNum).apply()
                choice(valueNum)
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** Changes the type (lecture, other, interview) of a finished recording: audio and speakers adapt. */
    fun askType(a: Activity, recording: Library.Recording, service: RecorderService?, onDone: () -> Unit) {
        if (service?.busy(recording.base) == true) {
            Toast.makeText(a, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        // The current one: the user mode if it has one, otherwise the built-in type.
        val currentOne = recording.info().getProperty("modalita")?.takeIf { Modes.find(a, it) != null }
            ?: recording.kind ?: Library.TYPE_OTHER
        fun voice(kind: String, iconView: Int, titleText: Int, desc: Int, begin: () -> Unit) = Sheet.Item(
            iconView, a.getString(titleText),
            if (kind == currentOne) a.getString(R.string.tipo_attuale) else a.getString(desc),
            enabledFlag = kind != currentOne || kind == Library.TYPE_INTERVIEW,
        ) { begin() }
        fun send(kind: String, people: Int = RecorderService.PEOPLE_NONE) {
            a.startService(
                android.content.Intent(a, RecorderService::class.java)
                    .setAction(RecorderService.ACTION_CHANGE_TYPE)
                    .putExtra(RecorderService.EXTRA_BASE, recording.base)
                    .putExtra(RecorderService.EXTRA_TYPE, kind)
                    .putExtra(RecorderService.EXTRA_PEOPLE, people)
            )
            Toast.makeText(a, R.string.tipo_cambiato, Toast.LENGTH_SHORT).show()
            onDone()
        }
        Sheet.reveal(
            a, a.getString(R.string.cambia_tipo), a.getString(R.string.cambia_tipo_spiegazione),
            listOf(
                voice(Library.TYPE_LECTURE, R.drawable.ic_lezione, R.string.tipo_reg_lezione, R.string.cambia_in_lezione) {
                    send(Library.TYPE_LECTURE)
                },
                voice(Library.TYPE_OTHER, R.drawable.ic_mic, R.string.tipo_reg_altro, R.string.cambia_in_altro) {
                    send(Library.TYPE_OTHER)
                },
                voice(Library.TYPE_INTERVIEW, R.drawable.ic_persone, R.string.tipo_reg_intervista, R.string.cambia_in_intervista) {
                    askPeople(a) { send(Library.TYPE_INTERVIEW, it) }
                },
            ) + Modes.all(a).map { m ->
                // The modes created by the user (Settings › Recording).
                Sheet.Item(
                    Modes.iconRes(m.icon), m.name,
                    if (m.id == currentOne) a.getString(R.string.tipo_attuale) else Modes.describe(a, m),
                    enabledFlag = m.id != currentOne || m.speakers == Modes.SPEAKERS_INTERVIEW,
                ) {
                    if (m.speakers == Modes.SPEAKERS_INTERVIEW) askPeople(a) { send(m.id, it) } else send(m.id)
                }
            },
        )
    }
}
