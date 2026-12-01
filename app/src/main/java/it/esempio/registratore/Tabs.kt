package it.esempio.registratore

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors

/**
 * The pill with the two tabs "Audio" and "Transcript" (as in Google Recorder):
 * the selected one is filled, the other transparent. Remembers the last choice.
 */
class Tabs(
    private val audio: MaterialButton,
    private val textValue: MaterialButton,
    private val audioView: View,
    private val textPane: View,
    private val preferenceKey: String,
    /** Wide layouts (tablet): audio and transcript side by side, both always visible; the tabs are hidden. */
    val together: Boolean = false,
    // Last, so the screens can pass it as a block after the parentheses.
    private val wasChanged: (Boolean) -> Unit = {},
) {
    private val prefs = audio.context.getSharedPreferences("schede", android.content.Context.MODE_PRIVATE)

    var chosenAudio: Boolean = prefs.getBoolean(preferenceKey, false)
        private set

    init {
        // Both visible: the screens treat the waveform as shown (it keeps updating).
        if (together) {
            chosenAudio = true
            // Both are on screen: the Audio / Transcript switch has nothing to do, so it goes away.
            (audio.parent as? View)?.visibility = View.GONE
        }
        audio.setOnClickListener { choose(true) }
        textValue.setOnClickListener { choose(false) }
        reveal()
    }

    fun choose(onAudio: Boolean, remember: Boolean = true) {
        if (remember) prefs.edit().putBoolean(preferenceKey, onAudio).apply()
        if (chosenAudio == onAudio) return
        chosenAudio = onAudio
        reveal()
        wasChanged(onAudio)
    }

    private fun reveal() {
        if (together) {
            audioView.visibility = View.VISIBLE
            textPane.visibility = View.VISIBLE
            return
        }
        // The new view rises and appears, the old one fades (no animation on first opening).
        if (chosenAudio) Motion.swap(textPane, audioView) else Motion.swap(audioView, textPane)
        colorize(audio, chosenAudio)
        colorize(textValue, !chosenAudio)
    }

    private fun colorize(b: MaterialButton, choice: Boolean) {
        val bgColor = if (choice) MaterialColors.getColor(b, com.google.android.material.R.attr.colorSecondaryContainer) else Color.TRANSPARENT
        val firstOne = MaterialColors.getColor(
            b,
            if (choice) com.google.android.material.R.attr.colorOnSecondaryContainer
            else com.google.android.material.R.attr.colorOnSurfaceVariant,
        )
        Motion.fadeBackground(b, bgColor)
        b.setTextColor(firstOne)
        b.iconTint = ColorStateList.valueOf(firstOne)
        b.isSelected = choice
    }
}
