package it.esempio.registratore

import android.content.Intent
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.widget.ScrollView
import android.view.ViewGroup
import android.widget.TextView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.chip.Chip
import com.google.android.material.color.MaterialColors
import com.google.android.material.button.MaterialButton
import it.esempio.registratore.RecorderService.Phase
import java.io.File

/**
 * Screen of the ongoing recording: time, live transcript, pause, Stop and notes.
 * Title and folder can be changed while recording. You can leave: the recording continues.
 */
class RecordActivity : BaseActivity() {

    private lateinit var txtRec: TextView
    private lateinit var txtTime: TextView
    private lateinit var txtName: TextView
    private lateinit var txtNotice: TextView
    private lateinit var txtText: TextView
    private lateinit var txtPartial: TextView
    private lateinit var scroll: ScrollView
    private lateinit var fabStop: MaterialButton
    private lateinit var fabPause: MaterialButton
    private lateinit var fabNote: MaterialButton
    private lateinit var loader: View
    private lateinit var folderChip: Chip
    private lateinit var notesChip: Chip
    private lateinit var recDot: View
    /** So the notes file isn't re-read on every update. */
    private var seenNotes: Pair<String, Long>? = null
    private lateinit var toolbar: MaterialToolbar

    /** The recording shown: when it ends, its detail screen opens. */
    private var viewBase: String? = null
    private var lastText = ""
    /** The text scrolls down by itself, until you scroll back up to re-read. */
    private var follow = true
    /** The recording has ended and the screen is closing: do nothing more. */
    private var closedFlag = false
    private var openedOn = 0L

    private lateinit var liveWaveform: WaveformZoom
    private lateinit var tabs: Tabs

    private val handler = Handler(Looper.getMainLooper())
    /** The live waveform: updated only while the Audio tab is visible. */
    private var lastPeaks = 0L
    private var seenTime = -1L
    private var seenAt = 0L
    /**
     * On every screen frame (60-120 times per second) the waveform scrolls following the recording's
     * clock, so it moves continuously; new values are read every 50 ms.
     */
    private val updateWaveform = object : Runnable {
        override fun run() {
            val s = service
            if (s != null) {
                val now = SystemClock.elapsedRealtime()
                if (now - lastPeaks >= 50) {
                    lastPeaks = now
                    // Only the new part of the detailed waveform.
                    s.liveDetailSince(liveWaveform.detailSize)?.let { liveWaveform.appendDetail(it) }
                }
                // Audio arrives in blocks: between one block and the next, time is advanced with the clock.
                val real = s.recordingTimeMs()
                if (real != seenTime) {
                    seenTime = real
                    seenAt = now
                }
                val estimated = if (s.paused) real else real + (now - seenAt).coerceIn(0, 300)
                val ms = maxOf(estimated, liveWaveform.positionMs.takeIf { it <= real + 300 } ?: 0)
                liveWaveform.durationMs = ms
                liveWaveform.positionMs = ms
            }
            if (tabs.chosenAudio && !isFinishing) liveWaveform.postOnAnimation(this)
        }
    }
    private val clock = object : Runnable {
        override fun run() {
            service?.let { txtTime.text = Library.formatDuration(it.recordingTimeMs()) }
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cover screen of flip phones: its own layout (status, time, waveform, Mark / Pause / Stop).
        setContentView(if (Compact.isOn(this)) R.layout.activity_registra_esterno else R.layout.activity_registra)
        applyInsets(findViewById(R.id.radice))

        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        // Cover screen: no toolbar, a small back button next to the status.
        findViewById<View>(R.id.btnIndietroEsterno)?.setOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { showOptions(); true }
        txtRec = findViewById(R.id.txtRec)
        txtTime = findViewById(R.id.txtTempo)
        txtName = findViewById(R.id.txtNome)
        txtNotice = findViewById(R.id.txtAvviso)
        txtText = findViewById(R.id.txtTesto)
        txtPartial = findViewById(R.id.txtParziale)
        scroll = findViewById(R.id.scroll)
        loader = findViewById(R.id.caricamento)
        fabStop = findViewById(R.id.fabFerma)
        fabStop.setOnClickListener { service?.stopNow() }
        scroll.setOnScrollChangeListener { _, _, _, _, _ ->
            val contentBox = scroll.getChildAt(0)?.height ?: 0
            follow = contentBox - (scroll.height + scroll.scrollY) < 120
        }
        fabNote = findViewById(R.id.fabNota)
        folderChip = findViewById(R.id.chipCartella)
        notesChip = findViewById(R.id.chipNote)
        recDot = findViewById(R.id.puntoRec)
        txtName.setOnClickListener { rename() }
        folderChip.setOnClickListener { move() }
        notesChip.setOnClickListener { showNotes() }
        // Quick mark: a note at the current point; something can be written in it from the bottom notification.
        findViewById<View>(R.id.chipSegno).setOnClickListener {
            val s = service ?: return@setOnClickListener
            val base = s.currentBase ?: return@setOnClickListener
            val ms = s.recordingTimeMs()
            val n = Notes.readIn(base).count { it.textValue.startsWith(getString(R.string.segno)) } + 1
            val note = Notes.Note(ms, getString(R.string.segno_n, n))
            Notes.addItem(base, note)
            updateNotes(force = true)
            com.google.android.material.snackbar.Snackbar.make(it, getString(R.string.segnato_a, Library.formatDuration(ms)), com.google.android.material.snackbar.Snackbar.LENGTH_LONG)
                .setAction(R.string.scrivi) { _ ->
                    Notes.ask(this, { s.currentBase ?: base }, note.ms, note) { updateNotes(force = true) }
                }
                .showUnlessCompact()
        }
        fabNote.setOnClickListener {
            val s = service ?: return@setOnClickListener
            Notes.ask(this, { s.currentBase ?: viewBase.orEmpty() }, s.recordingTimeMs(), null) { updateNotes(force = true) }
        }
        liveWaveform = findViewById(R.id.ondaDalVivo)
        liveWaveform.live = true
        tabs = Tabs(
            findViewById(R.id.schedaAudio), findViewById(R.id.schedaTesto),
            findViewById(R.id.vistaAudio), findViewById(R.id.vistaTesto), "registra",
            together = findViewById<View>(R.id.dueColonne) != null,
        ) { audio ->
            liveWaveform.removeCallbacks(updateWaveform)
            if (audio) liveWaveform.postOnAnimation(updateWaveform)
        }
        fabPause = findViewById(R.id.fabPausa)
        fabPause.setOnClickListener {
            val s = service ?: return@setOnClickListener
            if (s.paused) s.resume() else s.pauseNow()
        }
    }

    override fun onStart() {
        super.onStart()
        openedOn = SystemClock.elapsedRealtime()
        handler.post(clock)
        if (tabs.chosenAudio) liveWaveform.postOnAnimation(updateWaveform)
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        liveWaveform.removeCallbacks(updateWaveform)
    }

    override fun onStateChanged() {
        if (closedFlag || isFinishing) return
        val s = service ?: return
        when (s.phase) {
            Phase.RECORDING, Phase.CLOSING -> {
                viewBase = s.currentBase
                val itemName = s.currentBase?.let { File(it).name }.orEmpty()
                txtName.text = itemName
                val folder = currentFolder()
                // Large screens held upright: the name (editable) takes the place of the title.
                toolbar.title = if (findViewById<View>(R.id.verticaleGrande) != null) "" else getString(R.string.registrazione)
                folderChip.text = if (folder.isEmpty()) getString(R.string.nessuna_cartella) else Folders.tagLabel(this, folder)
                updateNotes()
                // Without live transcription: only the waveform, no Transcript tab.
                val live = s.liveTranscription
                findViewById<View>(R.id.schede).visibility = if (live && !tabs.together) View.VISIBLE else View.GONE
                if (!live && !tabs.chosenAudio) tabs.choose(true, remember = false)

                val closing = s.phase == Phase.CLOSING
                txtRec.text = getString(
                    when {
                        closing -> R.string.stato_chiusura
                        s.paused -> R.string.in_pausa
                        else -> R.string.rec
                    }
                )
                txtRec.setTextColor(
                    MaterialColors.getColor(
                        txtRec,
                        if (s.paused || closing) com.google.android.material.R.attr.colorOnSurfaceVariant
                        else androidx.appcompat.R.attr.colorError,
                    )
                )
                recDot.visibility = if (s.paused || closing) View.GONE else View.VISIBLE
                // While the transcription is finishing: Expressive loading indicator.
                loader.visibility = if (closing) View.VISIBLE else View.GONE
                txtTime.alpha = if (s.paused) 0.5f else 1f
                fabStop.isEnabled = !closing
                fabStop.alpha = if (closing) 0.4f else 1f
                fabPause.isEnabled = !closing
                fabPause.alpha = if (closing) 0.4f else 1f
                Motion.switchIcon(fabPause, if (s.paused) R.drawable.ic_mic else R.drawable.ic_pausa)
                fabNote.isEnabled = !closing
                fabNote.alpha = if (closing) 0.4f else 1f
                fabPause.contentDescription = getString(if (s.paused) R.string.riprendi else R.string.metti_in_pausa)
                // Large screens: the buttons also have their name, which follows the state.
                if (!fabPause.text.isNullOrEmpty()) fabPause.text = fabPause.contentDescription

                txtNotice.text = s.statusMessage
                txtNotice.visibility = if (s.statusMessage.isBlank()) View.GONE else View.VISIBLE

                if (s.liveText != lastText || txtPartial.text.toString() != s.partial) {
                    if (s.liveText != lastText) {
                        lastText = s.liveText
                        txtText.text = s.liveText
                    }
                    txtPartial.text = s.partial
                    val emptyView = s.liveText.isEmpty() && s.partial.isEmpty()
                    txtText.hint = if (emptyView) getString(R.string.in_ascolto) else null
                    // New text is at the bottom: follow it, unless the user is re-reading further up.
                    if (follow) scroll.post { scroll.scrollTo(0, scroll.getChildAt(0)?.height ?: 0) }
                }
            }
            else -> {
                val base = viewBase
                if (base == null && SystemClock.elapsedRealtime() - openedOn < 2000) {
                    // The "record" command may not have reached the service yet: wait a moment.
                    handler.postDelayed({ if (service != null) onStateChanged() }, 300)
                    return
                }
                // Recording finished: open its detail screen (only once: the service notifies several times
                // in a row, and previously each notification opened another identical screen). If it didn't start, the reason
                // is shown by the main screen.
                closedFlag = true
                if (base != null) {
                    startActivity(Intent(this, DetailActivity::class.java).putExtra(DetailActivity.EXTRA_BASE, base))
                }
                finish()
            }
        }
    }

    // ------------------------------------------------------------------
    // Title, folder and notes during recording
    // ------------------------------------------------------------------

    private fun currentRecording(): Library.Recording? =
        service?.currentBase?.let { Library.fromBase(this, it) }

    /** "" if the recording isn't in a folder. */
    private fun currentFolder(): String {
        val dir = File(service?.currentBase ?: return "").parentFile ?: return ""
        return if (dir.absolutePath == Library.rootDir(this).absolutePath) "" else dir.name
    }

    private fun rename() {
        val recording = currentRecording() ?: return
        Actions.askRename(this, recording, service) { onStateChanged() }
    }

    private fun move() {
        val recording = currentRecording() ?: return
        Actions.askMove(this, recording, service) { onStateChanged() }
    }

    private fun showOptions() {
        val folder = currentFolder()
        val menuItems = listOfNotNull(
            Sheet.Item(R.drawable.ic_modifica, getString(R.string.modifica_titolo)) { rename() },
            Sheet.Item(R.drawable.ic_cartella, getString(R.string.sposta_in)) { move() },
            if (folder.isEmpty()) null
            else Sheet.Item(R.drawable.ic_modifica, getString(R.string.rinomina_cartella), Folders.tagLabel(this, folder)) {
                Actions.askRenameFolder(this, folder, service) { onStateChanged() }
            },
            Sheet.Item(R.drawable.ic_note, getString(R.string.aggiungi_nota)) { fabNote.performClick() },
            Sheet.Item(R.drawable.ic_note, getString(R.string.note), noteCount()) { showNotes() },
        )
        ExpressiveMenu.reveal(this, toolbar.findViewById(R.id.azione_altro) ?: toolbar, menuItems)
    }

    private fun noteCount(): String? {
        val n = service?.currentBase?.let { Notes.readIn(it).size } ?: 0
        return if (n == 0) getString(R.string.nessuna_nota) else resources.getQuantityString(R.plurals.n_note, n, n)
    }

    /** The "3 notes" chip: updated only when the notes file changes. */
    private fun updateNotes(force: Boolean = false) {
        val base = service?.currentBase ?: return
        val keyOf = base to Notes.file(base).lastModified()
        if (!force && keyOf == seenNotes) return
        seenNotes = keyOf
        val n = Notes.readIn(base).size
        notesChip.visibility = if (n > 0) View.VISIBLE else View.GONE
        notesChip.text = resources.getQuantityString(R.plurals.n_note, n, n)
    }

    /** The list of notes written so far: tapping one edits or deletes it. */
    private fun showNotes() {
        val s = service ?: return
        val base = s.currentBase ?: return
        val notes = Notes.readIn(base)
        val menuItems = notes.map { n ->
            Sheet.Item(
                R.drawable.ic_note, n.textValue,
                if (n.ms >= 0) getString(R.string.nota_al_minuto, Library.formatDuration(n.ms)) else null,
            ) {
                Notes.ask(this, { s.currentBase ?: base }, n.ms, n) { updateNotes(force = true) }
            }
        } + Sheet.Item(R.drawable.ic_aggiungi, getString(R.string.aggiungi_nota)) { fabNote.performClick() }
        Sheet.reveal(this, getString(R.string.note), noteCount(), menuItems)
    }
}
