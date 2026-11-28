package it.esempio.registratore

import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import androidx.core.view.ViewCompat
import com.google.android.material.color.MaterialColors
import kotlin.math.abs

/**
 * Swipe on a settings row (like the notifications):
 * - to the left: the red trash appears; swiping all the way asks to delete;
 * - to the right: the settings appear, in grey; swiping all the way opens them.
 * A short swipe leaves the button visible, to tap it.
 */
object SwipeActions {

    /**
     * Call after the rows have their group backgrounds (Groups.groupItems).
     * [onDelete] receives a function that puts the row back (if the deletion is cancelled).
     */
    @SuppressLint("ClickableViewAccessibility")
    fun attach(row: View, deleteLabel: String, settingsLabel: String, onDelete: (reset: () -> Unit) -> Unit, onSettings: () -> Unit) {
        val parent = row.parent as? ViewGroup ?: return
        val ctx = row.context
        val d = ctx.resources.displayMetrics.density
        val index = parent.indexOfChild(row)
        val lp = row.layoutParams
        parent.removeView(row)

        // Behind the row: a layer with the same rounded shape, red or grey depending on the direction.
        val wrapper = FrameLayout(ctx)
        val under = FrameLayout(ctx)
        under.background = row.background?.constantState?.newDrawable()?.mutate()
        val red = MaterialColors.getColor(row, com.google.android.material.R.attr.colorErrorContainer)
        val onRed = MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnErrorContainer)
        val grey = MaterialColors.getColor(row, com.google.android.material.R.attr.colorSurfaceContainerHighest)
        val onGrey = MaterialColors.getColor(row, com.google.android.material.R.attr.colorOnSurfaceVariant)
        val open = (88 * d)
        // A small icon (24 dp) in the middle of the uncovered space, with a 48 dp touch area.
        fun button(icon: Int, label: String, gravity: Int) = ImageView(ctx).apply {
            setImageResource(icon)
            contentDescription = label
            scaleType = ImageView.ScaleType.CENTER
            visibility = View.INVISIBLE
            under.addView(this, FrameLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt(), gravity or Gravity.CENTER_VERTICAL).apply {
                marginStart = (20 * d).toInt()
                marginEnd = (20 * d).toInt()
            })
        }
        val trash = button(R.drawable.ic_elimina_contorno, deleteLabel, Gravity.END)
        val gear = button(R.drawable.ic_impostazioni, settingsLabel, Gravity.START)
        trash.imageTintList = ColorStateList.valueOf(onRed)
        gear.imageTintList = ColorStateList.valueOf(onGrey)
        wrapper.addView(under, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        // The row's place in the list (and its margins) go to the wrapper; the row fills it.
        wrapper.addView(row, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        wrapper.layoutParams = lp
        parent.addView(wrapper, index)

        fun paint(x: Float) {
            under.backgroundTintList = ColorStateList.valueOf(if (x < 0) red else grey)
            trash.visibility = if (x < 0) View.VISIBLE else View.INVISIBLE
            gear.visibility = if (x > 0) View.VISIBLE else View.INVISIBLE
            // The icon grows a little when letting go would do the action.
            val full = abs(x) > row.width * 0.5f
            val s = if (full) 1.25f else 1f
            (if (x < 0) trash else gear).apply { scaleX = s; scaleY = s }
            under.alpha = if (x == 0f) 0f else 1f
        }
        fun moveTo(x: Float, then: (() -> Unit)? = null) {
            row.animate().translationX(x).setDuration(220).setInterpolator(Motion.EMPHASIZED)
                .setUpdateListener { paint(row.translationX) }
                .withEndAction { paint(x); then?.invoke() }
                .start()
        }
        val reset = { moveTo(0f) }
        fun delete() = moveTo(-row.width.toFloat()) { onDelete(reset) }
        fun settings() = moveTo(0f) { onSettings() }
        trash.setOnClickListener { delete() }
        gear.setOnClickListener { settings() }
        paint(0f)

        val slop = ViewConfiguration.get(ctx).scaledTouchSlop
        var downX = 0f
        var downY = 0f
        var startTx = 0f
        var dragging = false
        row.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downX = e.rawX; downY = e.rawY; startTx = row.translationX; dragging = false
                    row.animate().cancel()
                    false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX
                    if (!dragging && abs(dx) > slop && abs(dx) > abs(e.rawY - downY)) {
                        dragging = true
                        row.parent.requestDisallowInterceptTouchEvent(true)
                        row.isPressed = false
                        row.cancelLongPress()
                    }
                    if (dragging) {
                        row.translationX = (startTx + dx).coerceIn(-row.width.toFloat(), row.width.toFloat())
                        paint(row.translationX)
                    }
                    dragging
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (!dragging) {
                        // A tap on a row left open closes it (instead of opening it).
                        if (row.translationX != 0f && e.actionMasked == MotionEvent.ACTION_UP) {
                            moveTo(0f)
                            row.isPressed = false
                            return@setOnTouchListener true
                        }
                        return@setOnTouchListener false
                    }
                    dragging = false
                    val x = row.translationX
                    when {
                        x < -row.width * 0.5f -> delete()
                        x > row.width * 0.5f -> settings()
                        x < -open / 2 -> moveTo(-open)
                        x > open / 2 -> moveTo(open)
                        else -> moveTo(0f)
                    }
                    true
                }
                else -> false
            }
        }

        // TalkBack: the same two actions, without swiping.
        ViewCompat.addAccessibilityAction(row, deleteLabel) { _, _ -> onDelete {}; true }
        ViewCompat.addAccessibilityAction(row, settingsLabel) { _, _ -> onSettings(); true }
    }
}
