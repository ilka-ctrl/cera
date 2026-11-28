package it.esempio.registratore

import android.app.Activity
import android.content.Context
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder

/**
 * General app choices: which categories are used (Lecture, Other, Interview), live transcription
 * and whether the initial setup has already been done.
 */
object Setup {

    private const val KEY_CATEGORIES = "categorie_attive"
    private const val KEY_SETUP_DONE = "configurazione_fatta"

    /** All categories, in display order. */
    val CATEGORIES = listOf(Library.TYPE_LECTURE, Library.TYPE_OTHER, Library.TYPE_INTERVIEW)

    private fun prefs(ctx: Context) = ctx.getSharedPreferences(RecorderService.PREFS, Context.MODE_PRIVATE)

    /** Built-in categories plus the modes created by the user, in display order. */
    fun allKinds(ctx: Context): List<String> = CATEGORIES + Modes.all(ctx).map { it.id }

    /** The enabled categories (at least one). */
    fun categories(ctx: Context): List<String> {
        val p = prefs(ctx)
        val savedOnes = p.getString(KEY_CATEGORIES, null)
        val activeOnes = if (savedOnes == null) {
            // Before this setting there was only "Offer Lecture mode".
            if (p.getBoolean(RecorderService.KEY_SHOW_LECTURE, true)) CATEGORIES else CATEGORIES - Library.TYPE_LECTURE
        } else {
            savedOnes.split(',')
        }
        return allKinds(ctx).filter { it in activeOnes }.ifEmpty { listOf(Library.TYPE_OTHER) }
    }

    /**
     * Enables or disables a category.
     * @return false if it was the last enabled one (one always stays)
     */
    fun setCategory(ctx: Context, kind: String, activate: Boolean): Boolean {
        val nowMs = categories(ctx).toMutableSet()
        if (activate) nowMs.add(kind) else nowMs.remove(kind)
        if (nowMs.isEmpty()) return false
        prefs(ctx).edit().putString(KEY_CATEGORIES, allKinds(ctx).filter { it in nowMs }.joinToString(",")).apply()
        return true
    }

    fun live(ctx: Context) = prefs(ctx).getBoolean(RecorderService.KEY_LIVE_TRANSCRIPTION, true)

    fun setLive(ctx: Context, yes: Boolean) {
        prefs(ctx).edit().putBoolean(RecorderService.KEY_LIVE_TRANSCRIPTION, yes).apply()
    }

    /** Live with Parakeet on the phone (otherwise with the recognition service, usually Google). */
    fun parakeetEngine(ctx: Context) =
        prefs(ctx).getString(RecorderService.KEY_LIVE_ENGINE, RecorderService.ENGINE_SERVICE) == RecorderService.ENGINE_PARAKEET

    fun setParakeetEngine(ctx: Context, yes: Boolean) {
        prefs(ctx).edit().putString(
            RecorderService.KEY_LIVE_ENGINE,
            if (yes) RecorderService.ENGINE_PARAKEET else RecorderService.ENGINE_SERVICE,
        ).apply()
    }

    fun transcribeAfter(ctx: Context) = prefs(ctx).getBoolean(RecorderService.KEY_TRANSCRIBE_AFTER, true)

    fun setTranscribeAfter(ctx: Context, yes: Boolean) {
        prefs(ctx).edit().putBoolean(RecorderService.KEY_TRANSCRIBE_AFTER, yes).apply()
    }

    /** Settings › Playback: keep listening with the screen off or outside the app. */
    const val KEY_BACKGROUND_PLAYBACK = "ascolto_in_background"

    fun backgroundPlayback(ctx: Context) = prefs(ctx).getBoolean(KEY_BACKGROUND_PLAYBACK, false)

    // ------------------------------------------------------------------
    // Imported files (Settings › Importing): what happens after an audio or video is imported
    // ------------------------------------------------------------------

    const val KEY_IMPORT_TRANSCRIBE = "importa_trascrivi"
    const val KEY_IMPORT_SPEAKERS = "importa_interlocutori"
    const val KEY_IMPORT_DENOISE = "importa_senza_rumore"
    const val KEY_IMPORT_COMPRESS = "importa_comprimi"

    /** Transcribe right after importing (with Parakeet, if present). */
    fun importTranscribe(ctx: Context) = prefs(ctx).getBoolean(KEY_IMPORT_TRANSCRIBE, true)

    /** Tell the speakers apart (only if transcribing). */
    fun importSpeakers(ctx: Context) = importTranscribe(ctx) && prefs(ctx).getBoolean(KEY_IMPORT_SPEAKERS, false)

    /** Also make a copy without background noise. */
    fun importDenoise(ctx: Context) = prefs(ctx).getBoolean(KEY_IMPORT_DENOISE, false)

    /** Compress the audio at the end (otherwise it stays a high-quality WAV). */
    fun importCompress(ctx: Context) = prefs(ctx).getBoolean(KEY_IMPORT_COMPRESS, true)

    fun setImportOption(ctx: Context, key: String, yes: Boolean) {
        prefs(ctx).edit().putBoolean(key, yes).apply()
    }

    fun done(ctx: Context) = prefs(ctx).getBoolean(KEY_SETUP_DONE, false)

    fun markDone(ctx: Context) {
        prefs(ctx).edit().putBoolean(KEY_SETUP_DONE, true).apply()
    }

    /** Icon of a category or of a user mode. */
    fun iconFor(ctx: Context, kind: String): Int = Modes.find(ctx, kind)?.let { Modes.iconRes(it.icon) } ?: iconView(kind)

    /** Icon of a recording: its mode if it has one, otherwise its type. */
    fun iconOf(ctx: Context, r: Library.Recording): Int {
        val p = r.info()
        return Modes.find(ctx, p.getProperty("modalita"))?.let { Modes.iconRes(it.icon) } ?: iconView(p.getProperty("tipo") ?: Library.TYPE_OTHER)
    }

    /** Name of a recording's mode or type (for screen readers and exports). */
    fun nameOf(ctx: Context, r: Library.Recording): String {
        val p = r.info()
        return Modes.find(ctx, p.getProperty("modalita"))?.name ?: itemName(ctx, p.getProperty("tipo") ?: Library.TYPE_OTHER)
    }

    fun iconView(kind: String) = when (kind) {
        Library.TYPE_LECTURE -> R.drawable.ic_lezione
        Library.TYPE_INTERVIEW -> R.drawable.ic_persone
        else -> R.drawable.ic_mic
    }

    fun itemName(ctx: Context, kind: String): String = Modes.find(ctx, kind)?.name ?: ctx.getString(
        when (kind) {
            Library.TYPE_LECTURE -> R.string.tipo_reg_lezione
            Library.TYPE_INTERVIEW -> R.string.tipo_reg_intervista
            else -> R.string.tipo_reg_altro
        }
    )

    fun jobDescription(ctx: Context, kind: String): String = Modes.find(ctx, kind)?.let { Modes.describe(ctx, it) } ?: ctx.getString(
        when (kind) {
            Library.TYPE_LECTURE -> R.string.categoria_lezione_desc
            Library.TYPE_INTERVIEW -> R.string.categoria_intervista_desc
            else -> R.string.categoria_altro_desc
        }
    )

    /**
     * Notice before turning on live transcription: the audio is processed by Google's service.
     * [onConfirm] runs only if accepted.
     */
    fun googlePrivacyNotice(a: Activity, onConfirm: () -> Unit, cancelJob: () -> Unit = {}) {
        MaterialAlertDialogBuilder(a)
            .setIcon(R.drawable.ic_avviso)
            .setTitle(R.string.privacy_google_titolo)
            .setMessage(R.string.privacy_google_testo)
            .setPositiveButton(R.string.attiva) { _, _ -> onConfirm() }
            .setNegativeButton(R.string.annulla) { _, _ -> cancelJob() }
            .setOnCancelListener { cancelJob() }
            .show()
    }
}

/**
 * A settings row, like Android's: icon in a colored circle, title,
 * short description and, on the right, a switch or a value. Several rows in a container
 * form a group with rounded corners (see [Groups.groupItems]).
 */
class SettingRow private constructor(val viewOf: View) {
    val iconView: ImageView = viewOf.findViewById(R.id.iconaRiga)
    val titleText: TextView = viewOf.findViewById(R.id.titoloRiga)
    val summaryView: TextView = viewOf.findViewById(R.id.sommarioRiga)
    val valueNum: TextView = viewOf.findViewById(R.id.valoreRiga)
    val switchView: AnimatedSwitch = viewOf.findViewById(R.id.interruttoreRiga)

    /** Enables or disables the whole row (off = lighter and not touchable). */
    var enabledFlag: Boolean = true
        set(v) {
            field = v
            viewOf.isEnabled = v
            switchView.isEnabled = v
            viewOf.alpha = if (v) 1f else 0.45f
        }

    companion object {
        /**
         * @param switchView null = no switch; otherwise the initial state
         * @param onChanged when the switch (or the row) is tapped: receives the new state
         * @param onPress when a row without a switch is tapped
         */
        fun addItem(
            container: LinearLayout,
            iconView: Int,
            titleText: String,
            summaryView: String? = null,
            switchView: Boolean? = null,
            onChanged: ((SettingRow, Boolean) -> Unit)? = null,
            onPress: ((SettingRow) -> Unit)? = null,
        ): SettingRow {
            val v = LayoutInflater.from(container.context).inflate(R.layout.riga_impostazione, container, false)
            val r = SettingRow(v)
            // All rows have the same ids: Android, when recreating the screen (for example when changing theme),
            // would give them all the last one's state and fire the listeners. The state is set by the code.
            r.switchView.isSaveEnabled = false
            r.iconView.setImageResource(iconView)
            r.titleText.text = titleText
            r.summaryView.text = summaryView
            r.summaryView.visibility = if (summaryView.isNullOrEmpty()) View.GONE else View.VISIBLE
            if (switchView != null) {
                r.switchView.visibility = View.VISIBLE
                r.switchView.isChecked = switchView
                r.switchView.contentDescription = titleText
                r.switchView.setOnCheckedChangeListener { _, yes -> onChanged?.invoke(r, yes) }
                v.setOnClickListener { if (r.enabledFlag) r.switchView.toggle() }
            } else if (onPress != null) {
                v.setOnClickListener { if (r.enabledFlag) onPress(r) }
            } else {
                v.isClickable = false
            }
            container.addView(v)
            return r
        }

        /** Sets the description text (empty = hidden). */
        fun SettingRow.describe(textValue: String?) {
            summaryView.text = textValue
            summaryView.visibility = if (textValue.isNullOrEmpty()) View.GONE else View.VISIBLE
        }

        /** Shows a value on the right (for example "Present"). */
        fun SettingRow.showValue(textValue: String, colorValue: Int? = null) {
            valueNum.text = textValue
            valueNum.visibility = View.VISIBLE
            if (colorValue != null) valueNum.setTextColor(colorValue)
        }
    }

    /** Changes the switch state without calling the change callback. */
    fun setSilently(yes: Boolean, stateListener: (SettingRow, Boolean) -> Unit) {
        switchView.setOnCheckedChangeListener(null)
        switchView.isChecked = yes
        switchView.setOnCheckedChangeListener { _, v -> stateListener(this, v) }
    }
}
