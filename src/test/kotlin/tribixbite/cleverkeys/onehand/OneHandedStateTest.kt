package tribixbite.cleverkeys.onehand

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import tribixbite.cleverkeys.KeyValue
import tribixbite.cleverkeys.customization.CommandRegistry

class OneHandedStateTest {

    @Test
    fun `toggle activates remembered side and restores OFF`() {
        val state = OneHandedState()
        assertThat(state.mode).isEqualTo(OneHandedMode.OFF)
        assertThat(state.lastSide).isEqualTo(OneHandedMode.RIGHT)

        assertThat(state.toggle()).isEqualTo(OneHandedMode.RIGHT)
        assertThat(state.mode).isEqualTo(OneHandedMode.RIGHT)

        assertThat(state.toggle()).isEqualTo(OneHandedMode.OFF)
        assertThat(state.mode).isEqualTo(OneHandedMode.OFF)
    }

    @Test
    fun `flipSide swaps left and right and remembers preferred side across toggle`() {
        val state = OneHandedState()
        state.toggle() // RIGHT
        assertThat(state.flipSide()).isEqualTo(OneHandedMode.LEFT)
        assertThat(state.lastSide).isEqualTo(OneHandedMode.LEFT)

        state.exit()
        assertThat(state.mode).isEqualTo(OneHandedMode.OFF)
        // Re-toggling restores LEFT (the last used side)
        assertThat(state.toggle()).isEqualTo(OneHandedMode.LEFT)
    }

    @Test
    fun `landscape automatically suspends one-handed mode without losing portrait setting`() {
        val state = OneHandedState(initialMode = OneHandedMode.RIGHT)
        assertThat(state.effectiveMode(isLandscape = false)).isEqualTo(OneHandedMode.RIGHT)
        assertThat(state.effectiveMode(isLandscape = true)).isEqualTo(OneHandedMode.OFF)
        // Rotating back to portrait keeps RIGHT
        assertThat(state.effectiveMode(isLandscape = false)).isEqualTo(OneHandedMode.RIGHT)
    }

    @Test
    fun `cycleWidth steps through 80, 75, 85 and wraps back to 80`() {
        val state = OneHandedState()
        assertThat(state.widthPercent).isEqualTo(80)
        assertThat(state.cycleWidth()).isEqualTo(75)
        assertThat(state.cycleWidth()).isEqualTo(85)
        assertThat(state.cycleWidth()).isEqualTo(80)
    }

    @Test
    fun `fromStored and normalizeWidth handle unexpected inputs safely`() {
        assertThat(OneHandedMode.fromStored("LEFT")).isEqualTo(OneHandedMode.LEFT)
        assertThat(OneHandedMode.fromStored("right")).isEqualTo(OneHandedMode.RIGHT)
        assertThat(OneHandedMode.fromStored(null)).isEqualTo(OneHandedMode.OFF)
        assertThat(OneHandedMode.fromStored("invalid")).isEqualTo(OneHandedMode.OFF)
        assertThat(OneHandedState.normalizeWidth(999)).isEqualTo(80)
        assertThat(OneHandedState.normalizeWidth(75)).isEqualTo(75)
    }

    @Test
    fun `one_handed_mode key and command are registered`() {
        val kv = KeyValue.getKeyByName("one_handed_mode")
        assertThat(kv.getKind()).isEqualTo(KeyValue.Kind.Event)
        assertThat(kv.getEvent()).isEqualTo(KeyValue.Event.ONE_HANDED_MODE)
        assertThat(CommandRegistry.getByName("one_handed_mode")).isNotNull()
    }
}
