package it.esempio.registratore

import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.sin

/**
 * Changes the sample rate of a mono audio stream (for example from 48,000 to 16,000 Hz),
 * with a low-pass filter that avoids "aliasing" whistles. Works in chunks: call [addItem]
 * as many times as needed and [endPos] at the end. Pure Kotlin, no Android dependencies.
 *
 * Fast ("polyphase") version: the ratio between the two rates is a fixed fraction
 * (48,000 → 16,000 = 3:1, 44,100 → 16,000 = 441:160), so all filter coefficients
 * are computed only once at the start. For each sample only multiplications and additions remain.
 */
class Resampler(srcHz: Int, fromHz: Int) {

    private val identical = srcHz == fromHz
    private val up: Int        // L: the output advances by 1 every...
    private val down: Int       // M: ...M/L input samples
    private val half: Int      // half the filter width, in input samples
    private val widthPx: Int
    /** coefficients[phase * width + k] */
    private val coefficients: FloatArray

    init {
        val g = mcd(srcHz, fromHz)
        up = fromHz / g
        down = srcHz / g
        val cutPoint = minOf(1.0, fromHz.toDouble() / srcHz) * 0.9   // relative to the input Nyquist frequency
        half = ceil(6 / cutPoint).toInt()
        widthPx = 2 * half
        coefficients = FloatArray(if (identical) 0 else up * widthPx)
        if (!identical) {
            for (phase in 0 until up) {
                val fraction = phase.toDouble() / up   // position of the output between two input samples
                for (k in 0 until widthPx) {
                    val d = fraction - (k - half + 1)  // distance (in input samples) from sample k
                    val x = cutPoint * d
                    val sinc = if (x == 0.0) 1.0 else sin(PI * x) / (PI * x)
                    val hannWindow = if (Math.abs(d) >= half) 0.0 else 0.5 * (1 + cos(PI * d / half))
                    coefficients[phase * widthPx + k] = (cutPoint * sinc * hannWindow).toFloat()
                }
            }
        }
    }

    private var buf = FloatArray(16_384)
    private var lengthOf = 0
    private var bufStart = 0L       // absolute index of sample buf[0]
    private var nextOne = 0L        // absolute index of the next output sample
    private var output = FloatArray(4096)

    fun addItem(samplesBuf: FloatArray, n: Int, deliver: (FloatArray, Int) -> Unit) {
        if (n <= 0) return
        if (identical) {
            deliver(samplesBuf, n)
            return
        }
        if (lengthOf + n > buf.size) buf = buf.copyOf(maxOf(buf.size * 2, lengthOf + n))
        System.arraycopy(samplesBuf, 0, buf, lengthOf, n)
        lengthOf += n
        produce(deliver)
    }

    /** End of the stream: delivers the last samples. */
    fun endPos(deliver: (FloatArray, Int) -> Unit) {
        if (identical) return
        addItem(FloatArray(half + 1), half + 1, deliver)
    }

    private fun produce(deliver: (FloatArray, Int) -> Unit) {
        var howManyItems = 0
        val bufEnd = bufStart + lengthOf
        val c = coefficients
        val b = buf
        while (true) {
            val positionValue = nextOne * down                // in "units" of 1/L input sample
            val center = positionValue / up                   // input sample right before the output
            if (center + half >= bufEnd) break
            val phase = (positionValue % up).toInt()
            val firstOne = (center - half + 1 - bufStart).toInt()
            val base = phase * widthPx
            var sumValue = 0f
            if (firstOne >= 0) {
                for (k in 0 until widthPx) sumValue += b[firstOne + k] * c[base + k]
            } else {
                for (k in -firstOne until widthPx) sumValue += b[firstOne + k] * c[base + k]  // only at the start of the file
            }
            output[howManyItems++] = sumValue
            if (howManyItems == output.size) {
                deliver(output, howManyItems)
                howManyItems = 0
            }
            nextOne++
        }
        if (howManyItems > 0) deliver(output, howManyItems)

        // Discards the samples no longer needed.
        val firstUseful = nextOne * down / up - half + 1
        val discard = (firstUseful - bufStart).coerceIn(0, lengthOf.toLong()).toInt()
        if (discard > 0) {
            System.arraycopy(buf, discard, buf, 0, lengthOf - discard)
            lengthOf -= discard
            bufStart += discard
        }
    }

    private fun mcd(a: Int, b: Int): Int = if (b == 0) a else mcd(b, a % b)
}
