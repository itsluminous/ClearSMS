package app.clearsms.ui.inbox

import androidx.compose.runtime.saveable.SaverScope
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The hidden Archived row's fold state and pull gesture (issue #184): it is
 * folded at rest, unfolds with a finger pull at the top, stays open after a
 * release past the threshold, springs back short of it, and folds again
 * once scrolled out of view. A fling never reveals it.
 */
class ArchivedRevealStateTest {
    private val threshold = 72f

    private fun state(open: Boolean = false) = ArchivedRevealState(initiallyOpen = open).apply { thresholdPx = threshold }

    @Test
    fun `at rest the row is folded to zero height`() {
        val state = state()
        assertThat(state.open).isFalse()
        assertThat(state.dragging).isFalse()
        assertThat(state.targetFraction).isEqualTo(0f)
    }

    @Test
    fun `a pull unfolds the row in step with the finger`() {
        val state = state()
        state.pull(36f)
        assertThat(state.targetFraction).isWithin(0.001f).of(0.5f)
        state.pull(100f)
        // Past the threshold the row is fully unfolded and grows no further.
        assertThat(state.targetFraction).isEqualTo(1f)
    }

    @Test
    fun `a release past the threshold keeps the row open`() {
        val state = state()
        state.pull(threshold + 1f)
        assertThat(state.armed).isTrue()

        assertThat(state.release()).isTrue()

        assertThat(state.open).isTrue()
        assertThat(state.dragging).isFalse()
        assertThat(state.targetFraction).isEqualTo(1f)
    }

    @Test
    fun `a release short of the threshold folds the row again`() {
        val state = state()
        state.pull(threshold - 1f)
        assertThat(state.armed).isFalse()

        assertThat(state.release()).isFalse()

        assertThat(state.open).isFalse()
        assertThat(state.targetFraction).isEqualTo(0f)
    }

    @Test
    fun `the threshold is 72 dp`() {
        assertThat(ArchivedRevealState.THRESHOLD.value).isEqualTo(72f)
    }

    @Test
    fun `passing the threshold ticks exactly once per crossing`() {
        val state = state()
        assertThat(state.pull(50f)).isFalse()
        assertThat(state.pull(30f)).isTrue()
        assertThat(state.pull(10f)).isFalse()
        // Back below and over again: a second deliberate crossing, a second tick.
        state.unpull(-20f)
        assertThat(state.armed).isFalse()
        assertThat(state.pull(20f)).isTrue()
    }

    @Test
    fun `an upward drag takes back no more than the pull holds, and a pull taken back ends`() {
        val state = state()
        state.pull(30f)

        assertThat(state.unpull(-50f)).isEqualTo(-30f)

        assertThat(state.pullPx).isEqualTo(0f)
        assertThat(state.dragging).isFalse()
        assertThat(state.unpull(-10f)).isEqualTo(0f)
    }

    @Test
    fun `an open row is not pulled further`() {
        val state = state(open = true)
        assertThat(state.pull(100f)).isFalse()
        assertThat(state.dragging).isFalse()
        assertThat(state.targetFraction).isEqualTo(1f)
    }

    @Test
    fun `the open row folds once scrolled out of view, and only then`() {
        val open = state(open = true)
        // Still on screen under the pills: stays open.
        assertThat(open.isScrolledAway(listOf("filters", ARCHIVED_ROW_KEY, 11L))).isFalse()
        // Scrolled above the viewport: folds.
        assertThat(open.isScrolledAway(listOf(11L, 12L))).isTrue()
        open.fold()
        assertThat(open.open).isFalse()
        assertThat(open.targetFraction).isEqualTo(0f)
        // Before the first layout there are no visible items: not "out of view".
        assertThat(state(open = true).isScrolledAway(emptyList())).isFalse()
        // A folded row has nothing to fold.
        assertThat(state().isScrolledAway(listOf(11L))).isFalse()
    }

    @Test
    fun `reveal opens the row without a pull`() {
        val state = state()
        state.pull(10f)
        state.reveal()
        assertThat(state.open).isTrue()
        assertThat(state.dragging).isFalse()
        assertThat(state.pullPx).isEqualTo(0f)
    }

    @Test
    fun `only the open flag is saved`() {
        val scope = SaverScope { true }
        val saved = with(ArchivedRevealState.Saver) { scope.save(state(open = true).apply { pull(5f) }) }
        assertThat(saved).isTrue()
        val restored = ArchivedRevealState.Saver.restore(saved!!)!!
        assertThat(restored.open).isTrue()
        assertThat(restored.dragging).isFalse()
        assertThat(restored.pullPx).isEqualTo(0f)
    }
}

class ArchivedRevealConnectionTest {
    private val threshold = 72f
    private val state = ArchivedRevealState().apply { thresholdPx = threshold }
    private var allowed = true
    private var atTop = true
    private var barOpen = true
    private var ticks = 0

    private val connection =
        ArchivedRevealConnection(
            state = state,
            gestureAllowed = { allowed },
            listAtTop = { atTop },
            barFullyOpen = { barOpen },
            onThresholdCrossed = { ticks++ },
        )

    private fun drag(dy: Float): Offset {
        // The scrollable's own order: pre-scroll, the list's own consumption
        // (none at the top), then post-scroll with what is left.
        val pre = connection.onPreScroll(Offset(0f, dy), NestedScrollSource.UserInput)
        val left = Offset(0f, dy) - pre
        return pre + connection.onPostScroll(Offset.Zero, left, NestedScrollSource.UserInput)
    }

    @Test
    fun `a finger drag at the top with the bar open starts the pull and consumes it`() {
        assertThat(drag(20f)).isEqualTo(Offset(0f, 20f))
        assertThat(state.dragging).isTrue()
        assertThat(state.pullPx).isEqualTo(20f)
    }

    @Test
    fun `a fling never reveals the row`() =
        runTest {
            // A fling's deltas arrive as side effects, never as user input.
            val consumed = connection.onPostScroll(Offset.Zero, Offset(0f, 500f), NestedScrollSource.SideEffect)
            assertThat(consumed).isEqualTo(Offset.Zero)
            assertThat(state.dragging).isFalse()
            assertThat(connection.onPreFling(Velocity(0f, 8000f))).isEqualTo(Velocity.Zero)
            assertThat(state.open).isFalse()
        }

    @Test
    fun `no pull away from the top, under a collapsed bar, or with the gesture off`() {
        atTop = false
        assertThat(drag(20f)).isEqualTo(Offset.Zero)
        atTop = true
        barOpen = false
        assertThat(drag(20f)).isEqualTo(Offset.Zero)
        barOpen = true
        allowed = false
        assertThat(drag(20f)).isEqualTo(Offset.Zero)
        assertThat(state.dragging).isFalse()
    }

    @Test
    fun `releasing past the threshold opens the row and swallows the fling`() =
        runTest {
            drag(threshold + 8f)
            assertThat(ticks).isEqualTo(1)

            val consumed = connection.onPreFling(Velocity(0f, 1200f))

            assertThat(consumed).isEqualTo(Velocity(0f, 1200f))
            assertThat(state.open).isTrue()
            // Open: a further pull at the top gives the normal stretch.
            assertThat(drag(30f)).isEqualTo(Offset.Zero)
        }

    @Test
    fun `releasing short of the threshold springs back`() =
        runTest {
            drag(threshold / 2)
            connection.onPreFling(Velocity.Zero)
            assertThat(state.open).isFalse()
            assertThat(state.targetFraction).isEqualTo(0f)
            assertThat(ticks).isEqualTo(0)
        }

    @Test
    fun `dragging back up folds the pull before anything else moves`() {
        drag(40f)
        val consumed = connection.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput)
        // Only the 40 px the pull held; the other 20 px scroll the bar and list as usual.
        assertThat(consumed).isEqualTo(Offset(0f, -40f))
        assertThat(state.dragging).isFalse()
    }

    @Test
    fun `a list fling after an ordinary scroll is never swallowed`() =
        runTest {
            assertThat(connection.onPreFling(Velocity(0f, -3000f))).isEqualTo(Velocity.Zero)
        }

    @Test
    fun `the gesture is off in selection mode, without a row, and under assistive navigation`() {
        assertThat(ArchivedRevealGesture.allowed(rowExists = true, selectionActive = false, assistiveNavigation = false)).isTrue()
        assertThat(ArchivedRevealGesture.allowed(rowExists = true, selectionActive = true, assistiveNavigation = false)).isFalse()
        assertThat(ArchivedRevealGesture.allowed(rowExists = false, selectionActive = false, assistiveNavigation = false)).isFalse()
        assertThat(ArchivedRevealGesture.allowed(rowExists = true, selectionActive = false, assistiveNavigation = true)).isFalse()
    }
}

class ArchivedRowSummaryTest {
    @Test
    fun `nothing archived means no row at all`() {
        assertThat(ArchivedRowSummary.from(emptyList()) { it }).isNull()
    }

    @Test
    fun `the count is every archived conversation and the newest three are named`() {
        val senders = listOf("Airtel", "MYNTRA", "ZOMATO", "Landlord", "Jio")
        val summary = ArchivedRowSummary.from(senders) { it }!!
        assertThat(summary.count).isEqualTo(5)
        assertThat(summary.newestNames).containsExactly("Airtel", "MYNTRA", "ZOMATO").inOrder()
        assertThat(summary.moreCount).isEqualTo(2)
    }

    @Test
    fun `a name is listed once, and a short archive needs no 'more'`() {
        val summary = ArchivedRowSummary.from(listOf("+15550001", "+15550001")) { "Synthetic Sender" }!!
        assertThat(summary.count).isEqualTo(2)
        assertThat(summary.newestNames).containsExactly("Synthetic Sender")
        assertThat(summary.moreCount).isEqualTo(1)
        assertThat(ArchivedRowSummary.from(listOf("A")) { it }!!.moreCount).isEqualTo(0)
    }
}
