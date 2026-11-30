package it.esempio.registratore

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import android.widget.RemoteViews
import kotlin.math.max
import kotlin.math.sqrt

/**
 * Recording widget, for the home screen and the lock screen (Android 16 QPR2 and later):
 * the time, the waveform of the last seconds and the Mark / Pause / Stop buttons.
 * When nothing is being recorded it offers to start a new recording (without a folder) or to open Cera.
 *
 * The buttons send their action to [RecorderService] directly, so they also work without unlocking.
 * The service redraws it when something changes; while recording with the screen on it sends a new
 * waveform image 10 times a second (one 100 ms bar per frame). A widget can't animate by itself.
 */
class RecordingWidget : AppWidgetProvider() {

    override fun onUpdate(ctx: Context, manager: AppWidgetManager, ids: IntArray) {
        refresh(ctx, force = true)
    }

    companion object {
        private var lastSignature = ""
        private var lastChecked = 0L

        private fun ids(ctx: Context): IntArray =
            AppWidgetManager.getInstance(ctx).getAppWidgetIds(ComponentName(ctx, RecordingWidget::class.java))

        /**
         * The waveform only (10 times a second while recording, screen on): a partial update that sends
         * just the new image, much lighter than redrawing the whole widget. Every second it also checks
         * whether the rest changed (a mark added from the recording screen).
         */
        fun frame(ctx: Context) {
            val app = ctx.applicationContext
            val now = SystemClock.elapsedRealtime()
            if (now - lastChecked >= 1_000) refresh(app)
            val s = RecorderService.active ?: return
            val base = s.currentBase ?: return
            // Paused: the waveform is still, the full update already drew it in grey.
            if (s.phase != RecorderService.Phase.RECORDING || s.paused || !lastSignature.startsWith("true/")) return
            val ids = try {
                ids(app)
            } catch (_: Exception) {
                return
            }
            if (ids.isEmpty()) return
            val views = RemoteViews(app.packageName, R.layout.widget_registrazione)
            views.setImageViewBitmap(R.id.widgetOnda, drawWaveform(app, s, base, s.paused))
            try {
                AppWidgetManager.getInstance(app).partiallyUpdateAppWidget(ids, views)
            } catch (e: Exception) {
                DebugLog.reportError("widget", "frame failed", e)
            }
        }

        /**
         * Redraws the whole widget, only if something changed (recording / paused / stopped, a new mark)
         * or with [force].
         */
        fun refresh(ctx: Context, force: Boolean = false) {
            val app = ctx.applicationContext
            val ids = try {
                ids(app)
            } catch (_: Exception) {
                return
            }
            if (ids.isEmpty()) return
            val s = RecorderService.active
            val base = s?.currentBase
            val recording = s != null && base != null && s.phase == RecorderService.Phase.RECORDING
            val marks = if (recording) Notes.readIn(base!!).size else 0
            val signature = "$recording/${s?.paused}/$marks/$base"
            val now = SystemClock.elapsedRealtime()
            lastChecked = now
            if (!force && signature == lastSignature) return
            lastSignature = signature

            val views = RemoteViews(app.packageName, R.layout.widget_registrazione)
            if (!recording) {
                views.setViewVisibility(R.id.widgetAttivo, View.GONE)
                views.setViewVisibility(R.id.widgetInattivo, View.VISIBLE)
                views.setOnClickPendingIntent(R.id.widgetApri, openApp(app))
                // Without the microphone permission the app has to ask for it first: "Record" opens it.
                val canRecord = app.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                    android.content.pm.PackageManager.PERMISSION_GRANTED
                views.setOnClickPendingIntent(R.id.widgetRegistra, if (canRecord) startRecording(app) else openApp(app))
            } else {
                val paused = s!!.paused
                views.setViewVisibility(R.id.widgetAttivo, View.VISIBLE)
                views.setViewVisibility(R.id.widgetInattivo, View.GONE)
                // The chronometer counts by itself; when paused it stays still on the recorded time.
                views.setChronometer(R.id.widgetTempo, now - s.recordingTimeMs(), null, !paused)
                val state = app.getString(if (paused) R.string.widget_in_pausa else R.string.widget_registrazione)
                views.setTextViewText(
                    R.id.widgetStato,
                    if (marks > 0) "$state · ${app.resources.getQuantityString(R.plurals.widget_segni, marks, marks)}" else state,
                )
                views.setViewVisibility(R.id.widgetPunto, if (paused) View.INVISIBLE else View.VISIBLE)
                views.setImageViewBitmap(R.id.widgetOnda, drawWaveform(app, s, base, paused))
                views.setImageViewResource(R.id.widgetPausa, if (paused) R.drawable.widget_ic_play else R.drawable.widget_ic_pausa)
                views.setContentDescription(R.id.widgetPausa, app.getString(if (paused) R.string.riprendi else R.string.metti_in_pausa))
                views.setOnClickPendingIntent(
                    R.id.widgetPausa,
                    action(app, if (paused) RecorderService.ACTION_RESUME else RecorderService.ACTION_PAUSE, 11),
                )
                views.setOnClickPendingIntent(R.id.widgetSegno, action(app, RecorderService.ACTION_MARK, 12))
                views.setOnClickPendingIntent(R.id.widgetFerma, action(app, RecorderService.ACTION_STOP, 13))
                views.setOnClickPendingIntent(R.id.widgetTempo, openApp(app, RecordActivity::class.java))
            }
            try {
                AppWidgetManager.getInstance(app).updateAppWidget(ids, views)
            } catch (e: Exception) {
                DebugLog.reportError("widget", "update failed", e)
            }
        }

        private fun action(ctx: Context, action: String, code: Int): PendingIntent = PendingIntent.getService(
            ctx, code, Intent(ctx, RecorderService::class.java).setAction(action),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        /**
         * Starts a recording without a folder (it can be moved later). Android lets a microphone service
         * start from the background only because of a tap on a widget: so it's sent from here directly.
         */
        private fun startRecording(ctx: Context): PendingIntent = PendingIntent.getForegroundService(
            ctx, 14, Intent(ctx, RecorderService::class.java).setAction(RecorderService.ACTION_RECORD_WIDGET),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        private fun openApp(ctx: Context, screen: Class<*> = MainActivity::class.java): PendingIntent = PendingIntent.getActivity(
            ctx, 10, Intent(ctx, screen).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )

        // --- The waveform, drawn like the recording screen's ---------------------------------
        // Same data (peak and RMS every 5 ms), same bars (100 ms each, 3 dp every 5 dp, rounded,
        // RMS body and peak halo), same height scale as the app ([Waveform.Scale]: the saturated stretches
        // are left out), so it doesn't change at every update.
        // Only the values added since the last update are read from the service.

        private const val BARS = 60
        private const val PAIRS_PER_BAR = 100 / Waveform.MS_PER_DETAIL
        private const val TAIL_PAIRS = (BARS + 2) * PAIRS_PER_BAR
        private const val SILENCE = 0.00316f
        private const val MIN_REFERENCE = 0.01f

        private var trackedBase: String? = null
        private var seenBytes = 0
        private val scale = Waveform.Scale()
        private var totalPairs = 0L
        private var tail = ByteArray(0)

        private fun updateDetail(s: RecorderService, base: String) {
            if (base != trackedBase) {
                trackedBase = base
                seenBytes = 0
                scale.reset()
                totalPairs = 0
                tail = ByteArray(0)
            }
            val fresh = s.liveDetailSince(seenBytes) ?: return
            val even = fresh.size - fresh.size % 2
            if (even < 2) return
            seenBytes += even
            var i = 0
            while (i < even) {
                scale.add(fresh[i].toInt() and 0xff, fresh[i + 1].toInt() and 0xff)
                i += 2
            }
            totalPairs += even / 2
            val joined = tail + fresh.copyOf(even)
            tail = if (joined.size > TAIL_PAIRS * 2) joined.copyOfRange(joined.size - TAIL_PAIRS * 2, joined.size) else joined
        }

        /**
         * The last ~6 seconds, newest on the right. The newest bar slides in from the right edge and grows
         * as its 100 ms arrive, so between two frames everything moves by a fraction of a bar.
         */
        private fun drawWaveform(ctx: Context, s: RecorderService, base: String, paused: Boolean): Bitmap {
            updateDetail(s, base)
            // At most 1.5× density and opaque (painted on the widget's own background, RGB_565): the frame
            // crosses to the launcher / lock screen 10 times a second, so it's kept small (~50 KB).
            val dens = minOf(ctx.resources.displayMetrics.density, 1.5f)
            val step = 5 * dens
            val barWidth = 3 * dens
            val radius = barWidth / 2
            val w = (BARS * step).toInt()
            val h = (40 * dens).toInt()
            val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.RGB_565)
            val canvas = Canvas(bmp)
            canvas.drawColor(ctx.getColor(R.color.widget_sfondo))
            if (totalPairs == 0L) return bmp
            val color = ctx.getColor(if (paused) R.color.widget_onda_pausa else R.color.widget_onda)
            val body = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
            val halo = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; alpha = 70 }
            // Saturated audio (wind on the microphone): the whole bar in red, as in the app.
            val red = ctx.getColor(R.color.widget_saturo)
            val clippedBody = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = red }
            val clippedHalo = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = red; alpha = 110 }
            val saturated = Waveform.AMPLITUDE[Waveform.SATURATED_DETAIL]
            val loudest = scale.reference().coerceAtLeast(MIN_REFERENCE)
            val firstPair = totalPairs - tail.size / 2          // absolute index of tail[0]
            val endMs = totalPairs * Waveform.MS_PER_DETAIL
            val lastBar = (endMs - 1) / 100
            val fraction = (endMs - lastBar * 100) / 100f       // (0, 1]: how much of the newest bar exists
            val cy = h / 2f
            val full = h - 2f
            val rect = RectF()
            for (d in 0..BARS) {
                val bar = lastBar - d
                if (bar < 0) break
                val fromPair = bar * PAIRS_PER_BAR
                if (fromPair < firstPair) break
                val toPair = minOf(fromPair + PAIRS_PER_BAR, totalPairs)
                var peak = 0f
                var square = 0f
                var n = 0
                for (a in fromPair until toPair) {
                    val i = ((a - firstPair) * 2).toInt()
                    val pk = Waveform.AMPLITUDE[tail[i].toInt() and 0xff]
                    val r = Waveform.AMPLITUDE[tail[i + 1].toInt() and 0xff]
                    if (pk > peak) peak = pk
                    square += r * r
                    n++
                }
                if (n == 0) continue
                val cx = w - step / 2 - (d + fraction - 1) * step
                if (cx < -step) break
                val grow = if (d == 0) fraction.coerceAtLeast(0.15f) else 1f
                if (peak < SILENCE) {
                    // True silence: a small dot, as in the app.
                    if (grow > 0.5f) canvas.drawCircle(cx, cy, minOf(radius, 1.2f * dens), body)
                    continue
                }
                val p = (peak / loudest).coerceAtMost(1f)
                val r = (sqrt(square / n) / loudest).coerceAtMost(p)
                val hp = max(barWidth, p * full) * grow
                val hr = minOf(hp, max(barWidth, r * full) * grow)
                val clipped = peak >= saturated && !paused
                if (hp > hr + 1f) {
                    rect.set(cx - radius, cy - hp / 2, cx + radius, cy + hp / 2)
                    canvas.drawRoundRect(rect, radius, radius, if (clipped) clippedHalo else halo)
                }
                rect.set(cx - radius, cy - hr / 2, cx + radius, cy + hr / 2)
                canvas.drawRoundRect(rect, radius, radius, if (clipped) clippedBody else body)
            }
            return bmp
        }
    }
}
