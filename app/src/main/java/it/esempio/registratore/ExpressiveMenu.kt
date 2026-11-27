package it.esempio.registratore

import android.app.Activity
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.PopupWindow
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors

/**
 * The three-dot menu in Material 3 Expressive style: a colored box with very rounded
 * corners that "blooms" from the button's corner, with the items (text on the left, icon on the right)
 * arriving one after another. Uses the same items as the bottom sheets.
 */
object ExpressiveMenu {

    fun reveal(a: Activity, still: View, menuItems: List<Sheet.Item>) {
        val d = a.resources.displayMetrics.density
        val viewOf = LayoutInflater.from(a).inflate(R.layout.menu_espressivo, null)
        val tabView: MaterialCardView = viewOf.findViewById(R.id.schedaMenu)
        val itemsList: LinearLayout = viewOf.findViewById(R.id.vociMenu)
        val popup = PopupWindow(viewOf, LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT, true)
        popup.setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        popup.isOutsideTouchable = true
        popup.elevation = 0f

        // The same colors as the sheets that used to open from the bottom.
        val textCol = MaterialColors.getColor(tabView, com.google.android.material.R.attr.colorOnSurface)
        val iconColor = MaterialColors.getColor(tabView, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val errorColor = MaterialColors.getColor(tabView, androidx.appcompat.R.attr.colorError)
        val rows = ArrayList<View>()
        for (v in menuItems) {
            val row = LayoutInflater.from(a).inflate(R.layout.riga_menu_espressivo, itemsList, false)
            val textValue: TextView = row.findViewById(R.id.testoMenu)
            val iconView: ImageView = row.findViewById(R.id.iconaMenu)
            textValue.text = v.textValue
            // Icon 0 = no icon (the space stays, so the texts are aligned).
            if (v.iconView != 0) iconView.setImageResource(v.iconView) else iconView.visibility = View.INVISIBLE
            textValue.setTextColor(if (v.dangerous) errorColor else textCol)
            iconView.imageTintList = android.content.res.ColorStateList.valueOf(if (v.dangerous) errorColor else iconColor)
            row.isEnabled = v.enabledFlag
            row.alpha = if (v.enabledFlag) 1f else 0.38f
            if (v.enabledFlag) {
                Motion.pressable(row)
                row.setOnClickListener {
                    dispose(popup, tabView)
                    // The action starts as soon as the menu has begun closing.
                    row.postDelayed({ v.actionName() }, 90)
                }
            }
            itemsList.addView(row)
            rows.add(row)
        }

        // Below the button if there is room, otherwise above (for buttons at the bottom of the screen).
        val hannWindow = android.graphics.Rect()
        still.getWindowVisibleDisplayFrame(hannWindow)
        viewOf.measure(
            View.MeasureSpec.makeMeasureSpec(hannWindow.width(), View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
        )
        val heightPx = viewOf.measuredHeight
        val pos = IntArray(2)
        still.getLocationOnScreen(pos)
        val edgeMargin = (8 * d).toInt()
        val below = hannWindow.bottom - (pos[1] + still.height) - edgeMargin
        val aboveDb = pos[1] - hannWindow.top - edgeMargin
        val above = heightPx > below && aboveDb > below
        val available = if (above) aboveDb else below
        val h = if (heightPx > available) available.coerceAtLeast((120 * d).toInt()) else heightPx
        if (h < heightPx) popup.height = h
        if (above) popup.showAsDropDown(still, 0, -(still.height + h) + edgeMargin, Gravity.END)
        else popup.showAsDropDown(still, 0, -edgeMargin, Gravity.END)

        // Appearance: from the button's position the box expands with a small bounce,
        // the items slide in one at a time.
        tabView.post {
            tabView.pivotX = tabView.width.toFloat()
            tabView.pivotY = if (above) tabView.height.toFloat() else 0f
            tabView.scaleX = 0.6f
            tabView.scaleY = 0.3f
            tabView.alpha = 0f
            tabView.animate().scaleX(1f).scaleY(1f).alpha(1f).setDuration(380)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.1f)).start()
            rows.forEachIndexed { i, r ->
                val alphaValue = r.alpha
                r.alpha = 0f
                r.translationY = -10 * d
                r.animate().alpha(alphaValue).translationY(0f).setStartDelay(60L + i * 35L).setDuration(240)
                    .setInterpolator(Motion.EMPHASIZED).start()
            }
        }
    }

    private fun dispose(popup: PopupWindow, tabView: View) {
        tabView.animate().scaleX(0.85f).scaleY(0.7f).alpha(0f).setDuration(140)
            .setInterpolator(Motion.EMPHASIZED).withEndAction {
                if (popup.isShowing) popup.dismiss()
            }.start()
    }
}
