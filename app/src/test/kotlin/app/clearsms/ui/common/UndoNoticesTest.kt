package app.clearsms.ui.common

import app.cash.turbine.test
import app.clearsms.data.repository.UndoManager
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.test.runTest
import org.junit.Test

/**
 * The cross-screen undo mailbox (issue #184): a notice reaches the next
 * collector once, only the newest survives, and one that outlived the undo
 * window is dropped, because its delete has already committed and an Undo
 * would revert whatever happens to be pending instead.
 */
class UndoNoticesTest {
    private var now = 1_000_000L
    private val notices = UndoNotices { now }

    @Test
    fun `a posted notice is delivered once to the next collector`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            notices.events.test {
                assertThat(awaitItem()).isEqualTo(UndoUiEvent.Deleted(1))
                expectNoEvents()
            }
            notices.events.test { expectNoEvents() }
        }

    @Test
    fun `only the newest notice is kept`() =
        runTest {
            notices.post(UndoUiEvent.Archived(2))
            notices.post(UndoUiEvent.Deleted(1))
            notices.events.test {
                assertThat(awaitItem()).isEqualTo(UndoUiEvent.Deleted(1))
                expectNoEvents()
            }
        }

    @Test
    fun `a notice still inside the undo window is delivered`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            now += UndoManager.UNDO_WINDOW_MS
            notices.events.test { assertThat(awaitItem()).isEqualTo(UndoUiEvent.Deleted(1)) }
        }

    @Test
    fun `a notice that outlived the undo window is dropped`() =
        runTest {
            notices.post(UndoUiEvent.Deleted(1))
            now += UndoManager.UNDO_WINDOW_MS + 1
            notices.events.test { expectNoEvents() }
        }
}
