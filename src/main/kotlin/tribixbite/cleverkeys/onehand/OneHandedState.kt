package tribixbite.cleverkeys.onehand

/**
 * Pure state machine for One-Handed Mode (單手模式).
 *
 * Manages docking side ([OneHandedMode.LEFT] / [OneHandedMode.RIGHT]), active toggle,
 * remembered preferred side, and width percentage (`80%` / `75%` / `85%`).
 * Automatically suspends in landscape orientation while preserving the user's portrait
 * preference so rotating back to portrait restores One-Handed Mode seamlessly.
 *
 * Pure JVM (no Android dependencies) so all transitions run in `runPureTests`.
 */
enum class OneHandedMode {
    OFF,
    LEFT,
    RIGHT;

    val isActive: Boolean get() = this != OFF

    companion object {
        fun fromStored(raw: String?): OneHandedMode = when (raw?.uppercase()) {
            "LEFT" -> LEFT
            "RIGHT" -> RIGHT
            else -> OFF
        }
    }
}

class OneHandedState(
    initialMode: OneHandedMode = OneHandedMode.OFF,
    initialLastSide: OneHandedMode = OneHandedMode.RIGHT,
    initialWidthPercent: Int = DEFAULT_WIDTH_PERCENT,
) {
    var mode: OneHandedMode = initialMode
        private set

    var lastSide: OneHandedMode =
        if (initialLastSide == OneHandedMode.LEFT) OneHandedMode.LEFT else OneHandedMode.RIGHT
        private set

    var widthPercent: Int = normalizeWidth(initialWidthPercent)
        private set

    /** Effective docking mode given current screen orientation (always OFF in landscape). */
    fun effectiveMode(isLandscape: Boolean): OneHandedMode =
        if (isLandscape) OneHandedMode.OFF else mode

    /** Toggle between OFF and [lastSide]. */
    fun toggle(): OneHandedMode {
        mode = if (mode.isActive) OneHandedMode.OFF else lastSide
        return mode
    }

    /** Switch explicitly to LEFT or RIGHT (or OFF). */
    fun setMode(newMode: OneHandedMode) {
        mode = newMode
        if (newMode == OneHandedMode.LEFT || newMode == OneHandedMode.RIGHT) {
            lastSide = newMode
        }
    }

    /** Flip between LEFT and RIGHT while active (or flips [lastSide] if OFF). */
    fun flipSide(): OneHandedMode {
        val next = if (effectiveActiveSide() == OneHandedMode.RIGHT) OneHandedMode.LEFT else OneHandedMode.RIGHT
        lastSide = next
        if (mode.isActive) {
            mode = next
        }
        return mode
    }

    /** Exit One-Handed Mode back to full width while keeping [lastSide]. */
    fun exit() {
        mode = OneHandedMode.OFF
    }

    /** Cycle keyboard width among [WIDTH_PRESETS] (`80% → 75% → 85% → 80%`). */
    fun cycleWidth(): Int {
        val idx = WIDTH_PRESETS.indexOf(widthPercent)
        widthPercent = WIDTH_PRESETS[(idx + 1) % WIDTH_PRESETS.size]
        return widthPercent
    }

    private fun effectiveActiveSide(): OneHandedMode =
        if (mode.isActive) mode else lastSide

    companion object {
        const val PREF_MODE = "one_handed_mode"
        const val PREF_LAST_SIDE = "one_handed_last_side"
        const val PREF_WIDTH_PERCENT = "one_handed_width_percent"
        const val DEFAULT_WIDTH_PERCENT = 80
        val WIDTH_PRESETS = listOf(80, 75, 85)

        fun normalizeWidth(value: Int): Int =
            if (value in WIDTH_PRESETS) value else DEFAULT_WIDTH_PERCENT
    }
}
