package it.esempio.registratore

import android.app.Activity
import android.text.InputType
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout
import java.io.File
import java.io.IOException

/**
 * A recording's notes, in the "<name>.note.tsv" file: one note per line, "milliseconds<TAB>text".
 * The milliseconds tell at which point of the recording it was written (-1 = no precise point).
 *
 * The service never touches this file: notes can be added, edited and removed at
 * any time, even while recording or while the recording is being processed.
 */
object Notes {

    class Note(val ms: Long, val textValue: String)

    fun file(base: String) = File("$base.note.tsv")

    fun readIn(base: String): List<Note> = readFile(file(base))

    fun readFile(f: File): List<Note> {
        if (!f.exists()) return emptyList()
        return try {
            f.readLines().mapNotNull { row ->
                if (row.isBlank()) return@mapNotNull null
                val tab = row.indexOf('\t')
                val ms = if (tab > 0) row.substring(0, tab).toLongOrNull() ?: -1 else -1
                val textValue = decodeAudio(if (tab > 0) row.substring(tab + 1) else row)
                if (textValue.isBlank()) null else Note(ms, textValue)
            }
        } catch (e: IOException) {
            DebugLog.reportError("notes", "reading failed", e)
            emptyList()
        }
    }

    /** Saves the notes in time order; with no notes the file is removed. */
    fun writeOut(base: String, notes: List<Note>) {
        val f = file(base)
        try {
            if (notes.isEmpty()) {
                f.delete()
                return
            }
            val sortedList = notes.sortedWith(compareBy({ it.ms < 0 }, { it.ms }))
            f.writeText(sortedList.joinToString("\n") { "${it.ms}\t${encode(it.textValue.trim())}" } + "\n")
        } catch (e: IOException) {
            DebugLog.reportError("notes", "saving failed", e)
        }
    }

    fun addItem(base: String, note: Note) = writeOut(base, readIn(base) + note)

    fun replaceWith(base: String, old: Note, newOne: Note) =
        writeOut(base, readIn(base).map { if (equalOnes(it, old)) newOne else it })

    fun removeIt(base: String, note: Note) {
        val allOf = readIn(base).toMutableList()
        val i = allOf.indexOfFirst { equalOnes(it, note) }
        if (i >= 0) allOf.removeAt(i)
        writeOut(base, allOf)
    }

    /** All notes in a single text (for search and for sharing). */
    fun fullText(base: String): String = fullTextFile(file(base))

    fun fullTextFile(f: File): String = readFile(f).joinToString("\n") { n ->
        if (n.ms >= 0) "[${Library.formatDuration(n.ms)}] ${n.textValue}" else n.textValue
    }

    private fun equalOnes(a: Note, b: Note) = a.ms == b.ms && a.textValue == b.textValue

    private fun encode(t: String) = t.replace("\\", "\\\\").replace("\t", "\\t").replace("\n", "\\n").replace("\r", "")
    private fun decodeAudio(t: String): String {
        val sb = StringBuilder(t.length)
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '\\' && i + 1 < t.length) {
                when (t[i + 1]) {
                    'n' -> sb.append('\n')
                    't' -> sb.append('\t')
                    '\\' -> sb.append('\\')
                    else -> sb.append(t[i + 1])
                }
                i += 2
            } else {
                sb.append(c)
                i++
            }
        }
        return sb.toString()
    }

    // ------------------------------------------------------------------
    // Screens
    // ------------------------------------------------------------------

    /**
     * Dialog to write or edit a note.
     * @param ms point in the recording (-1 = none), shown below the title
     * @param existing the note to edit, or null for a new one
     * @param onChanged called after saving or deleting
     */
    fun ask(a: Activity, base: () -> String, ms: Long, existing: Note?, onChanged: () -> Unit) {
        val viewOf = LayoutInflater.from(a).inflate(R.layout.dialogo_nota, null)
        val box: TextInputLayout = viewOf.findViewById(R.id.boxNota)
        val inputField: TextInputEditText = viewOf.findViewById(R.id.campoNota)
        inputField.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE or InputType.TYPE_TEXT_FLAG_CAP_SENTENCES
        inputField.setText(existing?.textValue.orEmpty())
        inputField.setSelection(inputField.text?.length ?: 0)
        if (ms >= 0) box.helperText = a.getString(R.string.nota_al_minuto, Library.formatDuration(ms))

        val dialogBox = MaterialAlertDialogBuilder(a)
            .setTitle(if (existing == null) R.string.nuova_nota else R.string.modifica_nota)
            .setView(viewOf)
            .setPositiveButton(R.string.salva) { _, _ ->
                val textValue = inputField.text?.toString()?.trim().orEmpty()
                val b = base()       // read now: the recording might have been renamed in the meantime
                when {
                    textValue.isEmpty() && existing != null -> removeIt(b, existing)
                    textValue.isEmpty() -> return@setPositiveButton
                    existing == null -> addItem(b, Note(ms, textValue))
                    else -> replaceWith(b, existing, Note(existing.ms, textValue))
                }
                onChanged()
            }
            .setNegativeButton(R.string.annulla, null)
        if (existing != null) {
            dialogBox.setNeutralButton(R.string.elimina) { _, _ ->
                removeIt(base(), existing)
                onChanged()
            }
        }
        dialogBox.show()
        inputField.requestFocus()
    }

    /**
     * Fills a container with the notes (item_nota layout).
     * @param onTap opens the note to edit it
     * @param play if not null, the note's time becomes a button that plays that point
     */
    fun reveal(container: ViewGroup, notes: List<Note>, onTap: (Note) -> Unit, play: ((Long) -> Unit)?) {
        container.removeAllViews()
        val inflater = LayoutInflater.from(container.context)
        for (n in notes) {
            val v = inflater.inflate(R.layout.item_nota, container, false)
            val timeValue: TextView = v.findViewById(R.id.tempoNota)
            val textValue: TextView = v.findViewById(R.id.testoNota)
            textValue.text = n.textValue
            if (n.ms >= 0) {
                timeValue.visibility = View.VISIBLE
                timeValue.text = Library.formatDuration(n.ms)
                if (play != null) timeValue.setOnClickListener { play(n.ms) } else timeValue.isClickable = false
            } else {
                timeValue.visibility = View.GONE
            }
            v.setOnClickListener { onTap(n) }
            container.addView(v)
        }
    }
}
