package it.esempio.registratore

import android.app.Activity
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.textfield.TextInputEditText
import com.google.android.material.textfield.TextInputLayout

/**
 * A recording mode, on a screen of its own, in two steps: name and icon (the same icons as
 * Android's Modes), then the settings: transcription, who is speaking, raw audio, noise-free copy.
 */
class ModeActivity : BaseActivity() {

    companion object {
        private const val EXTRA_ID = "modalita"

        /** [existing] null = new mode. */
        fun open(a: Activity, existing: Modes.Mode?) {
            a.startActivity(Intent(a, ModeActivity::class.java).apply { if (existing != null) putExtra(EXTRA_ID, existing.id) })
        }

        /** Asks before deleting a mode; [onDeleted] after it's gone, [onCancel] if not. */
        fun askDelete(a: Activity, mode: Modes.Mode, onDeleted: () -> Unit, onCancel: () -> Unit = {}) {
            var deleted = false
            MaterialAlertDialogBuilder(a)
                .setIcon(R.drawable.ic_elimina)
                .setTitle(a.getString(R.string.modo_elimina_titolo, mode.name))
                .setMessage(R.string.modo_elimina_testo)
                .setPositiveButton(R.string.elimina) { _, _ ->
                    deleted = true
                    Modes.delete(a, mode.id)
                    onDeleted()
                }
                .setNegativeButton(R.string.annulla, null)
                .setOnDismissListener { if (!deleted) onCancel() }
                .show()
        }
    }

    private var icon = "work"
    private var step = 0
    private var transcription = Modes.TRANSCRIBE_DEFAULT
    private var speakers = Modes.SPEAKERS_NONE
    private var raw = false
    private var denoise = false
    private var existing: Modes.Mode? = null

    private lateinit var toolbar: MaterialToolbar
    private lateinit var bar: LinearProgressIndicator
    private lateinit var stepName: View
    private lateinit var stepOptions: View
    private lateinit var nameField: TextInputLayout
    private lateinit var nameText: TextInputEditText
    private lateinit var btnBack: MaterialButton
    private lateinit var btnNext: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_modalita)
        applyInsets(findViewById(R.id.radice))
        val mode = Modes.find(this, intent.getStringExtra(EXTRA_ID))
        existing = mode

        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        if (mode != null) {
            toolbar.inflateMenu(R.menu.modalita)
            toolbar.setOnMenuItemClickListener {
                if (it.itemId == R.id.menu_elimina_modo) askDelete(this, mode, onDeleted = { finish() })
                true
            }
        }
        bar = findViewById(R.id.barraPassiModo)
        stepName = findViewById(R.id.passoNomeModo)
        stepOptions = findViewById(R.id.passoOpzioniModo)
        nameField = findViewById(R.id.campoNomeModo)
        nameText = findViewById(R.id.testoNomeModo)
        btnBack = findViewById(R.id.btnIndietroModo)
        btnNext = findViewById(R.id.btnAvantiModo)

        if (savedInstanceState == null) {
            icon = mode?.icon ?: "work"
            nameText.setText(mode?.name.orEmpty())
            transcription = mode?.transcription ?: Modes.TRANSCRIBE_DEFAULT
            speakers = mode?.speakers ?: Modes.SPEAKERS_NONE
            raw = mode?.raw ?: false
            denoise = mode?.denoise ?: false
        } else {
            icon = savedInstanceState.getString("icona") ?: "work"
            step = savedInstanceState.getInt("passo")
            transcription = savedInstanceState.getInt("trascrizione")
            speakers = savedInstanceState.getInt("interlocutori")
            raw = savedInstanceState.getBoolean("grezzo")
            denoise = savedInstanceState.getBoolean("pulita")
        }
        nameText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) { nameField.error = null }
        })
        nameText.setOnEditorActionListener { _, _, _ -> next(); true }

        buildIconGrid()
        buildOptions()
        btnBack.setOnClickListener { back() }
        btnNext.setOnClickListener { next() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        reveal(animated = false)
    }

    // ------------------------------------------------------------------
    // Steps
    // ------------------------------------------------------------------

    private fun reveal(animated: Boolean) {
        bar.setProgressCompat(step + 1, animated)
        toolbar.setTitle(
            if (step == 0) (if (existing == null) R.string.modo_nuova else R.string.modo_modifica) else R.string.modo_impostazioni
        )
        btnBack.visibility = if (step == 0) View.INVISIBLE else View.VISIBLE
        btnNext.setText(if (step == 0) R.string.avanti else R.string.salva)
        btnNext.setIconResource(if (step == 0) 0 else R.drawable.ic_check)
        val showing = if (step == 0) stepName else stepOptions
        val hiding = if (step == 0) stepOptions else stepName
        hiding.visibility = View.GONE
        showing.visibility = View.VISIBLE
        if (step == 1) {
            findViewById<ImageView>(R.id.iconaRiepilogoModo).setImageResource(Modes.iconRes(icon))
            findViewById<TextView>(R.id.nomeRiepilogoModo).text = nameText.text?.toString()?.trim()
        }
        if (animated) {
            // The new step slides in a little and fades in (like the initial setup).
            showing.alpha = 0f
            showing.translationX = (if (step == 1) 40 else -40) * resources.displayMetrics.density
            showing.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(Motion.EMPHASIZED).start()
        }
    }

    private fun next() {
        if (step == 0) {
            if (nameText.text?.toString()?.trim().isNullOrEmpty()) {
                nameField.error = getString(R.string.modo_nome_mancante)
                nameText.requestFocus()
                return
            }
            // Closes the keyboard before showing the settings.
            (getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager)
                .hideSoftInputFromWindow(nameText.windowToken, 0)
            step = 1
            reveal(animated = true)
        } else {
            save()
        }
    }

    private fun back() {
        if (step == 1) {
            step = 0
            reveal(animated = true)
        } else {
            finish()
        }
    }

    private fun save() {
        Modes.save(
            this,
            Modes.Mode(
                id = existing?.id ?: Modes.newId(),
                name = nameText.text?.toString()?.trim().orEmpty(),
                icon = icon,
                transcription = transcription,
                speakers = speakers,
                raw = raw,
                denoise = denoise,
            ),
        )
        finish()
    }

    // ------------------------------------------------------------------
    // Step 1: the icon grid, circles like in Settings › Modes
    // ------------------------------------------------------------------

    private fun buildIconGrid() {
        val preview = findViewById<ImageView>(R.id.iconaModoScelta)
        val grid = findViewById<LinearLayout>(R.id.grigliaIconeModo)
        val d = resources.displayMetrics.density
        val perRow = 6
        val cells = ArrayList<Pair<String, ImageView>>()
        fun paint() {
            preview.setImageResource(Modes.iconRes(icon))
            for ((key, iv) in cells) {
                val chosen = key == icon
                iv.backgroundTintList = ColorStateList.valueOf(
                    MaterialColors.getColor(iv, if (chosen) androidx.appcompat.R.attr.colorPrimary else com.google.android.material.R.attr.colorSurfaceContainerHighest)
                )
                iv.imageTintList = ColorStateList.valueOf(
                    MaterialColors.getColor(iv, if (chosen) com.google.android.material.R.attr.colorOnPrimary else com.google.android.material.R.attr.colorOnSurfaceVariant)
                )
                iv.isSelected = chosen
            }
        }
        Modes.ICONS.chunked(perRow).forEach { rowIcons ->
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            for ((key, res) in rowIcons) {
                val cell = FrameLayout(this)
                val iv = ImageView(this).apply {
                    setImageResource(res)
                    setBackgroundResource(R.drawable.sfondo_cerchio)
                    val pad = (12 * d).toInt()
                    setPadding(pad, pad, pad, pad)
                    contentDescription = key.replace('_', ' ')
                    setOnClickListener { icon = key; paint() }
                }
                cell.addView(iv, FrameLayout.LayoutParams((48 * d).toInt(), (48 * d).toInt(), Gravity.CENTER))
                row.addView(cell, LinearLayout.LayoutParams(0, (58 * d).toInt(), 1f))
                cells.add(key to iv)
            }
            repeat(perRow - rowIcons.size) { row.addView(View(this), LinearLayout.LayoutParams(0, 1, 1f)) }
            grid.addView(row)
        }
        paint()
    }

    // ------------------------------------------------------------------
    // Step 2: the settings, as cards (like the initial setup) and switch rows
    // ------------------------------------------------------------------

    private fun buildOptions() {
        fun cards(container: LinearLayout, options: List<Triple<Int, Int, Pair<Int, Int>>>, current: () -> Int, choose: (Int) -> Unit) {
            val views = ArrayList<Pair<MaterialCardView, Int>>()
            fun paint() {
                for ((v, valueNum) in views) {
                    v.isChecked = valueNum == current()
                    v.findViewById<RadioButton>(R.id.radioOpzione).isChecked = valueNum == current()
                }
            }
            for ((valueNum, iconRes, texts) in options) {
                val v = layoutInflater.inflate(R.layout.opzione_configurazione, container, false) as MaterialCardView
                v.findViewById<ImageView>(R.id.iconaOpzione).setImageResource(iconRes)
                v.findViewById<TextView>(R.id.titoloOpzione).setText(texts.first)
                v.findViewById<TextView>(R.id.testoOpzione).setText(texts.second)
                v.setOnClickListener { choose(valueNum); paint() }
                container.addView(v)
                views.add(v to valueNum)
            }
            paint()
        }
        cards(
            findViewById(R.id.scelteTrascrizioneModo),
            listOf(
                Triple(Modes.TRANSCRIBE_DEFAULT, R.drawable.ic_impostazioni, R.string.modo_trascrivi_predefinito to R.string.modo_trascrivi_predefinito_desc),
                Triple(Modes.TRANSCRIBE_LIVE, R.drawable.ic_trascrivi, R.string.modo_trascrivi_vivo to R.string.modo_trascrivi_vivo_desc),
                Triple(Modes.TRANSCRIBE_AFTER, R.drawable.ic_auto, R.string.modo_trascrivi_dopo to R.string.modo_trascrivi_dopo_desc),
                Triple(Modes.TRANSCRIBE_NONE, R.drawable.ic_onda, R.string.modo_trascrivi_mai to R.string.modo_trascrivi_mai_desc),
            ),
            { transcription }, { transcription = it },
        )
        cards(
            findViewById(R.id.scelteInterlocutoriModo),
            listOf(
                Triple(Modes.SPEAKERS_NONE, R.drawable.ic_mic, R.string.modo_interlocutori_no to R.string.modo_interlocutori_no_desc),
                Triple(Modes.SPEAKERS_LECTURE, R.drawable.ic_lezione, R.string.modo_interlocutori_lezione to R.string.modo_interlocutori_lezione_desc),
                Triple(Modes.SPEAKERS_INTERVIEW, R.drawable.ic_persone, R.string.modo_interlocutori_persone to R.string.modo_interlocutori_intervista_desc),
            ),
            { speakers }, { speakers = it },
        )
        val audio: LinearLayout = findViewById(R.id.opzioniAudioModo)
        SettingRow.addItem(
            audio, R.drawable.ic_onda, getString(R.string.modo_audio_grezzo_lungo), getString(R.string.modo_audio_grezzo_desc),
            switchView = raw, onChanged = { _, yes -> raw = yes },
        )
        SettingRow.addItem(
            audio, R.drawable.ic_rumore, getString(R.string.modo_copia_pulita_lungo), getString(R.string.modo_copia_pulita_desc),
            switchView = denoise, onChanged = { _, yes -> denoise = yes },
        )
        Groups.groupItems(audio)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString("icona", icon)
        outState.putInt("passo", step)
        outState.putInt("trascrizione", transcription)
        outState.putInt("interlocutori", speakers)
        outState.putBoolean("grezzo", raw)
        outState.putBoolean("pulita", denoise)
    }

    /** Nothing here depends on the recording in progress. */
    override fun onStateChanged() {}

}
