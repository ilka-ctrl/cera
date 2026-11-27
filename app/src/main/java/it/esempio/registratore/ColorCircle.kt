package it.esempio.registratore

import android.content.Context
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.view.View
import com.google.android.material.color.DynamicColors
import com.google.android.material.color.DynamicColorsOptions
import com.google.android.material.color.MaterialColors

/**
 * A color to pick, as in Android's settings: a circle split in three
 * (top: primary color, bottom left: secondary, bottom right: tertiary)
 * computed from the seed color with the same system as the app. The selected one has a ring around it.
 */
class ColorCircle(ctx: Context, val seed: Int) : View(ctx) {

    private val d = resources.displayMetrics.density
    private val pPrimary = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pSecondary = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pTertiary = Paint(Paint.ANTI_ALIAS_FLAG)
    private val pBorder = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val pRing = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE }
    private val rectF = RectF()

    var chosen = false
        set(v) {
            field = v
            isSelected = v
            animate().scaleX(if (v) 1f else 0.92f).scaleY(if (v) 1f else 0.92f).setDuration(220)
                .setInterpolator(Motion.EMPHASIZED).start()
            invalidate()
        }

    init {
        // Start with the color itself; the three real palette colors arrive right after (computed separately,
        // because computing them all together slowed down opening the settings) and then stay in memory.
        pPrimary.color = seed
        pSecondary.color = seed
        pTertiary.color = seed
        val dark = Appearance.dark(ctx)
        val readyOnes = cache[seed to dark]
        if (readyOnes != null) {
            applyOn(readyOnes)
        } else {
            val themeValue = ctx
            Thread {
                val three = try {
                    val c = DynamicColors.wrapContextIfAvailable(themeValue, DynamicColorsOptions.Builder().setContentBasedSource(seed).build())
                    intArrayOf(
                        MaterialColors.getColor(c, androidx.appcompat.R.attr.colorPrimary, seed),
                        MaterialColors.getColor(c, com.google.android.material.R.attr.colorSecondaryContainer, seed),
                        MaterialColors.getColor(c, com.google.android.material.R.attr.colorTertiaryContainer, seed),
                    )
                } catch (_: Exception) {
                    intArrayOf(seed, seed, seed)
                }
                cache[seed to dark] = three
                post { applyOn(three) }
            }.start()
        }
        pBorder.color = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOutlineVariant, 0x40808080)
        pBorder.strokeWidth = 1.5f * d
        pRing.color = MaterialColors.getColor(ctx, com.google.android.material.R.attr.colorOnSurface, 0xFFFFFFFF.toInt())
        pRing.strokeWidth = 3f * d
        scaleX = 0.92f
        scaleY = 0.92f
        isClickable = true
        isFocusable = true
        Motion.pressable(this, 0.85f)
    }

    private fun applyOn(three: IntArray) {
        pPrimary.color = three[0]
        pSecondary.color = three[1]
        pTertiary.color = three[2]
        invalidate()
    }

    private companion object {
        val cache = java.util.concurrent.ConcurrentHashMap<Pair<Int, Boolean>, IntArray>()
    }

    override fun onDraw(c: Canvas) {
        val cx = width / 2f
        val cy = height / 2f
        val externalDevice = minOf(width, height) / 2f - 2 * d
        // Ring of the selected color, with a gap before the disc.
        if (chosen) c.drawCircle(cx, cy, externalDevice - pRing.strokeWidth / 2, pRing)
        else c.drawCircle(cx, cy, externalDevice - pBorder.strokeWidth / 2, pBorder)
        val r = externalDevice - 7 * d
        rectF.set(cx - r, cy - r, cx + r, cy + r)
        c.drawArc(rectF, 180f, 180f, true, pPrimary)     // top half
        c.drawArc(rectF, 90f, 90f, true, pSecondary)     // bottom left
        c.drawArc(rectF, 0f, 90f, true, pTertiary)       // bottom right
    }
}
