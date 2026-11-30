package it.esempio.registratore

import android.annotation.SuppressLint
import android.app.Activity
import android.content.Context
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.ItemTouchHelper
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.checkbox.MaterialCheckBox
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * The tools of the Edit audio screen: their order and which ones are hidden.
 * Each tool stays in its section (Cut, Clean up the sound, Volume); "Undo" is always there.
 */
object EditTools {

    private const val KEY_ORDER = "strumenti_ordine"
    private const val KEY_HIDDEN = "strumenti_nascosti"

    class Tool(val key: String, val icon: Int, val title: Int)

    /** Sections and their tools, in the default order. */
    val SECTIONS: List<Pair<Int, List<Tool>>> = listOf(
        R.string.sezione_taglio to listOf(
            Tool("delete", R.drawable.ic_elimina, R.string.mod_elimina),
            Tool("keep", R.drawable.ic_ritaglia, R.string.mod_tieni),
            Tool("split", R.drawable.ic_dividi, R.string.mod_dividi),
            Tool("silences", R.drawable.ic_silenzi, R.string.mod_silenzi),
            Tool("export", R.drawable.ic_esporta, R.string.mod_esporta_selezione),
        ),
        R.string.sezione_pulizia to listOf(
            Tool("noise", R.drawable.ic_rumore, R.string.mod_rumore),
            Tool("profile", R.drawable.ic_profilo, R.string.mod_profilo),
            Tool("pen", R.drawable.ic_penna, R.string.mod_penna),
            Tool("highpass", R.drawable.ic_filtro, R.string.mod_passa_alto),
            Tool("deess", R.drawable.ic_modo_speech_bubble, R.string.mod_deess),
            Tool("dereverb", R.drawable.ic_modo_classical_building, R.string.mod_riverbero),
        ),
        R.string.sezione_volume to listOf(
            Tool("compressor", R.drawable.ic_compressore, R.string.mod_compressore),
            Tool("normalize", R.drawable.ic_normalizza, R.string.mod_normalizza),
            Tool("amplify", R.drawable.ic_volume, R.string.mod_amplifica),
            Tool("eq", R.drawable.ic_equalizzatore, R.string.mod_eq),
            Tool("level", R.drawable.ic_persone, R.string.mod_livella),
            Tool("fade", R.drawable.ic_onda, R.string.mod_dissolvenze),
        ),
    )

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    private fun savedOrder(ctx: Context): List<String> =
        prefs(ctx).getString(KEY_ORDER, null)?.split(',')?.filter { it.isNotEmpty() }.orEmpty()

    fun hidden(ctx: Context): Set<String> = prefs(ctx).getStringSet(KEY_HIDDEN, emptySet()).orEmpty()

    /** [keys] of one section in the user's order (tools not in the saved order keep their place at the end). */
    fun <T> arrange(ctx: Context, items: List<T>, keyOf: (T) -> String): List<T> {
        val order = savedOrder(ctx)
        return items.sortedBy { order.indexOf(keyOf(it)).let { i -> if (i < 0) Int.MAX_VALUE else i } }
    }

    private fun save(ctx: Context, order: List<String>, hiddenOnes: Set<String>) {
        prefs(ctx).edit().putString(KEY_ORDER, order.joinToString(",")).putStringSet(KEY_HIDDEN, hiddenOnes).apply()
    }

    private fun reset(ctx: Context) {
        prefs(ctx).edit().remove(KEY_ORDER).remove(KEY_HIDDEN).apply()
    }

    // ------------------------------------------------------------------
    // "Customize tools": drag to reorder (within the section), tick to show or hide
    // ------------------------------------------------------------------

    private sealed class Row {
        class Header(val title: Int) : Row()
        class Item(val tool: Tool, val section: Int, var shown: Boolean) : Row()
    }

    @SuppressLint("ClickableViewAccessibility", "NotifyDataSetChanged")
    fun customize(a: Activity, onDone: () -> Unit) {
        val hiddenOnes = hidden(a)
        val rows = ArrayList<Row>()
        for ((title, tools) in SECTIONS) {
            rows.add(Row.Header(title))
            for (t in arrange(a, tools) { it.key }) rows.add(Row.Item(t, title, t.key !in hiddenOnes))
        }
        val d = a.resources.displayMetrics.density
        // Every change is saved and shown right away (also if the dialog is closed with Back).
        fun commit() {
            val items = rows.filterIsInstance<Row.Item>()
            save(a, items.map { it.tool.key }, items.filter { !it.shown }.map { it.tool.key }.toSet())
            onDone()
        }
        val list = RecyclerView(a).apply {
            layoutManager = LinearLayoutManager(a)
            setPadding(0, (8 * d).toInt(), 0, 0)
        }
        lateinit var helper: ItemTouchHelper

        class Holder(v: View) : RecyclerView.ViewHolder(v)
        val adapter = object : RecyclerView.Adapter<Holder>() {
            override fun getItemCount() = rows.size
            override fun getItemViewType(position: Int) = if (rows[position] is Row.Header) 0 else 1
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder = Holder(
                if (viewType == 0) TextView(a, null, 0, R.style.TitoloSezione).apply {
                    layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    setPadding((24 * d).toInt(), (16 * d).toInt(), (24 * d).toInt(), (4 * d).toInt())
                } else a.layoutInflater.inflate(R.layout.riga_strumento, parent, false)
            )
            override fun onBindViewHolder(h: Holder, position: Int) {
                when (val r = rows[position]) {
                    is Row.Header -> (h.itemView as TextView).setText(r.title)
                    is Row.Item -> {
                        val v = h.itemView
                        v.findViewById<ImageView>(R.id.iconaStrumento).setImageResource(r.tool.icon)
                        val name = v.findViewById<TextView>(R.id.nomeStrumento)
                        name.setText(r.tool.title)
                        name.alpha = if (r.shown) 1f else 0.5f
                        val box = v.findViewById<MaterialCheckBox>(R.id.visibileStrumento)
                        box.setOnCheckedChangeListener(null)
                        box.isChecked = r.shown
                        box.contentDescription = a.getString(R.string.strumenti_mostra, a.getString(r.tool.title))
                        box.setOnCheckedChangeListener { _, yes ->
                            r.shown = yes
                            name.alpha = if (yes) 1f else 0.5f
                            commit()
                        }
                        v.setOnClickListener { box.toggle() }
                        v.findViewById<View>(R.id.manigliaStrumento).setOnTouchListener { _, e ->
                            if (e.actionMasked == MotionEvent.ACTION_DOWN) helper.startDrag(h)
                            false
                        }
                    }
                }
            }
        }
        helper = ItemTouchHelper(object : ItemTouchHelper.Callback() {
            override fun getMovementFlags(rv: RecyclerView, vh: RecyclerView.ViewHolder) =
                if (rows.getOrNull(vh.bindingAdapterPosition) is Row.Item) makeMovementFlags(ItemTouchHelper.UP or ItemTouchHelper.DOWN, 0) else 0
            override fun isLongPressDragEnabled() = true
            override fun onMove(rv: RecyclerView, from: RecyclerView.ViewHolder, to: RecyclerView.ViewHolder): Boolean {
                val f = from.bindingAdapterPosition
                val t = to.bindingAdapterPosition
                val a1 = rows.getOrNull(f) as? Row.Item ?: return false
                val a2 = rows.getOrNull(t) as? Row.Item ?: return false
                // Only within its own section.
                if (a1.section != a2.section) return false
                java.util.Collections.swap(rows, f, t)
                adapter.notifyItemMoved(f, t)
                return true
            }
            override fun onSwiped(vh: RecyclerView.ViewHolder, direction: Int) {}
            override fun onSelectedChanged(vh: RecyclerView.ViewHolder?, actionState: Int) {
                super.onSelectedChanged(vh, actionState)
                if (actionState == ItemTouchHelper.ACTION_STATE_DRAG) vh?.itemView?.apply {
                    setBackgroundColor(MaterialColors.getColor(this, com.google.android.material.R.attr.colorSurfaceContainerHighest))
                    elevation = 6 * d
                }
            }
            override fun clearView(rv: RecyclerView, vh: RecyclerView.ViewHolder) {
                super.clearView(rv, vh)
                vh.itemView.background = null
                vh.itemView.elevation = 0f
                commit()
            }
        })
        list.adapter = adapter
        helper.attachToRecyclerView(list)

        MaterialAlertDialogBuilder(a)
            .setTitle(R.string.strumenti_personalizza)
            .setMessage(R.string.strumenti_spiegazione)
            .setView(list)
            .setPositiveButton(R.string.fatto, null)
            .setNeutralButton(R.string.strumenti_ripristina) { _, _ ->
                reset(a)
                onDone()
            }
            .show()
    }
}
