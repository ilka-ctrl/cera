package it.esempio.registratore

import android.app.Activity
import android.content.Context
import android.view.View
import android.view.ViewGroup

/**
 * Small, almost square windows: the outer (cover) screen of flip phones (Galaxy Z Flip, Razr: about
 * 360×400 dp). The recording and listening screens have their own layouts there
 * (activity_registra_esterno, activity_dettaglio_esterno): the time, the waveform (the same precise one,
 * with saturation in red), a strip of transcript, the controls. Opening the phone gives back the full
 * screen at the same point (the screen is recreated and keeps its state).
 */
object Compact {

    /** Both sides under 480 dp: a cover screen (a phone in landscape is wider, a small window in split screen counts too). */
    fun isOn(ctx: Context): Boolean = with(ctx.resources.configuration) {
        screenWidthDp in 1..479 && screenHeightDp in 1..479
    }

    fun gone(a: Activity, vararg ids: Int) {
        for (id in ids) a.findViewById<View>(id)?.visibility = View.GONE
    }

    /** The Audio / Transcript pill (an include without its own id): its parent is the pill. */
    fun hideTabs(a: Activity) {
        (a.findViewById<View>(R.id.schedaAudio)?.parent as? View)?.visibility = View.GONE
    }

    /** Resizes a round/pill button keeping its proportions. */
    fun shrink(v: View?, heightDp: Int) {
        if (v == null) return
        val lp = v.layoutParams ?: return
        val d = v.resources.displayMetrics.density
        val newHeight = (heightDp * d).toInt()
        if (lp.height > 0 && lp.width > 0) lp.width = lp.width * newHeight / lp.height
        lp.height = newHeight
        v.layoutParams = lp
    }

    /** Moves [v] into [target] at [index] (for example the "Mark" chip among the recording controls). */
    fun moveInto(v: View?, target: ViewGroup?, index: Int) {
        if (v == null || target == null) return
        (v.parent as? ViewGroup)?.removeView(v)
        target.addView(v, index.coerceAtMost(target.childCount))
    }
}

/**
 * Shows the message, except on the cover screen: there messages like "Audio compressed" or
 * "Marked at…" would cover the controls, and they say nothing you need.
 */
fun com.google.android.material.snackbar.Snackbar.showUnlessCompact() {
    if (!Compact.isOn(context)) show()
}
