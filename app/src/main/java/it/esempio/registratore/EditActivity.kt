package it.esempio.registratore

import android.content.Context
import android.content.Intent
import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.slider.Slider

/**
 * Audio editing, like in Audacity: select a stretch on the waveform (or with "Start here" and
 * "End here" while listening) and choose what to do. Long edits are done by the service in the background;
 * the result shows up in the recording's detail screen.
 */
class EditActivity : BaseActivity() {

    companion object {
        private const val EXTRA_BASE = "base"

        fun openScreen(ctx: Context, base: String) = ctx.startActivity(Intent(ctx, EditActivity::class.java).putExtra(EXTRA_BASE, base))
    }

    private lateinit var recording: Library.Recording
    private lateinit var waveform: WaveformSelection
    private lateinit var txtSelection: TextView
    private lateinit var txtPosition: TextView
    private lateinit var btnPlay: MaterialButton
    private lateinit var itemsList: LinearLayout
    private var player: MediaPlayer? = null
    private var durationValue = 0L
    private val handler = Handler(Looper.getMainLooper())
    private val stepForward = object : Runnable {
        override fun run() {
            val p = player ?: return
            val ms = p.currentPosition.toLong()
            // When playing the selection, stop at its end.
            if (stopAt > 0 && ms >= stopAt) {
                p.pause()
                stopAt = -1
                updatePlay()
            }
            waveform.positionMs = ms
            txtPosition.text = Library.formatDuration(ms)
            if (p.isPlaying) handler.postDelayed(this, 40)
        }
    }
    private var stopAt = -1L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = intent.getStringExtra(EXTRA_BASE) ?: return finish()
        recording = Library.fromBase(this, base)
        setContentView(R.layout.activity_montaggio)
        val rootDir: View = findViewById(R.id.radice)
        applyInsets(rootDir)
        val toolbar: MaterialToolbar = findViewById(R.id.toolbar)
        // Edits go into the "Edited" version: the original stays as it is.
        toolbar.subtitle = getString(if (recording.editedFile != null) R.string.montaggio_su_modificata else R.string.montaggio_su_originale, recording.itemName)
        toolbar.setNavigationOnClickListener { finish() }
        // Customize tools: order and which ones to show.
        toolbar.inflateMenu(R.menu.modifica)
        toolbar.setOnMenuItemClickListener { item ->
            if (item.itemId == R.id.menu_personalizza_strumenti) {
                EditTools.customize(this) { buildActions() }
                true
            } else false
        }
        waveform = findViewById(R.id.ondaSelezione)
        txtSelection = findViewById(R.id.txtSelezione)
        txtPosition = findViewById(R.id.txtPosizioneMontaggio)
        btnPlay = findViewById(R.id.btnPlayMontaggio)
        itemsList = findViewById(R.id.listaAzioni)

        durationValue = recording.durationMs
        waveform.durationMs = durationValue
        waveform.onSelectionChanged = { _, _ -> showSelection() }
        waveform.go = { ms -> jumpTo(ms) }
        findViewById<View>(R.id.btnInizioQui).setOnClickListener {
            val p = waveform.positionMs
            waveform.setRange(p, if (waveform.selTo > p) waveform.selTo else minOf(durationValue, p + 10_000))
        }
        findViewById<View>(R.id.btnFineQui).setOnClickListener {
            val p = waveform.positionMs
            waveform.setRange(if (waveform.selFrom in 0 until p) waveform.selFrom else maxOf(0, p - 10_000), p)
        }
        btnPlay.setOnClickListener { playOrStop() }
        txtPosition.text = Library.formatDuration(0)
        showSelection()

        // Waveform (usually already ready).
        val app = applicationContext
        Thread {
            // The detailed one first (it also prepares the normal one, needed for the silence estimates).
            val d = Waveform.computeDetail(app, recording.current) { isFinishing }
            val p = Waveform.computePeaks(app, recording.current) { isFinishing }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                findViewById<View>(R.id.caricamentoOnda).visibility = View.GONE
                if (p == null) {
                    waveform.statusMessage = getString(R.string.onda_non_disponibile)
                } else {
                    waveform.peaks = p
                    waveform.detail = d
                    if (durationValue <= 0) {
                        durationValue = p.size.toLong() * Waveform.MS_PER_VALUE
                        waveform.durationMs = durationValue
                    }
                }
            }
        }.start()
    }

    override fun onStart() {
        super.onStart()
        buildActions()
    }

    override fun onStop() {
        super.onStop()
        player?.pause()
        updatePlay()
    }

    override fun onDestroy() {
        super.onDestroy()
        handler.removeCallbacksAndMessages(null)
        player?.release()
        player = null
    }

    override fun onStateChanged() {
        buildActions()
    }

    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Export.REQUEST_FOLDER) {
            Export.saveToFolder(this, if (resultCode == RESULT_OK) data?.data else null)
        }
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    private fun preparePlayer(): MediaPlayer? {
        player?.let { return it }
        return try {
            MediaPlayer().apply {
                setDataSource(recording.current.absolutePath)
                prepare()
                setOnCompletionListener { updatePlay() }
            }.also { player = it }
        } catch (e: Exception) {
            DebugLog.reportError("editing", "player not started", e)
            null
        }
    }

    private fun playOrStop() {
        val p = preparePlayer() ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            // With a selection: play exactly that.
            if (waveform.selFrom >= 0 && waveform.selTo > waveform.selFrom) {
                val inside = waveform.positionMs in waveform.selFrom until waveform.selTo
                if (!inside) p.seekTo(waveform.selFrom.toInt())
                stopAt = waveform.selTo
            } else {
                stopAt = -1
            }
            p.start()
            handler.post(stepForward)
        }
        updatePlay()
    }

    private fun jumpTo(ms: Long) {
        txtPosition.text = Library.formatDuration(ms)
        player?.seekTo(ms.toInt())
    }

    private fun updatePlay() {
        Motion.switchIcon(btnPlay, if (player?.isPlaying == true) R.drawable.ic_pausa else R.drawable.ic_play)
        btnPlay.contentDescription = getString(if (player?.isPlaying == true) R.string.pausa else R.string.ascolta)
    }

    private fun showSelection() {
        txtSelection.text = if (waveform.selFrom >= 0 && waveform.selTo > waveform.selFrom) {
            getString(
                R.string.selezione_da_a,
                Library.formatDuration(waveform.selFrom), Library.formatDuration(waveform.selTo), Library.formatDuration(waveform.selTo - waveform.selFrom),
            )
        } else {
            getString(R.string.selezione_suggerimento)
        }
        // Actions are redrawn only when the selection appears or disappears (not on every finger movement).
        val valid = waveform.selFrom >= 0 && waveform.selTo - waveform.selFrom >= 200
        if (valid != validSelection) {
            validSelection = valid
            buildActions()
        }
    }
    private var validSelection = false

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private class EditAction(
        val key: String, val iconView: Int, val titleText: Int, val jobDescription: Int, val enabledFlag: Boolean = true,
        val dangerous: Boolean = false,
        /** Replaces the description (for example "Undo: Delete selection"). */
        val detail: String? = null,
        val doIt: () -> Unit,
    )

    private fun buildActions() {
        if (!::itemsList.isInitialized) return
        val sel = waveform.selFrom >= 0 && waveform.selTo - waveform.selFrom >= 200
        val busy = service?.isBusy(recording.base) == true
        val profile = NoiseProfile.readIn(this)
        itemsList.removeAllViews()

        section(
            R.string.sezione_taglio,
            listOf(
                EditAction("delete", R.drawable.ic_elimina, R.string.mod_elimina, R.string.mod_elimina_desc, sel) {
                    onConfirm(R.string.mod_elimina, getString(R.string.mod_elimina_conferma, Library.formatDuration(waveform.selTo - waveform.selFrom))) {
                        send(RecorderService.OP_DELETE, waveform.selFrom, waveform.selTo)
                    }
                },
                EditAction("keep", R.drawable.ic_ritaglia, R.string.mod_tieni, R.string.mod_tieni_desc, sel) {
                    onConfirm(R.string.mod_tieni, getString(R.string.mod_tieni_conferma)) {
                        send(RecorderService.OP_KEEP, waveform.selFrom, waveform.selTo)
                    }
                },
                EditAction("split", R.drawable.ic_dividi, R.string.mod_dividi, R.string.mod_dividi_desc, durationValue > 3_000) {
                    if (waveform.positionMs !in 1_000..(durationValue - 1_000)) {
                        Toast.makeText(this, R.string.mod_dividi_punto, Toast.LENGTH_LONG).show()
                        return@EditAction
                    }
                    onConfirm(R.string.mod_dividi, getString(R.string.mod_dividi_conferma, Library.formatDuration(waveform.positionMs))) {
                        send(RecorderService.OP_SPLIT, waveform.positionMs, 0)
                    }
                },
                EditAction("silences", R.drawable.ic_silenzi, R.string.mod_silenzi, R.string.mod_silenzi_desc) { askSilences() },
                // Doesn't change the recording: only the selected stretch is exported.
                EditAction("export", R.drawable.ic_esporta, R.string.mod_esporta_selezione, R.string.mod_esporta_selezione_desc, sel) {
                    player?.pause()
                    updatePlay()
                    Export.askSelection(this, recording, waveform.selFrom, waveform.selTo)
                },
            ),
        )
        section(
            R.string.sezione_pulizia,
            listOf(
                EditAction(
                    "noise", R.drawable.ic_rumore, R.string.mod_rumore,
                    if (profile != null) R.string.mod_rumore_desc else R.string.mod_rumore_senza_profilo, profile != null,
                ) { effect(Effects.Kind.NOISE) },
                EditAction("profile", R.drawable.ic_profilo, R.string.mod_profilo, R.string.mod_profilo_desc, sel) {
                    send(RecorderService.OP_PROFILE, waveform.selFrom, waveform.selTo, dispose = false)
                    Toast.makeText(this, R.string.profilo_in_corso, Toast.LENGTH_SHORT).show()
                },
                EditAction("pen", R.drawable.ic_penna, R.string.mod_penna, R.string.mod_penna_desc) { effect(Effects.Kind.PEN) },
                EditAction("highpass", R.drawable.ic_filtro, R.string.mod_passa_alto, R.string.mod_passa_alto_desc) { effect(Effects.Kind.HIGH_PASS) },
                EditAction("deess", R.drawable.ic_modo_speech_bubble, R.string.mod_deess, R.string.mod_deess_desc) { effect(Effects.Kind.DEESS) },
                EditAction("dereverb", R.drawable.ic_modo_classical_building, R.string.mod_riverbero, R.string.mod_riverbero_desc) { effect(Effects.Kind.DEREVERB) },
            ),
        )
        section(
            R.string.sezione_volume,
            listOf(
                EditAction("compressor", R.drawable.ic_compressore, R.string.mod_compressore, R.string.mod_compressore_desc) { effect(Effects.Kind.COMPRESSOR) },
                EditAction("normalize", R.drawable.ic_normalizza, R.string.mod_normalizza, R.string.mod_normalizza_desc) { effect(Effects.Kind.NORMALIZE) },
                EditAction("amplify", R.drawable.ic_volume, R.string.mod_amplifica, R.string.mod_amplifica_desc) { askAmplify() },
                EditAction("eq", R.drawable.ic_equalizzatore, R.string.mod_eq, R.string.mod_eq_desc) { effect(Effects.Kind.VOICE_EQ) },
                EditAction("level", R.drawable.ic_persone, R.string.mod_livella, R.string.mod_livella_desc) { effect(Effects.Kind.LEVEL) },
                EditAction("fade", R.drawable.ic_onda, R.string.mod_dissolvenze, R.string.mod_dissolvenze_desc) { askFade() },
            ),
        )
        // Undo: the last edit, and the history to go back several steps at once.
        val history = if (Editing.hasBackup(recording)) Editing.history(recording) else emptyList()
        if (history.isNotEmpty()) {
            section(
                R.string.sezione_annulla,
                listOfNotNull(
                    EditAction(
                        "undo", R.drawable.ic_annulla, R.string.mod_annulla, R.string.mod_annulla_desc, dangerous = true,
                        detail = getString(R.string.annulla_cosa, stepName(history[0])),
                    ) {
                        onConfirm(R.string.mod_annulla, getString(R.string.mod_annulla_conferma)) {
                            send(RecorderService.OP_UNDO, 1, 0)
                        }
                    },
                    if (history.size > 1) EditAction(
                        "undo", R.drawable.ic_cronologia, R.string.cronologia_modifiche, R.string.cronologia_modifiche_desc,
                        detail = resources.getQuantityString(R.plurals.cronologia_passi, history.size, history.size),
                    ) { showHistory(history) } else null,
                ),
            )
        }
        if (busy) {
            for (i in 0 until itemsList.childCount) itemsList.getChildAt(i).alpha = 0.5f
        }
    }

    private fun section(titleText: Int, allActions: List<EditAction>) {
        // The user's order, without the hidden tools ("Undo" is always there); an empty section disappears.
        val hiddenOnes = EditTools.hidden(this)
        val actionsList = EditTools.arrange(this, allActions) { it.key }.filter { it.key == "undo" || it.key !in hiddenOnes }
        if (actionsList.isEmpty()) return
        itemsList.addView(TextView(this).apply {
            setText(titleText)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleSmall)
            setTextColor(MaterialColors.getColor(this, androidx.appcompat.R.attr.colorPrimary))
            val d = resources.displayMetrics.density
            setPadding((12 * d).toInt(), (20 * d).toInt(), 0, (8 * d).toInt())
        })
        val busy = service?.isBusy(recording.base) == true
        for ((i, a) in actionsList.withIndex()) {
            val row = layoutInflater.inflate(R.layout.riga_foglio, itemsList, false)
            Groups.bgColor(row, i, actionsList.size)
            row.findViewById<ImageView>(R.id.iconaVoce).setImageResource(a.iconView)
            row.findViewById<TextView>(R.id.testoVoce).setText(a.titleText)
            row.findViewById<TextView>(R.id.descrizioneVoce).apply {
                if (a.detail != null) text = a.detail else setText(a.jobDescription)
                visibility = View.VISIBLE
            }
            val activate = a.enabledFlag && !busy
            row.alpha = if (activate) 1f else 0.45f
            if (activate) {
                Motion.pressable(row)
                row.setOnClickListener { a.doIt() }
            }
            itemsList.addView(row)
        }
    }

    private fun onConfirm(titleText: Int, statusMessage: String, yes: () -> Unit) {
        MaterialAlertDialogBuilder(this)
            .setTitle(titleText)
            .setMessage(statusMessage + "\n\n" + getString(R.string.mod_si_annulla))
            .setPositiveButton(R.string.continua) { _, _ -> yes() }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun effect(kind: Effects.Kind, valueNum: Float = 0f) {
        val titles = mapOf(
            Effects.Kind.NOISE to R.string.mod_rumore, Effects.Kind.PEN to R.string.mod_penna,
            Effects.Kind.HIGH_PASS to R.string.mod_passa_alto, Effects.Kind.COMPRESSOR to R.string.mod_compressore,
            Effects.Kind.NORMALIZE to R.string.mod_normalizza, Effects.Kind.AMPLIFY to R.string.mod_amplifica,
            Effects.Kind.VOICE_EQ to R.string.mod_eq, Effects.Kind.DEESS to R.string.mod_deess,
            Effects.Kind.LEVEL to R.string.mod_livella, Effects.Kind.DEREVERB to R.string.mod_riverbero,
            Effects.Kind.FADE to R.string.mod_dissolvenze,
        )
        onConfirm(titles[kind] ?: R.string.modifica_audio, getString(R.string.effetto_conferma)) {
            send(RecorderService.OP_EFFECT + kind.name, 0, 0, valueNum)
        }
    }

    private fun askAmplify() {
        val viewOf = layoutInflater.inflate(R.layout.dialogo_valore, null)
        val slider: Slider = viewOf.findViewById(R.id.sliderValore)
        val txt: TextView = viewOf.findViewById(R.id.txtValore)
        val explain: TextView = viewOf.findViewById(R.id.txtSpiegazioneValore)
        slider.valueFrom = -24f
        slider.valueTo = 24f
        slider.stepSize = 1f
        slider.value = 6f
        slider.contentDescription = getString(R.string.mod_amplifica)
        slider.setLabelFormatter { v -> getString(R.string.db, if (v > 0) "+${v.toInt()}" else v.toInt().toString()) }
        // The voice level now (the loudest 5% of the recording), to show where it would end up.
        val voiceDb = waveform.peaks?.takeIf { it.isNotEmpty() }?.let { Waveform.percentile(it, 0.95) / 255.0 * 80 - 80 }
        explain.visibility = View.VISIBLE
        fun after(v: Int) = voiceDb?.let { it + v }
        fun reveal() {
            val v = slider.value.toInt()
            val change = getString(R.string.db, if (v > 0) "+$v" else v.toString())
            val now = voiceDb
            txt.text = change
            explain.text = if (now != null) getString(R.string.volume_da_a, "%.0f".format(now), "%.0f".format(now + v))
            else getString(R.string.mod_amplifica_desc)
        }
        slider.addOnChangeListener { _, _, _ -> reveal() }
        reveal()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.mod_amplifica)
            .setView(viewOf)
            .setPositiveButton(R.string.continua) { _, _ ->
                val v = slider.value.toInt()
                fun apply() = send(RecorderService.OP_EFFECT + Effects.Kind.AMPLIFY.name, 0, 0, v.toFloat())
                // Too loud: the voice would go past -6 dB (squeezed by the limiter, it can distort),
                // or a very large boost (the background noise rises as much). Ask first, like the privacy notices.
                val result = after(v)
                if (v > 12 || (v > 0 && result != null && result > -6)) {
                    MaterialAlertDialogBuilder(this)
                        .setIcon(R.drawable.ic_avviso)
                        .setTitle(R.string.volume_alto_titolo)
                        .setMessage(
                            if (result != null) getString(R.string.volume_alto_testo, "+$v", "%.0f".format(result))
                            else getString(R.string.volume_alto_testo_senza, "+$v")
                        )
                        .setPositiveButton(R.string.volume_alto_procedi) { _, _ -> apply() }
                        .setNegativeButton(R.string.annulla, null)
                        .show()
                } else {
                    apply()
                }
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }


    /** The name of an edit in the history ("Delete selection", "De-esser", ...), from its OP_* code. */
    private fun stepName(step: Editing.Step): String {
        val op = step.operation
        val res = when {
            op == RecorderService.OP_DELETE -> R.string.mod_elimina
            op == RecorderService.OP_KEEP -> R.string.mod_tieni
            op == RecorderService.OP_SPLIT -> R.string.mod_dividi
            op == RecorderService.OP_SILENCES -> R.string.mod_silenzi
            op.startsWith(RecorderService.OP_EFFECT) -> when (runCatching { Effects.Kind.valueOf(op.removePrefix(RecorderService.OP_EFFECT)) }.getOrNull()) {
                Effects.Kind.NOISE -> R.string.mod_rumore
                Effects.Kind.PEN -> R.string.mod_penna
                Effects.Kind.HIGH_PASS -> R.string.mod_passa_alto
                Effects.Kind.COMPRESSOR -> R.string.mod_compressore
                Effects.Kind.NORMALIZE -> R.string.mod_normalizza
                Effects.Kind.AMPLIFY -> R.string.mod_amplifica
                Effects.Kind.VOICE_EQ -> R.string.mod_eq
                Effects.Kind.DEESS -> R.string.mod_deess
                Effects.Kind.LEVEL -> R.string.mod_livella
                Effects.Kind.DEREVERB -> R.string.mod_riverbero
                Effects.Kind.FADE -> R.string.mod_dissolvenze
                null -> R.string.modifica_audio
            }
            else -> R.string.modifica_audio
        }
        return getString(res)
    }

    /** The edit history: tap a step to go back to before it (all the later ones are undone too). */
    private fun showHistory(history: List<Editing.Step>) {
        val timeFormat = java.text.SimpleDateFormat("d MMM · HH:mm", java.util.Locale.getDefault())
        Sheet.reveal(
            this,
            getString(R.string.cronologia_modifiche),
            getString(R.string.cronologia_spiegazione),
            history.mapIndexed { i, step ->
                Sheet.Item(
                    if (i == 0) R.drawable.ic_annulla else R.drawable.ic_cronologia,
                    getString(R.string.cronologia_prima_di, stepName(step)),
                    listOf(
                        timeFormat.format(java.util.Date(step.timeMs)),
                        resources.getQuantityString(R.plurals.cronologia_annulla_n, i + 1, i + 1),
                    ).joinToString(" · "),
                ) {
                    onConfirm(R.string.cronologia_modifiche, resources.getQuantityString(R.plurals.cronologia_conferma, i + 1, i + 1)) {
                        send(RecorderService.OP_UNDO, (i + 1).toLong(), 0)
                    }
                }
            },
        )
    }

    /** Fades at the start and at the end: how long. */
    private fun askFade() {
        val viewOf = layoutInflater.inflate(R.layout.dialogo_valore, null)
        val slider: Slider = viewOf.findViewById(R.id.sliderValore)
        val txt: TextView = viewOf.findViewById(R.id.txtValore)
        val explain: TextView = viewOf.findViewById(R.id.txtSpiegazioneValore)
        slider.valueFrom = 0.5f
        slider.valueTo = 10f
        slider.stepSize = 0.5f
        slider.value = 2f
        explain.setText(R.string.dissolvenze_spiegazione)
        explain.visibility = View.VISIBLE
        slider.contentDescription = getString(R.string.mod_dissolvenze)
        slider.setLabelFormatter { v -> "%.1f s".format(v) }
        fun reveal() { txt.text = getString(R.string.dissolvenze_durata, "%.1f".format(slider.value)) }
        slider.addOnChangeListener { _, _, _ -> reveal() }
        reveal()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.mod_dissolvenze)
            .setView(viewOf)
            .setPositiveButton(R.string.continua) { _, _ ->
                send(RecorderService.OP_EFFECT + Effects.Kind.FADE.name, 0, 0, slider.value)
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun askSilences() {
        val viewOf = layoutInflater.inflate(R.layout.dialogo_valore, null)
        val slider: Slider = viewOf.findViewById(R.id.sliderValore)
        val txt: TextView = viewOf.findViewById(R.id.txtValore)
        val explain: TextView = viewOf.findViewById(R.id.txtSpiegazioneValore)
        slider.valueFrom = 1f
        slider.valueTo = 10f
        slider.stepSize = 0.5f
        slider.value = 2f
        explain.setText(R.string.silenzi_spiegazione)
        explain.visibility = View.VISIBLE
        slider.contentDescription = getString(R.string.mod_silenzi)
        // The value as screen readers read it (and as the bubble shows it): "2.5 s".
        slider.setLabelFormatter { v -> "%.1f s".format(v) }
        val peaks = waveform.peaks
        fun reveal() {
            val ms = (slider.value * 1000).toLong()
            val estimate = peaks?.let { p ->
                val kept = Editing.keptWithoutSilences(p, durationValue, ms)
                durationValue - kept.sumOf { it.last - it.first }
            }
            txt.text = if (estimate != null) getString(R.string.silenzi_stima, "%.1f".format(slider.value), Library.shortDuration(estimate))
            else getString(R.string.silenzi_soglia, "%.1f".format(slider.value))
        }
        slider.addOnChangeListener { _, _, _ -> reveal() }
        reveal()
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.mod_silenzi)
            .setView(viewOf)
            .setPositiveButton(R.string.continua) { _, _ ->
                send(RecorderService.OP_SILENCES, (slider.value * 1000).toLong(), 0)
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun send(operation: String, fromPos: Long, a: Long, valueNum: Float = 0f, dispose: Boolean = true) {
        if (service?.isBusy(recording.base) == true) {
            Toast.makeText(this, R.string.in_elaborazione_aspetta, Toast.LENGTH_LONG).show()
            return
        }
        player?.pause()
        command(RecorderService.ACTION_EDIT) {
            putExtra(RecorderService.EXTRA_BASE, recording.base)
            putExtra(RecorderService.EXTRA_OPERATION, operation)
            putExtra(RecorderService.EXTRA_FROM, fromPos)
            putExtra(RecorderService.EXTRA_TO, a)
            putExtra(RecorderService.EXTRA_VALUE, valueNum)
        }
        if (dispose) {
            Toast.makeText(this, R.string.modifica_in_corso, Toast.LENGTH_SHORT).show()
            finish()
        }
    }
}
