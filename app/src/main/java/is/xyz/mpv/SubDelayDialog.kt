package `is`.xyz.mpv

import `is`.xyz.mpv.databinding.DialogDecimalBinding
import android.view.LayoutInflater
import android.view.KeyEvent
import android.view.View
import android.view.ViewConfiguration
import androidx.core.view.isVisible
import java.math.BigDecimal
import kotlin.math.roundToInt

internal class SubDelayDialog(
    private val rangeMin: Double, private val rangeMax: Double
) {
    private lateinit var binding: DialogDecimalBinding
    var onChanged: (() -> Unit)? = null
    private var repeatingButton: View? = null
    private val repeatStep = object : Runnable {
        override fun run() {
            val button = repeatingButton ?: return
            if (!button.isEnabled || !button.hasFocus() ||
                !button.hasWindowFocus() || !button.isAttachedToWindow) {
                stopRepeating()
                return
            }
            button.performClick()
            if (repeatingButton === button)
                button.postDelayed(this, REPEAT_INTERVAL)
        }
    }

    fun stopRepeating() {
        repeatingButton?.let {
            it.removeCallbacks(repeatStep)
            it.isPressed = false
        }
        repeatingButton = null
    }

    fun buildView(layoutInflater: LayoutInflater): View {
        binding = DialogDecimalBinding.inflate(layoutInflater)
        binding.assComfort.isVisible = true
        binding.assComfort.setOnCheckedChangeListener { _, _ -> onChanged?.invoke() }

        binding.editText.isVisible = false
        binding.editText2.isVisible = false
        binding.delayValue.isVisible = true
        binding.delayValue2.isVisible = true
        arrayOf(binding.btnMinus, binding.btnMinus2).forEach {
            it.setText(R.string.sub_delay_minus)
        }
        arrayOf(binding.btnPlus, binding.btnPlus2).forEach {
            it.setText(R.string.sub_delay_plus)
        }
        binding.btnMinus.setOnClickListener { delay1 = stepDelay(delay1, -STEP) }
        binding.btnPlus.setOnClickListener { delay1 = stepDelay(delay1, STEP) }
        binding.btnMinus2.setOnClickListener { delay2?.let { delay2 = stepDelay(it, -STEP) } }
        binding.btnPlus2.setOnClickListener { delay2?.let { delay2 = stepDelay(it, STEP) } }
        arrayOf(binding.btnMinus, binding.btnPlus, binding.btnMinus2, binding.btnPlus2).forEach {
            it.setOnKeyListener { button, keyCode, event ->
                if (keyCode in arrayOf(KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER,
                        KeyEvent.KEYCODE_NUMPAD_ENTER)) {
                    if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0 &&
                        button.isEnabled && repeatingButton !== button) {
                        stopRepeating()
                        repeatingButton = button
                        button.isPressed = true
                        button.performClick()
                        button.postDelayed(repeatStep, ViewConfiguration.getLongPressTimeout().toLong())
                    } else if (event.action == KeyEvent.ACTION_UP) {
                        stopRepeating()
                    }
                    true
                } else false
            }
            it.setOnFocusChangeListener { button, focused ->
                if (!focused && repeatingButton === button)
                    stopRepeating()
            }
        }
        binding.root.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(view: View) {}
            override fun onViewDetachedFromWindow(view: View) = stopRepeating()
        })
        binding.rowFontPrimary.isVisible = true
        binding.fontMinus.setOnClickListener {
            fontScale1 = (fontScale1 - FONT_STEP).coerceIn(FONT_MIN, FONT_MAX)
        }
        binding.fontPlus.setOnClickListener {
            fontScale1 = (fontScale1 + FONT_STEP).coerceIn(FONT_MIN, FONT_MAX)
        }
        binding.fontMinus2.setOnClickListener {
            fontScale2?.let { fontScale2 = (it - FONT_STEP).coerceIn(FONT_MIN, FONT_MAX) }
        }
        binding.fontPlus2.setOnClickListener {
            fontScale2?.let { fontScale2 = (it + FONT_STEP).coerceIn(FONT_MIN, FONT_MAX) }
        }

        return binding.root
    }

    private fun stepDelay(value: Double, delta: Double): Double =
        BigDecimal.valueOf(value).add(BigDecimal.valueOf(delta)).toDouble().coerceIn(rangeMin, rangeMax)

    /** Primary sub delay */
    var delay1: Double = 0.0
        set(value) {
            field = value
            binding.delayValue.text = binding.root.context.getString(R.string.sub_delay_seconds, value)
            binding.btnMinus.isEnabled = value > rangeMin
            binding.btnPlus.isEnabled = value < rangeMax
            onChanged?.invoke()
        }

    /**
     * Secondary sub delay. Set to null to hide related UI parts.
     */
    var delay2: Double? = null
        set(v) {
            field = v
            arrayOf(binding.label1, binding.label2, binding.rowSecondary).forEach {
                it.isVisible = v != null
            }
            if (v != null) {
                binding.delayValue2.text = binding.root.context.getString(R.string.sub_delay_seconds, v)
                binding.btnMinus2.isEnabled = v > rangeMin
                binding.btnPlus2.isEnabled = v < rangeMax
            }
            onChanged?.invoke()
        }

    var fontScale1: Double = 1.0
        set(value) {
            field = value
            val percentage = (value * 100).roundToInt()
            binding.fontScaleValue.text = binding.root.context.getString(
                R.string.sub_font_percentage, percentage)
            binding.fontMinus.isEnabled = percentage > FONT_MIN * 100
            binding.fontPlus.isEnabled = percentage < FONT_MAX * 100
            onChanged?.invoke()
        }

    var fontScale2: Double? = null
        set(value) {
            field = value
            binding.rowFontSecondary.isVisible = value != null
            if (value != null) {
                val percentage = (value * 100).roundToInt()
                binding.fontScaleValue2.text = binding.root.context.getString(
                    R.string.sub_font_percentage, percentage)
                binding.fontMinus2.isEnabled = percentage > FONT_MIN * 100
                binding.fontPlus2.isEnabled = percentage < FONT_MAX * 100
            }
            onChanged?.invoke()
        }

    var assComfort: Boolean
        get() = binding.assComfort.isChecked
        set(value) { binding.assComfort.isChecked = value }

    companion object {
        private const val STEP = 0.1
        private const val REPEAT_INTERVAL = 100L
        private const val FONT_STEP = 0.1
        private const val FONT_MIN = 0.1
        private const val FONT_MAX = 100.0
    }
}
