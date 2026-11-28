package it.esempio.registratore

import android.content.Intent
import android.os.Bundle
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.FileProvider
import com.google.android.material.appbar.MaterialToolbar
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.color.MaterialColors
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import it.esempio.registratore.SettingRow.Companion.describe
import it.esempio.registratore.SettingRow.Companion.showValue

class SettingsActivity : BaseActivity() {

    private lateinit var micContainer: LinearLayout

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_impostazioni)
        applyInsets(findViewById(R.id.radice))
        findViewById<MaterialToolbar>(R.id.toolbar).setNavigationOnClickListener { finish() }

        setupCategories()
        micContainer = findViewById(R.id.contenitoreMicrofono)
        loadMicrophones()
        setupTranscription()
        setupPlayback()
        setupImport()
        setupModels()
        setupAudio()
        setupProfile()
        setupAppearance()
        setupDiagnostics()
        setupAbout()
        setupGithub()
    }

    override fun onStateChanged() {}

    override fun onMicrophonesChanged() = loadMicrophones()

    private val prefs get() = getSharedPreferences(RecorderService.PREFS, MODE_PRIVATE)

    // ------------------------------------------------------------------
    // Recording: categories and microphone
    // ------------------------------------------------------------------

    /**
     * A row with a switch for each category, built-in or created by the user; the last enabled one
     * can't be turned off. Tapping a user mode opens it for editing; at the bottom, "New mode".
     */
    private fun setupCategories() {
        val container: LinearLayout = findViewById(R.id.contenitoreCategorie)
        container.removeAllViews()
        val rows = LinkedHashMap<String, SettingRow>()
        fun updateLocks() {
            val activeOnes = Setup.categories(this)
            // If only one is left, its switch is locked (on).
            for ((kind, r) in rows) r.switchView.isEnabled = !(activeOnes.size == 1 && kind in activeOnes)
        }
        for (kind in Setup.allKinds(this)) {
            val r = SettingRow.addItem(
                container, Setup.iconFor(this, kind), Setup.itemName(this, kind), Setup.jobDescription(this, kind),
                switchView = kind in Setup.categories(this),
                onChanged = { r, yes ->
                    if (!Setup.setCategory(this, kind, yes)) {
                        r.setSilently(true) { rr, v -> Setup.setCategory(this, kind, v); updateLocks() }
                        Toast.makeText(this, R.string.categoria_almeno_una, Toast.LENGTH_SHORT).show()
                    }
                    updateLocks()
                },
            )
            Modes.find(this, kind)?.let { mode ->
                // The switch still turns it on and off; the rest of the row opens its settings.
                r.viewOf.setOnClickListener { ModeActivity.open(this, mode) }
                Accessibility.labelActions(r.viewOf, click = getString(R.string.modo_modifica))
            }
            rows[kind] = r
        }
        SettingRow.addItem(container, R.drawable.ic_aggiungi, getString(R.string.modo_nuova), getString(R.string.modo_nuova_desc), onPress = {
            ModeActivity.open(this, null)
        })
        Groups.groupItems(container)
        // User modes: swipe left to delete (red trash), right for their settings (grey).
        for ((kind, r) in rows) {
            val mode = Modes.find(this, kind) ?: continue
            SwipeActions.attach(
                r.viewOf, getString(R.string.elimina), getString(R.string.modo_modifica),
                onDelete = { reset -> ModeActivity.askDelete(this, mode, onDeleted = { setupCategories() }, onCancel = reset) },
                onSettings = { ModeActivity.open(this, mode) },
            )
        }
        updateLocks()
    }

    /** The microphone: a row that opens the choice. */
    private fun loadMicrophones() {
        val c = micContainer
        c.removeAllViews()
        val choice = Microphones.chosenKey(this)
        val externals = Microphones.externals(this)
        val menuItems = listOf("" to getString(R.string.mic_telefono)) + externals.map { Microphones.keyOf(it) to Microphones.itemName(this, it) }
        val chosenName = menuItems.firstOrNull { it.first == choice }?.second
            ?: if (choice.isEmpty()) getString(R.string.mic_telefono)
            else getString(R.string.mic_scollegato, choice.substringAfter('|').ifBlank { getString(R.string.mic_esterno) })
        SettingRow.addItem(c, R.drawable.ic_mic, getString(R.string.sezione_microfono), chosenName, onPress = {
            MaterialAlertDialogBuilder(this)
                .setTitle(R.string.sezione_microfono)
                .setSingleChoiceItems(menuItems.map { it.second }.toTypedArray<CharSequence>(), menuItems.indexOfFirst { it.first == choice }) { d, i ->
                    d.dismiss()
                    val keyOf = menuItems[i].first
                    val device = externals.firstOrNull { Microphones.keyOf(it) == keyOf }
                    if (device != null && Microphones.isBluetooth(device)) {
                        Microphones.headsetWarning(this, onConfirm = { Microphones.setValue(this, keyOf); loadMicrophones() }, cancelJob = {})
                    } else {
                        Microphones.setValue(this, keyOf)
                        loadMicrophones()
                    }
                }
                .setNegativeButton(R.string.annulla, null)
                .show()
        })
        Groups.groupItems(c)
        // The explanation below.
        c.addView(TextView(this, null, 0, R.style.NotaSezione).apply { setText(R.string.spiegazione_microfono) })
        (c.getChildAt(1).layoutParams as? LinearLayout.LayoutParams)?.topMargin = (8 * resources.displayMetrics.density).toInt()
    }

    // ------------------------------------------------------------------
    // Transcription: live (Google) or at the end (Parakeet)
    // ------------------------------------------------------------------

    private fun setupTranscription() {
        val c: LinearLayout = findViewById(R.id.contenitoreTrascrizione)
        val note: TextView = findViewById(R.id.txtNotaTrascrizione)
        c.removeAllViews()
        val live = Setup.live(this)
        val services = RecorderService.installedServices(this)
        fun tagLabel(cn: android.content.ComponentName) = try {
            packageManager.getServiceInfo(cn, 0).loadLabel(packageManager).toString()
        } catch (_: Exception) {
            cn.packageName
        }
        fun isGoogle(cn: android.content.ComponentName?) = cn?.packageName?.startsWith("com.google.") == true
        SettingRow.addItem(
            c, R.drawable.ic_trascrivi, getString(R.string.opzione_dal_vivo), getString(R.string.dal_vivo_desc),
            switchView = live,
            onChanged = { r, yes ->
                val withGoogle = !Setup.parakeetEngine(this) && isGoogle(RecorderService.chosenService(this))
                if (yes && withGoogle) {
                    // With Google, the privacy notice first; if not accepted, the switch goes back off.
                    Setup.googlePrivacyNotice(
                        this,
                        onConfirm = { Setup.setLive(this, true); c.post { setupTranscription() } },
                        cancelJob = { r.setSilently(false) { _, _ -> }; c.post { setupTranscription() } },
                    )
                } else {
                    Setup.setLive(this, yes)
                    c.post { setupTranscription() }
                }
            },
        )
        if (live) {
            // Who transcribes: Parakeet on the phone or an installed recognition service (Google or others).
            val withParakeet = Setup.parakeetEngine(this)
            val chosen = RecorderService.chosenService(this)
            SettingRow.addItem(
                c, R.drawable.ic_auto, getString(R.string.chi_trascrive),
                when {
                    withParakeet -> getString(R.string.motore_parakeet)
                    chosen == null -> getString(R.string.nessun_servizio)
                    else -> tagLabel(chosen)
                },
                onPress = {
                    val menuItems = listOf(getString(R.string.motore_parakeet)) + services.map { tagLabel(it) }
                    val currentOne = if (withParakeet) 0 else services.indexOf(chosen) + 1
                    MaterialAlertDialogBuilder(this)
                        .setTitle(R.string.chi_trascrive)
                        .setSingleChoiceItems(menuItems.toTypedArray<CharSequence>(), currentOne) { d, i ->
                            d.dismiss()
                            if (i == 0) {
                                Setup.setParakeetEngine(this, true)
                                setupTranscription()
                                return@setSingleChoiceItems
                            }
                            val cn = services[i - 1]
                            val applyOn = {
                                prefs.edit().putString(RecorderService.KEY_SERVICE, cn.flattenToString()).apply()
                                Setup.setParakeetEngine(this, false)
                                setupTranscription()
                            }
                            if (isGoogle(cn)) Setup.googlePrivacyNotice(this, onConfirm = applyOn) else applyOn()
                        }
                        .setNegativeButton(R.string.annulla, null)
                        .show()
                },
            )
            if (!withParakeet) {
                SettingRow.addItem(
                    c, R.drawable.ic_lingua, getString(R.string.lingua_titolo), Languages.itemName(Languages.choice(this)),
                    onPress = {
                        val entries = Languages.entries(this)
                        val codes = entries.map { it.first }
                        MaterialAlertDialogBuilder(this)
                            .setTitle(R.string.lingua_titolo)
                            .setSingleChoiceItems(entries.map { it.second }.toTypedArray<CharSequence>(), codes.indexOf(Languages.choice(this))) { d, i ->
                                Languages.setValue(this, codes[i])
                                d.dismiss()
                                setupTranscription()
                            }
                            .setNegativeButton(R.string.annulla, null)
                            .show()
                    },
                )
            }
            note.setText(
                when {
                    withParakeet -> R.string.nota_dal_vivo_parakeet
                    isGoogle(chosen) -> R.string.nota_dal_vivo_google
                    else -> R.string.nota_dal_vivo_servizio
                }
            )
        } else {
            SettingRow.addItem(
                c, R.drawable.ic_testo, getString(R.string.opzione_trascrivi_dopo), getString(R.string.trascrivi_dopo_desc),
                switchView = Setup.transcribeAfter(this),
                onChanged = { _, yes -> Setup.setTranscribeAfter(this, yes) },
            )
            note.setText(R.string.nota_senza_dal_vivo)
        }
        Groups.groupItems(c)
    }

    // ------------------------------------------------------------------
    // Playback
    // ------------------------------------------------------------------

    private fun setupPlayback() {
        val c: LinearLayout = findViewById(R.id.contenitoreAscolto)
        c.removeAllViews()
        SettingRow.addItem(
            c, R.drawable.ic_play, getString(R.string.ascolto_background), getString(R.string.ascolto_background_desc),
            switchView = Setup.backgroundPlayback(this),
            onChanged = { _, yes -> Setup.setImportOption(this, Setup.KEY_BACKGROUND_PLAYBACK, yes) },
        )
        Groups.groupItems(c)
    }

    // ------------------------------------------------------------------
    // Importing: what happens to imported or shared audio and video files
    // ------------------------------------------------------------------

    private fun setupImport() {
        val c: LinearLayout = findViewById(R.id.contenitoreImportazione)
        c.removeAllViews()
        val withParakeet = Parakeet.available(this)
        lateinit var speakersRow: SettingRow
        SettingRow.addItem(
            c, R.drawable.ic_trascrivi, getString(R.string.importa_trascrivi),
            getString(if (withParakeet) R.string.importa_trascrivi_desc else R.string.importa_trascrivi_servizio_desc),
            switchView = Setup.importTranscribe(this),
            onChanged = { _, yes ->
                Setup.setImportOption(this, Setup.KEY_IMPORT_TRANSCRIBE, yes)
                // Telling speakers apart needs the transcript.
                speakersRow.enabledFlag = yes
            },
        )
        speakersRow = SettingRow.addItem(
            c, R.drawable.ic_persone, getString(R.string.importa_interlocutori), getString(R.string.importa_interlocutori_desc),
            switchView = prefs.getBoolean(Setup.KEY_IMPORT_SPEAKERS, false),
            onChanged = { _, yes -> Setup.setImportOption(this, Setup.KEY_IMPORT_SPEAKERS, yes) },
        )
        speakersRow.enabledFlag = Setup.importTranscribe(this)
        SettingRow.addItem(
            c, R.drawable.ic_rumore, getString(R.string.importa_senza_rumore), getString(R.string.importa_senza_rumore_desc),
            switchView = Setup.importDenoise(this),
            onChanged = { _, yes -> Setup.setImportOption(this, Setup.KEY_IMPORT_DENOISE, yes) },
        )
        SettingRow.addItem(
            c, R.drawable.ic_compressore, getString(R.string.importa_comprimi), getString(R.string.importa_comprimi_desc),
            switchView = Setup.importCompress(this),
            onChanged = { _, yes -> Setup.setImportOption(this, Setup.KEY_IMPORT_COMPRESS, yes) },
        )
        Groups.groupItems(c)
    }

    /** The models that run on the phone, and whether they are present. */
    private fun setupModels() {
        val c: LinearLayout = findViewById(R.id.contenitoreModelli)
        val models = ModelStore.topLevelModels(this)
        val hasVoiceModel = models.any { Speakers.isSpeakerModel(it) }
        val hasDenoiser = models.any { Denoiser.isDenoiseModel(it) }
        val ok = MaterialColors.getColor(c, androidx.appcompat.R.attr.colorPrimary)
        val missingOne = MaterialColors.getColor(c, androidx.appcompat.R.attr.colorError)
        fun row(iconView: Int, titleText: Int, desc: Int, present: Boolean) {
            SettingRow.addItem(c, iconView, getString(titleText), getString(desc))
                .showValue(getString(if (present) R.string.presente else R.string.mancante), if (present) ok else missingOne)
        }
        row(R.drawable.ic_trascrivi, R.string.modello_parakeet, R.string.modello_parakeet_desc, Parakeet.available(this))
        // Silero: a switch if the model is there, otherwise "Missing" like the other models.
        if (SileroVad.available(this)) {
            SettingRow.addItem(
                c, R.drawable.ic_onda, getString(R.string.modello_silero), getString(R.string.modello_silero_desc),
                switchView = SileroVad.enabled(this),
                onChanged = { _, yes -> prefs.edit().putBoolean(SileroVad.KEY, yes).apply() },
            )
        } else {
            row(R.drawable.ic_onda, R.string.modello_silero, R.string.modello_silero_desc, false)
        }
        row(R.drawable.ic_persone, R.string.modello_voci, R.string.modello_voci_desc, hasVoiceModel)
        row(R.drawable.ic_rumore, R.string.modello_rumore, R.string.modello_rumore_desc, hasDenoiser)
        // The model pack: import it (or a newer one), and delete it to free space.
        SettingRow.addItem(c, R.drawable.ic_cartella, getString(R.string.guida_importa), getString(R.string.modelli_importa_desc), onPress = {
            installer.pick()
        })
        val importedMb = ModelStore.importedBytes(this) / (1024 * 1024)
        if (importedMb > 0) {
            SettingRow.addItem(c, R.drawable.ic_elimina, getString(R.string.modelli_elimina), getString(R.string.modelli_elimina_desc, importedMb), onPress = {
                MaterialAlertDialogBuilder(this)
                    .setTitle(R.string.modelli_elimina)
                    .setMessage(R.string.modelli_elimina_conferma)
                    .setNegativeButton(R.string.annulla, null)
                    .setPositiveButton(R.string.elimina) { _, _ ->
                        ModelStore.deleteImported(this)
                        recreate()
                    }
                    .show()
            })
        }
        Groups.groupItems(c)
        // Parakeet missing: the step-by-step guide, right below.
        val guide: android.widget.FrameLayout = findViewById(R.id.contenitoreGuidaModelli)
        guide.removeAllViews()
        if (!Parakeet.available(this)) {
            val g = layoutInflater.inflate(R.layout.guida_modelli, guide, false)
            installer.bindGuide(g)
            guide.addView(g)
        }
    }

    /** Installs the model pack; afterwards the screen is redrawn with the new models. */
    private val installer = ModelInstaller(this) { recreate() }

    // ------------------------------------------------------------------
    // Audio and noise profile
    // ------------------------------------------------------------------

    private fun setupAudio() {
        val qualityGroup: MaterialButtonToggleGroup = findViewById(R.id.sceltaQualitaImpostazioni)
        val formatGroup: MaterialButtonToggleGroup = findViewById(R.id.gruppoFormatoAudio)
        val txtQuality: TextView = findViewById(R.id.txtQualita)
        val qualityIds = listOf(R.id.btnQualita0, R.id.btnQualita1, R.id.btnQualita2)
        qualityGroup.check(qualityIds[prefs.getInt(Compression.KEY_QUALITY, Compression.DEFAULT_QUALITY).coerceIn(0, 2)])
        formatGroup.check(if (prefs.getString(Compression.KEY_FORMAT, "opus") == "aac") R.id.btnFormatoAac else R.id.btnFormatoOpus)
        fun showQuality() {
            val s = Compression.choices(this).first()
            txtQuality.text = getString(R.string.qualita_spiegazione, s.bitrate / 1000, Compression.mbPerHour(s))
        }
        showQuality()
        qualityGroup.addOnButtonCheckedListener { _, id, yes ->
            if (yes) {
                prefs.edit().putInt(Compression.KEY_QUALITY, qualityIds.indexOf(id).coerceAtLeast(0)).apply()
                showQuality()
            }
        }
        formatGroup.addOnButtonCheckedListener { _, id, yes ->
            if (yes) {
                prefs.edit().putString(Compression.KEY_FORMAT, if (id == R.id.btnFormatoAac) "aac" else "opus").apply()
                showQuality()
            }
        }
    }

    private fun setupProfile() {
        val txtProfile: TextView = findViewById(R.id.txtProfilo)
        val txtReduction: TextView = findViewById(R.id.txtRiduzione)
        val reductionSlider: com.google.android.material.slider.Slider = findViewById(R.id.sliderRiduzione)
        val btnDeleteProfile: View = findViewById(R.id.btnCancellaProfilo)
        fun showProfile() {
            val p = NoiseProfile.readIn(this)
            txtProfile.text = if (p == null) getString(R.string.profilo_nessuno) else getString(
                R.string.profilo_da, p.origin, "%.1f".format(p.durationMs / 1000.0),
                java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date(p.created)),
            )
            btnDeleteProfile.visibility = if (p == null) View.GONE else View.VISIBLE
        }
        showProfile()
        reductionSlider.value = prefs.getInt(NoiseProfile.KEY_REDUCTION, NoiseProfile.DEFAULT_REDUCTION).toFloat().coerceIn(6f, 30f)
        txtReduction.text = getString(R.string.riduzione_db, reductionSlider.value.toInt())
        reductionSlider.setLabelFormatter { v -> getString(R.string.riduzione_db, v.toInt()) }
        reductionSlider.addOnChangeListener { _, v, _ ->
            prefs.edit().putInt(NoiseProfile.KEY_REDUCTION, v.toInt()).apply()
            txtReduction.text = getString(R.string.riduzione_db, v.toInt())
        }
        btnDeleteProfile.setOnClickListener {
            NoiseProfile.erase(this)
            showProfile()
        }
    }

    // ------------------------------------------------------------------
    // Diagnostics and information
    // ------------------------------------------------------------------

    private fun setupDiagnostics() {
        val c: LinearLayout = findViewById(R.id.contenitoreDiagnostica)
        lateinit var row: SettingRow
        fun refresh() {
            row.describe(getString(R.string.diario_desc) + "\n" + getString(R.string.dimensione_diario, DebugLog.sizeOf() / 1024))
        }
        row = SettingRow.addItem(
            c, R.drawable.ic_diario, getString(R.string.opzione_diario), null,
            switchView = DebugLog.running(),
            onChanged = { _, yes ->
                DebugLog.setValue(this, yes)
                refresh()
            },
        )
        refresh()
        Groups.groupItems(c)
        findViewById<View>(R.id.btnCondividiDiario).setOnClickListener {
            val f = DebugLog.fileToShare(this)
            if (f == null || f.length() == 0L) {
                Toast.makeText(this, R.string.diario_vuoto, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val uri = FileProvider.getUriForFile(this, "$packageName.file", f)
            val sendIntent = Intent(Intent.ACTION_SEND)
                .setType("text/plain")
                .putExtra(Intent.EXTRA_SUBJECT, getString(R.string.condividi_diario))
                .putExtra(Intent.EXTRA_STREAM, uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            startActivity(Intent.createChooser(sendIntent, getString(R.string.condividi_diario)))
        }
        findViewById<View>(R.id.btnCancellaDiario).setOnClickListener {
            DebugLog.erase()
            refresh()
        }
    }

    private fun setupAbout() {
        val c: LinearLayout = findViewById(R.id.contenitoreInformazioni)
        SettingRow.addItem(c, R.drawable.ic_avviso, getString(R.string.sezione_privacy), getString(R.string.spiegazione_privacy))
        SettingRow.addItem(c, R.drawable.ic_cartella, getString(R.string.sezione_file), getString(R.string.apri_cartella_desc), onPress = {
            FolderDocumentsProvider.openScreen(this)
        })
        SettingRow.addItem(c, R.drawable.ic_auto, getString(R.string.rifai_configurazione), getString(R.string.rifai_configurazione_desc), onPress = {
            startActivity(Intent(this, SetupActivity::class.java))
        })
        val versionValue = try {
            packageManager.getPackageInfo(packageName, 0).versionName
        } catch (_: Exception) {
            null
        }
        SettingRow.addItem(c, R.drawable.ic_info, getString(R.string.versione_app), versionValue ?: "?")
        Groups.groupItems(c)
    }

    /** At the very bottom: the project on GitHub (code, news, reports, and a star if you like it). */
    private fun setupGithub() {
        val c: LinearLayout = findViewById(R.id.contenitoreGithub)
        c.removeAllViews()
        SettingRow.addItem(c, R.drawable.ic_github, getString(R.string.github_titolo), getString(R.string.github_desc), onPress = {
            Project.openRepo(this)
        })
        Groups.groupItems(c)
    }

    override fun onResume() {
        super.onResume()
        // After the initial setup was redone, or after installing a service.
        if (::micContainer.isInitialized) {
            setupTranscription()
            setupCategories()
        }
    }

    // ------------------------------------------------------------------
    // Appearance: theme, pure black, colors
    // ------------------------------------------------------------------

    private fun setupAppearance() {
        val themeGroup: MaterialButtonToggleGroup = findViewById(R.id.gruppoTema)
        themeGroup.check(
            when (Appearance.themeValue(this)) {
                Appearance.THEME_LIGHT -> R.id.temaChiaro
                Appearance.THEME_DARK -> R.id.temaScuro
                else -> R.id.temaAutomatico
            }
        )
        themeGroup.addOnButtonCheckedListener { _, id, chosen ->
            if (!chosen) return@addOnButtonCheckedListener
            val themeValue = when (id) {
                R.id.temaChiaro -> Appearance.THEME_LIGHT
                R.id.temaScuro -> Appearance.THEME_DARK
                else -> Appearance.THEME_AUTO
            }
            if (themeValue != Appearance.themeValue(this)) Appearance.setThemeMode(this, themeValue)
        }

        val swBlack: MaterialSwitch = findViewById(R.id.swNero)
        swBlack.isChecked = Appearance.black(this)
        swBlack.setOnCheckedChangeListener { _, v ->
            Appearance.setBlack(this, v)
            if (Appearance.dark(this)) recreate()
        }

        // Opening animation (the wax drop that becomes the seal): it can be turned off.
        val swOpening: MaterialSwitch = findViewById(R.id.swAnimazioneApertura)
        swOpening.isChecked = Appearance.openingAnimation(this)
        swOpening.setOnCheckedChangeListener { _, v -> Appearance.setOpeningAnimation(this, v) }

        // Colors: Material You (from the system) or a seed color picked here.
        val swMaterialYou: MaterialSwitch = findViewById(R.id.swMaterialYou)
        val cardColor: View = findViewById(R.id.cardColore)
        swMaterialYou.isChecked = Appearance.materialYou(this)
        cardColor.visibility = if (swMaterialYou.isChecked) View.GONE else View.VISIBLE
        swMaterialYou.setOnCheckedChangeListener { _, yes ->
            Motion.reveal(cardColor, !yes)
            Appearance.setMaterialYou(this, yes)
            // Let the switch animation finish, then recreate the screen with the new colors.
            swMaterialYou.postDelayed({ if (!isFinishing) recreate() }, 200)
        }

        val seed = Appearance.seed(this)
        val grid: android.widget.GridLayout = findViewById(R.id.tavolozze)
        val d = resources.displayMetrics.density
        val circles = ArrayList<ColorCircle>()
        fun choose(colorValue: Int) {
            if (colorValue == Appearance.colorValue(this)) return
            circles.forEach { it.chosen = it.seed == colorValue }
            Appearance.setColor(this, colorValue)
            grid.postDelayed({ if (!isFinishing) recreate() }, 150)
        }
        for (t in Appearance.PALETTES) {
            val c = ColorCircle(this, t.colorValue).apply {
                contentDescription = getString(t.itemName)
                layoutParams = android.widget.GridLayout.LayoutParams().apply {
                    width = (60 * d).toInt()
                    height = (60 * d).toInt()
                    setMargins((2 * d).toInt(), (4 * d).toInt(), (2 * d).toInt(), (4 * d).toInt())
                }
                setOnClickListener { choose(t.colorValue) }
            }
            c.chosen = !Appearance.materialYou(this) && t.colorValue == seed
            circles.add(c)
            grid.addView(c)
        }

        // Any color, written as #RRGGBB.
        val inputField: com.google.android.material.textfield.TextInputLayout = findViewById(R.id.campoEsadecimale)
        val textValue: com.google.android.material.textfield.TextInputEditText = findViewById(R.id.testoEsadecimale)
        textValue.setText(String.format("#%06X", seed and 0xFFFFFF))
        fun applyOn() {
            val t = textValue.text?.toString()?.trim()?.removePrefix("#").orEmpty()
            val v = if (t.length == 6) t.toLongOrNull(16) else null
            if (v == null) {
                inputField.error = getString(R.string.colore_non_valido)
                return
            }
            inputField.error = null
            choose((0xFF000000 or v).toInt())
        }
        inputField.setEndIconOnClickListener { applyOn() }
        textValue.setOnEditorActionListener { _, _, _ -> applyOn(); true }
        // Applied by itself too, a moment after a complete code is typed (before, the ✓ had to be pressed
        // and it looked like the color didn't change).
        val autoApply = Runnable { if (!isFinishing) applyOn() }
        textValue.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(e: android.text.Editable?) {
                textValue.removeCallbacks(autoApply)
                inputField.error = null
                val t = e?.toString()?.trim()?.removePrefix("#").orEmpty()
                if (t.length == 6 && textValue.hasFocus()) textValue.postDelayed(autoApply, 900)
            }
        })
    }
}
