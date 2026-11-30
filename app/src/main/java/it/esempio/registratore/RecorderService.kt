package it.esempio.registratore

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.net.Uri
import android.os.Binder
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.speech.RecognitionService
import androidx.core.app.NotificationCompat
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Foreground service: does all the app's work, even with the screen off.
 *  - records (the app uses the microphone and passes the audio to the speech recognition service) and transcribes live;
 *  - then, one after another, the "jobs": importing a file, transcribing it, reducing noise,
 *    telling the speakers apart.
 */
class RecorderService : Service() {

    enum class Phase { IDLE, RECORDING, CLOSING, WORK }

    /** Called (on the main thread) whenever something to show changes. */
    interface StateListener {
        fun onStateChanged()
    }

    inner class Link : Binder() {
        val service: RecorderService get() = this@RecorderService
    }

    private sealed class Job {
        /** To identify the job when it should be removed from the queue. */
        val id = counter++

        // "var": if the recording is renamed or moved while the job is queued, the job follows it.
        class Importer(val uri: Uri, var folder: String, val itemName: String) : Job()
        class Transcribe(var base: String, val engine: String = ENGINE_AUTO) : Job()
        class Denoise(var base: String) : Job()
        /** [ifNeeded]: queued automatically, so if there is no transcript it is skipped without notice. */
        class Speakers(var base: String, val people: Int, val ifNeeded: Boolean = false) : Job()
        class Compress(var base: String) : Job()
        /** Prepares the audio for another type: [raw] = uncompressed WAV (interview), otherwise 16 kHz WAV to compress. */
        class Convert(var base: String, val raw: Boolean) : Job()
        /** Audio edit (cut, split, silences, effects, noise profile, undo). */
        class Edit(var base: String, val operation: String, val fromPos: Long, val a: Long, val valueNum: Float) : Job()

        private companion object {
            var counter = 1L
        }
    }

    /** A pending job, as the screens show it. */
    class Queued(val id: Long, val jobDescription: String, val itemName: String)

    companion object {
        /** The running service (the widget reads the recording state from here). */
        @Volatile var active: RecorderService? = null
            private set

        /** How often the WAV header is updated while recording: after a crash at most this much is "unknown". */
        private const val HEADER_EVERY_MS = 5_000L

        const val ACTION_RECORD = "it.esempio.registratore.REGISTRA"
        const val ACTION_STOP = "it.esempio.registratore.FERMA"
        const val ACTION_PAUSE = "it.esempio.registratore.PAUSA"
        const val ACTION_RESUME = "it.esempio.registratore.RIPRENDI"
        const val ACTION_ABORT = "it.esempio.registratore.ANNULLA"
        /** Adds a mark ("Mark 3") at this point of the recording: from the notification and the widget. */
        const val ACTION_MARK = "it.esempio.registratore.SEGNO"
        /** New recording from the widget: no folder, the only category enabled or "Other". */
        const val ACTION_RECORD_WIDGET = "it.esempio.registratore.REGISTRA_WIDGET"
        const val ACTION_IMPORT = "it.esempio.registratore.IMPORTA"
        const val ACTION_TRANSCRIBE = "it.esempio.registratore.TRASCRIVI"
        const val ACTION_DENOISE = "it.esempio.registratore.PULISCI"
        const val ACTION_SPEAKERS = "it.esempio.registratore.INTERLOCUTORI"
        const val ACTION_CHANGE_TYPE = "it.esempio.registratore.CAMBIA_TIPO"
        const val ACTION_EDIT = "it.esempio.registratore.MODIFICA"
        const val EXTRA_OPERATION = "operazione"
        const val EXTRA_FROM = "da"
        const val EXTRA_TO = "a"
        const val EXTRA_VALUE = "valore"
        /** Operations of [ACTION_EDIT]; effects are "effetto:" + the name of an [Effects.Kind]. */
        const val OP_DELETE = "elimina"
        const val OP_KEEP = "tieni"
        const val OP_SPLIT = "dividi"
        const val OP_SILENCES = "silenzi"
        const val OP_PROFILE = "profilo"
        const val OP_UNDO = "annulla"
        const val OP_EFFECT = "effetto:"
        /** Compresses the edited version (when leaving the recording). */
        const val OP_COMPRESS = "comprimi"
        const val EXTRA_FOLDER = "cartella"
        const val EXTRA_BASE = "base"
        const val EXTRA_PEOPLE = "persone"
        const val EXTRA_ENGINE = "motore"
        const val EXTRA_TYPE = "tipo"
        /** The agenda event the recording started from (by pressing Record on a lecture). */
        const val EXTRA_AGENDA_EVENT = "evento_agenda"

        /** What to transcribe a file with: Parakeet if available, Parakeet, or the speech recognition service (Google). */
        const val ENGINE_AUTO = "automatico"
        const val ENGINE_PARAKEET = "parakeet"
        const val ENGINE_SERVICE = "servizio"

        const val PREFS = "impostazioni"
        const val KEY_SERVICE = "servizio"
        const val KEY_FOLDER = "cartella"
        /** false = Lecture mode is not offered when Record is pressed. */
        const val KEY_SHOW_LECTURE = "mostra_lezione"
        /** false = no transcription while recording (audio only). */
        const val KEY_LIVE_TRANSCRIPTION = "trascrizione_vivo"
        /** Without live transcription: transcribe automatically when the recording ends. */
        const val KEY_TRANSCRIBE_AFTER = "trascrivi_dopo"
        /** Who transcribes live: [ENGINE_PARAKEET] (on the phone) or [ENGINE_SERVICE] (Google or others). */
        const val KEY_LIVE_ENGINE = "motore_dal_vivo"
        /** Interview: don't tell speakers apart. (-1 = lecture, 0 = automatic, 2..8 = how many people) */
        const val PEOPLE_NONE = -2
        const val GOOGLE_PACKAGE = "com.google.android.tts"

        private const val SAMPLE_RATE = 16_000
        private const val BYTES_PER_MS = 32L      // 16 kHz, mono, 16 bit
        private const val AUDIO_BLOCK = 6400    // 200 ms at 16 kHz: few CPU wake-ups
        private const val RECORDING_HZ = 48_000  // interviews: high-quality raw audio
        private const val CHANNEL_ID = "lavoro"
        private const val NOTIFICATION_ID = 1

        /** The recognition service chosen in the settings (or Google's, or the first one found). */
        fun chosenService(ctx: Context): ComponentName? {
            val found = installedServices(ctx)
            val saved = ctx.getSharedPreferences(PREFS, MODE_PRIVATE).getString(KEY_SERVICE, null)
            return found.firstOrNull { it.flattenToString() == saved }
                ?: found.firstOrNull { it.packageName == GOOGLE_PACKAGE }
                ?: found.firstOrNull()
        }

        /**
         * Services that always open the microphone themselves and ignore the audio passed by the app:
         * with Cera (which records and passes the audio to them) they would only hear silence.
         */
        private val UNSUITABLE_SERVICES = setOf("dev.soupslurpr.transcribro")

        fun installedServices(ctx: Context): List<ComponentName> =
            ctx.packageManager.queryIntentServices(Intent(RecognitionService.SERVICE_INTERFACE), 0)
                .map { ComponentName(it.serviceInfo.packageName, it.serviceInfo.name) }
                .filter { it.packageName !in UNSUITABLE_SERVICES }
    }

    // --- state readable by the screens ---
    private val stateListeners = LinkedHashSet<StateListener>()
    var phase = Phase.IDLE
        private set
    /** The recording being worked on (path without extension). */
    var currentBase: String? = null
        private set
    /** What is being done, e.g. "Transcription" (for the progress bar). */
    var jobDescription = ""
        private set
    /** Progress of the current job, 0-100, or -1 if unknown. */
    var percent = -1
        private set
    /** Last message to show (job outcome, warnings, errors). */
    var statusMessage = ""
        private set
    var liveText = ""
        private set
    var partial = ""
        private set
    /** Incremented every time the files change: the screens reload the list. */
    var versionValue = 0
        private set
    val pendingJobs: Int get() = queue.size

    /** The pending jobs, in the order they will be done. */
    fun queued(): List<Queued> = queue.map { Queued(it.id, jobDescription(it), nameOf(it)) }

    /** Removes a job that hasn't started yet from the queue. */
    fun removeFromQueue(id: Long) {
        val l = queue.firstOrNull { it.id == id } ?: return
        queue.remove(l)
        if (l is Job.Importer) releasePermission(l.uri)
        notifyListeners()
    }

    /** true if the recording is in use: being recorded, current job or queued. */
    fun busy(base: String): Boolean =
        (phase != Phase.IDLE && currentBase == base) || queue.any { baseOf(it) == base }

    /**
     * true if a processing job is working on this very recording right now: its files are open
     * in another thread, so it can't be renamed or moved. During recording it can, though:
     * the audio keeps being written to the same file even if it's renamed.
     */
    fun isBusy(base: String): Boolean = phase == Phase.WORK && currentBase == base

    /** true if a processing job is working right now on something inside this folder. */
    fun folderBusy(dir: File): Boolean =
        phase == Phase.WORK && currentBase?.startsWith(dir.absolutePath + File.separator) == true

    /**
     * Call after renaming or moving a recording (or a whole folder):
     * the ongoing recording and the queued jobs follow the files.
     * Must be called on the main thread, like everything that uses currentBase.
     */
    fun pathChanged(oldValue: String, newValue: String) {
        fun follow(p: String): String = when {
            p == oldValue -> newValue
            p.startsWith(oldValue + File.separator) -> newValue + p.substring(oldValue.length)
            else -> p
        }
        currentBase?.let { currentBase = follow(it) }
        for (l in queue) when (l) {
            is Job.Transcribe -> l.base = follow(l.base)
            is Job.Denoise -> l.base = follow(l.base)
            is Job.Speakers -> l.base = follow(l.base)
            is Job.Compress -> l.base = follow(l.base)
            is Job.Convert -> l.base = follow(l.base)
            is Job.Edit -> l.base = follow(l.base)
            is Job.Importer -> {}
        }
        DebugLog.writeOut("paths", "${File(oldValue).name} → ${File(newValue).name}")
        versionValue++
        if (phase != Phase.IDLE) updateNotification()
        notifyListeners()
    }

    /** A folder was renamed: queued imports into that folder follow it. */
    fun renamedFolder(old: String, newOne: String) {
        for (l in queue) if (l is Job.Importer && l.folder == old) l.folder = newOne
    }

    private fun baseOf(l: Job): String? = when (l) {
        is Job.Importer -> null
        is Job.Transcribe -> l.base
        is Job.Denoise -> l.base
        is Job.Speakers -> l.base
        is Job.Compress -> l.base
        is Job.Convert -> l.base
        is Job.Edit -> l.base
    }

    private fun nameOf(l: Job): String = when (l) {
        is Job.Importer -> l.itemName
        else -> File(baseOf(l).orEmpty()).name
    }

    private fun jobDescription(l: Job): String = getString(
        when (l) {
            is Job.Importer -> R.string.desc_importazione
            is Job.Transcribe -> R.string.desc_trascrizione
            is Job.Denoise -> R.string.desc_pulizia
            is Job.Speakers -> R.string.desc_interlocutori
            is Job.Compress -> R.string.desc_compressione
            is Job.Convert -> R.string.desc_conversione
            is Job.Edit -> when {
                l.operation.startsWith(OP_EFFECT) -> R.string.desc_effetto
                l.operation == OP_PROFILE -> R.string.desc_profilo
                l.operation == OP_UNDO -> R.string.desc_annulla_modifica
                l.operation == OP_COMPRESS -> R.string.desc_compressione
                else -> R.string.desc_modifica
            }
        }
    )

    private fun releasePermission(uri: Uri) {
        try {
            contentResolver.releasePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: Exception) {
        }
    }

    fun recordingTimeMs(): Long = audioBytes * 1000 / (recordingHz * 2L)

    fun addListener(a: StateListener) {
        stateListeners.add(a)
    }

    fun removeListener(a: StateListener) {
        stateListeners.remove(a)
    }

    fun clearMessage() {
        statusMessage = ""
    }

    private val handler = Handler(Looper.getMainLooper())
    private lateinit var wakeLock: PowerManager.WakeLock
    private val queue = ArrayDeque<Job>()
    @Volatile private var cancelled = false
    private var jobStart = 0L

    // --- recording ---
    private var transcriber: LiveEngine? = null
    private val textValue = StringBuilder()
    private val segments = ArrayList<Speakers.Segment>()
    private var audioRecord: AudioRecord? = null
    /** The waveform of the ongoing recording (shown by the recording screen). */
    @Volatile
    private var liveWaveform: Waveform.Collector? = null

    /** The waveform recorded so far, or null if not recording. */
    fun livePeaks(): ByteArray? = liveWaveform?.snapshot()

    /** The detailed waveform recorded so far, from byte [from] on (only the new part). */
    fun liveDetailSince(from: Int): ByteArray? = liveWaveform?.detailSince(from)
    private var audioThread: Thread? = null
    @Volatile private var audioRunning = false
    /** Recording paused: the microphone is off and the time is stopped. */
    @Volatile var paused = false
        private set
    @Volatile private var audioBytes = 0L
    @Volatile private var recordingHz = SAMPLE_RATE
    private var recordingKind = Library.TYPE_OTHER
    /** The user mode of the current recording (Settings › Recording), or null for the built-in ones. */
    private var recordingMode: Modes.Mode? = null
    private var recordingPeople = PEOPLE_NONE
    /** The ongoing recording has live transcription (otherwise the screen shows only the waveform). */
    @Volatile var liveTranscription = true
        private set
    private var usedMicrophone: android.media.AudioDeviceInfo? = null

    // ------------------------------------------------------------------
    // Lifecycle
    // ------------------------------------------------------------------

    override fun onCreate() {
        super.onCreate()
        active = this
        wakeLock = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "registratore:lavoro")
            .apply { setReferenceCounted(false) }
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL_ID, getString(R.string.canale_notifiche), NotificationManager.IMPORTANCE_LOW)
        )
    }

    override fun onBind(intent: Intent?): IBinder = Link()

    /** Android 15 limits the time of background jobs: if the limit is reached, we stop. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        queue.clear()
        cancelJob()
        finishInput()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_RECORD -> record(
                intent.getStringExtra(EXTRA_FOLDER).orEmpty(),
                intent.getStringExtra(EXTRA_TYPE) ?: Library.TYPE_OTHER,
                intent.getStringExtra(EXTRA_AGENDA_EVENT),
                intent.getIntExtra(EXTRA_PEOPLE, PEOPLE_NONE),
            )
            ACTION_STOP -> stopNow()
            ACTION_PAUSE -> pauseNow()
            ACTION_RESUME -> resume()
            ACTION_ABORT -> cancelJob()
            ACTION_MARK -> addMark()
            ACTION_RECORD_WIDGET -> {
                if (phase != Phase.IDLE) {
                    // Already recording or busy (the service is already in the foreground).
                    android.widget.Toast.makeText(this, R.string.occupato, android.widget.Toast.LENGTH_SHORT).show()
                } else {
                    val categories = Setup.categories(this)
                    val kind = if (categories.size == 1) categories[0] else Library.TYPE_OTHER
                    record("", kind, fromWidget = true)
                }
            }
            ACTION_IMPORT -> intent.data?.let {
                addItem(Job.Importer(it, intent.getStringExtra(EXTRA_FOLDER).orEmpty(), Importer.originalName(this, it)))
            }
            ACTION_TRANSCRIBE -> intent.getStringExtra(EXTRA_BASE)?.let {
                addItem(Job.Transcribe(it, intent.getStringExtra(EXTRA_ENGINE) ?: ENGINE_AUTO))
            }
            ACTION_DENOISE -> intent.getStringExtra(EXTRA_BASE)?.let { addItem(Job.Denoise(it)) }
            ACTION_SPEAKERS -> intent.getStringExtra(EXTRA_BASE)?.let {
                addItem(Job.Speakers(it, intent.getIntExtra(EXTRA_PEOPLE, -1)))
            }
            ACTION_EDIT -> intent.getStringExtra(EXTRA_BASE)?.let {
                addItem(
                    Job.Edit(
                        it, intent.getStringExtra(EXTRA_OPERATION) ?: return@let,
                        intent.getLongExtra(EXTRA_FROM, 0), intent.getLongExtra(EXTRA_TO, 0), intent.getFloatExtra(EXTRA_VALUE, 0f),
                    )
                )
            }
            ACTION_CHANGE_TYPE -> intent.getStringExtra(EXTRA_BASE)?.let {
                changeType(it, intent.getStringExtra(EXTRA_TYPE) ?: Library.TYPE_OTHER, intent.getIntExtra(EXTRA_PEOPLE, PEOPLE_NONE))
            }
        }
        if (phase == Phase.IDLE && queue.isEmpty()) finishInput()
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        super.onDestroy()
        if (active === this) active = null
        cancelled = true
        if (phase == Phase.RECORDING || phase == Phase.CLOSING) {
            stopAudio()
            transcriber?.tearDown()
            transcriber = null
            saveTranscript()
        }
        handler.removeCallbacksAndMessages(null)
        if (wakeLock.isHeld) wakeLock.release()
    }

    private fun notifyListeners() {
        stateListeners.toList().forEach { it.onStateChanged() }
        RecordingWidget.refresh(this)
    }

    /** While recording: the widget's waveform moves (10 frames a second with the screen on). */
    private val widgetTicker = object : Runnable {
        override fun run() {
            if (phase != Phase.RECORDING) return
            // 10 frames a second (one bar each) while someone can see it; with the screen off only the state.
            val screenOn = getSystemService(android.os.PowerManager::class.java)?.isInteractive != false
            if (screenOn) RecordingWidget.frame(this@RecorderService) else RecordingWidget.refresh(this@RecorderService)
            handler.postDelayed(this, if (screenOn) 100 else 2_000)
        }
    }

    /**
     * The widget started the service with startForegroundService: Android requires it to go to the
     * foreground anyway, even if the recording can't start. It does, says why, and leaves.
     */
    private fun notStartedFromWidget() {
        android.widget.Toast.makeText(this, statusMessage, android.widget.Toast.LENGTH_LONG).show()
        if (foregroundColor(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)) finishInput()
    }

    /** A mark at the current point, numbered like the ones added from the recording screen. */
    private fun addMark() {
        val base = currentBase ?: return
        if (phase != Phase.RECORDING) return
        val n = Notes.readIn(base).count { it.textValue.startsWith(getString(R.string.segno)) } + 1
        val label = getString(R.string.segno_n, n)
        Notes.addItem(base, Notes.Note(recordingTimeMs(), label))
        DebugLog.writeOut("recording", "mark added at ${recordingTimeMs() / 1000} s (notification/widget)")
        android.widget.Toast.makeText(this, getString(R.string.widget_segno_aggiunto, label), android.widget.Toast.LENGTH_SHORT).show()
        versionValue++
        notifyListeners()
    }

    private fun foregroundColor(kind: Int): Boolean = try {
        startForeground(NOTIFICATION_ID, notificationOf(), kind)
        true
    } catch (e: Exception) {
        statusMessage = getString(R.string.err_primo_piano, e.toString())
        DebugLog.reportError("service", "startForeground failed (type $kind)", e)
        false
    }

    private fun notificationOf(): Notification {
        val openScreen = PendingIntent.getActivity(
            this, 0,
            Intent(this, if (phase == Phase.RECORDING) RecordActivity::class.java else MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val recordingNow = phase == Phase.RECORDING || phase == Phase.CLOSING
        val actionName = PendingIntent.getService(
            this, 1,
            Intent(this, RecorderService::class.java).setAction(if (recordingNow) ACTION_STOP else ACTION_ABORT),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val notificationText = when {
            recordingNow && paused -> getString(R.string.notifica_pausa)
            recordingNow -> getString(R.string.notifica_registrazione)
            percent >= 0 -> "$jobDescription… $percent%"
            else -> "$jobDescription…"
        }
        val pauseNow = PendingIntent.getService(
            this, 2,
            Intent(this, RecorderService::class.java).setAction(if (paused) ACTION_RESUME else ACTION_PAUSE),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notifica)
            .setContentTitle(currentBase?.let { File(it).name } ?: getString(R.string.app_name))
            .setContentText(notificationText)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setSilent(true)
            .setContentIntent(openScreen)
        if (phase == Phase.RECORDING) {
            val mark = PendingIntent.getService(
                this, 3,
                Intent(this, RecorderService::class.java).setAction(ACTION_MARK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            builder.addAction(0, getString(R.string.segno), mark)
            builder.addAction(0, getString(if (paused) R.string.riprendi else R.string.metti_in_pausa), pauseNow)
        }
        return builder
            .addAction(0, getString(if (recordingNow) R.string.ferma else R.string.annulla), actionName)
            .build()
    }

    private fun updateNotification() {
        try {
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notificationOf())
        } catch (_: SecurityException) {
        }
    }

    /** Nothing more to do: the service leaves the foreground and shuts down as soon as the screens close. */
    private fun finishInput() {
        handler.removeCallbacks(widgetTicker)
        phase = Phase.IDLE
        currentBase = null
        jobDescription = ""
        percent = -1
        if (wakeLock.isHeld) wakeLock.release()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        notifyListeners()
    }

    // ------------------------------------------------------------------
    // Recording
    // ------------------------------------------------------------------

    private fun record(
        folder: String,
        requestedKind: String,
        agendaEvent: String? = null,
        people: Int = PEOPLE_NONE,
        fromWidget: Boolean = false,
    ) {
        if (phase != Phase.IDLE) {
            statusMessage = getString(R.string.occupato)
            notifyListeners()
            return
        }
        // A user mode records like the closest built-in type, with its own transcription choice.
        val mode = Modes.find(this, requestedKind)
        val kind = mode?.baseKind ?: requestedKind
        val prefs = getSharedPreferences(PREFS, MODE_PRIVATE)
        val live = when (mode?.transcription) {
            Modes.TRANSCRIBE_LIVE -> true
            Modes.TRANSCRIBE_AFTER, Modes.TRANSCRIBE_NONE -> false
            else -> prefs.getBoolean(KEY_LIVE_TRANSCRIPTION, true)
        }
        val withParakeet = live && prefs.getString(KEY_LIVE_ENGINE, ENGINE_SERVICE) == ENGINE_PARAKEET
        val service = if (live && !withParakeet) chosenService(this) else null
        if (live && !withParakeet && service == null) {
            statusMessage = getString(R.string.nessun_servizio)
            notifyListeners()
            if (fromWidget) notStartedFromWidget()
            return
        }
        if (withParakeet && !Parakeet.available(this)) {
            statusMessage = getString(R.string.err_parakeet_dal_vivo)
            notifyListeners()
            if (fromWidget) notStartedFromWidget()
            return
        }

        // Automatic name: "17-11-2026 09.30 - storia" inside the "storia" folder.
        val recordingStartMs = System.currentTimeMillis()
        val folderName = Library.cleanName(folder)
        val rootDir = Library.rootDir(this)
        val dir = if (folderName.isEmpty()) rootDir else File(rootDir, folderName)
        dir.mkdirs()
        val data = SimpleDateFormat("dd-MM-yyyy HH.mm", Locale.ITALY).format(Date())
        val base = File(dir, Library.freeName(dir, if (folderName.isEmpty()) data else "$data - $folderName")).absolutePath

        phase = Phase.RECORDING
        currentBase = base
        jobDescription = getString(R.string.desc_registrazione)
        percent = -1
        statusMessage = ""
        textValue.clear()
        segments.clear()
        liveText = ""
        partial = ""
        audioBytes = 0
        paused = false
        recordingKind = kind
        recordingMode = mode
        recordingPeople = people
        liveTranscription = live
        // Always at 48 kHz: the saved audio keeps the high frequencies of the voice too. Live transcription
        // gets a 16 kHz copy (which is what it needs).
        recordingHz = RECORDING_HZ

        if (!foregroundColor(ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)) {
            finishInput()
            return
        }
        wakeLock.acquire(6 * 60 * 60 * 1000L)

        val tr: LiveEngine? = when {
            withParakeet -> ParakeetLive(this, liveListener)
            service != null -> Transcriber(this, service, fromFileSource = false, clockMs = { recordingTimeMs() }, callbacks = liveListener)
            else -> null
        }
        transcriber = tr
        var started = startAudio(File("$base.wav"), tr)
        if (!started && recordingHz != SAMPLE_RATE) {
            // The microphone doesn't accept 48 kHz: fall back to 16 kHz.
            DebugLog.writeOut("recording", "$recordingHz Hz not available, using $SAMPLE_RATE Hz")
            recordingHz = SAMPLE_RATE
            started = startAudio(File("$base.wav"), tr)
        }
        if (!started) {
            statusMessage = getString(R.string.err_microfono)
            DebugLog.writeOut("recording", "AudioRecord not available")
            transcriber = null
            finishInput()
            return
        }
        tr?.begin()
        Library.fromBase(this, base).setInfo("tipo", kind)
        if (mode != null) Library.fromBase(this, base).setInfo("modalita", mode.id)
        if (kind == Library.TYPE_INTERVIEW) Library.fromBase(this, base).setInfo("persone", people.toString())
        if (tr != null) Library.fromBase(this, base).setInfo("motore", if (withParakeet) Library.ENGINE_PARAKEET else Library.ENGINE_LIVE)
        Library.fromBase(this, base).setInfo("inizio", recordingStartMs.toString())
        // This way the agenda links it to that lecture whatever the time.
        if (!agendaEvent.isNullOrEmpty()) Library.fromBase(this, base).setInfo("evento_agenda", agendaEvent)
        DebugLog.writeOut(
            "recording",
            "started: ${File(base).name} · type=${DebugLog.typeName(kind)} · $recordingHz Hz · live=${if (withParakeet) "Parakeet" else service?.flattenToShortString() ?: "no (audio only)"} · " +
                "microphone=${usedMicrophone?.let { Microphones.keyOf(it) } ?: "phone"} · routed to=${audioRecord?.routedDevice?.let { "${it.type}/${it.productName}" }}"
        )
        versionValue++
        notifyListeners()
        handler.removeCallbacks(widgetTicker)
        handler.post(widgetTicker)
    }

    fun pauseNow() {
        if (phase != Phase.RECORDING || paused) return
        paused = true
        try {
            audioRecord?.stop()   // really turns the microphone off (the green dot disappears too)
        } catch (_: IllegalStateException) {
        }
        transcriber?.pauseNow()
        DebugLog.writeOut("recording", "paused at ${recordingTimeMs() / 1000} s")
        updateNotification()
        notifyListeners()
    }

    fun resume() {
        if (phase != Phase.RECORDING || !paused) return
        try {
            audioRecord?.startRecording()
        } catch (e: IllegalStateException) {
            DebugLog.reportError("recording", "microphone resume failed", e)
        }
        paused = false
        transcriber?.resume()
        DebugLog.writeOut("recording", "resumed at ${recordingTimeMs() / 1000} s")
        updateNotification()
        notifyListeners()
    }

    fun stopNow() {
        if (phase != Phase.RECORDING) return
        paused = false
        DebugLog.writeOut("recording", "stopped after ${recordingTimeMs() / 1000} s · transcriber active=${transcriber != null}")
        phase = Phase.CLOSING
        updateNotification()
        notifyListeners()
        stopAudio()
        val tr = transcriber
        if (tr != null) tr.finishInput() else recordingFinished()
    }

    private val liveListener = object : Transcriber.Listener {
        override fun partial(textValue: String) {
            partial = textValue
            notifyListeners()
        }

        override fun sentence(textValue: String, startMs: Long, endMs: Long) = addSentence(textValue, startMs, endMs, saveNow = true)

        override fun reportError(codeValue: Int) {
            transcriber = null
            DebugLog.writeOut("recording", "live transcription interrupted: error $codeValue")
            if (phase == Phase.RECORDING) {
                // The transcription has stopped, but the audio keeps being recorded.
                statusMessage = getString(R.string.trascrizione_interrotta, recognitionErrorMessage(this@RecorderService, codeValue))
                notifyListeners()
            } else {
                statusMessage = recognitionErrorMessage(this@RecorderService, codeValue)
                recordingFinished()
            }
        }

        override fun finished() {
            transcriber = null
            recordingFinished()
        }
    }

    private fun addSentence(sentence: String, startMs: Long, endMs: Long, saveNow: Boolean) {
        segments.add(Speakers.Segment(startMs, endMs, sentence))
        if (textValue.isNotEmpty()) textValue.append(' ')
        textValue.append(sentence)
        liveText = textValue.toString()
        // Progressive saving: if something goes wrong the text isn't lost.
        if (saveNow) currentBase?.let {
            try {
                File("$it.txt").appendText(if (textValue.length == sentence.length) sentence else " $sentence")
            } catch (_: IOException) {
            }
        }
        notifyListeners()
    }

    private fun saveTranscript() {
        val base = currentBase ?: return
        try {
            File("$base.txt").writeText(textValue.toString())
            if (segments.isNotEmpty()) Speakers.writeSegments(File("$base.seg.tsv"), segments)
        } catch (_: IOException) {
        }
    }

    private fun recordingFinished() {
        val base = currentBase
        DebugLog.writeOut("recording", "finished: ${segments.size} sentences, ${textValue.length} characters, audio ${recordingTimeMs() / 1000} s")
        saveTranscript()
        versionValue++
        if (base != null && File("$base.wav").exists()) {
            // Without live transcription: transcribe now (if set that way), before the rest.
            val mode = recordingMode
            val transcribeAfter = !liveTranscription && when (mode?.transcription) {
                Modes.TRANSCRIBE_AFTER -> true
                Modes.TRANSCRIBE_NONE -> false
                else -> getSharedPreferences(PREFS, MODE_PRIVATE).getBoolean(KEY_TRANSCRIBE_AFTER, true)
            }
            if (transcribeAfter) queue.addLast(Job.Transcribe(base))
            val hasText = segments.isNotEmpty() || transcribeAfter
            if (mode != null) {
                // User mode: its own choices.
                if (hasText) when (mode.speakers) {
                    Modes.SPEAKERS_LECTURE -> queue.addLast(Job.Speakers(base, -1, ifNeeded = true))
                    Modes.SPEAKERS_INTERVIEW -> if (recordingPeople != PEOPLE_NONE) queue.addLast(Job.Speakers(base, recordingPeople, ifNeeded = true))
                }
                if (mode.denoise) queue.addLast(Job.Denoise(base))
                if (!mode.raw) queue.addLast(Job.Compress(base))
            } else when (recordingKind) {
                // Lecture: lecturer and contributions, then compressed audio.
                Library.TYPE_LECTURE -> {
                    if (hasText) queue.addLast(Job.Speakers(base, -1, ifNeeded = true))
                    queue.addLast(Job.Compress(base))
                }
                // Other: compressed audio only.
                Library.TYPE_OTHER -> queue.addLast(Job.Compress(base))
                // Interview: high-quality raw audio, plus the noise-free copy; then, if requested, who is speaking.
                Library.TYPE_INTERVIEW -> {
                    queue.addLast(Job.Denoise(base))
                    if (hasText && recordingPeople != PEOPLE_NONE) {
                        queue.addLast(Job.Speakers(base, recordingPeople, ifNeeded = true))
                    }
                }
            }
        }
        phase = Phase.IDLE
        RecordingWidget.refresh(this, force = true)
        nextJob()
    }

    @SuppressLint("MissingPermission")
    private fun startAudio(wavFile: File, tr: LiveEngine?): Boolean {
        val hz = recordingHz
        val minBuf = AudioRecord.getMinBufferSize(hz, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        if (minBuf <= 0) return false
        val rec = try {
            AudioRecord(
                MediaRecorder.AudioSource.VOICE_RECOGNITION,
                hz,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                maxOf(minBuf, hz * 2),
            )
        } catch (e: Exception) {
            return false
        }
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            rec.release()
            return false
        }
        usedMicrophone = Microphones.applyOn(this, rec)
        val wav = try {
            // A valid header right away (length 0, then updated): after a crash the file is already a WAV.
            FileOutputStream(wavFile).also { it.write(Denoiser.wavHeader(0, hz)) }
        } catch (e: IOException) {
            rec.release()
            return false
        }

        audioRecord = rec
        val waveform = Waveform.Collector(hz, detailed = true)
        liveWaveform = waveform
        audioRunning = true
        rec.startRecording()
        // Reads the microphone, writes to file and passes the audio to the transcriber.
        // When recording at 48 kHz (interviews), speech recognition gets a 16 kHz copy.
        val resampler = if (hz != SAMPLE_RATE && tr != null) Resampler(hz, SAMPLE_RATE) else null
        audioThread = Thread {
            val buf = ByteArray(AUDIO_BLOCK * hz / SAMPLE_RATE)
            var samplesBuf = FloatArray(buf.size / 2)
            var headerAt = android.os.SystemClock.elapsedRealtime()
            wav.buffered(64 * 1024).use { out ->
                while (audioRunning) {
                    // Every few seconds: everything to disk and the real length in the header.
                    val now = android.os.SystemClock.elapsedRealtime()
                    if (now - headerAt >= HEADER_EVERY_MS) {
                        headerAt = now
                        try {
                            out.flush()
                            wav.fd.sync()
                        } catch (_: IOException) {
                        }
                        writeHeader(wavFile, audioBytes, hz)
                    }
                    if (paused) {
                        Thread.sleep(50)
                        continue
                    }
                    val n = rec.read(buf, 0, buf.size)
                    if (paused) continue   // read while pausing: discard it
                    if (n > 0) {
                        out.write(buf, 0, n)
                        audioBytes += n
                        waveform.addPcm(buf, n)
                        if (tr == null) {
                            // Without live transcription: audio only.
                        } else if (resampler == null) {
                            tr.send(buf.copyOf(n))
                        } else {
                            val q = n / 2
                            if (samplesBuf.size < q) samplesBuf = FloatArray(q)
                            for (k in 0 until q) {
                                samplesBuf[k] = ((buf[2 * k].toInt() and 0xff) or (buf[2 * k + 1].toInt() shl 8)).toShort() / 32768f
                            }
                            resampler.addItem(samplesBuf, q) { c, m ->
                                val b = ByteArray(m * 2)
                                for (k in 0 until m) {
                                    val v = (c[k] * 32768f).toInt().coerceIn(-32768, 32767)
                                    b[2 * k] = v.toByte()
                                    b[2 * k + 1] = (v shr 8).toByte()
                                }
                                tr.send(b)
                            }
                        }
                    } else if (n < 0) {
                        break
                    }
                }
            }
        }.apply { start() }
        return true
    }

    private fun stopAudio() {
        if (!audioRunning && audioRecord == null) return
        audioRunning = false
        audioThread?.join(1500)
        audioThread = null
        audioRecord?.run {
            try {
                stop()
            } catch (_: IllegalStateException) {
            }
            release()
        }
        audioRecord = null
        Microphones.releaseIt(this, usedMicrophone)
        usedMicrophone = null
        currentBase?.let {
            val wav = File("$it.wav")
            writeHeader(wav, audioBytes, recordingHz)
            // The waveform is already ready: the detail screen doesn't have to recompute it.
            liveWaveform?.let { o ->
                Waveform.persist(this, wav, o.endPos())
                Waveform.persistDetail(this, wav, o.detail())
            }
        }
        liveWaveform = null
    }

    private fun writeHeader(file: File, dataBytes: Long, hz: Int) {
        try {
            RandomAccessFile(file, "rw").use {
                it.seek(0)
                it.write(Denoiser.wavHeader(dataBytes, hz))
            }
        } catch (_: IOException) {
        }
    }

    // ------------------------------------------------------------------
    // Jobs (one at a time)
    // ------------------------------------------------------------------

    private fun addItem(job: Job) {
        queue.addLast(job)
        if (phase == Phase.IDLE) nextJob() else notifyListeners()
    }

    /** Cancels the current job (queued ones stay: remove them with [removeFromQueue]). */
    fun cancelJob() {
        if (phase != Phase.WORK) return
        cancelled = true
        transcriber?.let {
            it.tearDown()
            transcriber = null
            jobFinished(getString(R.string.annullato))
        }
    }

    private fun nextJob() {
        val job = queue.removeFirstOrNull()
        if (job == null) {
            finishInput()
            return
        }
        phase = Phase.WORK
        cancelled = false
        percent = 0
        jobStart = android.os.SystemClock.elapsedRealtime()
        currentBase = baseOf(job)
        jobDescription = jobDescription(job)
        foregroundColor(ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        wakeLock.acquire(3 * 60 * 60 * 1000L)
        DebugLog.writeOut("job", "start: ${job::class.simpleName} · ${nameOf(job)} · queued after: ${queue.size}")
        notifyListeners()

        when (job) {
            is Job.Importer -> importUri(job)
            is Job.Transcribe -> transcribeFile(job.base, job.engine)
            is Job.Denoise -> denoise(job.base)
            is Job.Speakers -> speakers(job.base, job.people, job.ifNeeded)
            is Job.Compress -> compress(job.base)
            is Job.Convert -> convert(job.base, job.raw)
            is Job.Edit -> editOp(job)
        }
    }

    private fun jobFinished(outcome: String) {
        if (phase != Phase.WORK) return
        // How long it took: useful to tell if something is too slow.
        val secondsCount = (android.os.SystemClock.elapsedRealtime() - jobStart) / 1000
        DebugLog.writeOut("job", "done after $secondsCount s: ${DebugLog.inEnglish(this, outcome)}")
        statusMessage = if (secondsCount < 5) outcome else "$outcome (${Library.formatDuration(secondsCount * 1000)})"
        versionValue++
        nextJob()
    }

    private var lastNotification = -1

    /** From any thread. */
    private fun reportProgress(p: Int) {
        handler.post {
            if (phase != Phase.WORK || p == percent) return@post
            percent = p
            if (p / 5 != lastNotification) {
                lastNotification = p / 5
                updateNotification()
            }
            notifyListeners()
        }
    }

    /** Runs [job] on a separate thread, then reports the outcome on the main thread. */
    private fun inBackground(job: () -> String) {
        Thread {
            val outcome = try {
                job()
            } catch (t: Throwable) {
                DebugLog.reportError("job", "error", t)
                getString(R.string.errore_generico, t.message ?: t.toString())
            }
            handler.post { jobFinished(outcome) }
        }.start()
    }

    private fun importUri(l: Job.Importer) {
        val folderName = Library.cleanName(l.folder)
        val rootDir = Library.rootDir(this)
        val dir = if (folderName.isEmpty()) rootDir else File(rootDir, folderName)
        dir.mkdirs()
        val itemName = Library.freeName(dir, Library.cleanName(Importer.originalName(this, l.uri)).ifEmpty { "Importata" })
        val base = File(dir, itemName).absolutePath
        val tempFile = File("$base.wav.tmp")
        currentBase = base
        notifyListeners()

        Thread {
            var info: Importer.Info? = null
            val outcome: String? = try {
                // At 48 kHz, like recordings: the audio keeps its quality for editing and export
                // (transcription and noise reduction get a 16 kHz copy when they need it).
                info = Importer.convert(this, l.uri, tempFile, { cancelled }, { reportProgress(it) }, outHz = RECORDING_HZ)
                when {
                    info == null -> getString(R.string.annullato)
                    tempFile.renameTo(File("$base.wav")) -> null
                    else -> getString(R.string.errore_generico, "rename")
                }
            } catch (t: Throwable) {
                DebugLog.reportError("import", "error", t)
                getString(R.string.importazione_fallita, t.message ?: t.toString())
            }
            releasePermission(l.uri)
            handler.post {
                val i = info
                if (outcome == null && i != null && i.silent) {
                    // The converted audio is silent: no point transcribing it, report what the file was like.
                    jobFinished(getString(R.string.importazione_muta, itemName, i.jobDescription()))
                } else if (outcome == null && i != null) {
                    // Imported: what happens next is chosen in Settings › Importing
                    // (transcription, speakers, noise-free copy, compression), in this order.
                    Library.fromBase(this, base).setInfo("tipo", Library.TYPE_OTHER)
                    Library.fromBase(this, base).setInfo("importata", "1")
                    val next = buildList<Job> {
                        if (Setup.importTranscribe(this@RecorderService)) add(Job.Transcribe(base))
                        if (Setup.importSpeakers(this@RecorderService)) add(Job.Speakers(base, 0, ifNeeded = true))
                        if (Setup.importDenoise(this@RecorderService)) add(Job.Denoise(base))
                        if (Setup.importCompress(this@RecorderService)) add(Job.Compress(base))
                    }
                    for (job in next.asReversed()) queue.addFirst(job)
                    jobFinished(getString(R.string.importazione_riuscita, itemName) + "\n" + i.jobDescription())
                } else {
                    tempFile.delete()
                    jobFinished(outcome ?: getString(R.string.annullato))
                }
            }
        }.start()
    }

    private fun transcribeFile(base: String, engine: String) {
        if (engine != ENGINE_SERVICE && Parakeet.available(this)) transcribeWithParakeet(base) else transcribeWithService(base)
    }

    /**
     * The 16 kHz mono WAV that transcription, speakers and noise reduction work on.
     * If the recording is compressed (or is a 48 kHz interview) a temporary one is created.
     * Call on a separate thread. Preparation progress takes the first [portion] points.
     * @return the file and "is temporary (must be deleted)", or null if cancelled
     * @throws IOException if there is no audio
     */
    private fun workingWav(base: String, portion: Int): Pair<File, Boolean>? {
        val recording = Library.fromBase(this, base)
        // The current version: the edited one, if any (the transcript follows its timings).
        val sourceFile = recording.current.takeIf { it.exists() } ?: throw IOException(getString(R.string.audio_mancante))
        if (Wav.readIn(sourceFile)?.isWorking == true) return sourceFile to false
        val tempFile = File(cacheDir, "lavoro_${System.currentTimeMillis()}.wav")
        DebugLog.writeOut("job", "preparing the working audio from ${sourceFile.name}")
        val info = Importer.convert(this, Uri.fromFile(sourceFile), tempFile, { cancelled }, { reportProgress(it * portion / 100) })
        if (info == null) {
            tempFile.delete()
            return null
        }
        return tempFile to true
    }

    /** Progress of a job that comes after audio preparation (which took [portion] points). */
    private fun progressAfter(portion: Int): (Int) -> Unit = { p -> reportProgress(portion + p * (100 - portion) / 100) }

    private fun preparationShare(base: String): Int =
        if (Wav.readIn(Library.fromBase(this, base).current)?.isWorking == true) 0 else 15

    /** With Parakeet, on the phone: much faster than the recognition service. */
    private fun transcribeWithParakeet(base: String) {
        jobDescription = getString(R.string.desc_trascrizione_parakeet)
        notifyListeners()
        val portion = preparationShare(base)
        inBackground {
            val (wav, tempFile) = workingWav(base, portion) ?: return@inBackground getString(R.string.annullato)
            try {
                val sentences = Parakeet.transcribe(this, wav, { cancelled }, progressAfter(portion))
                val recording = Library.fromBase(this, base)
                when {
                    sentences == null -> getString(R.string.annullato)
                    // Nothing new: the existing transcript stays as it is.
                    sentences.isEmpty() && recording.hasTranscript() -> getString(R.string.trascrizione_vuota_tenuta)
                    else -> {
                        val old = recording.archiveTranscript(undecided = true)
                        File("$base.ruoli.txt").delete()      // the old labels are no longer valid
                        File("$base${Speakers.EMBEDDINGS_SUFFIX}").delete()
                        File("$base${Speakers.CORRECTIONS_SUFFIX}").delete()
                        File("${base}_interlocutori.txt").delete()
                        File("$base.txt").writeText(sentences.joinToString(" ") { it.textValue })
                        Speakers.writeSegments(File("$base.seg.tsv"), sentences)
                        recording.setInfo("motore", Library.ENGINE_PARAKEET)
                        when {
                            sentences.isEmpty() -> getString(R.string.trascrizione_vuota)
                            old != null -> getString(R.string.trascrizione_riuscita_vecchia)
                            else -> getString(R.string.trascrizione_riuscita)
                        }
                    }
                }
            } finally {
                if (tempFile) wav.delete()
            }
        }
    }

    /** With the recognition service (Google): the audio is passed to it as if it were live. */
    private fun transcribeWithService(base: String) {
        val service = chosenService(this)
        if (service == null) {
            jobFinished(getString(R.string.nessun_servizio))
            return
        }
        val portion = preparationShare(base)
        // First, if needed, the working audio (on a separate thread); then the transcription.
        Thread {
            val ready = try {
                workingWav(base, portion)
            } catch (e: Exception) {
                handler.post { jobFinished(e.message ?: getString(R.string.audio_mancante)) }
                return@Thread
            }
            handler.post {
                when {
                    phase != Phase.WORK -> ready?.let { if (it.second) it.first.delete() }
                    ready == null -> jobFinished(getString(R.string.annullato))
                    else -> startServiceTranscription(base, service, ready.first, ready.second, portion)
                }
            }
        }.start()
    }

    private fun startServiceTranscription(base: String, service: ComponentName, wav: File, tempFile: Boolean, portion: Int) {
        textValue.clear()
        segments.clear()
        liveText = ""
        partial = ""
        val total = (wav.length() - 44).coerceAtLeast(1)
        val stepForward = progressAfter(portion)

        lateinit var tr: Transcriber
        tr = Transcriber(
            this, service, fromFileSource = true,
            // The service lags a bit behind what we passed it (the pipe holds ~2 s).
            clockMs = { ((tr.bytesSent - 65_536) / BYTES_PER_MS).coerceAtLeast(0) },
            callbacks = object : Transcriber.Listener {
                override fun partial(textValue: String) {
                    partial = textValue
                    notifyListeners()
                }

                override fun sentence(textValue: String, startMs: Long, endMs: Long) =
                    addSentence(textValue, startMs, endMs, saveNow = false)

                override fun reportError(codeValue: Int) {
                    transcriber = null
                    DebugLog.writeOut("transcription", "service: error $codeValue after ${tr.bytesSent / 32000} s of audio sent")
                    complete(recognitionErrorMessage(this@RecorderService, codeValue))
                }

                override fun finished() {
                    transcriber = null
                    complete(null)
                }

                fun complete(reportError: String?) {
                    if (tempFile) wav.delete()
                    val recording = Library.fromBase(this@RecorderService, base)
                    val keepOld = segments.isEmpty() && recording.hasTranscript()
                    var old: Library.TranscriptVersion? = null
                    if (!keepOld && (segments.isNotEmpty() || reportError == null)) {
                        old = recording.archiveTranscript(undecided = true)
                        File("$base.ruoli.txt").delete()      // the old labels are no longer valid
                        File("$base${Speakers.EMBEDDINGS_SUFFIX}").delete()
                        File("$base${Speakers.CORRECTIONS_SUFFIX}").delete()
                        File("${base}_interlocutori.txt").delete()
                        saveTranscript()
                        recording.setInfo("motore", Library.ENGINE_GOOGLE)
                    }
                    jobFinished(
                        when {
                            reportError != null -> getString(R.string.trascrizione_fallita, reportError)
                            keepOld -> getString(R.string.trascrizione_vuota_tenuta)
                            segments.isEmpty() -> getString(R.string.trascrizione_vuota)
                            old != null -> getString(R.string.trascrizione_riuscita_vecchia)
                            else -> getString(R.string.trascrizione_riuscita)
                        }
                    )
                }
            },
        )
        transcriber = tr
        tr.begin()

        // Reads the file and passes it to the transcriber (which waits for the service, if needed).
        Thread {
            try {
                RandomAccessFile(wav, "r").use { raf ->
                    raf.seek(44)
                    val buf = ByteArray(AUDIO_BLOCK)
                    var readCount = 0L
                    while (!cancelled) {
                        val n = raf.read(buf)
                        if (n <= 0) break
                        if (!tr.send(buf.copyOf(n))) break
                        readCount += n
                        stepForward((readCount * 100 / total).toInt().coerceIn(0, 99))
                    }
                }
            } catch (_: IOException) {
            }
            handler.post {
                if (transcriber === tr) tr.finishInput()
                else if (tempFile && cancelled) wav.delete()
            }
        }.start()
    }

    private fun denoise(base: String) {
        if (!Library.fromBase(this, base).audio.exists()) {
            jobFinished(getString(R.string.audio_mancante))
            return
        }
        val denoised = File("${base}_pulito.wav")
        val portion = preparationShare(base)
        inBackground {
            val (wav, tempFile) = workingWav(base, portion) ?: return@inBackground getString(R.string.annullato)
            try {
                if (Denoiser.denoise(this, wav, denoised, { cancelled }, progressAfter(portion))) {
                    // Which version it was made from: needed to know which timings to play it with.
                    val recording = Library.fromBase(this, base)
                    recording.setInfo("pulitoDa", if (recording.editedFile != null) "modificata" else "originale")
                    getString(R.string.pulizia_riuscita)
                } else {
                    denoised.delete()
                    getString(R.string.annullato)
                }
            } catch (e: Speakers.ModelMissing) {
                denoised.delete()
                getString(R.string.pulizia_modello_mancante)
            } finally {
                if (tempFile) wav.delete()
            }
        }
    }

    private fun speakers(base: String, people: Int, ifNeeded: Boolean = false) {
        val seg = File("$base.seg.tsv")
        if (!Library.fromBase(this, base).audio.exists() || !seg.exists()) {
            if (ifNeeded) {
                jobFinished(getString(R.string.analisi_saltata))
            } else {
                jobFinished(getString(R.string.analisi_niente))
            }
            return
        }
        val portion = preparationShare(base)
        inBackground {
            val (wav, tempFile) = workingWav(base, portion) ?: return@inBackground getString(R.string.annullato)
            try {
                val segmentsFile = Speakers.readSegments(seg)
                val stepForward = progressAfter(portion)
                val folderDir = Speakers.folderOf(Library.fromBase(this, base))
                val labels = Speakers.analyze(this, base, folderDir, wav, segmentsFile, people, { cancelled }) { processedCount, total ->
                    stepForward(processedCount * 100 / maxOf(1, total))
                }
                if (labels == null) {
                    getString(R.string.annullato)
                } else {
                    Speakers.writeLabels(File("$base.ruoli.txt"), labels)
                    File("${base}_interlocutori.txt").writeText(Speakers.labeledText(segmentsFile, labels))
                    getString(R.string.analisi_riuscita)
                }
            } catch (e: Speakers.ModelMissing) {
                getString(R.string.analisi_modello_mancante)
            } finally {
                if (tempFile) wav.delete()
            }
        }
    }

    /** Compresses the audio (lectures, "other", imported files) and deletes the WAV, only if everything is fine. */
    private fun compress(base: String) {
        val recording = Library.fromBase(this, base)
        val fmt = Wav.readIn(recording.wav)
        if (fmt == null || fmt.channelCount != 1 || fmt.bit != 16) {
            jobFinished(getString(R.string.compressione_non_serve))
            return
        }
        inBackground {
            val firstRec = recording.wav.length()
            val compressed = Compression.compress(recording.wav, base, { cancelled }, { reportProgress(it) }, Compression.choices(this))
                ?: return@inBackground getString(R.string.annullato)
            recording.setOriginalDuration(fmt.durationMs)
            Waveform.carryTo(this, recording.wav, compressed)
            recording.wav.delete()
            getString(R.string.compressione_riuscita, firstRec / 1_048_576, maxOf(1, compressed.length() / 1_048_576))
        }
    }

    // ------------------------------------------------------------------
    // Changing type after recording
    // ------------------------------------------------------------------

    /**
     * Lecture / other / interview even after recording: changes the audio (compressed or raw)
     * and the speakers as if it had been recorded that way.
     * The audio can't get better than it was: switching to interview makes it uncompressed,
     * but it stays at the quality it was recorded with.
     */
    private fun changeType(base: String, requestedKind: String, people: Int) {
        val recording = Library.fromBase(this, base)
        if (!recording.audio.exists()) {
            statusMessage = getString(R.string.audio_mancante)
            notifyListeners()
            return
        }
        // A user mode: saved as its closest built-in type, plus the mode (for name and icon).
        val mode = Modes.find(this, requestedKind)
        val kind = mode?.baseKind ?: requestedKind
        recording.setInfo("tipo", kind)
        if (mode != null) {
            recording.setInfo("modalita", mode.id)
        } else if (recording.info().getProperty("modalita") != null) {
            // Changed by hand to a built-in type: it no longer belongs to a user mode.
            recording.setInfo("modalita", "")
        }
        if (kind == Library.TYPE_INTERVIEW) recording.setInfo("persone", people.toString())
        if (mode != null) {
            DebugLog.writeOut("type", "${recording.itemName}: now a user mode (${DebugLog.typeName(kind)})")
            val hasText = recording.segments.exists()
            // Same jobs as at the end of a recording made with that mode.
            if (mode.raw) addItem(Job.Convert(base, raw = true))
            if (hasText) when (mode.speakers) {
                Modes.SPEAKERS_LECTURE -> addItem(Job.Speakers(base, -1, ifNeeded = true))
                Modes.SPEAKERS_INTERVIEW -> if (people != PEOPLE_NONE) addItem(Job.Speakers(base, people, ifNeeded = true))
            }
            if (mode.speakers == Modes.SPEAKERS_INTERVIEW && people == PEOPLE_NONE) recording.removeSpeakers()
            if (mode.denoise) addItem(Job.Denoise(base))
            if (!mode.raw) addItem(Job.Compress(base))
            versionValue++
            notifyListeners()
            return
        }
        DebugLog.writeOut("type", "${recording.itemName}: now ${DebugLog.typeName(kind)}" + if (kind == Library.TYPE_INTERVIEW) " ($people people)" else "")
        val hasText = recording.segments.exists()
        when (kind) {
            Library.TYPE_LECTURE -> {
                if (hasText) addItem(Job.Speakers(base, -1, ifNeeded = true))
                addItem(Job.Compress(base))
            }
            Library.TYPE_OTHER -> addItem(Job.Compress(base))
            Library.TYPE_INTERVIEW -> {
                addItem(Job.Convert(base, raw = true))
                addItem(Job.Denoise(base))
                if (people == PEOPLE_NONE) {
                    recording.removeSpeakers()
                } else if (hasText) {
                    addItem(Job.Speakers(base, people, ifNeeded = true))
                }
            }
        }
        versionValue++
        notifyListeners()
    }

    private fun convert(base: String, raw: Boolean) {
        val recording = Library.fromBase(this, base)
        val fmt = Wav.readIn(recording.wav)
        inBackground {
            if (raw) {
                // Interview: the uncompressed WAV is needed.
                if (fmt != null) return@inBackground getString(R.string.conversione_non_serve)
                val compressed = recording.audio.takeIf { it.exists() } ?: return@inBackground getString(R.string.audio_mancante)
                val tmp = File("$base.wav.tmp")
                // At the file's sample rate (usually 48 kHz), so no quality is lost.
                val hz = audioSampleRate(compressed).takeIf { it in 8_000..48_000 } ?: 48_000
                val info = Importer.convert(this, Uri.fromFile(compressed), tmp, { cancelled }, { reportProgress(it) }, hz)
                if (info == null) {
                    tmp.delete()
                    return@inBackground getString(R.string.annullato)
                }
                if (!tmp.renameTo(recording.wav)) {
                    tmp.delete()
                    return@inBackground getString(R.string.conversione_non_riuscita)
                }
                Waveform.cached(this, compressed)?.let { Waveform.persist(this, recording.wav, it) }
                listOf(recording.opus, recording.m4a).forEach { it.delete() }
                getString(R.string.conversione_riuscita_grezzo)
            } else {
                // Lecture or other: the WAV must be 16 kHz mono to be compressed.
                if (fmt == null || fmt.isWorking) return@inBackground getString(R.string.conversione_non_serve)
                val tmp = File("$base.16k.tmp")
                val info = Importer.convert(this, Uri.fromFile(recording.wav), tmp, { cancelled }, { reportProgress(it) })
                if (info == null) {
                    tmp.delete()
                    return@inBackground getString(R.string.annullato)
                }
                val oldValue = File(recording.wav.path + ".vecchio")
                if (!recording.wav.renameTo(oldValue) || !tmp.renameTo(recording.wav)) {
                    oldValue.renameTo(recording.wav)
                    tmp.delete()
                    return@inBackground getString(R.string.conversione_non_riuscita)
                }
                oldValue.delete()
                getString(R.string.conversione_riuscita)
            }
        }
    }

    // ------------------------------------------------------------------
    // Audio editing
    // ------------------------------------------------------------------

    private fun editOp(l: Job.Edit) {
        val recording = Library.fromBase(this, l.base)
        // What this edit is, for the edit history (OP_* code, the effect included).
        Editing.nextLabel = l.operation
        inBackground {
            val outcome: String? = when {
                l.operation == OP_UNDO -> {
                    // fromPos = how many steps back (from the edit history); at least one.
                    val steps = l.fromPos.toInt().coerceIn(1, Editing.MAX_STEPS)
                    repeat(steps) { if (Editing.hasBackup(recording)) Editing.restore(recording) }
                    if (steps == 1) getString(R.string.modifica_annullata) else getString(R.string.modifiche_annullate, steps)
                }
                l.operation == OP_DELETE -> {
                    val durationValue = recording.durationMs
                    val kept = listOf(0L..l.fromPos, l.a..durationValue).filter { it.last > it.first }
                    Editing.cut(this, recording, kept, notesOutside = true, { cancelled }) { reportProgress(it) }
                }
                l.operation == OP_KEEP -> Editing.cut(this, recording, listOf(l.fromPos..l.a), notesOutside = false, { cancelled }) { reportProgress(it) }
                l.operation == OP_SPLIT -> {
                    // The two parts start as WAV: if the recording was compressed, they are compressed afterwards.
                    val needsCompression = recording.compressed || recording.editedOpus.exists() || recording.editedM4a.exists()
                    Editing.splitAt(this, recording, l.fromPos, { cancelled }) { reportProgress(it) }?.let { (msg, baseB) ->
                        if (needsCompression) handler.post {
                            addItem(Job.Compress(recording.base))
                            addItem(Job.Compress(baseB))
                        }
                        msg
                    }
                }
                l.operation == OP_COMPRESS -> Editing.compressEdited(this, recording, { cancelled }) { reportProgress(it) }
                l.operation == OP_SILENCES -> {
                    val peaks = Waveform.computePeaks(this, recording.current) { cancelled } ?: throw IOException(getString(R.string.onda_non_disponibile))
                    val durationValue = recording.durationMs
                    val kept = Editing.keptWithoutSilences(peaks, durationValue, minimumMs = l.fromPos.takeIf { it > 0 } ?: 1_500)
                    val removedFlag = durationValue - kept.sumOf { it.last - it.first }
                    if (removedFlag < 1_000) getString(R.string.silenzi_niente)
                    else Editing.cut(this, recording, kept, notesOutside = true, { cancelled }) { reportProgress(it) }
                        ?.let { getString(R.string.silenzi_fatti, Library.shortDuration(removedFlag)) }
                }
                l.operation == OP_PROFILE -> Editing.createProfile(this, recording, l.fromPos, l.a, { cancelled }) { reportProgress(it) }
                l.operation.startsWith(OP_EFFECT) -> {
                    val kind = Effects.Kind.valueOf(l.operation.removePrefix(OP_EFFECT))
                    val valueNum = if (kind == Effects.Kind.NOISE) {
                        getSharedPreferences(PREFS, MODE_PRIVATE).getInt(NoiseProfile.KEY_REDUCTION, NoiseProfile.DEFAULT_REDUCTION).toFloat()
                    } else {
                        l.valueNum
                    }
                    Editing.effect(this, recording, kind, valueNum, { cancelled }) { reportProgress(it) }
                }
                else -> getString(R.string.errore_generico, l.operation)
            }
            versionValue++
            outcome ?: getString(R.string.annullato)
        }
    }
}
