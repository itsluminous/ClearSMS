package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import org.junit.Test

/**
 * The cross-screen undo mailbox (issue #184): a notice reaches the next
 * collector once, only the newest survives, it carries the deadline of the
 * undo window it was posted in, and one whose window closed before delivery
 * is dropped, because its delete has already committed.
 *
 * Absence is asserted with a timeout under runTest's virtual clock (instant
 * in real time), so a missing filter would make it fail.
 */
class UndoNoticesTest {
    private var now = 1_000_000L
    private val notices = UndoNotices().also { it.clock = { now } }

    private suspend fun next(): UndoNotice? = withTimeoutOrNull(1_000) { notices.events.first() }

    @Test
    fun `a posted notice is delivered once with the deadline of its undo window`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            assertThat(next()).isEqualTo(UndoNotice(UndoUiEvent.Deleted(1), 1_000_000L + UndoManager.UNDO_WINDOW_MS))
            assertThat(next()).isNull()
        }

    @Test
    fun `only the newest notice is kept`() =
        runTest {
            notices.post(UndoUiEvent.Archived(2))
            notices.post(UndoUiEvent.Deleted(1))
            assertThat(next()?.event).isEqualTo(UndoUiEvent.Deleted(1))
            assertThat(next()).isNull()
        }

    @Test
    fun `remaining time counts down from the full window`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            now += 1_200
            val notice = checkNotNull(next())
            assertThat(notices.remainingMs(notice)).isEqualTo(UndoManager.UNDO_WINDOW_MS - 1_200)
        }

    @Test
    fun `a notice whose window closed before delivery is dropped`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            now += UndoManager.UNDO_WINDOW_MS
            assertThat(next()).isNull()
            // Consumed and discarded, not merely delayed.
            now -= UndoManager.UNDO_WINDOW_MS
            assertThat(next()).isNull()
        }
}
