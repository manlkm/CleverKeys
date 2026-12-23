package tribixbite.cleverkeys.onehand

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import tribixbite.cleverkeys.Theme

/**
 * Horizontal wrapper container that docks CleverKeys' input view (SuggestionBar + Keyboard2View)
 * to the left or right edge in One-Handed Mode alongside a themed side control gutter.
 *
 * Keeping the full `inputView` intact inside a weighted child means `Keyboard2View.onMeasure`
 * scales key widths and labels naturally and every touch/short-swipe/swipe coordinate stays
 * local to `Keyboard2View` with zero offset drift.
 */
class OneHandedFrameView(context: Context) : LinearLayout(context) {

    var onExit: (() -> Unit)? = null
    var onFlipSide: (() -> Unit)? = null
    var onCycleWidth: (() -> Unit)? = null

    private val gutter: LinearLayout
    private val expandButton: TextView
    private val flipButton: TextView
    private val widthButton: TextView

    private var wrappedContent: View? = null

    init {
        orientation = HORIZONTAL
        layoutParams = ViewGroup.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            ViewGroup.LayoutParams.WRAP_CONTENT
        )
        gravity = Gravity.BOTTOM

        expandButton = createGutterButton("⤢", "Exit one-handed mode") { onExit?.invoke() }
        flipButton = createGutterButton("◀", "Switch left/right side") { onFlipSide?.invoke() }
        widthButton = createGutterButton("80%", "Adjust one-handed width", textSp = 12f) { onCycleWidth?.invoke() }

        gutter = LinearLayout(context).apply {
            orientation = VERTICAL
            gravity = Gravity.CENTER
            val pad = dpToPx(6)
            setPadding(pad, pad, pad, pad)
            addView(expandButton)
            addView(flipButton)
            addView(widthButton)
        }
    }

    /**
     * Bind [content] into this wrapper docked on [mode] (`LEFT` or `RIGHT`) at [widthPercent]
     * of screen width, styled with [theme].
     */
    fun bind(content: View, mode: OneHandedMode, widthPercent: Int, theme: Theme?) {
        require(mode.isActive) { "OneHandedFrameView.bind requires LEFT or RIGHT mode" }

        // Detach content from any prior parent before re-attaching
        (content.parent as? ViewGroup)?.let { p ->
            if (p !== this) p.removeView(content)
        }
        removeAllViews()
        wrappedContent = content

        val clampedPct = widthPercent.coerceIn(65, 90)
        val contentWeight = clampedPct.toFloat()
        val gutterWeight = (100 - clampedPct).toFloat()

        val contentLp = LayoutParams(0, LayoutParams.WRAP_CONTENT, contentWeight)
        val gutterLp = LayoutParams(0, LayoutParams.MATCH_PARENT, gutterWeight)

        applyTheme(theme, mode, clampedPct)

        if (mode == OneHandedMode.RIGHT) {
            addView(gutter, gutterLp)
            addView(content, contentLp)
        } else {
            addView(content, contentLp)
            addView(gutter, gutterLp)
        }
    }

    /** Detach any wrapped content so it can be handed directly to `setInputView` in full-width mode. */
    fun detachContent(): View? {
        val c = wrappedContent
        if (c != null && c.parent === this) {
            removeView(c)
        }
        removeAllViews()
        wrappedContent = null
        return c
    }

    private fun applyTheme(theme: Theme?, mode: OneHandedMode, widthPercent: Int) {
        val bgColor = theme?.colorKeyboardBackground?.takeIf { it != 0 }
            ?: theme?.colorKeyboardSurface?.takeIf { it != 0 }
            ?: Color.rgb(24, 24, 28)
        setBackgroundColor(bgColor)
        gutter.setBackgroundColor(bgColor)

        val keyBg = theme?.colorKey?.takeIf { it != 0 } ?: Color.argb(60, 255, 255, 255)
        val iconColor = theme?.labelColor?.takeIf { it != 0 } ?: Color.WHITE
        val secondaryColor = theme?.subLabelColor?.takeIf { it != 0 } ?: Color.LTGRAY
        val ripple = theme?.rippleColor?.takeIf { it != 0 } ?: Color.argb(70, 255, 255, 255)

        flipButton.text = if (mode == OneHandedMode.RIGHT) "◀" else "▶"
        widthButton.text = "$widthPercent%"

        styleButton(expandButton, keyBg, iconColor, ripple)
        styleButton(flipButton, keyBg, iconColor, ripple)
        styleButton(widthButton, keyBg, secondaryColor, ripple)
    }

    private fun styleButton(button: TextView, bgColor: Int, textColor: Int, rippleColor: Int) {
        button.setTextColor(textColor)
        val shape = GradientDrawable().apply {
            cornerRadius = dpToPx(12).toFloat()
            setColor(bgColor)
        }
        button.background = RippleDrawable(ColorStateList.valueOf(rippleColor), shape, null)
    }

    private fun createGutterButton(
        label: String,
        description: String,
        textSp: Float = 20f,
        onClick: () -> Unit,
    ): TextView = TextView(context).apply {
        text = label
        contentDescription = description
        gravity = Gravity.CENTER
        setTextSize(TypedValue.COMPLEX_UNIT_SP, textSp)
        setTypeface(Typeface.DEFAULT_BOLD, Typeface.BOLD)
        val size = dpToPx(44)
        layoutParams = LayoutParams(size, size).apply {
            val vMargin = dpToPx(8)
            setMargins(0, vMargin, 0, vMargin)
        }
        isClickable = true
        isFocusable = true
        setOnClickListener { onClick() }
    }

    private fun dpToPx(dp: Int): Int =
        TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp.toFloat(), resources.displayMetrics).toInt()
}
