package it.esempio.registratore

import android.annotation.SuppressLint
import android.graphics.Canvas
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import androidx.graphics.shapes.RoundedPolygon
import androidx.graphics.shapes.toPath
import com.google.android.material.shape.MaterialShapes
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Decorative Material 3 Expressive shapes, drawn here (without depending on other libraries):
 * - COOKIE: a circle with a softly wavy edge (9 lobes), like the "cookies" of the shapes library;
 * - STAR: a soft star (12 rounded points), to draw attention (recording in progress);
 * - FLOWER: 6 wide petals;
 * They all fill the same box. Folders use the official shapes (see [FolderShape]).
 */
class ExpressiveShape(val kind: Kind, colorValue: Int) : Drawable() {

    enum class ShapeStyle { RADIAL, PENTAGON_SHAPE, PILL_SHAPE, OVAL_SHAPE }

    /** @param sharp above 1 the points are sharper (stars, sun); 1 = soft waves */
    enum class Kind(val lobes: Int, val amount: Float, val sharp: Float = 1f, val styleKind: ShapeStyle = ShapeStyle.RADIAL) {
        COOKIE(9, 0.075f),
        STAR(12, 0.085f),
        FLOWER_SHAPE(6, 0.13f),
        BURST_SHAPE(10, 0.13f, 1.8f),
        SUNNY_SHAPE(8, 0.12f, 2.4f),
        COOKIE4(4, 0.09f),
        COOKIE6(6, 0.08f),
        PENTAGON_SHAPE(5, 0f, styleKind = ShapeStyle.PENTAGON_SHAPE),
        PILL_SHAPE(0, 0f, styleKind = ShapeStyle.PILL_SHAPE),
        OVAL_SHAPE(0, 0f, styleKind = ShapeStyle.OVAL_SHAPE),
    }

    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorValue }
    private val pathShape = Path()

    var colorValue: Int
        get() = brush.color
        set(v) {
            brush.color = v
            invalidateSelf()
        }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        pathShape.reset()
        brush.pathEffect = null
        val cx = bounds.exactCenterX()
        val cy = bounds.exactCenterY()
        val half = min(bounds.width(), bounds.height()) / 2f
        when (kind.styleKind) {
            ShapeStyle.RADIAL -> {
                val base = half / (1 + kind.amount)
                val steps = 360
                for (i in 0..steps) {
                    val t = (2 * Math.PI * i / steps).toFloat()
                    // The radius oscillates: cos(n·t) gives n rounded lobes; with "sharpness" > 1 the points get narrower.
                    // The 4-lobe cookie has its lobes at the corners (it looks like a soft square, not a diamond).
                    val phase = if (kind == Kind.COOKIE4) (Math.PI / 4).toFloat() else 0f
                    var v = cos(kind.lobes * (t + phase))
                    if (kind.sharp != 1f) v = 2 * Math.pow(((v + 1) / 2).toDouble(), kind.sharp.toDouble()).toFloat() - 1
                    val r = base * (1 + kind.amount * v)
                    val x = cx + r * sin(t)
                    val y = cy - r * cos(t)
                    if (i == 0) pathShape.moveTo(x, y) else pathShape.lineTo(x, y)
                }
                pathShape.close()
            }
            ShapeStyle.PENTAGON_SHAPE -> {
                // Point at the top; shifted down a bit so it looks centered; rounded corners.
                val r = half * 1.02f
                val dy = r * (1 - cos(Math.PI / 5).toFloat()) / 2
                for (i in 0 until 5) {
                    val t = (2 * Math.PI * i / 5).toFloat()
                    val x = cx + r * sin(t)
                    val y = cy + dy - r * cos(t)
                    if (i == 0) pathShape.moveTo(x, y) else pathShape.lineTo(x, y)
                }
                pathShape.close()
                brush.pathEffect = android.graphics.CornerPathEffect(half * 0.35f)
            }
            ShapeStyle.PILL_SHAPE -> {
                // Diagonal capsule, 60% of the box wide.
                val side = half * 2
                val thickness = side * 0.6f
                val lengthOf = side * 1.16f
                pathShape.addRoundRect(
                    cx - lengthOf / 2, cy - thickness / 2, cx + lengthOf / 2, cy + thickness / 2,
                    thickness / 2, thickness / 2, Path.Direction.CW,
                )
                pathShape.transform(android.graphics.Matrix().apply { setRotate(-45f, cx, cy) })
            }
            ShapeStyle.OVAL_SHAPE -> {
                // Diagonal ellipse.
                val a = half * 1.18f
                val b = a * 0.66f
                pathShape.addOval(cx - a, cy - b, cx + a, cy + b, Path.Direction.CW)
                pathShape.transform(android.graphics.Matrix().apply { setRotate(-45f, cx, cy) })
            }
        }
    }

    /** Rotation in degrees (the shape spins on itself). */
    var angle = 0f
        set(v) {
            field = v
            invalidateSelf()
        }
    private var turn: android.animation.ValueAnimator? = null

    /** Slowly spins the shape (for example while recording); when stopped it stays where it is. */
    fun spin(yes: Boolean) {
        if (!yes) {
            turn?.cancel()
            turn = null
            return
        }
        if (turn?.isRunning == true) return
        val fromPos = angle
        turn = android.animation.ValueAnimator.ofFloat(fromPos, fromPos + 360f).apply {
            duration = 9_000
            repeatCount = android.animation.ValueAnimator.INFINITE
            interpolator = android.view.animation.LinearInterpolator()
            addUpdateListener { angle = (it.animatedValue as Float) % 360f }
            start()
        }
    }

    override fun draw(canvas: Canvas) {
        if (angle == 0f) {
            canvas.drawPath(pathShape, brush)
            return
        }
        val c = canvas.save()
        canvas.rotate(angle, bounds.exactCenterX(), bounds.exactCenterY())
        canvas.drawPath(pathShape, brush)
        canvas.restoreToCount(c)
    }

    override fun setAlpha(alpha: Int) {
        brush.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        brush.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Richiesto da Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * The 35 Material 3 Expressive shapes (circle, cookies, clover, burst, heart…), as in Material's
 * shapes library: for folders. Each folder has its own, picked "at random" from the name but always the same,
 * static, all the same size and with the theme colors.
 */
@SuppressLint("RestrictedApi")
class FolderShape(folderName: String, colorValue: Int) : Drawable() {

    companion object {
        private val SHAPES: List<RoundedPolygon> by lazy {
            listOf(
                MaterialShapes.CIRCLE, MaterialShapes.SQUARE, MaterialShapes.SLANTED_SQUARE, MaterialShapes.ARCH,
                MaterialShapes.SEMI_CIRCLE, MaterialShapes.OVAL, MaterialShapes.PILL, MaterialShapes.TRIANGLE,
                MaterialShapes.ARROW, MaterialShapes.FAN, MaterialShapes.DIAMOND, MaterialShapes.CLAM_SHELL,
                MaterialShapes.PENTAGON, MaterialShapes.GEM, MaterialShapes.VERY_SUNNY, MaterialShapes.SUNNY,
                MaterialShapes.COOKIE_4, MaterialShapes.COOKIE_6, MaterialShapes.COOKIE_7, MaterialShapes.COOKIE_9,
                MaterialShapes.COOKIE_12, MaterialShapes.CLOVER_4, MaterialShapes.CLOVER_8, MaterialShapes.BURST,
                MaterialShapes.SOFT_BURST, MaterialShapes.BOOM, MaterialShapes.SOFT_BOOM, MaterialShapes.FLOWER,
                MaterialShapes.PUFFY, MaterialShapes.PUFFY_DIAMOND, MaterialShapes.GHOSTISH, MaterialShapes.PIXEL_CIRCLE,
                MaterialShapes.PIXEL_TRIANGLE, MaterialShapes.BUN, MaterialShapes.HEART,
            ).map { MaterialShapes.normalize(it, true) }   // all in the 0..1 square, same size
        }

        /** A shape "at random" but always the same for the same name. */
        fun indexValue(itemName: String): Int {
            // Mixes the bits: similar names ("History", "History 2") must not get neighboring shapes.
            var h = itemName.hashCode()
            h = h xor (h ushr 16)
            h *= -0x7a143595
            h = h xor (h ushr 13)
            return Math.floorMod(h, SHAPES.size)
        }

        /** The shape outline (0..1), shared by all folders with the same shape. */
        private val paths = HashMap<Int, Path>()

        private fun pathShape(i: Int): Path = synchronized(paths) { paths.getOrPut(i) { SHAPES[i].toPath() } }
    }

    private val unitPath = pathShape(indexValue(folderName))
    private val pathShape = Path()
    private val brush = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = colorValue }

    override fun onBoundsChange(bounds: Rect) {
        super.onBoundsChange(bounds)
        // A small margin: shapes with points don't touch the edges of the box.
        val side = min(bounds.width(), bounds.height()) * 0.96f
        val m = android.graphics.Matrix()
        m.setScale(side, side)
        m.postTranslate(bounds.exactCenterX() - side / 2, bounds.exactCenterY() - side / 2)
        pathShape.reset()
        unitPath.transform(m, pathShape)
    }

    override fun draw(canvas: Canvas) = canvas.drawPath(pathShape, brush)

    override fun setAlpha(alpha: Int) {
        brush.alpha = alpha
        invalidateSelf()
    }

    override fun setColorFilter(colorFilter: ColorFilter?) {
        brush.colorFilter = colorFilter
        invalidateSelf()
    }

    @Deprecated("Richiesto da Drawable")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/**
 * Rows grouped in blocks (Material 3 Expressive, "contain content"): soft background, large corners
 * at the start and end of the group, small ones between rows, 2 dp of space between rows.
 */
object Groups {
    fun bgColor(v: View, positionValue: Int, total: Int) {
        v.setBackgroundResource(
            when {
                total <= 1 -> R.drawable.gruppo_solo
                positionValue == 0 -> R.drawable.gruppo_primo
                positionValue == total - 1 -> R.drawable.gruppo_ultimo
                else -> R.drawable.gruppo_mezzo
            }
        )
        (v.layoutParams as? ViewGroup.MarginLayoutParams)?.let {
            it.topMargin = if (positionValue == 0) 0 else (2 * v.resources.displayMetrics.density).toInt()
            v.layoutParams = it
        }
    }

    /** All rows of a container (LinearLayout) in a single group. */
    fun groupItems(container: ViewGroup) {
        val n = container.childCount
        for (i in 0 until n) bgColor(container.getChildAt(i), i, n)
    }
}
