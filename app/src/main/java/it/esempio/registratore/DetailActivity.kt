package it.esempio.registratore

import android.media.MediaPlayer
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import android.text.SpannableString
import android.text.Spanned
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.google.android.material.snackbar.Snackbar
import it.esempio.registratore.RecorderService.Phase
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Detail screen of a recording: playback, transcript (tap a sentence to hear it) and actions.
 */
class DetailActivity : BaseActivity() {

    companion object {
        /** Cover screen: how long a note stays visible after playback reaches it. */
        private const val NOTE_SHOWN_MS = 6_000L
        private const val STATE_POSITION = "posizione"
        private const val STATE_PLAYING = "in_riproduzione"
        private const val STATE_FILE = "file_in_ascolto"
        const val EXTRA_BASE = "base"
        const val EXTRA_SEARCH = "cerca"
    }

    /** [firstOne] and [lastOne]: the transcript pieces that make up the paragraph (-1 if none). */
    private class Paragraph(val tagLabel: String?, val startMs: Long, val textValue: String, val firstOne: Int = -1, val lastOne: Int = -1)

    private lateinit var recording: Library.Recording
    private lateinit var rootDir: View
    private lateinit var toolbar: MaterialToolbar
    private lateinit var banner: WorkBanner
    private lateinit var txtMessage: TextView
    private lateinit var cardPlayer: View
    private lateinit var btnPlay: com.google.android.material.button.MaterialButton
    private lateinit var zoomWaveform: WaveformZoom
    private lateinit var overviewWaveform: WaveformOverview
    private lateinit var positionBar: com.google.android.material.progressindicator.LinearProgressIndicator
    private lateinit var tabs: Tabs
    private lateinit var noteMarkers: NoteMarkers
    private lateinit var btnSpeed: com.google.android.material.button.MaterialButton
    /** Playback speed (kept for all recordings). */
    private var playbackSpeed = 1f
    private lateinit var txtPosition: TextView
    private lateinit var txtDuration: TextView
    private lateinit var audioGroup: MaterialButtonToggleGroup
    private lateinit var itemsList: RecyclerView
    private lateinit var emptyView: View
    private lateinit var txtEmpty: TextView
    private lateinit var btnTranscribe: MaterialButton
    private lateinit var cardOld: View
    private lateinit var txtOld: TextView

    private val paragraphAdapter = ParagraphAdapter()
    /** The notes card, at the top of the list (a single row: paragraph positions are shifted by 1). */
    private val notesAdapter = NotesAdapter()
    private var paragraphs: List<Paragraph> = emptyList()
    private var highlightedIndex = -1
    /** Cover screen of flip phones: compact layout, notes pop up only when playback reaches them. */
    private val compact by lazy { Compact.isOn(this) }
    private var coverNotes: List<Notes.Note> = emptyList()
    /** Large screens held upright: notes and marks sit in the transcript, at their point. */
    private val bigPortrait by lazy { findViewById<View>(R.id.verticaleGrande) != null }
    private var inlineNotes: List<Notes.Note> = emptyList()

    private var player: MediaPlayer? = null
    private var playingFile: File? = null
    /** When the file being played was written: if it changes (an edit), it must be reloaded. */
    private var playingFileStamp = 0L
    /** The stretches of the original kept in the edited version (null = same timings). */
    private var timeMap: List<LongRange>? = null
    private var draggingNow = false
    private var seenVersion = -1
    private var busyFlag = false
    private var lastMessage = ""
    /** Words searched on the main screen: they are highlighted in the text. */
    private var words: List<String> = emptyList()

    private val handler = Handler(Looper.getMainLooper())
    private val updatePositionTask = object : Runnable {
        override fun run() {
            val p = player
            if (p != null && p.isPlaying) {
                showPosition(p.currentPosition.toLong())
                handler.postDelayed(this, 40)   // often: the waveform scrolls smoothly
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val base = intent.getStringExtra(EXTRA_BASE)
        if (base == null) {
            finish()
            return
        }
        recording = Library.fromBase(this, base)
        words = Search.words(intent.getStringExtra(EXTRA_SEARCH).orEmpty())

        setContentView(if (Compact.isOn(this)) R.layout.activity_dettaglio_esterno else R.layout.activity_dettaglio)
        rootDir = findViewById(R.id.radice)
        applyInsets(rootDir)
        toolbar = findViewById(R.id.toolbar)
        toolbar.setNavigationOnClickListener { finish() }
        toolbar.setOnMenuItemClickListener { voice -> actionName(voice.itemId); true }
        banner = WorkBanner(
            rootDir,
            cancelJob = { command(RecorderService.ACTION_ABORT) },
            removeItem = { id -> service?.removeFromQueue(id) },
        )
        txtMessage = findViewById(R.id.txtMessaggio)
        cardPlayer = findViewById(R.id.cardPlayer)
        btnPlay = findViewById(R.id.btnPlay)
        zoomWaveform = findViewById(R.id.ondaZoom)
        overviewWaveform = findViewById(R.id.ondaPanoramica)
        positionBar = findViewById(R.id.barraPosizione)
        // The wave of the bar moves only while playing: when stopped, it's flat.
        barAmplitude = positionBar.waveAmplitude
        barSpeed = positionBar.waveSpeed
        positionBar.waveAmplitude = 0
        positionBar.waveSpeed = 0
        noteMarkers = findViewById(R.id.segniNote)
        noteMarkers.onTap = { n ->
            jumpTo(n.ms, begin = true)   // the marks are already in the timings of the file being played
            Snackbar.make(rootDir, n.textValue.ifBlank { getString(R.string.nota_senza_testo) }, Snackbar.LENGTH_SHORT).showUnlessCompact()
        }
        btnSpeed = findViewById(R.id.btnVelocita)
        playbackSpeed = getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE).getFloat("velocita", 1f)
        showSpeed()
        btnSpeed.setOnClickListener { chooseSpeed() }
        // Bar to move around when there is no waveform: tap or drag.
        positionBar.setOnTouchListener { v, e ->
            val durationValue = zoomWaveform.durationMs
            if (durationValue <= 0) return@setOnTouchListener false
            val ms = ((e.x / v.width.coerceAtLeast(1)).coerceIn(0f, 1f) * durationValue).toLong()
            when (e.actionMasked) {
                android.view.MotionEvent.ACTION_DOWN, android.view.MotionEvent.ACTION_MOVE -> {
                    v.parent?.requestDisallowInterceptTouchEvent(true)
                    draggingNow = true
                    txtPosition.text = Library.formatDuration(ms)
                    positionBar.setProgressCompat((ms * 1000 / durationValue).toInt(), false)
                }
                android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL -> {
                    draggingNow = false
                    jumpTo(ms, begin = false)
                }
            }
            true
        }
        txtPosition = findViewById(R.id.txtPosizione)
        txtDuration = findViewById(R.id.txtDurata)
        audioGroup = findViewById(R.id.gruppoAudio)
        itemsList = findViewById(R.id.lista)
        emptyView = findViewById(R.id.vuoto)
        txtEmpty = findViewById(R.id.txtVuoto)
        btnTranscribe = findViewById(R.id.btnTrascrivi)
        cardOld = findViewById(R.id.cardVecchia)
        txtOld = findViewById(R.id.txtVecchia)
        findViewById<View>(R.id.btnVediVecchia).setOnClickListener {
            recording.pendingVersion()?.let { showVersion(it) }
        }
        findViewById<View>(R.id.btnEliminaVecchia).setOnClickListener {
            recording.pendingVersion()?.let { deleteVersion(it) }
        }
        findViewById<View>(R.id.btnConservaVecchia).setOnClickListener {
            recording.pendingVersion()?.let { keepVersion(it) }
        }

        itemsList.layoutManager = LinearLayoutManager(this)
        itemsList.adapter = ConcatAdapter(notesAdapter, paragraphAdapter)
        // Large screens held upright: "Add note" sits in the transcript header.
        findViewById<View>(R.id.btnAggiungiNotaTesto)?.setOnClickListener {
            val hasAudio = recording.audio.exists()
            val ms = player?.takeIf { hasAudio }?.currentPosition?.toLong()?.let { toTextTime(it) } ?: -1L
            Notes.ask(this, { recording.base }, if (ms > 0) ms else -1L, null) { updateMarkers() }
        }
        findViewById<View>(R.id.btnIndietro).setOnClickListener { skipIt(-10_000) }
        findViewById<View>(R.id.btnAvanti).setOnClickListener { skipIt(10_000) }

        btnPlay.setOnClickListener { playPause() }
        btnTranscribe.setOnClickListener { askEngine(newOne = true) }
        audioGroup.addOnButtonCheckedListener { _, id, selectedItem ->
            if (!selectedItem) return@addOnButtonCheckedListener
            val newValue = when (id) {
                R.id.btnPulito -> recording.denoised
                R.id.btnModificata -> recording.editedFile ?: recording.audio
                else -> recording.audio
            }
            if (newValue != playingFile) switchAudio(newValue)
        }
        // Waveform: dragging shows the time, lifting the finger jumps there.
        for (o in listOf<WaveformBase>(zoomWaveform, overviewWaveform)) {
            o.drag = { ms ->
                draggingNow = true
                txtPosition.text = Library.formatDuration(ms)
                zoomWaveform.positionMs = ms
                overviewWaveform.positionMs = ms
            }
            o.go = { ms ->
                draggingNow = false
                jumpTo(ms, begin = false)
            }
        }
        tabs = Tabs(
            findViewById(R.id.schedaAudio), findViewById(R.id.schedaTesto),
            findViewById(R.id.vistaAudio), findViewById(R.id.vistaTesto), "dettaglio",
            together = findViewById<View>(R.id.dueColonne) != null,
        )
        zoomWaveform.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> overviewWaveform.visibleMs = zoomWaveform.visibleMs }

        reload()
        restorePlayback(savedInstanceState)
    }

    // Turning the phone recreates the screen: playback continues from the same point, same version, same state.
    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        val p = player
        outState.putLong(STATE_POSITION, p?.currentPosition?.toLong() ?: zoomWaveform.positionMs)
        outState.putBoolean(STATE_PLAYING, p?.isPlaying == true)
        playingFile?.let { outState.putString(STATE_FILE, it.absolutePath) }
    }

    private fun restorePlayback(state: Bundle?) {
        if (state == null || playingFile == null) return   // no audio to play
        val file = state.getString(STATE_FILE)?.let { File(it) }
        if (file != null && file.exists() && file != playingFile) {
            switchAudio(file)
            selectVersionButton(file)
        }
        val positionValue = state.getLong(STATE_POSITION, 0L)
        val playing = state.getBoolean(STATE_PLAYING, false)
        if (positionValue > 0 || playing) jumpTo(positionValue, begin = playing)
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        if (Compact.isOn(this)) {
            // Cover screen of flip phones: title, waveform, time and controls; the transcript comes back when it's opened.
            Compact.gone(this, R.id.gruppoAudio)
            toolbar.subtitle = null
        }
    }

    override fun onStop() {
        super.onStop()
        // With background playback on, the audio keeps going (the notification is already there).
        if (!(Setup.backgroundPlayback(this) && player?.isPlaying == true && !isFinishing)) {
            player?.let { if (it.isPlaying) it.pause() }
            updatePlayButton()
        }
        handler.removeCallbacksAndMessages(null)
    }

    override fun onStart() {
        super.onStart()
        updatePlayButton()
        if (player?.isPlaying == true) handler.post(updatePositionTask)
    }

    /** What the playback notification can do. */
    private val playbackControls = object : PlaybackService.Controls {
        override val title: String get() = if (::recording.isInitialized) recording.itemName else getString(R.string.app_name)
        override val isPlaying: Boolean get() = player?.isPlaying == true
        override val subtitle: String
            get() = if (!::recording.isInitialized) getString(R.string.app_name) else listOfNotNull(
                java.text.DateFormat.getDateInstance(java.text.DateFormat.MEDIUM).format(Date(recording.dateMs)),
                recording.folder.ifEmpty { null },
            ).joinToString(" · ")
        override val positionMs: Long get() = player?.currentPosition?.toLong() ?: 0L
        override val durationMs: Long get() = player?.duration?.toLong()?.takeIf { it > 0 } ?: 0L
        override val speed: Float get() = playbackSpeed
        override fun seekTo(ms: Long) {
            jumpTo(ms, begin = player?.isPlaying == true)
        }
        override fun toggle() {
            val p = player ?: return
            if (p.isPlaying) p.pause() else begin(p)
            updatePlayButton()
        }
        override fun pause() {
            player?.let { if (it.isPlaying) it.pause() }
            updatePlayButton()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        // When leaving the recording, the edited version (WAV, to edit it quickly) gets compressed.
        if (isFinishing && ::recording.isInitialized && recording.editedWav.exists() && !recording.wav.exists()) {
            command(RecorderService.ACTION_EDIT) {
                putExtra(RecorderService.EXTRA_BASE, recording.base)
                putExtra(RecorderService.EXTRA_OPERATION, RecorderService.OP_COMPRESS)
            }
        }
        waveformCancelled = true
        volumeLevel?.release()
        volumeLevel = null
        player?.release()
        player = null
        PlaybackService.stop(this)
    }

    // ------------------------------------------------------------------
    // Waveform and volume
    // ------------------------------------------------------------------

    private var peaks: ByteArray? = null
    private var waveformFile: File? = null
    @Volatile
    private var waveformCancelled = false
    /** Boosts the playback volume (lecture recordings are often quiet). */
    private var volumeLevel: android.media.audiofx.LoudnessEnhancer? = null

    /** Computes (only once, then it stays cached) the waveform of the file being played. */
    private fun loadWaveform(f: File) {
        if (f == waveformFile) return
        waveformFile = f
        // Already computed (almost always): right away, with no indicator and nothing jumping.
        zoomWaveform.detail = null
        overviewWaveform.detail = null
        Waveform.cached(this, f)?.takeIf { it.isNotEmpty() }?.let { p ->
            findViewById<View>(R.id.caricamentoOnda).visibility = View.GONE
            showWaveform(p)
            loadDetail(f)
            return
        }
        peaks = null
        zoomWaveform.peaks = null
        overviewWaveform.peaks = null
        // While computing: only the indicator (no flat waveform) and the bar to move around.
        zoomWaveform.statusMessage = null
        zoomWaveform.visibility = View.INVISIBLE
        overviewWaveform.visibility = View.INVISIBLE
        positionBar.visibility = View.VISIBLE
        Motion.reveal(findViewById(R.id.caricamentoOnda), true)
        val app = applicationContext
        Thread {
            val p = Waveform.computePeaks(app, f) { waveformCancelled }
            runOnUiThread {
                if (isDestroyed || waveformFile != f) return@runOnUiThread
                findViewById<View>(R.id.caricamentoOnda).visibility = View.GONE
                if (p == null) {
                    // The bar to move around stays; in the box, a message instead of the waveform.
                    zoomWaveform.statusMessage = getString(R.string.onda_non_disponibile)
                    Motion.reveal(zoomWaveform, true)
                    return@runOnUiThread
                }
                Motion.reveal(zoomWaveform, true)
                showWaveform(p)
                loadDetail(f)
            }
        }.start()
    }

    /**
     * The detailed waveform (peaks and volume every 5 ms): it replaces the normal one as soon as it's ready.
     * Computed only once, then it stays cached.
     */
    private fun loadDetail(f: File) {
        val app = applicationContext
        Thread {
            val d = Waveform.cachedDetail(app, f) ?: Waveform.computeDetail(app, f) { waveformCancelled || waveformFile != f }
            runOnUiThread {
                if (isDestroyed || waveformFile != f || d == null) return@runOnUiThread
                zoomWaveform.detail = d
                overviewWaveform.detail = d
            }
        }.start()
    }

    private fun showWaveform(p: ByteArray) {
        positionBar.visibility = View.GONE
        overviewWaveform.visibility = View.VISIBLE
        zoomWaveform.statusMessage = null
        zoomWaveform.visibility = View.VISIBLE
        peaks = p
        zoomWaveform.peaks = p
        overviewWaveform.peaks = p
        // The waveform tells the real duration (the player's one is wrong with some compressed files).
        val ms = p.size.toLong() * Waveform.MS_PER_VALUE
        if (zoomWaveform.durationMs <= 0 || kotlin.math.abs(zoomWaveform.durationMs - ms) > ms / 20) {
            setBarDuration(ms)
            txtDuration.text = "/ " + Library.formatDuration(ms)
        }
        updateMarkers()
        applyVolume()
    }

    private fun applyVolume() {
        val p = player ?: return
        try {
            val v = volumeLevel ?: android.media.audiofx.LoudnessEnhancer(p.audioSessionId).also { volumeLevel = it }
            val mb = Waveform.savedMb(peaks)
            v.setTargetGain(mb)
            v.enabled = true
            DebugLog.writeOut("playback", "volume +${mb / 100} dB")
        } catch (e: Exception) {
            DebugLog.reportError("playback", "volume boost failed", e)
        }
    }

    private fun releasePlayer() {
        volumeLevel?.release()
        volumeLevel = null
        player?.release()
        player = null
    }

    override fun onStateChanged() {
        val s = service ?: return
        banner.reveal(s, onlyFor = recording.base)
        val newBusy = s.phase == Phase.WORK && s.currentBase == recording.base
        if (newBusy != busyFlag) {
            busyFlag = newBusy
            updateMenu()
            updateEmptyState()
        }
        if (s.versionValue != seenVersion) {
            val firstTime = seenVersion == -1
            seenVersion = s.versionValue
            if (!firstTime) reload()
            // Show the outcome of jobs that finish while the detail screen is open.
            if (!firstTime && s.statusMessage.isNotBlank() && s.statusMessage != lastMessage) {
                lastMessage = s.statusMessage
                Snackbar.make(rootDir, s.statusMessage, Snackbar.LENGTH_LONG).showUnlessCompact()
            }
        }
    }

    // ------------------------------------------------------------------
    // Content
    // ------------------------------------------------------------------

    private fun reload() {
        val fmt = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())
        toolbar.title = recording.itemName
        updateMarkers()
        toolbar.subtitle = listOfNotNull(
            recording.folder.ifEmpty { null },
            fmt.format(Date(recording.dateMs)),
            if (recording.audio.exists()) Library.shortDuration(recording.durationMs) else null,
        ).joinToString(" · ")
        // Cover screen: only the title (the date and length don't fit next to the buttons).
        if (Compact.isOn(this)) toolbar.subtitle = null

        // Audio (if the file being played no longer exists, for example because it was compressed)
        if (playingFile?.exists() == false) {
            releasePlayer()
            playingFile = null
            waveformFile = null
            updatePlayButton()
        }
        val hasAudio = recording.audio.exists()
        cardPlayer.visibility = if (hasAudio) View.VISIBLE else View.GONE
        if (!hasAudio) tabs.choose(false, remember = false)
        // The versions: Original, Edited, Noise-free (buttons only if there is more than one).
        timeMap = Versions.timeMap(recording)
        val versions = Versions.availableVersions(recording)
        audioGroup.visibility = if (versions.size > 1 && !Compact.isOn(this)) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnOriginale).visibility = if (Versions.Kind.ORIGINAL in versions) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnModificata).visibility = if (Versions.Kind.EDITED in versions) View.VISIBLE else View.GONE
        findViewById<View>(R.id.btnPulito).visibility = if (Versions.Kind.DENOISED in versions) View.VISIBLE else View.GONE
        // If the file being played no longer exists (deleted, compressed, edited) go back to the current version.
        val callbacks = playingFile
        if (callbacks != null && (!callbacks.exists() || callbacks.lastModified() != playingFileStamp)) {
            releasePlayer()
            playingFile = null
            waveformFile = null
        }
        if (hasAudio && playingFile == null) {
            val f = recording.current
            playingFile = f
            playingFileStamp = f.lastModified()
            val durationValue = durationOf(f)
            setBarDuration(durationValue)
            txtDuration.text = "/ " + Library.formatDuration(durationValue)
            txtPosition.text = Library.formatDuration(0)
            updatePlayButton()
        }
        playingFile?.let { f ->
            selectVersionButton(f)
            loadWaveform(f)
        }

        updateHistory()

        // Transcript
        paragraphs = buildParagraphs()
        highlightedIndex = -1
        paragraphAdapter.notifyDataSetChanged()
        if (notesAdapter.itemCount > 0) notesAdapter.notifyItemChanged(0)
        updateEmptyState()
        updateMenu()

        // When coming from a search, show the first paragraph containing the searched words.
        if (words.isNotEmpty()) {
            val firstOne = paragraphs.indexOfFirst { Search.positions(Search.normalizeText(it.textValue), words).isNotEmpty() }
            if (firstOne >= 0) itemsList.post { (itemsList.layoutManager as LinearLayoutManager).scrollToPositionWithOffset(firstOne + notesAdapter.itemCount, 0) }
        }
    }

    private fun updateEmptyState() {
        val withoutText = paragraphs.isEmpty()
        emptyView.visibility = if (withoutText) View.VISIBLE else View.GONE
        txtEmpty.setText(
            when {
                busyFlag -> R.string.lavoro_in_corso_qui
                recording.audio.exists() -> R.string.non_trascritta
                else -> R.string.niente_da_mostrare
            }
        )
        btnTranscribe.visibility = if (withoutText && recording.audio.exists() && !busyFlag) View.VISIBLE else View.GONE
    }

    private fun buildParagraphs(): List<Paragraph> {
        val segments = if (recording.segments.exists()) Speakers.readSegments(recording.segments) else emptyList()
        if (segments.isEmpty()) {
            val t = if (recording.textValue.exists()) recording.textValue.readText().trim() else ""
            return if (t.isEmpty()) emptyList() else listOf(Paragraph(null, -1, t))
        }
        val labels = Speakers.readLabels(recording.roles).takeIf { it.size == segments.size }

        val resultValue = ArrayList<Paragraph>()
        var tagLabel: String? = null
        var startPos = 0L
        var lastEnd = 0L
        var firstOne = 0
        var lastOne = 0
        val sb = StringBuilder()
        fun dispose() {
            if (sb.isNotEmpty()) resultValue.add(Paragraph(tagLabel, startPos, sb.toString(), firstOne, lastOne))
            sb.clear()
        }
        for ((i, s) in segments.withIndex()) {
            val e = labels?.get(i)
            val newValue = sb.isEmpty() ||
                e != tagLabel ||
                (labels == null && (s.startMs - lastEnd > 2500 || sb.length > 500)) ||
                sb.length > 1500
            if (newValue) {
                dispose()
                tagLabel = e
                startPos = s.startMs
                firstOne = i
            } else {
                sb.append(' ')
            }
            sb.append(s.textValue)
            lastEnd = s.endMs
            lastOne = i
        }
        dispose()
        return resultValue
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    private fun preparePlayer(): MediaPlayer? {
        val existing = player
        if (existing != null) return existing
        val f = playingFile ?: return null
        return try {
            DebugLog.writeOut("playback", "opening ${f.name} · ${f.length()} bytes · header=${wavHeader(f)}")
            MediaPlayer().apply {
                setOnErrorListener { _, what, extraValue ->
                    DebugLog.writeOut("playback", "MediaPlayer error what=$what extra=$extraValue")
                    false
                }
                setDataSource(f.absolutePath)
                // Keeps the CPU awake while playing with the screen off (only if background playback is on).
                if (Setup.backgroundPlayback(this@DetailActivity)) setWakeMode(applicationContext, android.os.PowerManager.PARTIAL_WAKE_LOCK)
                prepare()
                DebugLog.writeOut("playback", "ready · duration ${duration} ms")
                setOnCompletionListener {
                    updatePlayButton()
                    showPosition(duration.toLong())
                }
            }.also {
                player = it
                applyVolume()
                // With some compressed files the player gets the duration wrong: keep the one already known, if any.
                val note = peaks?.let { pk -> pk.size.toLong() * Waveform.MS_PER_VALUE } ?: durationOf(f)
                val durationValue = if (note > 0 && kotlin.math.abs(it.duration - note) > note / 20) note else it.duration.toLong()
                setBarDuration(durationValue)
                txtDuration.text = "/ " + Library.formatDuration(durationValue)
            }
        } catch (e: Exception) {
            DebugLog.reportError("playback", "MediaPlayer failed", e)
            Snackbar.make(rootDir, getString(R.string.errore_generico, e.message ?: e.toString()), Snackbar.LENGTH_LONG).show()
            null
        }
    }

    /** The first bytes of the WAV file, for the log (format, sample rate, declared size). */
    private fun wavHeader(f: File): String = try {
        f.inputStream().use { input ->
            val h = ByteArray(44)
            val n = input.read(h)
            val bb = java.nio.ByteBuffer.wrap(h, 0, n).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            if (n < 44) "short ($n bytes)"
            else "${String(h, 0, 4)}/${String(h, 8, 4)} format=${bb.getShort(20)} channels=${bb.getShort(22)} " +
                "hz=${bb.getInt(24)} bits=${bb.getShort(34)} data=${bb.getInt(40)}"
        }
    } catch (e: Exception) {
        "unreadable: ${e.message}"
    }

    private fun playPause() {
        val p = preparePlayer() ?: return
        if (p.isPlaying) {
            p.pause()
        } else {
            begin(p)
        }
        updatePlayButton()
    }

    /** Starts at the chosen speed (changing the speed while stopped would make it start by itself). */
    private fun begin(p: MediaPlayer) {
        p.start()
        // Background playback: the notification (and the service that keeps the app alive) starts with
        // the playback, while the app is on screen (Android doesn't allow starting it later from the background).
        if (Setup.backgroundPlayback(this)) PlaybackService.start(this, playbackControls)
        if (playbackSpeed != 1f) {
            try {
                p.playbackParams = p.playbackParams.setSpeed(playbackSpeed)
            } catch (e: Exception) {
                DebugLog.reportError("playback", "speed not set", e)
            }
        }
        handler.post(updatePositionTask)
    }

    private fun showSpeed() {
        btnSpeed.contentDescription = getString(R.string.velocita) + " " + formatSpeed(playbackSpeed)
    }

    private fun formatSpeed(v: Float) = "×" + (if (v == v.toInt().toFloat()) v.toInt().toString() else "%.2f".format(v).trimEnd('0').replace('.', ','))

    /** There is also the noise-free version: which one to edit? */
    private fun chooseVersionToEdit() {
        val hasEdited = recording.editedFile != null
        // Starting from the noise-free copy replaces the edits made so far, unless the copy was made from them.
        val replacesEdits = hasEdited && !recording.denoisedFromEdited
        Sheet.reveal(
            this, getString(R.string.modifica_quale), getString(R.string.modifica_quale_desc),
            listOf(
                if (hasEdited) Sheet.Item(R.drawable.ic_modifica, getString(R.string.audio_modificata), getString(R.string.modifica_da_modificata_desc)) {
                    EditActivity.openScreen(this, recording.base)
                } else Sheet.Item(R.drawable.ic_onda, getString(R.string.audio_originale), getString(R.string.modifica_da_originale_desc)) {
                    EditActivity.openScreen(this, recording.base)
                },
                Sheet.Item(
                    R.drawable.ic_rumore, getString(R.string.audio_pulito),
                    getString(if (replacesEdits) R.string.modifica_da_pulito_sostituisce_desc else R.string.modifica_da_pulito_desc),
                ) { startFromDenoised() },
            ),
        )
    }

    /** The noise-free copy becomes the version to edit (can be undone), then the edit screen opens. */
    private fun startFromDenoised() {
        val viewOf = layoutInflater.inflate(R.layout.dialogo_attesa, null)
        viewOf.findViewById<View>(R.id.barraAttesa).visibility = View.GONE
        val waitDialog = MaterialAlertDialogBuilder(this).setTitle(R.string.preparazione).setView(viewOf).setCancelable(false).show()
        val r = recording
        Thread {
            val reportError = try {
                Editing.startFromDenoised(applicationContext, r) { isFinishing }
                null
            } catch (e: Exception) {
                DebugLog.reportError("editing", "noise-free version not prepared", e)
                e
            }
            runOnUiThread {
                if (waitDialog.isShowing) waitDialog.dismiss()
                if (isDestroyed) return@runOnUiThread
                if (reportError != null) {
                    Toast.makeText(this, getString(R.string.errore_generico, reportError.message ?: reportError.toString()), Toast.LENGTH_LONG).show()
                } else {
                    releasePlayer()
                    playingFile = null
                    waveformFile = null
                    reload()
                    EditActivity.openScreen(this, r.base)
                }
            }
        }.start()
    }

    private fun chooseSpeed() {
        val valuesOf = listOf(0.5f, 1f, 1.5f, 2f, 3f)
        ExpressiveMenu.reveal(
            this, btnSpeed,
            valuesOf.map { v ->
                // Only the check mark on the selected one, no icon on the others.
                Sheet.Item(if (v == playbackSpeed) R.drawable.ic_check else 0, formatSpeed(v)) {
                    playbackSpeed = v
                    getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE).edit().putFloat("velocita", v).apply()
                    showSpeed()
                    player?.let { p ->
                        if (p.isPlaying) {
                            try {
                                p.playbackParams = p.playbackParams.setSpeed(v)
                            } catch (e: Exception) {
                                DebugLog.reportError("playback", "speed not set", e)
                            }
                        }
                    }
                }
            },
        )
    }

    /** The note marks above the small waveform (or above the bar). */
    private fun updateMarkers() {
        if (compact) coverNotes = Notes.readIn(recording.base)
        if (bigPortrait) {
            val fresh = Notes.readIn(recording.base).sortedBy { it.ms }
            if (fresh.map { it.ms to it.textValue } != inlineNotes.map { it.ms to it.textValue }) {
                inlineNotes = fresh
                if (::itemsList.isInitialized) paragraphAdapter.notifyDataSetChanged()
            }
        }
        if (!::noteMarkers.isInitialized) return
        noteMarkers.durationMs = zoomWaveform.durationMs
        noteMarkers.notes = if (recording.audio.exists()) Notes.readIn(recording.base).map { Notes.Note(toAudioTime(it.ms), it.textValue) } else emptyList()
    }

    /**
     * Cover screen: instead of the notes card (too big there), a small button appears over the waveform
     * for a few seconds when playback reaches a note; tapping it shows the text.
     */
    private fun showCoverNote(textMs: Long) {
        if (!compact) return
        val chip = findViewById<com.google.android.material.button.MaterialButton>(R.id.btnNotaEsterno) ?: return
        val note = coverNotes.lastOrNull { it.ms in (textMs - NOTE_SHOWN_MS)..textMs }
        if (note == null) {
            if (chip.visibility != View.GONE) chip.visibility = View.GONE
            return
        }
        if (chip.tag === note && chip.visibility == View.VISIBLE) return
        chip.tag = note
        chip.text = note.textValue.ifBlank { getString(R.string.nota_senza_testo) }.lineSequence().first()
        chip.visibility = View.VISIBLE
        chip.setOnClickListener {
            com.google.android.material.dialog.MaterialAlertDialogBuilder(this)
                .setTitle(getString(R.string.nota_alle, Library.formatDuration(note.ms)))
                .setMessage(note.textValue.ifBlank { getString(R.string.nota_senza_testo) })
                .setPositiveButton(android.R.string.ok, null)
                .setNeutralButton(R.string.nota_modifica) { _, _ ->
                    Notes.ask(this, { recording.base }, note.ms, note) { updateMarkers(); chip.tag = null }
                }
                .show()
        }
    }

    private fun jumpTo(ms: Long, begin: Boolean) {
        val p = preparePlayer() ?: return
        p.seekTo(ms, MediaPlayer.SEEK_CLOSEST)
        showPosition(ms)
        if (begin && !p.isPlaying) begin(p)
        updatePlayButton()
    }

    private fun switchAudio(newValue: File) {
        // Stay at the same point in the transcript (versions can have different timings if there are cuts).
        val positionValue = toTextTime(player?.currentPosition?.toLong() ?: 0L)
        val wasPlaying = player?.isPlaying == true
        releasePlayer()
        playingFile = newValue
        playingFileStamp = newValue.lastModified()
        val durationValue = durationOf(newValue)
        setBarDuration(durationValue)
        txtDuration.text = "/ " + Library.formatDuration(durationValue)
        loadWaveform(newValue)
        updateMarkers()
        if (wasPlaying || positionValue > 0) jumpTo(toAudioTime(positionValue), begin = wasPlaying)
        updatePlayButton()
    }

    private fun selectVersionButton(f: File) {
        val id = when (f) {
            recording.denoised -> R.id.btnPulito
            recording.audio -> R.id.btnOriginale
            else -> R.id.btnModificata
        }
        if (audioGroup.checkedButtonId != id) audioGroup.check(id)
    }

    /** The duration of the file being played (versions can have different durations). */
    private fun durationOf(f: File): Long = when (f) {
        recording.audio -> recording.originalDurationMs
        recording.denoised -> Wav.readIn(f)?.durationMs ?: recording.durationMs
        else -> recording.durationMs
    }

    /**
     * Does the file being played have the original's timings while the transcript follows the edited one's
     * (because cuts were made)? Then the times must be converted.
     */
    private fun originalTiming(): Boolean {
        if (timeMap == null) return false
        val f = playingFile ?: return false
        return f == recording.audio || (f == recording.denoised && !recording.denoisedFromEdited)
    }

    /** From the time of the file being played to the transcript time. */
    private fun toTextTime(ms: Long): Long = timeMap?.takeIf { originalTiming() }?.let { Versions.toEditedTime(it, ms) } ?: ms

    /** From the transcript time to the time of the file being played. */
    private fun toAudioTime(ms: Long): Long = timeMap?.takeIf { originalTiming() }?.let { Versions.toOriginalTime(it, ms) } ?: ms

    private fun setBarDuration(ms: Long) {
        zoomWaveform.durationMs = ms.coerceAtLeast(0)
        overviewWaveform.durationMs = ms.coerceAtLeast(0)
        if (::noteMarkers.isInitialized) noteMarkers.durationMs = ms.coerceAtLeast(0)
        overviewWaveform.visibleMs = zoomWaveform.visibleMs
    }

    private fun skipIt(deltaMs: Long) {
        val p = preparePlayer() ?: return
        val location = (p.currentPosition + deltaMs).coerceIn(0, zoomWaveform.durationMs.coerceAtLeast(0))
        jumpTo(location, begin = false)
    }

    private fun updatePlayButton() {
        val playIt = player?.isPlaying == true
        // Only the icon changes: no button animation.
        btnPlay.setIconResource(if (playIt) R.drawable.ic_pausa else R.drawable.ic_play)
        btnPlay.contentDescription = getString(if (playIt) R.string.pausa else R.string.ascolta)
        setBarWaving(playIt)
        PlaybackService.refresh(this)
    }

    // The wavy bar (when there's no waveform): it flattens on pause and starts waving again on play.
    private var barAmplitude = 0
    private var barSpeed = 0
    private var barWaving = false
    private var barAnimator: android.animation.ValueAnimator? = null

    private fun setBarWaving(on: Boolean) {
        if (on == barWaving) return
        barWaving = on
        barAnimator?.cancel()
        if (on) positionBar.waveSpeed = barSpeed
        barAnimator = android.animation.ValueAnimator.ofInt(positionBar.waveAmplitude, if (on) barAmplitude else 0).apply {
            duration = 300
            addUpdateListener { positionBar.waveAmplitude = it.animatedValue as Int }
            doOnEnd { if (!barWaving) positionBar.waveSpeed = 0 }
            start()
        }
    }

    private inline fun android.animation.ValueAnimator.doOnEnd(crossinline action: () -> Unit) {
        addListener(object : android.animation.AnimatorListenerAdapter() {
            override fun onAnimationEnd(animation: android.animation.Animator) = action()
        })
    }

    private fun showPosition(ms: Long) {
        if (!draggingNow) {
            zoomWaveform.positionMs = ms
            overviewWaveform.positionMs = ms
            if (positionBar.visibility == View.VISIBLE && zoomWaveform.durationMs > 0) {
                positionBar.setProgressCompat((ms * 1000 / zoomWaveform.durationMs).toInt(), false)
            }
            txtPosition.text = Library.formatDuration(ms)
        }
        // Highlights the paragraph being played.
        val t = toTextTime(ms)
        showCoverNote(t)
        val indexValue = paragraphs.indexOfLast { it.startMs in 0..t }
        if (indexValue != highlightedIndex) {
            val oldValue = highlightedIndex
            highlightedIndex = indexValue
            if (oldValue >= 0) paragraphAdapter.notifyItemChanged(oldValue)
            if (indexValue >= 0) {
                paragraphAdapter.notifyItemChanged(indexValue)
                val lm = itemsList.layoutManager as LinearLayoutManager
                val row = indexValue + notesAdapter.itemCount   // the notes card comes first (not on the cover screen)
                if (compact) {
                    // Small screen: the paragraph always starts at the top, so its first line is never cut.
                    itemsList.stopScroll()
                    lm.startSmoothScroll(object : androidx.recyclerview.widget.LinearSmoothScroller(this) {
                        override fun getVerticalSnapPreference() = androidx.recyclerview.widget.LinearSmoothScroller.SNAP_TO_START
                    }.apply { targetPosition = row })
                } else if (row < lm.findFirstVisibleItemPosition() || row > lm.findLastVisibleItemPosition()) {
                    itemsList.smoothScrollToPosition(row)
                }
            }
        }
    }

    // ------------------------------------------------------------------
    // Actions
    // ------------------------------------------------------------------

    private fun updateMenu() {
        toolbar.menu.findItem(R.id.azione_cronologia)?.isVisible = recording.versions().isNotEmpty()
        toolbar.menu.findItem(R.id.azione_preferito)?.let {
            it.setIcon(if (recording.favorite) R.drawable.ic_stella_piena else R.drawable.ic_stella)
            it.setTitle(if (recording.favorite) R.string.togli_preferiti else R.string.aggiungi_preferiti)
        }
    }

    private fun busy(): Boolean = busyFlag || service?.busy(recording.base) == true

    private fun actionName(id: Int) {
        when (id) {
            R.id.azione_preferito -> {
                recording.setFavorite(!recording.favorite)
                updateMenu()
            }
            R.id.azione_altro -> showMoreActions()
            R.id.azione_cronologia -> showHistory()
        }
    }

    /** The sheet with all the actions, looking the same as the long-press one. */
    @Deprecated("startActivityForResult")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: android.content.Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Export.REQUEST_FOLDER) {
            Export.saveToFolder(this, if (resultCode == RESULT_OK) data?.data else null)
        }
    }

    private fun showMoreActions() {
        val hasAudio = recording.audio.exists()
        val free = !busy()
        val menuItems = listOf(
            Sheet.Item(R.drawable.ic_persone, getString(R.string.interlocutori), enabledFlag = hasAudio && recording.segments.exists() && free) {
                askSpeakers()
            },
            Sheet.Item(R.drawable.ic_persone, getString(R.string.togli_interlocutori), enabledFlag = recording.hasSpeakers && free) {
                Actions.askRemoveSpeakers(this, recording, busy()) {
                    reload()
                    Snackbar.make(rootDir, R.string.interlocutori_tolti, Snackbar.LENGTH_SHORT).showUnlessCompact()
                }
            },
            Sheet.Item(R.drawable.ic_rumore, getString(R.string.riduci_rumore), enabledFlag = hasAudio && free) {
                command(RecorderService.ACTION_DENOISE) { putExtra(RecorderService.EXTRA_BASE, recording.base) }
            },
            Sheet.Item(
                R.drawable.ic_trascrivi,
                getString(if (recording.hasTranscript()) R.string.trascrivi_di_nuovo else R.string.trascrivi),
                enabledFlag = hasAudio && free,
            ) { askEngine(newOne = !recording.hasTranscript()) },
            Sheet.Item(
                R.drawable.ic_cronologia, getString(R.string.cronologia),
                recording.versions().size.takeIf { it > 0 }?.let { resources.getQuantityString(R.plurals.n_versioni, it, it) },
                enabledFlag = recording.versions().isNotEmpty(),
            ) { showHistory() },
            Sheet.Item(R.drawable.ic_nota, getString(R.string.condividi_audio), enabledFlag = hasAudio) {
                Actions.shareAudio(this, recording, playingFile ?: recording.audio)
            },
            Sheet.Item(R.drawable.ic_testo, getString(R.string.condividi_testo), enabledFlag = recording.hasTranscript()) {
                Actions.shareText(this, recording)
            },
            Sheet.Item(R.drawable.ic_modifica, getString(R.string.modifica_titolo), enabledFlag = service?.isBusy(recording.base) != true) {
                Actions.askRename(this, recording, service) { newOne ->
                    releasePlayer()
                    playingFile = null
                    recording = newOne
                    reload()
                }
            },
            Sheet.Item(R.drawable.ic_cartella, getString(R.string.sposta_in), enabledFlag = service?.isBusy(recording.base) != true) {
                Actions.askMove(this, recording, service) { newOne ->
                    releasePlayer()
                    playingFile = null
                    recording = newOne
                    reload()
                }
            },
            Sheet.Item(R.drawable.ic_taglia, getString(R.string.modifica_audio), enabledFlag = hasAudio && free) {
                if (recording.denoised.exists()) chooseVersionToEdit() else EditActivity.openScreen(this, recording.base)
            },
            Sheet.Item(
                R.drawable.ic_versioni, getString(R.string.versioni_audio),
                Versions.availableVersions(recording).joinToString(" · ") { Actions.versionLabel(this, it) },
                enabledFlag = hasAudio,
            ) {
                Actions.showVersions(this, recording, busy()) {
                    releasePlayer()
                    playingFile = null
                    waveformFile = null
                    reload()
                }
            },
            Sheet.Item(R.drawable.ic_duplica, getString(R.string.duplica), enabledFlag = service?.isBusy(recording.base) != true) {
                Actions.duplicate(this, recording) { copyFile ->
                    startActivity(android.content.Intent(this, DetailActivity::class.java).putExtra(EXTRA_BASE, copyFile.base))
                }
            },
            Sheet.Item(R.drawable.ic_esporta, getString(R.string.esporta), enabledFlag = hasAudio) {
                Export.ask(this, recording)
            },
            Sheet.Item(R.drawable.ic_statistiche, getString(R.string.statistiche_volume), enabledFlag = hasAudio) {
                VolumeStats.reveal(this, recording)
            },
            Sheet.Item(R.drawable.ic_tipo, getString(R.string.cambia_tipo), enabledFlag = hasAudio && free) {
                Actions.askType(this, recording, service) { reload() }
            },
            Sheet.Item(R.drawable.ic_unisci, getString(R.string.unisci), enabledFlag = hasAudio && free) {
                Actions.askMerge(this, recording, service) { merged ->
                    releasePlayer()
                    playingFile = null
                    waveformFile = null
                    recording = merged
                    reload()
                }
            },
            Sheet.Item(R.drawable.ic_elimina, getString(R.string.elimina), dangerous = true, enabledFlag = free) {
                Actions.askDelete(this, recording, busy()) {
                    releasePlayer()
                    finish()
                }
            },
        )
        val still = toolbar.findViewById<View>(R.id.azione_altro) ?: toolbar
        ExpressiveMenu.reveal(this, still, menuItems)
    }

    /** Asks what to transcribe with: Parakeet (fast, on the phone) or the speech recognition service (Google). */
    private fun askEngine(newOne: Boolean) {
        val parakeet = Parakeet.available(this)
        val menuItems = ArrayList<String>()
        val engines = ArrayList<String>()
        if (parakeet) {
            menuItems.add(getString(R.string.motore_parakeet))
            engines.add(RecorderService.ENGINE_PARAKEET)
        }
        menuItems.add(getString(R.string.motore_servizio))
        engines.add(RecorderService.ENGINE_SERVICE)

        var choice = 0
        val dialogBox = MaterialAlertDialogBuilder(this)
            .setTitle(if (newOne) R.string.trascrivi_con else R.string.trascrivi_di_nuovo)
            .setSingleChoiceItems(menuItems.toTypedArray(), 0) { _, which -> choice = which }
            .setPositiveButton(R.string.trascrivi) { _, _ ->
                command(RecorderService.ACTION_TRANSCRIBE) {
                    putExtra(RecorderService.EXTRA_BASE, recording.base)
                    putExtra(RecorderService.EXTRA_ENGINE, engines[choice])
                }
            }
            .setNegativeButton(R.string.annulla, null)
        if (!newOne) dialogBox.setMessage(R.string.trascrivi_di_nuovo_spiegazione)
        dialogBox.show()
    }

    // ------------------------------------------------------------------
    // Transcript history
    // ------------------------------------------------------------------

    private val versionFormat = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())

    private fun engineName(m: String?): String? = when (m) {
        Library.ENGINE_PARAKEET -> getString(R.string.motore_nome_parakeet)
        Library.ENGINE_GOOGLE -> getString(R.string.motore_nome_google)
        Library.ENGINE_LIVE -> getString(R.string.motore_nome_dal_vivo)
        else -> null
    }

    /** "17 Nov 2026 · 09:30 · Google, live" */
    private fun versionDescription(v: Library.TranscriptVersion): String =
        listOfNotNull(versionFormat.format(Date(v.transcribedOn)), engineName(v.engine)).joinToString(" · ")

    /** The "previous transcript" box and the history button. */
    private fun updateHistory() {
        val v = recording.pendingVersion()
        Motion.reveal(cardOld, v != null)
        if (v != null) txtOld.text = getString(R.string.vecchia_spiegazione, versionDescription(v))
        updateMenu()
    }

    /**
     * All transcripts of this recording: the one in use at the top, then the previous ones
     * (including the one just replaced, which you haven't decided on yet), each with the model that made it.
     */
    private fun showHistory() {
        val versions = recording.versions()
        if (versions.isEmpty()) return
        val inUse = listOfNotNull(
            versionFormat.format(Date(recording.textValue.lastModified())),
            engineName(recording.info().getProperty("motore")),
        ).joinToString(" · ")
        val menuItems = listOf(
            Sheet.Item(R.drawable.ic_check, getString(R.string.versione_in_uso, inUse), getString(R.string.versione_in_uso_desc)) {},
        ) + versions.map { v ->
            val startPos = v.textToShow().replace(Regex("\\s+"), " ").trim().take(90)
            val details = listOfNotNull(if (v.undecided) getString(R.string.versione_da_decidere) else null, startPos.ifEmpty { null })
                .joinToString(" · ")
            Sheet.Item(R.drawable.ic_cronologia, versionDescription(v), details.ifEmpty { null }) { showVersion(v) }
        }
        Sheet.reveal(this, getString(R.string.cronologia), getString(R.string.cronologia_sottotitolo), menuItems)
    }

    /** Shows the text of a previous transcript. */
    private fun showVersion(v: Library.TranscriptVersion) {
        val m = (24 * resources.displayMetrics.density).toInt()
        val textValue = TextView(this).apply {
            text = Speakers.localizeText(this@DetailActivity, v.textToShow()).ifBlank { getString(R.string.niente_testo) }
            setTextIsSelectable(true)
            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
            setPadding(m, m / 3, m, m / 2)
        }
        val viewOf = ScrollView(this).apply { addView(textValue) }
        val dialogBox = MaterialAlertDialogBuilder(this)
            .setTitle(versionDescription(v))
            .setView(viewOf)
        if (v.undecided) {
            dialogBox
                .setPositiveButton(R.string.conserva) { _, _ -> keepVersion(v) }
                .setNegativeButton(R.string.elimina) { _, _ -> deleteVersion(v) }
                .setNeutralButton(R.string.chiudi, null)
        } else {
            dialogBox
                .setPositiveButton(R.string.chiudi, null)
                .setNegativeButton(R.string.elimina) { _, _ -> deleteVersion(v) }
                .setNeutralButton(R.string.ripristina) { _, _ -> restoreVersion(v) }
        }
        dialogBox.show()
    }

    private fun keepVersion(v: Library.TranscriptVersion) {
        v.keep()
        updateHistory()
        Snackbar.make(rootDir, R.string.vecchia_conservata, Snackbar.LENGTH_LONG).showUnlessCompact()
    }

    private fun deleteVersion(v: Library.TranscriptVersion) {
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.elimina_versione_titolo)
            .setMessage(getString(R.string.elimina_versione_spiegazione, versionDescription(v)))
            .setPositiveButton(R.string.elimina) { _, _ ->
                v.deleteIt()
                updateHistory()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** The chosen transcript becomes the current one; the current one goes into the history. */
    private fun restoreVersion(v: Library.TranscriptVersion) {
        if (busy()) {
            Snackbar.make(rootDir, R.string.occupata, Snackbar.LENGTH_LONG).showUnlessCompact()
            return
        }
        if (recording.restore(v)) {
            reload()
            Snackbar.make(rootDir, R.string.versione_ripristinata, Snackbar.LENGTH_LONG).showUnlessCompact()
        } else {
            Snackbar.make(rootDir, R.string.ripristino_non_riuscito, Snackbar.LENGTH_LONG).showUnlessCompact()
        }
    }

    private fun askSpeakers() {
        val menuItems = arrayOf(
            getString(R.string.tipo_lezione),
            getString(R.string.tipo_persone, 2),
            getString(R.string.tipo_persone, 3),
            getString(R.string.tipo_persone, 4),
            getString(R.string.tipo_persone, 5),
            getString(R.string.tipo_persone, 6),
            getString(R.string.tipo_automatico),
        )
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.chi_parla)
            .setItems(menuItems) { _, choice ->
                val people = when (choice) {
                    0 -> -1
                    menuItems.size - 1 -> 0
                    else -> choice + 1
                }
                command(RecorderService.ACTION_SPEAKERS) {
                    putExtra(RecorderService.EXTRA_BASE, recording.base)
                    putExtra(RecorderService.EXTRA_PEOPLE, people)
                }
            }
            .show()
    }

    // ------------------------------------------------------------------
    // Paragraph list
    // ------------------------------------------------------------------

    /** Material You colors: lecturer = primary color, contributions = tertiary color. */
    private fun labelColor(v: View, e: String): Int = MaterialColors.getColor(
        v,
        when {
            e == Speakers.TEACHER -> androidx.appcompat.R.attr.colorPrimary
            e == Speakers.QUESTION -> com.google.android.material.R.attr.colorTertiary
            else -> when (e.filter { it.isDigit() }.toIntOrNull()?.rem(4)) {
                1 -> androidx.appcompat.R.attr.colorPrimary
                2 -> com.google.android.material.R.attr.colorTertiary
                3 -> com.google.android.material.R.attr.colorSecondary
                else -> androidx.appcompat.R.attr.colorError
            }
        }
    )

    private fun highlight(v: View, textValue: String): CharSequence {
        if (words.isEmpty()) return textValue
        val location = Search.positions(Search.normalizeText(textValue), words)
        if (location.isEmpty()) return textValue
        val bgColor = MaterialColors.getColor(v, com.google.android.material.R.attr.colorPrimaryContainer)
        val colorValue = MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnPrimaryContainer)
        val s = SpannableString(textValue)
        for (r in location) {
            s.setSpan(BackgroundColorSpan(bgColor), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            s.setSpan(ForegroundColorSpan(colorValue), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        return s
    }

    /** Who speaks in this paragraph: lecturer or contribution. The app learns from the correction and fixes the rest. */
    private fun askCorrection(p: Paragraph) {
        if (busy()) {
            Toast.makeText(this, R.string.occupata, Toast.LENGTH_LONG).show()
            return
        }
        val isTeacher = p.tagLabel == Speakers.TEACHER
        val preview = p.textValue.take(80) + if (p.textValue.length > 80) "…" else ""
        Sheet.reveal(
            this, getString(R.string.correggi_chi_parla), "«$preview»",
            listOf(
                Sheet.Item(
                    R.drawable.ic_lezione, getString(R.string.correggi_docente),
                    jobDescription = if (isTeacher) getString(R.string.correggi_gia) else null,
                    enabledFlag = !isTeacher,
                ) { applyCorrection(p, 0) },
                Sheet.Item(
                    R.drawable.ic_persone, getString(R.string.correggi_intervento),
                    jobDescription = if (!isTeacher) getString(R.string.correggi_gia) else null,
                    enabledFlag = isTeacher,
                ) { applyCorrection(p, 1) },
            ),
        )
    }

    private fun applyCorrection(p: Paragraph, role: Int) {
        val r = recording
        Thread {
            val outcome = try {
                Speakers.fix(r, p.firstOne, p.lastOne, role)
            } catch (e: Exception) {
                DebugLog.reportError("speakers", "correction failed", e)
                null
            }
            runOnUiThread {
                if (isDestroyed) return@runOnUiThread
                Toast.makeText(
                    this,
                    when (outcome) {
                        true -> R.string.correzione_imparata
                        false -> R.string.correzione_solo_qui
                        null -> R.string.correzione_non_riuscita
                    },
                    Toast.LENGTH_LONG,
                ).show()
                reload()
            }
        }.start()
    }

    private inner class ParagraphAdapter : RecyclerView.Adapter<ParagraphAdapter.Row>() {
        inner class Row(v: View, val paragraph: View = v) : RecyclerView.ViewHolder(v) {
            val tagLabel: TextView = v.findViewById(R.id.etichetta)
            val timeValue: TextView = v.findViewById(R.id.tempo)
            val textValue: TextView = v.findViewById(R.id.testo)
            /** Large screens held upright: the notes and marks after this paragraph. */
            val notesBox: LinearLayout? = v.findViewById(R.id.noteParagrafo)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Row {
            val inflater = LayoutInflater.from(parent.context)
            val paragraph = inflater.inflate(R.layout.item_paragrafo, parent, false).also { Motion.pressable(it, 0.98f) }
            if (!bigPortrait) return Row(paragraph)
            // The paragraph, then its notes as separate rows (not inside the highlighted box).
            val wrapper = LinearLayout(parent.context).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = RecyclerView.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            wrapper.addView(paragraph)
            wrapper.addView(LinearLayout(parent.context).apply {
                id = R.id.noteParagrafo
                orientation = LinearLayout.VERTICAL
            }, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
            return Row(wrapper, paragraph)
        }

        private fun fillNotes(h: Row, positionValue: Int) {
            val box = h.notesBox ?: return
            box.removeAllViews()
            val from = if (positionValue == 0) Long.MIN_VALUE else paragraphs[positionValue].startMs
            val to = paragraphs.getOrNull(positionValue + 1)?.startMs ?: Long.MAX_VALUE
            val markWord = getString(R.string.segno)
            for (n in inlineNotes) {
                if (n.ms < from || n.ms >= to) continue
                val time = Library.formatDuration(n.ms.coerceAtLeast(0))
                val isMark = n.textValue.startsWith(markWord) && n.textValue.length <= markWord.length + 4
                val row = if (isMark) {
                    layoutInflater.inflate(R.layout.riga_segno_testo, box, false).also {
                        it.findViewById<TextView>(R.id.titoloSegnoTesto).text = getString(R.string.segno_alle_breve, n.textValue, time)
                    }
                } else {
                    layoutInflater.inflate(R.layout.riga_nota_testo, box, false).also {
                        it.findViewById<TextView>(R.id.titoloNotaTesto).text = getString(R.string.nota_alle_breve, time)
                        it.findViewById<TextView>(R.id.testoNotaTesto).text = n.textValue.ifBlank { getString(R.string.nota_senza_testo) }
                    }
                }
                row.setOnClickListener { Notes.ask(this@DetailActivity, { recording.base }, n.ms, n) { updateMarkers() } }
                box.addView(row)
            }
        }

        override fun getItemCount() = paragraphs.size

        override fun onBindViewHolder(h: Row, positionValue: Int) {
            val p = paragraphs[positionValue]
            if (p.tagLabel != null) {
                h.tagLabel.visibility = View.VISIBLE
                h.tagLabel.text = Speakers.displayName(this@DetailActivity, p.tagLabel)
                h.tagLabel.setTextColor(labelColor(h.tagLabel, p.tagLabel))
            } else {
                h.tagLabel.visibility = View.GONE
            }
            h.timeValue.visibility = if (p.startMs >= 0) View.VISIBLE else View.GONE
            h.timeValue.text = Library.formatDuration(p.startMs.coerceAtLeast(0))
            h.textValue.text = highlight(h.textValue, p.textValue)
            h.paragraph.isActivated = positionValue == highlightedIndex
            fillNotes(h, positionValue)
            h.paragraph.setOnClickListener {
                if (p.startMs >= 0 && recording.audio.exists()) jumpTo(toAudioTime(p.startMs), begin = true)
            }
            // Lecture mode: tapping the label (or long-pressing the paragraph) corrects who is speaking.
            val correctable = p.firstOne >= 0 && (p.tagLabel == Speakers.TEACHER || p.tagLabel == Speakers.QUESTION)
            h.tagLabel.setOnClickListener(if (correctable) View.OnClickListener { askCorrection(p) } else null)
            h.tagLabel.isClickable = correctable
            h.paragraph.setOnLongClickListener(if (correctable) View.OnLongClickListener { askCorrection(p); true } else null)
            // Screen readers: "Speaker: Lecturer", and what tap / long press do.
            h.tagLabel.contentDescription = p.tagLabel?.let { getString(R.string.a11y_chi_parla, it) }
            val canPlay = p.startMs >= 0 && recording.audio.exists()
            Accessibility.labelActions(
                h.paragraph,
                click = if (canPlay) getString(R.string.a11y_ascolta_da_qui) else null,
                longClick = if (correctable) getString(R.string.a11y_correggi_chi_parla) else null,
            )
            if (correctable) Accessibility.labelActions(h.tagLabel, click = getString(R.string.a11y_correggi_chi_parla))
        }
    }

    /** The notes card: notes can always be added, edited and removed, even during processing. */
    private inner class NotesAdapter : RecyclerView.Adapter<NotesAdapter.Tab>() {
        inner class Tab(v: View) : RecyclerView.ViewHolder(v) {
            val titleText: TextView = v.findViewById(R.id.titoloNote)
            val emptyOnes: TextView = v.findViewById(R.id.vuotoNote)
            val container: ViewGroup = v.findViewById(R.id.contenitoreNote)
            val addItem: View = v.findViewById(R.id.btnAggiungiNota)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Tab(LayoutInflater.from(parent.context).inflate(R.layout.item_note_intestazione, parent, false))

        // Not on the cover screen: there the notes pop up when playback reaches them.
        override fun getItemCount() = if (compact || bigPortrait) 0 else 1

        override fun onBindViewHolder(h: Tab, positionValue: Int) {
            val notes = Notes.readIn(recording.base)
            updateMarkers()
            h.titleText.text = if (notes.isEmpty()) getString(R.string.note)
            else resources.getQuantityString(R.plurals.n_note, notes.size, notes.size)
            h.emptyOnes.visibility = if (notes.isEmpty()) View.VISIBLE else View.GONE
            val hasAudio = recording.audio.exists()
            Notes.reveal(
                h.container, notes,
                onTap = { n -> Notes.ask(this@DetailActivity, { recording.base }, n.ms, n) { notifyItemChanged(0) } },
                play = if (hasAudio) { ms -> jumpTo(toAudioTime(ms), begin = true) } else null,
            )
            h.addItem.setOnClickListener {
                // If playing, the note is tied to the current position.
                val ms = player?.takeIf { hasAudio }?.currentPosition?.toLong()?.let { toTextTime(it) } ?: -1L
                Notes.ask(this@DetailActivity, { recording.base }, if (ms > 0) ms else -1L, null) { notifyItemChanged(0) }
            }
        }
    }
}
