package app.clearsms.applock

import app.clearsms.domain.model.AppRelockDelay
import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * The app lock's session rules (GitHub #192), on a fake clock: when the app
 * is locked, when it locks again, and which trips away from the app do not
 * count as leaving.
 */
class AppLockSessionTest {
    private var now = 1_000_000L
    private val session = AppLockSession { now }

    private fun advance(millis: Long) {
        now += millis
    }

    @Test
    fun `a new session is locked - every launch asks`() {
        AppRelockDelay.entries.forEach { delay ->
            assertThat(AppLockSession { now }.isLocked(delay)).isTrue()
        }
        assertThat(session.onReturned(AppRelockDelay.DEFAULT)).isTrue()
    }

    @Test
    fun `unlocking opens the session until the app is left`() {
        session.onUnlocked()
        assertThat(session.isLocked(AppRelockDelay.IMMEDIATELY)).isFalse()
        advance(60 * 60_000L)
        // Still on the screen: time alone never locks.
        assertThat(session.isLocked(AppRelockDelay.ONE_MINUTE)).isFalse()
        assertThat(session.onReturned(AppRelockDelay.ONE_MINUTE)).isFalse()
    }

    @Test
    fun `the default locks again after one minute away, not before`() {
        assertThat(AppRelockDelay.DEFAULT).isEqualTo(AppRelockDelay.ONE_MINUTE)
        session.onUnlocked()
        session.onLeft()
        advance(59_000L)
        assertThat(session.onReturned(AppRelockDelay.DEFAULT)).isFalse()

        session.onLeft()
        advance(60_000L)
        assertThat(session.isLocked(AppRelockDelay.DEFAULT)).isTrue()
        assertThat(session.onReturned(AppRelockDelay.DEFAULT)).isTrue()
    }

    @Test
    fun `each timed option waits its own time away`() {
        listOf(
            AppRelockDelay.FIVE_MINUTES to 5 * 60_000L,
            AppRelockDelay.FIFTEEN_MINUTES to 15 * 60_000L,
        ).forEach { (delay, limit) ->
            val s = AppLockSession { now }
            s.onUnlocked()
            s.onLeft()
            advance(limit - 1)
            assertThat(s.isLocked(delay)).isFalse()
            advance(1)
            assertThat(s.isLocked(delay)).isTrue()
        }
    }

    @Test
    fun `every time you leave locks on any departure`() {
        session.onUnlocked()
        session.onLeft()
        advance(1L)
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `screen off option ignores time away and locks on screen off`() {
        session.onUnlocked()
        session.onLeft()
        advance(60 * 60_000L)
        assertThat(session.onReturned(AppRelockDelay.SCREEN_OFF)).isFalse()

        session.onScreenOff()
        assertThat(session.isLocked(AppRelockDelay.SCREEN_OFF)).isTrue()
        assertThat(session.onReturned(AppRelockDelay.SCREEN_OFF)).isTrue()
    }

    @Test
    fun `a lock that came back stays until the next unlock`() {
        session.onUnlocked()
        session.onLeft()
        advance(2 * 60_000L)
        assertThat(session.onReturned(AppRelockDelay.ONE_MINUTE)).isTrue()
        // Cancel on the unlock sheet: no onUnlocked, so it stays locked
        // however often the app comes back.
        assertThat(session.onReturned(AppRelockDelay.ONE_MINUTE)).isTrue()
        assertThat(session.isLocked(AppRelockDelay.FIFTEEN_MINUTES)).isTrue()
        session.onUnlocked()
        assertThat(session.isLocked(AppRelockDelay.ONE_MINUTE)).isFalse()
    }

    @Test
    fun `a picker the app opens does not count as leaving`() {
        session.onUnlocked()
        session.requestHandoff()
        advance(300L)
        session.onLeft()
        advance(2 * 60_000L)
        assertThat(session.isLocked(AppRelockDelay.IMMEDIATELY)).isFalse()
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isFalse()
    }

    @Test
    fun `a picker request is used once - the next departure counts`() {
        session.onUnlocked()
        session.requestHandoff()
        session.onLeft()
        session.onReturned(AppRelockDelay.IMMEDIATELY)
        session.onLeft()
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `a picker that never opened does not excuse a later departure`() {
        session.onUnlocked()
        session.requestHandoff()
        advance(AppLockSession.HANDOFF_WINDOW_MS + 1)
        session.onLeft()
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `the screen turning off during a picker ends the hand-off`() {
        session.onUnlocked()
        session.requestHandoff()
        session.onLeft()
        advance(10_000L)
        session.onScreenOff()
        advance(60_000L)
        assertThat(session.onReturned(AppRelockDelay.ONE_MINUTE)).isTrue()
    }

    @Test
    fun `a hand-off longer than the cap counts as time away from its start`() {
        session.onUnlocked()
        session.requestHandoff()
        session.onLeft()
        // Past the cap the hand-off is time away from its start, so a
        // picker left open for five minutes locks with "After 5 minutes".
        advance(AppLockSession.HANDOFF_MAX_MS + 1)
        assertThat(session.isLocked(AppRelockDelay.ONE_MINUTE)).isTrue()
        advance(5 * 60_000L - AppLockSession.HANDOFF_MAX_MS)
        assertThat(session.isLocked(AppRelockDelay.FIVE_MINUTES)).isTrue()
        assertThat(session.isLocked(AppRelockDelay.FIFTEEN_MINUTES)).isFalse()
        assertThat(session.onReturned(AppRelockDelay.FIVE_MINUTES)).isTrue()
    }

    @Test
    fun `an unlock sheet whose result never came back stops excusing departures`() {
        // Review round 1, F7: a lost prompt callback must not turn every
        // later departure into a hand-off.
        session.onUnlocked()
        session.onPromptStarted()
        assertThat(session.isPromptActive()).isTrue()
        advance(AppLockSession.HANDOFF_MAX_MS + 1)
        assertThat(session.isPromptActive()).isFalse()
        session.onLeft()
        assertThat(session.isLocked(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `a cancelled picker request is forgotten`() {
        session.onUnlocked()
        session.requestHandoff()
        session.cancelHandoff()
        session.onLeft()
        assertThat(session.isLocked(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `the unlock sheet's PIN screen does not count as leaving`() {
        session.onUnlocked()
        session.onPromptStarted()
        advance(20_000L)
        // "Use PIN" well after the sheet opened: still the app's own hand-off.
        session.onLeft()
        advance(30_000L)
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isFalse()
        session.onPromptFinished()
        assertThat(session.isLocked(AppRelockDelay.IMMEDIATELY)).isFalse()
    }

    @Test
    fun `leaving while the unlock sheet is up is time away once the sheet closes`() {
        session.onUnlocked()
        session.onPromptStarted()
        session.onLeft()
        // Home while the sheet was up: the system cancels it.
        session.onPromptFinished()
        advance(1L)
        assertThat(session.onReturned(AppRelockDelay.IMMEDIATELY)).isTrue()
    }

    @Test
    fun `a locked session in the background stays locked for notifications`() {
        // Nothing was unlocked in this process (a message woke it up).
        assertThat(session.isLocked(AppRelockDelay.FIFTEEN_MINUTES)).isTrue()
        session.onUnlocked()
        session.onLeft()
        advance(30_000L)
        assertThat(session.isLocked(AppRelockDelay.ONE_MINUTE)).isFalse()
        advance(30_000L)
        assertThat(session.isLocked(AppRelockDelay.ONE_MINUTE)).isTrue()
    }
}
