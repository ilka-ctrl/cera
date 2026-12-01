package it.esempio.registratore

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.SpannableString
import android.text.Spanned
import android.text.TextWatcher
import android.text.style.BackgroundColorSpan
import android.text.style.ForegroundColorSpan
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.floatingactionbutton.ExtendedFloatingActionButton
import com.google.android.material.snackbar.Snackbar
import it.esempio.registratore.RecorderService.Phase
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Main screen: search bar at the top, three sections in the bottom navigation bar
 * (Recordings, Favorites, Folders) and the Record button.
 * The app does NOT have the INTERNET permission: it can't send anything over the network.
 */
class MainActivity : BaseActivity() {

    companion object {
        /** From the Agenda: open the subject's folder and prepare a recording. */
        const val ACTION_RECORD_IN = "it.esempio.registratore.interno.REGISTRA_IN"
        const val EXTRA_BRIDGE_FOLDER = "cartella"
        const val EXTRA_BRIDGE_EVENT = "evento"
        private const val ALL_ITEMS = "*"
        private const val FAVORITES_KEY = "\u0000preferiti"   // value from previous versions: now it's a section
    }

    private enum class Section { RECORDINGS_KEY, FAVORITES_KEY, FOLDERS_KEY }

    /** A list row: the recording and, when searching, the matching text snippet. */
    private class Item(val recording: Library.Recording, val extractedFile: Pair<String, List<IntRange>>?)

    private lateinit var rootDir: View
    private lateinit var chipGroup: ChipGroup
    private lateinit var searchField: EditText
    private lateinit var itemsList: RecyclerView
    private lateinit var grid: RecyclerView
    private lateinit var chipScroll: View
    private lateinit var emptyView: View
    private lateinit var emptyIcon: ImageView
    private lateinit var btnClearSearch: View
    private lateinit var navigation: BottomNavigationView
    private lateinit var txtEmpty: TextView
    private lateinit var txtMessage: TextView
    private lateinit var fab: ExtendedFloatingActionButton
    private lateinit var banner: WorkBanner
    private val paragraphAdapter = ParagraphAdapter()
    private val folderAdapter = FolderAdapter()
    private var section = Section.RECORDINGS_KEY

    /** Folder selected in the Recordings section: ALL or a folder name. */
    private var filterValue = ALL_ITEMS
    private var question = ""
    private var seenVersion = -1
    private var seenState = ""
    private var manifestProps: List<Library.Recording> = emptyList()

    /** Transcripts already read (normalized for search), so they aren't re-read on every letter. */
    private val textsRead = HashMap<String, Pair<Long, String>>()

    private val handler = Handler(Looper.getMainLooper())
    private val searchRunnable = Runnable { applyFilter() }
    private val dateFormat = SimpleDateFormat("d MMM yyyy · HH:mm", Locale.getDefault())

    private val permissionRequest =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { outcome ->
            if (outcome[Manifest.permission.RECORD_AUDIO] == true) startRecordingFlow()
            else showNotice(getString(R.string.permesso_negato))
        }

    private val filePicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@registerForActivityResult
        try {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
        } catch (_: SecurityException) {
        }
        command(RecorderService.ACTION_IMPORT) {
            data = uri
            putExtra(RecorderService.EXTRA_FOLDER, folderForNew())
        }
        showNotice(getString(if (Setup.importTranscribe(this)) R.string.importazione_avviata else R.string.importazione_avviata_senza_testo))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        // Opening animation (only when the app starts, not when the screen is recreated).
        if (savedInstanceState == null) OpeningAnimation.play(this)
        rootDir = findViewById(R.id.radice)
        // First time: initial setup (live transcription, categories).
        if (savedInstanceState == null && !Setup.done(this)) {
            startActivity(Intent(this, SetupActivity::class.java))
        }

        findViewById<View>(R.id.btnMenu).setOnClickListener { btn ->
            ExpressiveMenu.reveal(
                this, btn,
                listOf(
                    Sheet.Item(R.drawable.ic_importa, getString(R.string.importa), getString(R.string.importa_desc)) {
                        filePicker.launch(arrayOf("audio/*", "video/*"))
                    },
                    Sheet.Item(R.drawable.ic_elimina, getString(R.string.cestino)) {
                        startActivity(Intent(this, TrashActivity::class.java))
                    },
                    Sheet.Item(R.drawable.ic_impostazioni, getString(R.string.impostazioni)) {
                        startActivity(Intent(this, SettingsActivity::class.java))
                    },
                ),
            )
        }

        chipGroup = findViewById(R.id.chipCartelle)
        searchField = findViewById(R.id.campoRicerca)
        itemsList = findViewById(R.id.lista)
        grid = findViewById(R.id.griglia)
        chipScroll = findViewById(R.id.scorriChip)
        emptyView = findViewById(R.id.vuoto)
        emptyIcon = findViewById(R.id.iconaVuoto)
        btnClearSearch = findViewById(R.id.btnCancellaRicerca)
        navigation = findViewById(R.id.navigazione)
        txtEmpty = findViewById(R.id.txtVuoto)
        txtMessage = findViewById(R.id.txtMessaggio)
        fab = findViewById(R.id.fabRegistra)
        banner = WorkBanner(
            rootDir,
            cancelJob = { command(RecorderService.ACTION_ABORT) },
            removeItem = { id -> service?.removeFromQueue(id) },
        )

        itemsList.layoutManager = LinearLayoutManager(this)
        itemsList.adapter = paragraphAdapter
        grid.layoutManager = GridLayoutManager(this, 2)
        grid.adapter = folderAdapter

        // The Record button shrinks when scrolling down and extends when scrolling back up.
        val shorten = object : RecyclerView.OnScrollListener() {
            override fun onScrolled(rv: RecyclerView, dx: Int, dy: Int) {
                if (dy > 12 && fab.isExtended) fab.shrink()
                if (dy < -12 && !fab.isExtended) fab.extend()
            }
        }
        itemsList.addOnScrollListener(shorten)
        grid.addOnScrollListener(shorten)

        filterValue = getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE)
            .getString(RecorderService.KEY_FOLDER, ALL_ITEMS) ?: ALL_ITEMS
        if (filterValue == FAVORITES_KEY) filterValue = ALL_ITEMS

        applyInsets(rootDir, below = false)
        navigation.setOnItemSelectedListener { voice ->
            val newOne = when (voice.itemId) {
                R.id.nav_preferiti -> Section.FAVORITES_KEY
                R.id.nav_cartelle -> Section.FOLDERS_KEY
                else -> Section.RECORDINGS_KEY
            }
            if (newOne != section) {
                section = newOne
                reload()
                itemsList.scrollToPosition(0)
            }
            true
        }
        navigation.setOnItemReselectedListener {
            itemsList.smoothScrollToPosition(0)
            grid.smoothScrollToPosition(0)
        }
        // Back from Favorites or Folders returns to Recordings, as in Google's apps.
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (section != Section.RECORDINGS_KEY) {
                    navigation.selectedItemId = R.id.nav_registrazioni
                } else {
                    isEnabled = false
                    onBackPressedDispatcher.onBackPressed()
                    isEnabled = true
                }
            }
        })
        btnClearSearch.setOnClickListener { searchField.setText("") }
        fab.setOnClickListener { recordPressed() }
        handleShare(intent)
        txtMessage.setOnClickListener {
            service?.clearMessage()
            txtMessage.visibility = View.GONE
        }
        searchField.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: Editable?) {
                question = s?.toString().orEmpty().trim()
                btnClearSearch.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                handler.removeCallbacks(searchRunnable)
                handler.postDelayed(searchRunnable, 250)
            }
        })
    }

    override fun onStart() {
        super.onStart()
        seenState = ""   // on return the rows are redrawn (red box of the ongoing recording)
        reload()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    /** A video or audio shared with the app from another app: its audio is extracted and imported. */
    private fun handleShare(i: Intent?) {
        if (i?.action == ACTION_RECORD_IN) {
            i.action = null      // only once (not again when rotating the screen)
            val folder = i.getStringExtra(EXTRA_BRIDGE_FOLDER).orEmpty()
            if (folder.isNotEmpty()) chooseFilter(folder)
            // The agenda event: it applies to the next recording, if it starts within 10 minutes.
            agendaEvent = i.getStringExtra(EXTRA_BRIDGE_EVENT)?.let { it to System.currentTimeMillis() }
            rootDir.postDelayed({ recordPressed() }, 400)   // time to bind to the service
            return
        }
        if (i == null) return
        // One file shared, several files shared, or "Open with" from a file manager or the gallery.
        val uris: List<android.net.Uri> = when (i.action) {
            Intent.ACTION_SEND -> listOfNotNull(i.getParcelableExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java))
            Intent.ACTION_SEND_MULTIPLE -> i.getParcelableArrayListExtra(Intent.EXTRA_STREAM, android.net.Uri::class.java).orEmpty()
            Intent.ACTION_VIEW -> listOfNotNull(i.data)
            else -> return
        }
        i.action = null // so it isn't imported again if the screen is recreated
        if (uris.isEmpty()) return
        DebugLog.writeOut("share", "received ${uris.size} files (${i.type})")
        for (uri in uris) {
            command(RecorderService.ACTION_IMPORT) {
                data = uri
                // The permission to read the file passes to the service, which keeps it until it's done.
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                putExtra(RecorderService.EXTRA_FOLDER, folderForNew())
            }
        }
        val c = folderForNew()
        showNotice(
            when {
                uris.size > 1 -> resources.getQuantityString(R.plurals.condivisione_ricevuti, uris.size, uris.size)
                c.isEmpty() -> getString(R.string.condivisione_ricevuta)
                else -> getString(R.string.condivisione_ricevuta_in, c)
            }
        )
    }

    override fun onPostCreate(savedInstanceState: Bundle?) {
        super.onPostCreate(savedInstanceState)
        // Cover screen of flip phones: just the recordings and the Record button (no search, filters or tabs).
        if (Compact.isOn(this)) Compact.gone(this, R.id.barraRicerca, R.id.scorriChip, R.id.navigazione)
    }

    /** The folder chosen for "Export › Save to folder" (from the long-press menu). */
    @Deprecated("Deprecated in Java")
    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        @Suppress("DEPRECATION")
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == Export.REQUEST_FOLDER) {
            Export.saveToFolder(this, if (resultCode == RESULT_OK) data?.data else null)
        }
    }

    override fun onStop() {
        super.onStop()
        handler.removeCallbacksAndMessages(null)
        // No animations while the app isn't visible (they restart on return, when the rows are redrawn).
        for (i in 0 until itemsList.childCount) {
            (itemsList.getChildAt(i).findViewById<View>(R.id.riquadro)?.background as? ExpressiveShape)?.spin(false)
        }
    }

    // ------------------------------------------------------------------

    override fun onStateChanged() {
        val s = service ?: return
        if (s.versionValue != seenVersion) {
            seenVersion = s.versionValue
            reload()
        }
        // Start or end of a recording or a processing job: the rows' colored boxes change.
        val stateValue = "${s.phase}|${s.currentBase}|${s.paused}"
        if (stateValue != seenState) {
            seenState = stateValue
            paragraphAdapter.notifyDataSetChanged()
        }
        banner.reveal(s)
        txtMessage.text = s.statusMessage
        txtMessage.visibility = if (s.statusMessage.isBlank()) View.GONE else View.VISIBLE
        updateFab()
    }

    /** The folder where new recordings and imported files go. */
    private fun folderForNew(): String = if (section != Section.RECORDINGS_KEY || filterValue == ALL_ITEMS) "" else filterValue

    /** The button's normal colors, to restore them when the recording ends. */
    private var fabColors: Triple<android.content.res.ColorStateList?, android.content.res.ColorStateList?, android.content.res.ColorStateList?>? = null

    private fun updateFab() {
        if (fabColors == null) fabColors = Triple(fab.backgroundTintList, fab.textColors, fab.iconTint)
        val inProgress = when (service?.phase) {
            Phase.RECORDING, Phase.CLOSING -> true
            else -> false
        }
        if (inProgress) {
            // Recording in progress: red button, like the row of the ongoing recording.
            fab.text = getString(R.string.torna_registrazione)
            val bottomColor = MaterialColors.getColor(fab, com.google.android.material.R.attr.colorErrorContainer)
            val firstOne = MaterialColors.getColor(fab, com.google.android.material.R.attr.colorOnErrorContainer)
            Motion.fadeBackground(fab, bottomColor, 400)
            fab.setTextColor(firstOne)
            fab.iconTint = android.content.res.ColorStateList.valueOf(firstOne)
        } else {
            val c = folderForNew()
            fab.text = if (c.isEmpty()) getString(R.string.registra) else getString(R.string.registra_in, c)
            fabColors?.let { (bgColor, textValue, iconView) ->
                fab.backgroundTintList = bgColor
                textValue?.let { fab.setTextColor(it) }
                fab.iconTint = iconView
            }
        }
    }

    private fun reload() {
        loadFolders()
        chipScroll.visibility = if (section == Section.RECORDINGS_KEY) View.VISIBLE else View.GONE
        itemsList.visibility = if (section == Section.FOLDERS_KEY) View.GONE else View.VISIBLE
        grid.visibility = if (section == Section.FOLDERS_KEY) View.VISIBLE else View.GONE
        searchField.setHint(if (section == Section.FOLDERS_KEY) R.string.cerca_cartelle else R.string.cerca)
        manifestProps = when (section) {
            Section.FAVORITES_KEY -> Library.listAll(this, null).filter { it.favorite }
            Section.FOLDERS_KEY -> emptyList()
            // Favorites stay in their place (by date): they have their own section anyway.
            Section.RECORDINGS_KEY -> Library.listAll(this, if (filterValue == ALL_ITEMS) null else filterValue)
        }
        applyFilter()
        updateFab()
    }

    private fun applyFilter() {
        if (section == Section.FOLDERS_KEY) {
            val words = Search.words(question)
            val folders = Library.folders(this).filter { Search.containsAll_(Search.normalizeText(it), words) }
            folderAdapter.setValue(folders)
            showEmpty(folders.isEmpty() && words.isNotEmpty(), R.drawable.ic_cartella, R.string.nessuna_cartella_trovata)
            return
        }
        val words = Search.words(question)
        val menuItems = if (words.isEmpty()) {
            manifestProps.map { Item(it, null) }
        } else {
            manifestProps.mapNotNull { r ->
                val titleText = Search.normalizeText(r.itemName)
                val textValue = normalizedText(r)
                when {
                    !Search.containsAll_("$titleText\n$textValue", words) -> null
                    else -> Item(r, Search.extractedFile(r.fullText(), words))
                }
            }
        }
        paragraphAdapter.setValue(menuItems, words)
        showEmpty(
            menuItems.isEmpty(),
            if (section == Section.FAVORITES_KEY) R.drawable.ic_stella else R.drawable.ic_registrazioni,
            when {
                words.isNotEmpty() -> R.string.nessun_risultato
                section == Section.FAVORITES_KEY -> R.string.vuoto_preferiti
                filterValue != ALL_ITEMS -> R.string.vuoto_cartella
                else -> R.string.vuoto
            },
        )
    }

    private fun showEmpty(reveal: Boolean, iconView: Int, textValue: Int) {
        emptyView.visibility = if (reveal) View.VISIBLE else View.GONE
        emptyIcon.setImageResource(iconView)
        txtEmpty.setText(textValue)
    }

    private fun normalizedText(r: Library.Recording): String {
        val modified = r.editedTexts
        textsRead[r.base]?.let { (whenMs, textValue) -> if (whenMs == modified) return textValue }
        val textValue = Search.normalizeText(r.fullText())
        textsRead[r.base] = modified to textValue
        return textValue
    }

    private fun loadFolders() {
        val folders = Library.folders(this)
        if (filterValue != ALL_ITEMS && filterValue !in folders) filterValue = ALL_ITEMS

        chipGroup.setOnCheckedStateChangeListener(null)
        chipGroup.removeAllViews()
        fun addChip(tagLabel: String, valueNum: String) {
            val chip = (layoutInflater.inflate(R.layout.chip_cartella, chipGroup, false) as Chip).apply {
                text = tagLabel
                tag = valueNum
                id = View.generateViewId()
                if (valueNum != ALL_ITEMS) {
                    setOnLongClickListener { folderOptions(valueNum); true }
                    Accessibility.labelActions(this, longClick = getString(R.string.a11y_opzioni_cartella))
                }
            }
            chipGroup.addView(chip)
            if (valueNum == filterValue) chipGroup.check(chip.id)
        }
        addChip(getString(R.string.tutte), ALL_ITEMS)
        folders.forEach { addChip(Folders.tagLabel(this, it), it) }
        val newOne = (layoutInflater.inflate(R.layout.chip_nuova, chipGroup, false) as Chip).apply {
            setOnClickListener { askNewFolder() }
        }
        chipGroup.addView(newOne)

        chipGroup.setOnCheckedStateChangeListener { group, ids ->
            val chosen = ids.firstOrNull()?.let { group.findViewById<Chip>(it)?.tag as? String } ?: ALL_ITEMS
            if (chosen != filterValue) {
                filterValue = chosen
                getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE).edit()
                    .putString(RecorderService.KEY_FOLDER, filterValue).apply()
                reload()
            }
        }
    }

    // ------------------------------------------------------------------
    // Recording
    // ------------------------------------------------------------------

    private fun recordPressed() {
        val s = service
        when (s?.phase) {
            Phase.RECORDING, Phase.CLOSING -> startActivity(Intent(this, RecordActivity::class.java))
            Phase.WORK -> showNotice(getString(R.string.occupato_dettaglio, s.jobDescription))
            else -> askPermissionsAndRecord()
        }
    }

    private fun askPermissionsAndRecord() {
        val missingOnes = arrayOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS).filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        // Notifications are only needed to show "recording in progress" with the Stop button.
        if (missingOnes.isEmpty()) startRecordingFlow() else permissionRequest.launch(missingOnes.toTypedArray())
    }

    /** Before recording: what is being recorded? Quality, compression and speakers depend on it. */
    private fun startRecordingFlow() {
        val c = folderForNew()
        fun begin(kind: String) {
            val mode = Modes.find(this, kind)
            if (!liveReady(mode)) return
            val interview = if (mode != null) mode.speakers == Modes.SPEAKERS_INTERVIEW else kind == Library.TYPE_INTERVIEW
            if (interview) Actions.askPeople(this) { people -> record(kind, people) }
            else record(kind)
        }
        // Only one category enabled: start right away, without asking.
        val categories = Setup.categories(this)
        if (categories.size == 1) {
            begin(categories[0])
            return
        }
        Sheet.reveal(
            this,
            getString(R.string.cosa_registri),
            if (c.isEmpty()) null else getString(R.string.nella_cartella, c),
            categories.map { kind ->
                Sheet.Item(Setup.iconFor(this, kind), Setup.itemName(this, kind), Setup.jobDescription(this, kind)) { begin(kind) }
            },
        )
    }

    /** Live transcription (from Settings or from the mode) needs its engine: if it's missing, say so. */
    private fun liveReady(mode: Modes.Mode?): Boolean {
        val live = when (mode?.transcription) {
            Modes.TRANSCRIBE_LIVE -> true
            Modes.TRANSCRIBE_AFTER, Modes.TRANSCRIBE_NONE -> false
            else -> Setup.live(this)
        }
        if (live) {
            if (Setup.parakeetEngine(this)) {
                if (!Parakeet.available(this)) {
                    showNotice(getString(R.string.err_parakeet_dal_vivo))
                    return false
                }
            } else if (RecorderService.chosenService(this) == null) {
                showNotice(getString(R.string.nessun_servizio))
                return false
            }
        }
        return true
    }

    /** Agenda event from which "Record" was pressed, and when. */
    private var agendaEvent: Pair<String, Long>? = null

    private fun record(kind: String, people: Int = RecorderService.PEOPLE_NONE) {
        val eventId = agendaEvent?.takeIf { System.currentTimeMillis() - it.second < 10 * 60_000 }?.first
        agendaEvent = null
        command(RecorderService.ACTION_RECORD) {
            putExtra(RecorderService.EXTRA_FOLDER, folderForNew())
            putExtra(RecorderService.EXTRA_TYPE, kind)
            putExtra(RecorderService.EXTRA_PEOPLE, people)
            if (eventId != null) putExtra(RecorderService.EXTRA_AGENDA_EVENT, eventId)
        }
        startActivity(Intent(this, RecordActivity::class.java))
    }

    // ------------------------------------------------------------------
    // Folders
    // ------------------------------------------------------------------

    private fun askNewFolder() {
        val inputField = EditText(this).apply {
            setHint(R.string.nome_cartella)
            setSingleLine(true)
        }
        val container = FrameLayout(this).apply {
            val m = (20 * resources.displayMetrics.density).toInt()
            setPadding(m, m / 2, m, 0)
            addView(inputField)
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(R.string.nuova_cartella)
            .setView(container)
            .setPositiveButton(R.string.crea) { _, _ ->
                val itemName = Library.cleanName(inputField.text?.toString())
                if (itemName.isEmpty()) return@setPositiveButton
                val existing = Library.folders(this).firstOrNull { it.equals(itemName, ignoreCase = true) }
                if (existing == null) File(Library.rootDir(this), itemName).mkdirs()
                if (section == Section.FOLDERS_KEY) reload() else chooseFilter(existing ?: itemName)
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    /** What can be done with a folder (from the folders button or by long-pressing its label). */
    private fun folderOptions(itemName: String) {
        val emptyOne = Library.emptyFolder(this, itemName)
        Sheet.reveal(
            this, Folders.tagLabel(this, itemName), null,
            listOf(
                Sheet.Item(R.drawable.ic_apri, getString(R.string.apri_cartella)) { chooseFilter(itemName) },
                Sheet.Item(R.drawable.ic_emoji, getString(R.string.scegli_emoji)) { askEmoji(itemName) },
                Sheet.Item(R.drawable.ic_modifica, getString(R.string.rinomina_cartella)) { askRenameFolder(itemName) },
            ) + (
                // The lecturer's voice learned in this folder's lectures (for example if the lecturer changes).
                File(Library.rootDir(this), itemName).takeIf { Speakers.hasVoice(it) }?.let { dir ->
                    listOf(
                        Sheet.Item(R.drawable.ic_lezione, getString(R.string.voce_docente_dimentica), getString(R.string.voce_docente_spiegazione)) {
                            Speakers.forgetVoice(dir)
                            Toast.makeText(this, R.string.voce_docente_dimenticata, Toast.LENGTH_SHORT).show()
                        },
                    )
                } ?: emptyList()
            ) + listOf(
                Sheet.Item(
                    R.drawable.ic_elimina, getString(R.string.elimina_cartella),
                    if (emptyOne) null else getString(R.string.cartella_non_vuota_breve),
                    dangerous = true, enabledFlag = emptyOne,
                ) { askDeleteFolder(itemName) },
            ),
        )
    }

    /** Opens a folder: goes back to the Recordings section with that folder selected. */
    private fun chooseFilter(valueNum: String) {
        filterValue = valueNum
        getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE).edit()
            .putString(RecorderService.KEY_FOLDER, filterValue).apply()
        if (section != Section.RECORDINGS_KEY) {
            searchField.setText("")
            navigation.selectedItemId = R.id.nav_registrazioni   // calls reload()
        } else {
            reload()
        }
    }

    private fun askEmoji(folder: String) {
        val d = resources.displayMetrics.density
        val grid = android.widget.GridLayout(this).apply {
            columnCount = 5
            setPadding((16 * d).toInt(), (8 * d).toInt(), (16 * d).toInt(), 0)
        }
        val inputField = EditText(this).apply {
            setHint(R.string.oppure_scrivi_emoji)
            setSingleLine(true)
        }
        val container = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            addView(grid)
            addView(FrameLayout(this@MainActivity).apply {
                setPadding((20 * d).toInt(), (8 * d).toInt(), (20 * d).toInt(), 0)
                addView(inputField)
            })
        }
        val dialogBox = MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.emoji_per, folder))
            .setView(container)
            .setPositiveButton(R.string.usa) { _, _ ->
                val caption = inputField.text?.toString().orEmpty()
                if (caption.isNotBlank()) {
                    Folders.setEmoji(this, folder, caption)
                    reload()
                }
            }
            .setNeutralButton(R.string.togli_emoji) { _, _ ->
                Folders.setEmoji(this, folder, null)
                reload()
            }
            .setNegativeButton(R.string.annulla, null)
            .create()
        val attributesList = obtainStyledAttributes(intArrayOf(android.R.attr.selectableItemBackgroundBorderless))
        val bgColor = attributesList.getResourceId(0, 0)
        attributesList.recycle()
        for (e in Folders.SUGGESTED_EMOJI) {
            grid.addView(TextView(this).apply {
                text = e
                textSize = 26f
                gravity = android.view.Gravity.CENTER
                minWidth = (52 * d).toInt()
                minHeight = (52 * d).toInt()
                setBackgroundResource(bgColor)
                setOnClickListener {
                    Folders.setEmoji(this@MainActivity, folder, e)
                    dialogBox.dismiss()
                    reload()
                }
            })
        }
        dialogBox.show()
    }

    private fun askRenameFolder(oldValue: String) {
        Actions.askRenameFolder(this, oldValue, service) { newValue ->
            if (filterValue == oldValue) filterValue = newValue
            textsRead.clear()
            reload()
        }
    }

    private fun askDeleteFolder(itemName: String) {
        val dir = File(Library.rootDir(this), itemName)
        if (!Library.emptyFolder(this, itemName)) {
            showNotice(getString(R.string.cartella_non_vuota, itemName))
            return
        }
        MaterialAlertDialogBuilder(this)
            .setTitle(getString(R.string.elimina_cartella_titolo, itemName))
            .setPositiveButton(R.string.elimina) { _, _ ->
                dir.deleteRecursively()      // only the app's hidden files remain (empty histories)
                if (filterValue == itemName) filterValue = ALL_ITEMS
                reload()
            }
            .setNegativeButton(R.string.annulla, null)
            .show()
    }

    private fun showNotice(textValue: String) {
        Snackbar.make(rootDir, textValue, Snackbar.LENGTH_LONG).setAnchorView(fab).show()
    }

    // ------------------------------------------------------------------
    // List
    // ------------------------------------------------------------------

    private inner class ParagraphAdapter : RecyclerView.Adapter<ParagraphAdapter.Row>() {
        private var menuItems: List<Item> = emptyList()
        private var words: List<String> = emptyList()

        fun setValue(newOnes: List<Item>, searchedWords: List<String>) {
            menuItems = newOnes
            words = searchedWords
            notifyDataSetChanged()
        }

        inner class Row(v: View) : RecyclerView.ViewHolder(v) {
            val boxView: View = v.findViewById(R.id.riquadro)
            val typeIcon: ImageView = v.findViewById(R.id.iconaTipo)
            val titleText: TextView = v.findViewById(R.id.titolo)
            val info: TextView = v.findViewById(R.id.info)
            val preview: TextView = v.findViewById(R.id.anteprima)
            val star: ImageButton = v.findViewById(R.id.btnStella)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Row(LayoutInflater.from(parent.context).inflate(R.layout.item_registrazione, parent, false).also { Motion.pressable(it) })

        override fun getItemCount() = menuItems.size

        override fun onBindViewHolder(h: Row, positionValue: Int) {
            Groups.bgColor(h.itemView, positionValue, itemCount)
            val voice = menuItems[positionValue]
            val r = voice.recording
            h.titleText.text = highlight(h.titleText, r.itemName, Search.positions(Search.normalizeText(r.itemName), words))

            // Box on the left: the recording type; red if this very one is being recorded.
            val s = service
            val isRecording = s != null && s.currentBase == r.base &&
                (s.phase == Phase.RECORDING || s.phase == Phase.CLOSING)
            val isBusy = s?.isBusy(r.base) == true
            h.typeIcon.setImageResource(Setup.iconOf(this@MainActivity, r))
            val (bottomColor, foregroundColor) = when {
                isRecording -> com.google.android.material.R.attr.colorErrorContainer to com.google.android.material.R.attr.colorOnErrorContainer
                isBusy -> com.google.android.material.R.attr.colorPrimaryContainer to com.google.android.material.R.attr.colorOnPrimaryContainer
                else -> com.google.android.material.R.attr.colorSecondaryContainer to com.google.android.material.R.attr.colorOnSecondaryContainer
            }
            // Different shapes to draw attention: soft star while recording, rounded box otherwise.
            if (isRecording) {
                // The star spins while recording and stops when paused.
                val colorValue = MaterialColors.getColor(h.boxView, bottomColor)
                val star = (h.boxView.background as? ExpressiveShape)?.takeIf { it.kind == ExpressiveShape.Kind.STAR }
                    ?: ExpressiveShape(ExpressiveShape.Kind.STAR, colorValue).also {
                        h.boxView.backgroundTintList = null
                        h.boxView.background = it
                    }
                star.colorValue = colorValue
                star.spin(service?.paused != true)
            } else {
                (h.boxView.background as? ExpressiveShape)?.spin(false)
                h.boxView.setBackgroundResource(R.drawable.sfondo_riquadro)
                h.boxView.backgroundTintList = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(h.boxView, bottomColor))
            }
            // For screen readers the icon says the type ("Lecture"), read before the title.
            h.typeIcon.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_YES
            h.typeIcon.contentDescription = Setup.nameOf(this@MainActivity, r)
            h.typeIcon.imageTintList = android.content.res.ColorStateList.valueOf(MaterialColors.getColor(h.typeIcon, foregroundColor))

            val parts = ArrayList<String>()
            when {
                isRecording -> parts.add(getString(R.string.stato_in_registrazione))
                isBusy -> parts.add(getString(R.string.stato_in_elaborazione))
            }
            parts.add(dateFormat.format(Date(r.dateMs)))
            if (r.audio.exists() && !isRecording) parts.add(Library.shortDuration(r.durationMs))
            if ((section != Section.RECORDINGS_KEY || filterValue != r.folder) && r.folder.isNotEmpty()) {
                parts.add(Folders.tagLabel(this@MainActivity, r.folder))
            }
            val noteCountOf = if (r.notes.exists()) Notes.readIn(r.base).size else 0
            if (noteCountOf > 0) parts.add(resources.getQuantityString(R.plurals.n_note, noteCountOf, noteCountOf))
            h.info.text = parts.joinToString(" · ")

            val extractedFile = voice.extractedFile
            if (extractedFile != null) {
                h.preview.text = highlight(h.preview, extractedFile.first, extractedFile.second)
                h.preview.alpha = 1f
            } else {
                val preview = r.preview()
                h.preview.text = preview.ifBlank { getString(R.string.senza_trascrizione) }
                h.preview.alpha = if (preview.isBlank()) 0.6f else 1f
            }

            h.star.setImageResource(if (r.favorite) R.drawable.ic_stella_piena else R.drawable.ic_stella)
            h.star.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(
                    h.star,
                    if (r.favorite) androidx.appcompat.R.attr.colorPrimary
                    else com.google.android.material.R.attr.colorOnSurfaceVariant,
                )
            )
            h.star.contentDescription = getString(if (r.favorite) R.string.togli_preferiti else R.string.aggiungi_preferiti)
            h.star.setOnClickListener {
                r.setFavorite(!r.favorite)
                reload()
            }

            h.itemView.setOnClickListener {
                // The one being recorded: go back to the recording screen (like "Back to recording").
                val stillRunning = service?.let { sv ->
                    sv.currentBase == r.base && (sv.phase == Phase.RECORDING || sv.phase == Phase.CLOSING)
                } == true
                if (stillRunning) {
                    startActivity(Intent(this@MainActivity, RecordActivity::class.java))
                    return@setOnClickListener
                }
                startActivity(
                    Intent(this@MainActivity, DetailActivity::class.java)
                        .putExtra(DetailActivity.EXTRA_BASE, r.base)
                        .putExtra(DetailActivity.EXTRA_SEARCH, question)
                )
            }
            h.itemView.setOnLongClickListener {
                Actions.showSheet(this@MainActivity, r, service) {
                    textsRead.remove(r.base)
                    reload()
                }
                true
            }
            Accessibility.labelActions(h.itemView, longClick = getString(R.string.a11y_altre_azioni))
        }

        private fun highlight(v: View, textValue: String, location: List<IntRange>): CharSequence {
            if (location.isEmpty()) return textValue
            val bgColor = MaterialColors.getColor(v, com.google.android.material.R.attr.colorPrimaryContainer)
            val colorValue = MaterialColors.getColor(v, com.google.android.material.R.attr.colorOnPrimaryContainer)
            val s = SpannableString(textValue)
            for (r in location) {
                if (r.first < 0 || r.last >= textValue.length) continue
                s.setSpan(BackgroundColorSpan(bgColor), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s.setSpan(ForegroundColorSpan(colorValue), r.first, r.last + 1, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            return s
        }
    }

    // ------------------------------------------------------------------
    // Folders section
    // ------------------------------------------------------------------

    /** The folder grid; the last card creates a new folder. */
    private inner class FolderAdapter : RecyclerView.Adapter<FolderAdapter.Tab>() {
        private var folders: List<String> = emptyList()

        fun setValue(newOnes: List<String>) {
            folders = newOnes
            notifyDataSetChanged()
        }

        inner class Tab(v: View) : RecyclerView.ViewHolder(v) {
            val boxView: View = v.findViewById(R.id.riquadroCartella)
            val iconView: ImageView = v.findViewById(R.id.iconaCartella)
            val emoji: TextView = v.findViewById(R.id.emojiCartella)
            val itemName: TextView = v.findViewById(R.id.nomeCartella)
            val howMany: TextView = v.findViewById(R.id.quanteCartella)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            Tab(LayoutInflater.from(parent.context).inflate(R.layout.item_cartella, parent, false).also { Motion.pressable(it) })

        override fun getItemCount() = folders.size + 1

        override fun onBindViewHolder(h: Tab, positionValue: Int) {
            if (positionValue == folders.size) {
                // "New folder"
                h.iconView.visibility = View.VISIBLE
                h.emoji.visibility = View.GONE
                h.iconView.setImageResource(R.drawable.ic_aggiungi)
                h.boxView.setBackgroundResource(R.drawable.sfondo_riquadro)
                h.boxView.backgroundTintList = android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(h.boxView, com.google.android.material.R.attr.colorSurfaceContainerHighest)
                )
                h.iconView.imageTintList = android.content.res.ColorStateList.valueOf(
                    MaterialColors.getColor(h.iconView, androidx.appcompat.R.attr.colorPrimary)
                )
                h.itemName.setText(R.string.nuova_cartella)
                h.howMany.setText(R.string.nuova_cartella_desc)
                h.itemView.setOnClickListener { askNewFolder() }
                h.itemView.setOnLongClickListener(null)
                return
            }
            val c = folders[positionValue]
            val e = Folders.emoji(this@MainActivity, c)
            h.emoji.visibility = if (e != null) View.VISIBLE else View.GONE
            h.iconView.visibility = if (e != null) View.GONE else View.VISIBLE
            h.emoji.text = e
            h.iconView.setImageResource(R.drawable.ic_cartella)
            // Folders: one of the Material 3 Expressive shapes, always the same one for each folder (static).
            h.boxView.backgroundTintList = null
            h.boxView.background = FolderShape(
                c,
                MaterialColors.getColor(h.boxView, com.google.android.material.R.attr.colorPrimaryContainer),
            )
            h.iconView.imageTintList = android.content.res.ColorStateList.valueOf(
                MaterialColors.getColor(h.iconView, com.google.android.material.R.attr.colorOnPrimaryContainer)
            )
            h.itemName.text = c
            val n = Library.listAll(this@MainActivity, c).size
            h.howMany.text = resources.getQuantityString(R.plurals.n_registrazioni, n, n)
            h.itemView.setOnClickListener { chooseFilter(c) }
            h.itemView.setOnLongClickListener { folderOptions(c); true }
            Accessibility.labelActions(h.itemView, longClick = getString(R.string.a11y_opzioni_cartella))
        }
    }
}
