package it.esempio.registratore

import android.view.LayoutInflater
import android.view.View
import android.widget.Button
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.progressindicator.LinearProgressIndicator

/**
 * The "job in progress" banner (banner_lavoro.xml layout): progress bar, Cancel button
 * and, if other jobs are pending, a list that opens to see them and remove them from the queue.
 */
class WorkBanner(
    rootDir: View,
    private val cancelJob: () -> Unit,
    private val removeItem: (Long) -> Unit,
) {
    private val banner: View = rootDir.findViewById(R.id.bannerLavoro)
    private val titleText: TextView = rootDir.findViewById(R.id.txtLavoro)
    private val detailText: TextView = rootDir.findViewById(R.id.txtLavoroDettaglio)
    private val bar: LinearProgressIndicator = rootDir.findViewById(R.id.progresso)
    private val btnCancel: Button = rootDir.findViewById(R.id.btnAnnulla)
    private val queueRow: View = rootDir.findViewById(R.id.rigaCoda)
    private val txtQueue: TextView = rootDir.findViewById(R.id.txtCoda)
    private val arrow: ImageView = rootDir.findViewById(R.id.frecciaCoda)
    private val queueList: LinearLayout = rootDir.findViewById(R.id.listaCoda)

    private var opened = false
    private var lastQueue: List<Long> = emptyList()

    init {
        btnCancel.setOnClickListener { cancelJob() }
        queueRow.setOnClickListener {
            opened = !opened
            queueList.visibility = if (opened) View.VISIBLE else View.GONE
            arrow.rotation = if (opened) 180f else 0f
        }
    }

    /**
     * @param onlyFor if not null, the banner appears only if the job concerns this recording
     */
    fun reveal(s: RecorderService?, onlyFor: String? = null) {
        val visibleFlag = s != null && s.phase == RecorderService.Phase.WORK &&
            (onlyFor == null || s.currentBase == onlyFor)
        banner.visibility = if (visibleFlag) View.VISIBLE else View.GONE
        if (!visibleFlag || s == null) return

        titleText.text = if (s.percent >= 0) "${s.jobDescription}… ${s.percent}%" else "${s.jobDescription}…"
        val itemName = s.currentBase?.let { java.io.File(it).name }
        detailText.text = itemName.orEmpty()
        detailText.visibility = if (onlyFor == null && itemName != null) View.VISIBLE else View.GONE
        bar.setProgressCompat(s.percent.coerceAtLeast(0), true)

        // Pending jobs
        val queue = s.queued()
        queueRow.visibility = if (queue.isEmpty()) View.GONE else View.VISIBLE
        if (queue.isEmpty()) {
            opened = false
            queueList.visibility = View.GONE
            arrow.rotation = 0f
        }
        txtQueue.text = banner.context.resources.getQuantityString(R.plurals.lavori_in_coda, queue.size, queue.size)
        val ids = queue.map { it.id }
        if (ids != lastQueue) {
            lastQueue = ids
            queueList.removeAllViews()
            val inflater = LayoutInflater.from(banner.context)
            for (l in queue) {
                val row = inflater.inflate(R.layout.riga_coda, queueList, false)
                row.findViewById<TextView>(R.id.txtDescrizione).text = l.jobDescription
                row.findViewById<TextView>(R.id.txtNome).text = l.itemName
                row.findViewById<ImageButton>(R.id.btnRimuovi).setOnClickListener { removeItem(l.id) }
                queueList.addView(row)
            }
        }
    }
}
