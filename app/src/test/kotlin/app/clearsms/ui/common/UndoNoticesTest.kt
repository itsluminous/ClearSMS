package app.clearsms.ui.common

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The app-wide cross-screen undo holder (issue #184): a posted notice is
 * observed (not consumed) until the host that showed it finishes it, only
 * the newest is kept, and two equal events stay distinct. Whether its Undo
 * still works is the UndoManager's to say, not this holder's.
 */
class UndoNoticesTest {
    private val notices = UndoNotices()

    @Test
    fun `a posted notice carries its event and token`() {
        notices.post(UndoUiEvent.Deleted(1), token = 42L)
        val notice = checkNotNull(notices.pending.value)
        assertThat(notice.event).isEqualTo(UndoUiEvent.Deleted(1))
        assertThat(notice.token).isEqualTo(42L)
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
        // Same event, same token, still two notices.
        assertThat(second).isNotEqualTo(first)
        notices.finished(first)
        assertThat(notices.pending.value).isEqualTo(second)
    }
}
