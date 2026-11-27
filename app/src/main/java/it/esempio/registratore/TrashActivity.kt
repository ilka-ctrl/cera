package it.esempio.registratore

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * The trash: deleted recordings. The audio is gone; title and transcript remain
 * (with speakers, if there were any), to read or share. It's emptied only by hand.
 */
class TrashActivity : BaseActivity() {

    private lateinit var itemsList: RecyclerView
    private lateinit var emptyView: View
    private lateinit var txtExplanation: View
    private lateinit var toolbar: MaterialToolbar
    private val paragraphAdapter = ParagraphAdapter()
    private val dateFormat = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_cestino)
        applyInsets(findViewById(R.id.radice))
        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener {
            if (it.itemId == R.id.azione_svuota) askEmptyTrash()
            true
        }
        itemsList = findViewById(R.id.lista)
        emptyView = findViewById(R.id.vuoto)
        txtExplanation = findViewById(R.id.txtSpiegazione)
        itemsList.layoutManager = LinearLayoutManager(this)
        itemsList.adapter = paragraphAdapter
        reload()
    }

    override fun onStateChanged() {}

    private fun reload() {
        val elements = Library.listTrash(this)
        paragraphAdapter.setValue(elements)
        // Empty: only the message in the middle (it already says what ends up here), no "Empty trash".
        emptyView.visibility = if (elements.isEmpty()) View.VISIBLE else View.GONE
        txtExplanation.visibility = if (elements.isEmpty()) View.GONE else View.VISIBLE
        toolbar.menu.findItem(R.id.azione_svuota)?.isVisible = elements.isNotEmpty()
    }

    private fun askEmptyTrash() {
        val n = Library.listTrash(this).size
        if (n == 0) return
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.svuota_cestino_titolo)
            .setMessage(resources.getQuantityString(R.plurals.svuota_cestino_n, n, n))
            .setPositiveButton(R.string.svuota) { _, _ ->
                Library.emptyTrash(this)
                reload()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun actionsList(e: Library.Trashed) {
        val notes = e.notes()
        val textValue = if (notes.isEmpty()) e.textValue() else e.textValue() + "\n\n" + getString(R.string.note) + ":\n" + notes
        Sheet.reveal(
            this, e.itemName, getString(R.string.eliminata_il, dateFormat.format(Date(e.deletedOn))),
            listOf(
                Sheet.Item(
                    R.drawable.ic_testo,
                    getString(if (notes.isEmpty()) R.string.cestino_leggi else R.string.cestino_leggi_note),
                    enabledFlag = textValue.isNotBlank(),
                ) { readIn(e, textValue) },
                Sheet.Item(R.drawable.ic_condividi, getString(R.string.condividi_testo), enabledFlag = textValue.isNotBlank()) {
                    shareIt(e, textValue)
                },
                Sheet.Item(R.drawable.ic_elimina, getString(R.string.elimina_per_sempre), dangerous = true) {
                    MaterialAlertDialogBuilder(this)
                        .setTitle(getString(R.string.elimina_titolo, e.itemName))
                        .setMessage(R.string.elimina_per_sempre_testo)
                        .setPositiveButton(R.string.elimina) { _, _ ->
                            e.deleteForever()
                            reload()
                        }
                        .setNegativeButton(R.string.annulla, null)
                        .show()
                },
            ),
        )
    }

    private fun readIn(e: Library.Trashed, textValue: String) {
        MaterialAlertDialogBuilder(this)
            .setTitle(e.itemName)
            .setMessage(textValue)
            .setPositiveButton(R.string.chiudi, null)
            .setNeutralButton(R.string.condividi_testo) { _, _ -> shareIt(e, textValue) }
            .show()
    }

    private fun shareIt(e: Library.Trashed, textValue: String) {
        val sendIntent = Intent(Intent.ACTION_SEND)
            .setType("text/plain")
            .putExtra(Intent.EXTRA_SUBJECT, e.itemName)
            .putExtra(Intent.EXTRA_TEXT, textValue)
        startActivity(Intent.createChooser(sendIntent, getString(R.string.condividi_testo)))
    }

    private inner class ParagraphAdapter : RecyclerView.Adapter<ParagraphAdapter.Row>() {
        private var elements: List<Library.Trashed> = emptyList()

        fun setValue(newItems: List<Library.Trashed>) {
            elements = newItems
            notifyDataSetChanged()
        }

        inner class Row(v: View) : RecyclerView.ViewHolder(v) {
            val titleText: TextView = v.findViewById(R.id.titolo)
            val info: TextView = v.findViewById(R.id.info)
            val preview: TextView = v.findViewById(R.id.anteprima)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_registrazione, parent, false)
            v.findViewById<View>(R.id.btnStella).visibility = View.GONE
            v.findViewById<android.widget.ImageView>(R.id.iconaTipo).setImageResource(R.drawable.ic_testo)
            Motion.pressable(v)
            return Row(v)
        }

        override fun getItemCount() = elements.size

        override fun onBindViewHolder(h: Row, positionValue: Int) {
            val e = elements[positionValue]
            h.titleText.text = e.itemName
            val parts = ArrayList<String>()
            parts.add(getString(R.string.eliminata_il, dateFormat.format(Date(e.deletedOn))))
            if (e.folder.isNotEmpty()) parts.add(getString(R.string.cestino_cartella, Folders.tagLabel(this@TrashActivity, e.folder)))
            if (e.withSpeakers) parts.add(getString(R.string.cestino_con_interlocutori))
            val noteCount = e.noteCount()
            if (noteCount > 0) parts.add(resources.getQuantityString(R.plurals.n_note, noteCount, noteCount))
            h.info.text = parts.joinToString(" · ")
            val textValue = e.textValue()
            h.preview.text = textValue.take(300).ifBlank { getString(R.string.cestino_senza_trascrizione) }
            h.preview.alpha = if (textValue.isBlank()) 0.6f else 1f
            h.itemView.setOnClickListener { actionsList(e) }
            h.itemView.setOnLongClickListener {
                actionsList(e)
                true
            }
            Accessibility.labelActions(h.itemView, click = getString(R.string.a11y_azioni), longClick = getString(R.string.a11y_azioni))
        }
    }
}
