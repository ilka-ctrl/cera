package it.esempio.registratore

import android.app.Activity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlin.math.roundToInt

/**
 * Volume statistics of a recording (from the waveform: level every 20 ms):
 * voice, background noise, how much speaking, pauses, clipped stretches, and a tip on what to use.
 */
object VolumeStats {

    class Outcome(
        val durationMs: Long,
        val voiceDb: Double,
        val noiseDb: Double,
        val maxDb: Double,
        val speechPercent: Int,
        val silenceMs: Long,
        val longestPauseMs: Long,
        val clippedMs: Long,
    ) {
        val ratioDb: Double get() = voiceDb - noiseDb
    }

    private fun db(v: Int) = v / 255.0 * 80 - 80

    fun computePeaks(peaks: ByteArray): Outcome {
        val step = Waveform.MS_PER_VALUE.toLong()
        val voice = Waveform.percentile(peaks, 0.95)
        val noise = Waveform.percentile(peaks, 0.10)
        var maximum = 0
        var speechFrames = 0
        var clipped = 0
        for (b in peaks) {
            val v = b.toInt() and 0xff
            if (v > maximum) maximum = v
            if (v >= voice - 80) speechFrames++        // within 25 dB of the voice
            if (v >= 252) clipped++             // close to the maximum for 20 ms in a row
        }
        // Pauses: at least 1.5 s, 30 dB below the voice.
        var silences = 0L
        var longest = 0L
        var i = 0
        while (i < peaks.size) {
            if ((peaks[i].toInt() and 0xff) >= voice - 96) {
                i++
                continue
            }
            var j = i
            while (j < peaks.size && (peaks[j].toInt() and 0xff) < voice - 96) j++
            val ms = (j - i) * step
            if (ms >= 1_500) {
                silences += ms
                if (ms > longest) longest = ms
            }
            i = j
        }
        return Outcome(
            peaks.size * step, db(voice), db(noise), db(maximum),
            if (peaks.isEmpty()) 0 else speechFrames * 100 / peaks.size, silences, longest, clipped * step,
        )
    }

    fun reveal(a: Activity, recording: Library.Recording) {
        val waitDialog = MaterialAlertDialogBuilder(a)
            .setTitle(R.string.statistiche_volume)
            .setView(a.layoutInflater.inflate(R.layout.dialogo_attesa, null).also { it.findViewById<View>(R.id.barraAttesa).visibility = View.GONE })
            .setNegativeButton(R.string.chiudi, null)
            .show()
        val app = a.applicationContext
        Thread {
            val p = Waveform.computePeaks(app, recording.current) { a.isFinishing }
            a.runOnUiThread {
                if (a.isDestroyed) return@runOnUiThread
                waitDialog.dismiss()
                if (p == null || p.isEmpty()) {
                    MaterialAlertDialogBuilder(a).setTitle(R.string.statistiche_volume)
                        .setMessage(R.string.onda_non_disponibile).setPositiveButton(R.string.ok, null).show()
                    return@runOnUiThread
                }
                val r = computePeaks(p)
                fun dB(x: Double) = a.getString(R.string.db, x.roundToInt().toString())
                val rows = listOf(
                    a.getString(R.string.stat_voce) to dB(r.voiceDb),
                    a.getString(R.string.stat_rumore) to dB(r.noiseDb),
                    a.getString(R.string.stat_rapporto) to dB(r.ratioDb),
                    a.getString(R.string.stat_massimo) to dB(r.maxDb),
                    a.getString(R.string.stat_parlato) to "${r.speechPercent}%",
                    a.getString(R.string.stat_silenzi) to Library.shortDuration(r.silenceMs),
                    a.getString(R.string.stat_pausa) to Library.shortDuration(r.longestPauseMs),
                    a.getString(R.string.stat_saturati) to if (r.clippedMs == 0L) a.getString(R.string.stat_nessuno) else Library.shortDuration(r.clippedMs),
                )
                val tips = ArrayList<String>()
                if (r.voiceDb < -30) tips.add(a.getString(R.string.consiglio_basso))
                if (r.ratioDb < 18) tips.add(a.getString(R.string.consiglio_rumore))
                if (r.silenceMs > r.durationMs / 5) tips.add(a.getString(R.string.consiglio_silenzi))
                if (r.clippedMs > 1_000) tips.add(a.getString(R.string.consiglio_saturato))

                val d = a.resources.displayMetrics.density
                val viewOf = LinearLayout(a).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((24 * d).toInt(), (8 * d).toInt(), (24 * d).toInt(), 0)
                }
                for ((tagLabel, valueNum) in rows) {
                    viewOf.addView(LinearLayout(a).apply {
                        orientation = LinearLayout.HORIZONTAL
                        setPadding(0, (6 * d).toInt(), 0, (6 * d).toInt())
                        addView(TextView(a).apply {
                            text = tagLabel
                            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyLarge)
                            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        addView(TextView(a).apply {
                            text = valueNum
                            setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_TitleMedium)
                        })
                    })
                }
                if (tips.isNotEmpty()) {
                    viewOf.addView(TextView(a).apply {
                        text = tips.joinToString("\n") { "• $it" }
                        setTextAppearance(com.google.android.material.R.style.TextAppearance_Material3_BodyMedium)
                        setPadding(0, (12 * d).toInt(), 0, 0)
                    })
                }
                MaterialAlertDialogBuilder(a)
                    .setTitle(R.string.statistiche_volume)
                    .setView(viewOf)
                    .setPositiveButton(R.string.ok, null)
                    .show()
            }
        }.start()
    }
}
