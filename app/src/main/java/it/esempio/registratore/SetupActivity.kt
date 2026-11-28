package it.esempio.registratore

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import androidx.activity.OnBackPressedCallback
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * Initial setup, the first time the app is opened (can be redone from the settings):
 *  1. welcome;
 *  2. live transcription with Google, yes or no (with the privacy notice);
 *  3. which categories to use (Lecture, Other, Interview);
 *  4. a star on GitHub, if you like the app.
 * Everything can be changed later in the settings.
 */
class SetupActivity : BaseActivity() {

    private var step = 0
    private val steps = 4

    /** The choice in step 2: null = not chosen yet. */
    private var choice: LiveChoice? = null

    private enum class LiveChoice { PARAKEET, SERVICE, NO }

    private lateinit var iconView: ImageView
    private lateinit var titleText: TextView
    private lateinit var textValue: TextView
    private lateinit var contentBox: LinearLayout
    private lateinit var cardNotice: View
    private lateinit var noticeTitle: TextView
    private lateinit var noticeText: TextView
    private lateinit var note: TextView
    private lateinit var bar: LinearProgressIndicator
    private lateinit var btnBack: MaterialButton
    private lateinit var btnForward: MaterialButton

    /** Installs the model pack (Parakeet) from the guide in step 2. */
    private val installer = ModelInstaller(this) { refreshGuide() }
    /** The guide to install Parakeet (step 2, when Parakeet is chosen). */
    private var guideView: View? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_configurazione)
        applyInsets(findViewById(R.id.radice))
        iconView = findViewById(R.id.iconaPasso)
        titleText = findViewById(R.id.titoloPasso)
        textValue = findViewById(R.id.testoPasso)
        contentBox = findViewById(R.id.contenutoPasso)
        cardNotice = findViewById(R.id.cardAvviso)
        noticeTitle = findViewById(R.id.titoloAvviso)
        noticeText = findViewById(R.id.testoAvviso)
        note = findViewById(R.id.notaPasso)
        bar = findViewById(R.id.barraPassi)
        btnBack = findViewById(R.id.btnIndietroPasso)
        btnForward = findViewById(R.id.btnAvantiPasso)

        // When redoing the setup, start from the current choices.
        if (Setup.done(this)) {
            choice = when {
                !Setup.live(this) -> LiveChoice.NO
                Setup.parakeetEngine(this) -> LiveChoice.PARAKEET
                else -> LiveChoice.SERVICE
            }
        }
        step = savedInstanceState?.getInt("passo") ?: 0
        savedInstanceState?.getString("scelta")?.let { choice = LiveChoice.valueOf(it) }

        btnForward.setOnClickListener { forward() }
        btnBack.setOnClickListener { back() }
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() = back()
        })
        reveal(animated = false)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putInt("passo", step)
        choice?.let { outState.putString("scelta", it.name) }
    }

    override fun onStateChanged() {}

    private fun forward() {
        if (step == 1) {
            val s = choice ?: return
            // Parakeet without the models: can't go on, the guide shows how to import them.
            if (s == LiveChoice.PARAKEET && !Parakeet.available(this)) {
                showGuideNeeded()
                return
            }
            Setup.setLive(this, s != LiveChoice.NO)
            if (s != LiveChoice.NO) Setup.setParakeetEngine(this, s == LiveChoice.PARAKEET)
            else Setup.setTranscribeAfter(this, true)
        }
        if (step < steps - 1) {
            step++
            reveal(animated = true)
        } else {
            Setup.markDone(this)
            finish()
        }
    }

    private fun back() {
        if (step > 0) {
            step--
            reveal(animated = true)
        } else {
            finish()
        }
    }

    private fun reveal(animated: Boolean) {
        bar.setProgressCompat(step + 1, animated)
        btnBack.visibility = if (step == 0) View.INVISIBLE else View.VISIBLE
        btnForward.setText(if (step == steps - 1) R.string.inizia else R.string.avanti)
        contentBox.removeAllViews()
        cardNotice.visibility = View.GONE
        note.visibility = View.GONE
        when (step) {
            0 -> stepWelcome()
            1 -> stepTranscription()
            2 -> stepCategories()
            else -> stepStar()
        }
        updateNextButton()
        findViewById<ScrollView>(R.id.scorri).scrollTo(0, 0)
        if (animated) {
            // The new content slides in a little and fades in.
            val viewOf = findViewById<View>(R.id.scorri)
            viewOf.alpha = 0f
            viewOf.translationX = 40 * resources.displayMetrics.density
            viewOf.animate().alpha(1f).translationX(0f).setDuration(260).setInterpolator(Motion.EMPHASIZED).start()
        }
    }

    private fun updateNextButton() {
        btnForward.isEnabled = step != 1 || choice != null
    }

    private fun stepWelcome() {
        iconView.setImageResource(R.drawable.ic_mic)
        titleText.setText(R.string.config_benvenuto)
        textValue.setText(R.string.config_benvenuto_testo)
        // At the bottom: record only with people's consent.
        noticeTitle.setText(R.string.consenso_titolo)
        noticeText.setText(R.string.consenso_testo)
        cardNotice.visibility = View.VISIBLE
        note.setText(R.string.config_si_cambia_dopo)
        note.visibility = View.VISIBLE
    }

    private fun stepTranscription() {
        iconView.setImageResource(R.drawable.ic_trascrivi)
        titleText.setText(R.string.config_trascrizione)
        textValue.setText(R.string.config_trascrizione_testo)
        noticeTitle.setText(R.string.privacy_google_titolo)
        noticeText.setText(R.string.privacy_google_testo)
        val tabs = ArrayList<Pair<MaterialCardView, LiveChoice>>()
        val guide = LayoutInflater.from(this).inflate(R.layout.guida_modelli, contentBox, false)
        guideView = guide
        installer.bindGuide(guide)
        guide.visibility = View.GONE
        fun choose(t: LiveChoice, fromTap: Boolean = false) {
            val google = RecorderService.chosenService(this)?.packageName?.startsWith("com.google.") == true
            // Google: the privacy notice as a dialog, so it can't go unnoticed; "Cancel" keeps the previous choice.
            if (fromTap && t == LiveChoice.SERVICE && google && choice != LiveChoice.SERVICE) {
                Setup.googlePrivacyNotice(this, onConfirm = { chooseRef?.invoke(t, false) })
                return
            }
            choice = t
            for ((s, valueNum) in tabs) {
                s.isChecked = valueNum == t
                s.findViewById<RadioButton>(R.id.radioOpzione).isChecked = valueNum == t
            }
            // The privacy notice only for Google (it also stays on the page); and if something is missing, say so.
            Motion.reveal(cardNotice, t == LiveChoice.SERVICE && google)
            // Parakeet: the guide to install it, right below the choices (and scrolled into view).
            val showGuide = t == LiveChoice.PARAKEET
            val wasHidden = guide.visibility != View.VISIBLE
            Motion.reveal(guide, showGuide)
            if (showGuide && wasHidden && !Parakeet.available(this)) {
                val scroll = findViewById<ScrollView>(R.id.scorri)
                guide.post { scroll.smoothScrollTo(0, guide.top + contentBox.top - (16 * resources.displayMetrics.density).toInt()) }
            }
            val problem = when {
                t == LiveChoice.SERVICE && RecorderService.chosenService(this) == null -> R.string.nessun_servizio
                t == LiveChoice.PARAKEET && !Parakeet.available(this) -> R.string.config_parakeet_serve_pacchetto
                else -> 0
            }
            note.visibility = if (problem != 0) View.VISIBLE else View.GONE
            if (problem != 0) note.setText(problem)
            updateNextButton()
        }
        fun option(valueNum: LiveChoice, iconRes: Int, t: Int, d: Int) {
            val v = LayoutInflater.from(this).inflate(R.layout.opzione_configurazione, contentBox, false) as MaterialCardView
            v.findViewById<ImageView>(R.id.iconaOpzione).setImageResource(iconRes)
            v.findViewById<TextView>(R.id.titoloOpzione).setText(t)
            v.findViewById<TextView>(R.id.testoOpzione).setText(d)
            v.setOnClickListener { choose(valueNum, fromTap = true) }
            contentBox.addView(v)
            tabs.add(v to valueNum)
        }
        option(LiveChoice.PARAKEET, R.drawable.ic_trascrivi, R.string.config_vivo_parakeet, R.string.config_vivo_parakeet_desc)
        option(LiveChoice.SERVICE, R.drawable.ic_auto, R.string.config_vivo_google, R.string.config_vivo_google_desc)
        option(LiveChoice.NO, R.drawable.ic_onda, R.string.config_vivo_no, R.string.config_vivo_no_desc)
        contentBox.addView(guide)
        chooseRef = { t, tap -> choose(t, tap) }
        choice?.let { choose(it) }
    }

    /** Used by the Google dialog to complete the choice after "Turn on". */
    private var chooseRef: ((LiveChoice, Boolean) -> Unit)? = null

    /** After installing: the guide shows "installed" (and the "models missing" note goes away). */
    private fun refreshGuide() {
        guideView?.let { installer.bindGuide(it) }
        if (step == 1 && choice == LiveChoice.PARAKEET && Parakeet.available(this)) note.visibility = View.GONE
    }

    /** "Next" with Parakeet but no models: scroll to the guide and make it noticeable. */
    private fun showGuideNeeded() {
        val guide = guideView ?: return
        val scroll = findViewById<ScrollView>(R.id.scorri)
        note.setText(R.string.config_parakeet_serve_pacchetto)
        note.visibility = View.VISIBLE
        guide.post {
            scroll.smoothScrollTo(0, guide.top + contentBox.top - (16 * resources.displayMetrics.density).toInt())
            guide.animate().translationX(8 * resources.displayMetrics.density).setDuration(60).withEndAction {
                guide.animate().translationX(0f).setDuration(240).setInterpolator(Motion.EMPHASIZED).start()
            }.start()
        }
        guide.announceForAccessibility(getString(R.string.config_parakeet_serve_pacchetto))
        Toast.makeText(this, R.string.config_parakeet_serve_pacchetto, Toast.LENGTH_SHORT).show()
    }

    private fun stepCategories() {
        iconView.setImageResource(R.drawable.ic_lezione)
        titleText.setText(R.string.config_categorie)
        textValue.setText(R.string.config_categorie_testo)
        val rows = LinkedHashMap<String, SettingRow>()
        fun updateLocks() {
            val activeOnes = Setup.categories(this)
            for ((kind, r) in rows) r.switchView.isEnabled = !(activeOnes.size == 1 && kind in activeOnes)
            note.visibility = View.VISIBLE
            note.text = if (activeOnes.size == 1) getString(R.string.config_una_categoria, Setup.itemName(this, activeOnes[0]))
            else getString(R.string.config_piu_categorie)
        }
        for (kind in Setup.CATEGORIES) {
            rows[kind] = SettingRow.addItem(
                contentBox, Setup.iconView(kind), Setup.itemName(this, kind), Setup.jobDescription(this, kind),
                switchView = kind in Setup.categories(this),
                onChanged = { r, yes ->
                    if (!Setup.setCategory(this, kind, yes)) {
                        r.setSilently(true) { _, v -> Setup.setCategory(this, kind, v); updateLocks() }
                        Toast.makeText(this, R.string.categoria_almeno_una, Toast.LENGTH_SHORT).show()
                    }
                    updateLocks()
                },
            )
        }
        Groups.groupItems(contentBox)
        updateLocks()
    }

    /** Last step: supporting the project with a star on GitHub (optional, "Start" goes on anyway). */
    private fun stepStar() {
        iconView.setImageResource(R.drawable.ic_github)
        titleText.setText(R.string.config_stella)
        textValue.setText(R.string.config_stella_testo)
        val button = LayoutInflater.from(this).inflate(R.layout.pulsante_stella, contentBox, false)
        button.setOnClickListener { Project.openRepo(this) }
        contentBox.addView(button)
        note.setText(R.string.config_stella_nota)
        note.visibility = View.VISIBLE
    }
}
