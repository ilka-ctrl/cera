package it.esempio.registratore

import android.animation.ArgbEvaluator
import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.res.ColorStateList
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.animation.OvershootInterpolator
import android.view.animation.PathInterpolator
import android.widget.ImageButton
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.floatingactionbutton.FloatingActionButton

/**
 * Interaction animations, in Material 3 Expressive style: what you touch "squishes"
 * a little and comes back with a small bounce; icon, color and view changes are smooth.
 * They respect the system "Animation scale" setting (even when animations are turned off).
 */
object Motion {

    /** Material 3 "emphasized" curve for transitions. */
    val EMPHASIZED = PathInterpolator(0.2f, 0f, 0f, 1f)
    private val BOUNCE = OvershootInterpolator(2.5f)

    /** How much it shrinks on press: buttons more, rows and cards less. */
    private const val BUTTON_PRESS = 0.90f
    private const val ROW_PRESS = 0.97f

    /** To exclude a view (for example a waveform being dragged). */
    const val TAG_NONE = "senza_animazione"

    /** Adds the animated press to all buttons and touchable elements under [rootDir]. */
    fun applyTo(rootDir: View) {
        if (rootDir.tag == TAG_NONE) return
        when (rootDir) {
            is MaterialButton, is FloatingActionButton, is ExtendedFloatingActionButton, is ImageButton -> pressable(rootDir, BUTTON_PRESS)
            is Chip -> pressable(rootDir, BUTTON_PRESS)
            is MaterialCardView -> if (rootDir.isClickable) pressable(rootDir, ROW_PRESS)
        }
        if (rootDir is ViewGroup) for (i in 0 until rootDir.childCount) applyTo(rootDir.getChildAt(i))
    }

    /** Animated press on a view: shrinks on touch, bounces back on release. */
    @SuppressLint("ClickableViewAccessibility")
    fun pressable(v: View, scaleOf: Float = ROW_PRESS) {
        v.setOnTouchListener { viewOf, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> if (viewOf.isEnabled) {
                    viewOf.animate().scaleX(scaleOf).scaleY(scaleOf).setDuration(110).setInterpolator(EMPHASIZED).start()
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL ->
                    viewOf.animate().scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(BOUNCE).start()
            }
            false   // the touch continues: click and long press work as before
        }
    }

    /** Changes a button's icon with a small spin and a bounce (for example Play ↔ Pause). */
    fun switchIcon(b: MaterialButton, iconView: Int) {
        if (b.getTag(R.id.tag_icona) == iconView) return
        val firstRec = b.getTag(R.id.tag_icona) != null
        b.setTag(R.id.tag_icona, iconView)
        if (!firstRec || !b.isLaidOut) {
            b.setIconResource(iconView)
            return
        }
        b.animate().cancel()
        b.animate().rotation(-12f).scaleX(0.85f).scaleY(0.85f).setDuration(90).setInterpolator(EMPHASIZED).withEndAction {
            b.setIconResource(iconView)
            b.rotation = 12f
            b.animate().rotation(0f).scaleX(1f).scaleY(1f).setDuration(320).setInterpolator(BOUNCE).start()
        }.start()
    }

    /** Background color that fades from the previous one to the new one. */
    fun fadeBackground(v: View, colorValue: Int, durationValue: Long = 250) {
        val fromPos = v.backgroundTintList?.defaultColor
        if (fromPos == null || fromPos == colorValue || !v.isLaidOut) {
            v.backgroundTintList = ColorStateList.valueOf(colorValue)
            return
        }
        ValueAnimator.ofObject(ArgbEvaluator(), fromPos, colorValue).apply {
            duration = durationValue
            interpolator = EMPHASIZED
            addUpdateListener { v.backgroundTintList = ColorStateList.valueOf(it.animatedValue as Int) }
            start()
        }
    }

    /** Replaces one view with another: the outgoing one fades, the incoming one rises a little and appears. */
    fun swap(exit: View, enter: View) {
        if (!exit.isLaidOut || exit.visibility != View.VISIBLE) {
            exit.visibility = View.GONE
            enter.visibility = View.VISIBLE
            return
        }
        val shift = 24 * enter.resources.displayMetrics.density
        exit.animate().cancel()
        enter.animate().cancel()
        exit.animate().alpha(0f).setDuration(120).setInterpolator(EMPHASIZED).withEndAction {
            exit.visibility = View.GONE
            exit.alpha = 1f
            enter.alpha = 0f
            enter.translationY = shift
            enter.visibility = View.VISIBLE
            enter.animate().alpha(1f).translationY(0f).setDuration(260).setInterpolator(EMPHASIZED).start()
        }.start()
    }

    /** An element appearing (for example a box becoming visible). */
    fun reveal(v: View, visibleFlag: Boolean) {
        if (visibleFlag == (v.visibility == View.VISIBLE)) return
        if (!visibleFlag) {
            v.animate().alpha(0f).scaleX(0.96f).scaleY(0.96f).setDuration(150).setInterpolator(EMPHASIZED).withEndAction {
                v.visibility = View.GONE
                v.alpha = 1f
                v.scaleX = 1f
                v.scaleY = 1f
            }.start()
        } else {
            v.alpha = 0f
            v.scaleX = 0.96f
            v.scaleY = 0.96f
            v.visibility = View.VISIBLE
            v.animate().alpha(1f).scaleX(1f).scaleY(1f).setDuration(260).setInterpolator(EMPHASIZED).start()
        }
    }
}
