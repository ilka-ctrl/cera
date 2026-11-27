package it.esempio.registratore

import android.content.Context
import android.graphics.drawable.Animatable
import android.util.AttributeSet
import androidx.core.content.ContextCompat
import com.google.android.material.materialswitch.MaterialSwitch

/**
 * Switch as in the Material 3 guidelines: off has a small thumb and no icon;
 * on, the thumb grows, slides to the right and a check mark is drawn inside.
 */
class AnimatedSwitch @JvmOverloads constructor(
    ctx: Context,
    attrs: AttributeSet? = null,
    defStyle: Int = com.google.android.material.R.attr.materialSwitchStyle,
) : MaterialSwitch(ctx, attrs, defStyle) {

    init {
        updateIcon(animated = false)
    }

    override fun setChecked(checked: Boolean) {
        val change = checked != isChecked
        super.setChecked(checked)
        // The superclass constructor calls setChecked before this class is ready.
        @Suppress("SENSELESS_COMPARISON")
        if (change && context != null) updateIcon(animated = isLaidOut)
    }

    private fun updateIcon(animated: Boolean) {
        if (!isChecked) {
            thumbIconDrawable = null
            return
        }
        val d = ContextCompat.getDrawable(context, if (animated) R.drawable.spunta_switch_animata else R.drawable.spunta_switch)?.mutate()
        thumbIconDrawable = d
        if (animated) (d as? Animatable)?.start()
    }
}
