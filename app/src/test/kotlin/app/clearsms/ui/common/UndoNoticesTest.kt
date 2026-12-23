package app.clearsms.ui.common

import app.clearsms.data.repository.UndoManager
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The app-wide cross-screen undo holder (issue #184): a posted notice is
 * observed (not consumed) until the host that showed it finishes it, only
 * the newest is kept, two equal events stay distinct, and the remaining
 * time counts down from the standard undo window.
 */
class UndoNoticesTest {
    private var now = 1_000_000L
    private val notices = UndoNotices().also { it.clock = { now } }

    @Test
    fun `a posted notice carries its token and the deadline of its undo window`() {
        notices.post(UndoUiEvent.Deleted(1), token = 42L)
        val notice = checkNotNull(notices.pending.value)
        assertThat(notice.event).isEqualTo(UndoUiEvent.Deleted(1))
        assertThat(notice.token).isEqualTo(42L)
        assertThat(notice.deadlineMs).isEqualTo(1_000_000L + UndoManager.UNDO_WINDOW_MS)
    }

    @Test
    fun `observing does not consume - the notice stays until it is finished`() {
        notices.post(UndoUiEvent.Deleted(1), token = 1L)
        val notice = checkNotNull(notices.pending.value)
        // A host that leaves composition never calls finished: still there.
        assertThat(notices.pending.value).isEqualTo(notice)
        notices.finished(notice)
        assertThat(notices.pending.value).isNull()
    }

    @Test
    fun `only the newest notice is kept, and finishing an older one leaves it`() {
        notices.post(UndoUiEvent.Deleted(1), token = 1L)
        val first = checkNotNull(notices.pending.value)
        notices.post(UndoUiEvent.Deleted(1), token = 1L)
        val second = checkNotNull(notices.pending.value)
        // Same event, same millisecond, still two notices.
        assertThat(second).isNotEqualTo(first)
        notices.finished(first)
        assertThat(notices.pending.value).isEqualTo(second)
    }

    @Test
    fun `remaining time counts down from the full window`() {
        notices.post(UndoUiEvent.Deleted(1), token = 1L)
        val notice = checkNotNull(notices.pending.value)
        now += 1_200
        assertThat(notices.remainingMs(notice)).isEqualTo(UndoManager.UNDO_WINDOW_MS - 1_200)
        now += UndoManager.UNDO_WINDOW_MS
        assertThat(notices.remainingMs(notice)).isLessThan(0L)
    }
}
