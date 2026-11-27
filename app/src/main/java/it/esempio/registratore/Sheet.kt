package it.esempio.registratore

import android.app.Activity
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.color.MaterialColors

/**
 * The bottom sheet with a list of actions (icon + text).
 * Used by both the ⋮ menu and the long press on a recording, so they look the same.
 */
object Sheet {

    /**
     * @param dangerous destructive action (Delete): red pill like the Stop button
     */
    class Item(
        val iconView: Int,
        val textValue: String,
        val jobDescription: String? = null,
        val dangerous: Boolean = false,
        val enabledFlag: Boolean = true,
        /** If set, this emoji is shown instead of the icon (for folders). */
        val emoji: String? = null,
        val actionName: () -> Unit,
    )

    fun reveal(a: Activity, titleText: String, subtitleText: String?, menuItems: List<Item>) {
        val sheet = BottomSheetDialog(a)
        val viewOf = a.layoutInflater.inflate(R.layout.foglio_azioni, null)
        viewOf.findViewById<TextView>(R.id.txtTitoloFoglio).text = titleText
        viewOf.findViewById<TextView>(R.id.txtSottotitoloFoglio).apply {
            text = subtitleText.orEmpty()
            visibility = if (subtitleText.isNullOrBlank()) View.GONE else View.VISIBLE
        }
        val itemsList: LinearLayout = viewOf.findViewById(R.id.listaVoci)

        for (v in menuItems) {
            val row = a.layoutInflater.inflate(R.layout.riga_foglio, itemsList, false)
            Motion.pressable(row)
            val iconView: ImageView = row.findViewById(R.id.iconaVoce)
            val textValue: TextView = row.findViewById(R.id.testoVoce)
            iconView.setImageResource(v.iconView)
            if (!v.emoji.isNullOrBlank()) {
                iconView.visibility = View.GONE
                row.findViewById<TextView>(R.id.emojiVoce).apply {
                    text = v.emoji
                    visibility = View.VISIBLE
                }
            }
            textValue.text = v.textValue
            row.findViewById<TextView>(R.id.descrizioneVoce).apply {
                text = v.jobDescription.orEmpty()
                visibility = if (v.jobDescription.isNullOrBlank()) View.GONE else View.VISIBLE
            }
            if (v.dangerous) {
                val colorValue = MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnErrorContainer)
                row.setBackgroundResource(R.drawable.sfondo_voce_pericolosa)
                iconView.setColorFilter(colorValue)
                textValue.setTextColor(colorValue)
                (row.layoutParams as? LinearLayout.LayoutParams)?.topMargin =
                    (10 * a.resources.displayMetrics.density).toInt()
            }
            if (v.enabledFlag) {
                row.setOnClickListener {
                    sheet.dismiss()
                    v.actionName()
                }
            } else {
                row.alpha = 0.38f
                row.isEnabled = false
            }
            itemsList.addView(row)
        }

        sheet.setContentView(viewOf)
        sheet.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        sheet.behavior.skipCollapsed = true
        sheet.show()
    }
}
