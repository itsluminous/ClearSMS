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
    fun `the open row folds once scrolled out of view upwards, and only then`() {
        val open = state(open = true)
        // Row at index 1 (after the pill row). Still the first or second item: stays open.
        assertThat(open.isScrolledAway(firstVisibleIndex = 0, rowIndex = 1)).isFalse()
        assertThat(open.isScrolledAway(firstVisibleIndex = 1, rowIndex = 1)).isFalse()
        // Scrolled above the viewport: folds.
        assertThat(open.isScrolledAway(firstVisibleIndex = 2, rowIndex = 1)).isTrue()
        open.fold()
        assertThat(open.open).isFalse()
        assertThat(open.targetFraction).isEqualTo(0f)
        // A row still BELOW the viewport (banners fill a short window) is not "scrolled away".
        assertThat(state(open = true).isScrolledAway(firstVisibleIndex = 0, rowIndex = 4)).isFalse()
        // A folded row has nothing to fold.
        assertThat(state().isScrolledAway(firstVisibleIndex = 9, rowIndex = 1)).isFalse()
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

    /**
     * One move of a finger drag, in the scrollable's own order: pre-scroll,
     * the list's own consumption ([listTakes]), then post-scroll with what
     * is left.
     */
    private fun move(
        dy: Float,
        listTakes: Float = 0f,
    ): Offset {
        val pre = connection.onPreScroll(Offset(0f, dy), NestedScrollSource.UserInput)
        val listConsumed = Offset(0f, listTakes)
        val left = Offset(0f, dy) - pre - listConsumed
        return pre + connection.onPostScroll(listConsumed, left, NestedScrollSource.UserInput)
    }

    @Test
    fun `a finger drag that starts at the top with the bar open pulls and consumes the delta`() {
        connection.onFingerDown()
        assertThat(move(20f)).isEqualTo(Offset(0f, 20f))
        assertThat(state.dragging).isTrue()
        assertThat(state.pullPx).isEqualTo(20f)
    }

    @Test
    fun `a fling never reveals the row`() =
        runTest {
            // The finger has lifted; the fling's deltas arrive as side effects.
            val consumed = connection.onPostScroll(Offset.Zero, Offset(0f, 500f), NestedScrollSource.SideEffect)
            assertThat(consumed).isEqualTo(Offset.Zero)
            assertThat(state.dragging).isFalse()
            assertThat(connection.onPreFling(Velocity(0f, 8000f))).isEqualTo(Velocity.Zero)
            assertThat(state.open).isFalse()
        }

    @Test
    fun `a mouse wheel or trackpad at the top never pulls - no finger is down`() {
        assertThat(move(120f)).isEqualTo(Offset.Zero)
        assertThat(state.dragging).isFalse()
    }

    @Test
    fun `no pull for a drag that starts away from the top, under a collapsed bar, or with the gesture off`() {
        atTop = false
        connection.onFingerDown()
        // The list scrolls back to the top during the drag and the drag goes on: still no pull.
        atTop = true
        assertThat(move(200f)).isEqualTo(Offset.Zero)
        connection.onFingersUp()

        barOpen = false
        connection.onFingerDown()
        barOpen = true
        assertThat(move(200f)).isEqualTo(Offset.Zero)
        connection.onFingersUp()

        allowed = false
        connection.onFingerDown()
        assertThat(move(200f)).isEqualTo(Offset.Zero)
        connection.onFingersUp()
        assertThat(state.open).isFalse()
    }

    @Test
    fun `selection mode entered mid-pull stops the pull`() {
        connection.onFingerDown()
        move(30f)
        allowed = false
        assertThat(move(30f).y).isEqualTo(30f) // the pull already running still owns its own finger
        state.cancelPull() // what the screen does when the gesture is no longer allowed
        assertThat(move(30f)).isEqualTo(Offset.Zero)
        assertThat(state.dragging).isFalse()
    }

    @Test
    fun `lifting past the threshold opens the row and swallows the fling`() =
        runTest {
            connection.onFingerDown()
            move(threshold + 8f)
            assertThat(ticks).isEqualTo(1)

            connection.onFingersUp()

            assertThat(state.open).isTrue()
            assertThat(connection.onPreFling(Velocity(0f, 1200f))).isEqualTo(Velocity(0f, 1200f))
            // Open: a further pull at the top gives the normal stretch.
            connection.onFingerDown()
            assertThat(move(30f)).isEqualTo(Offset.Zero)
        }

    @Test
    fun `lifting short of the threshold springs back and leaves the fling to the list`() =
        runTest {
            connection.onFingerDown()
            move(threshold / 2)
            connection.onFingersUp()
            assertThat(state.open).isFalse()
            assertThat(state.targetFraction).isEqualTo(0f)
            assertThat(ticks).isEqualTo(0)
        }

    @Test
    fun `dragging back up folds the pull before anything else moves`() {
        connection.onFingerDown()
        move(40f)
        val consumed = connection.onPreScroll(Offset(0f, -60f), NestedScrollSource.UserInput)
        // Only the 40 px the pull held; the other 20 px scroll the bar and list as usual.
        assertThat(consumed).isEqualTo(Offset(0f, -40f))
        assertThat(state.dragging).isFalse()
    }

    @Test
    fun `an open row on a list too short to scroll folds after an upward drag the list cannot take`() {
        state.reveal()
        connection.onFingerDown()
        // The list takes nothing (it fits the screen): the drag is left over.
        assertThat(move(-40f)).isEqualTo(Offset.Zero)
        assertThat(state.open).isTrue()
        move(-40f)
        assertThat(state.open).isFalse()
    }

    @Test
    fun `an upward drag the list does take never folds the open row`() {
        state.reveal()
        connection.onFingerDown()
        repeat(5) { move(-40f, listTakes = -40f) }
        assertThat(state.open).isTrue()
    }

    @Test
    fun `a list fling after an ordinary scroll is never swallowed`() =
        runTest {
            connection.onFingerDown()
            move(-50f, listTakes = -50f)
            connection.onFingersUp()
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

class InboxBannersTest {
    @Test
    fun `the row index counts exactly the banners and the pill row the list shows`() {
        val none = InboxBanners.shown(otp = false, defaultSms = false, contactsPermission = false, sorting = false)
        assertThat(InboxBanners.archivedRowIndex(none, pillRowShown = true)).isEqualTo(1)
        // Every pill hidden: the row sits right under the banners.
        assertThat(InboxBanners.archivedRowIndex(none, pillRowShown = false)).isEqualTo(0)
        val all = InboxBanners.shown(otp = true, defaultSms = true, contactsPermission = true, sorting = true, appLockPaused = true)
        assertThat(all).containsExactlyElementsIn(InboxBannerSlot.entries).inOrder()
        assertThat(InboxBanners.archivedRowIndex(all, pillRowShown = true)).isEqualTo(InboxBannerSlot.entries.size + 1)
        val two = InboxBanners.shown(otp = true, defaultSms = false, contactsPermission = false, sorting = true)
        assertThat(two).containsExactly(InboxBannerSlot.OTP, InboxBannerSlot.SORTING).inOrder()
        // The app lock's paused banner (#192) counts like any other.
        val paused = InboxBanners.shown(otp = false, defaultSms = false, contactsPermission = false, sorting = false, appLockPaused = true)
        assertThat(paused).containsExactly(InboxBannerSlot.APP_LOCK_PAUSED)
        assertThat(InboxBanners.archivedRowIndex(paused, pillRowShown = true)).isEqualTo(2)
    }
}

class ArchivedRowSummaryTest {
    @Test
    fun `nothing archived is an empty row, not no row`() {
        val empty = ArchivedRowSummary.from(0, emptyList()) { it }
        assertThat(empty).isEqualTo(ArchivedRowSummary.EMPTY)
        assertThat(empty.isEmpty).isTrue()
        assertThat(empty.moreCount).isEqualTo(0)
    }

    @Test
    fun `the count is every archived conversation and the newest three are named`() {
        val senders = listOf("Airtel", "MYNTRA", "ZOMATO", "Landlord", "Jio")
        val summary = ArchivedRowSummary.from(12, senders) { it }
        assertThat(summary.count).isEqualTo(12)
        assertThat(summary.newestNames).containsExactly("Airtel", "MYNTRA", "ZOMATO").inOrder()
        assertThat(summary.moreCount).isEqualTo(9)
    }

    @Test
    fun `a name is listed once, and a short archive needs no 'more'`() {
        val summary = ArchivedRowSummary.from(2, listOf("+15550001", "+15550001")) { "Synthetic Sender" }
        assertThat(summary.count).isEqualTo(2)
        assertThat(summary.newestNames).containsExactly("Synthetic Sender")
        assertThat(summary.moreCount).isEqualTo(1)
        assertThat(ArchivedRowSummary.from(1, listOf("A")) { it }.moreCount).isEqualTo(0)
    }
}
