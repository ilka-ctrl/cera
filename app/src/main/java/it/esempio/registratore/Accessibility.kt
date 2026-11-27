package it.esempio.registratore

import android.view.View
import androidx.core.view.ViewCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat

/**
 * Helpers for screen readers (TalkBack): they say what a tap or a long press does,
 * for example "double tap to play from here, double tap and hold for more actions".
 */
object Accessibility {

    /** Names the tap and/or long-press actions of [v] (null = leave the default). */
    fun labelActions(v: View, click: String? = null, longClick: String? = null) {
        if (click != null) ViewCompat.replaceAccessibilityAction(v, AccessibilityActionCompat.ACTION_CLICK, click, null)
        if (longClick != null) ViewCompat.replaceAccessibilityAction(v, AccessibilityActionCompat.ACTION_LONG_CLICK, longClick, null)
    }
}
