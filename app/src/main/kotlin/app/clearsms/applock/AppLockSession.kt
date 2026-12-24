package app.clearsms.applock

import app.clearsms.domain.model.AppRelockDelay

/**
 * The app lock's session rules, free of Android so they can be tested with
 * a fake clock (GitHub #192). [AppLock] feeds it the lifecycle events; this
 * class only decides "is the app locked right now?".
 *
 * The rules, in full:
 * - A new process starts LOCKED: nothing is persisted, so a cold launch
 *   (and a launch after the system killed the app) always asks.
 * - [onUnlocked] after a successful device-lock check opens the session.
 * - [onLeft] when the app leaves the screen starts the "away" clock; the
 *   app locks again once [AppRelockDelay] says the time away is up
 *   ([AppRelockDelay.IMMEDIATELY]: any time away;
 *   [AppRelockDelay.SCREEN_OFF]: only a screen-off locks).
 * - A hand-off the app starts itself - the camera, photo picker, file
 *   picker or contact picker it opens, or the system unlock sheet's PIN
 *   screen - does not count as leaving: [requestHandoff] (pickers) or
 *   [onPromptStarted] (unlock sheet) just before it, and the [onLeft] that
 *   follows is a hand-off instead of time away. Two limits keep this from
 *   becoming a way round the lock: the screen turning off ends a hand-off
 *   at once (the phone was put down), and a hand-off longer than
 *   [HANDOFF_MAX_MS] counts as time away from its start. A picker request
 *   that is not followed by leaving the app within [HANDOFF_WINDOW_MS] (the
 *   picker failed to open) is forgotten, so a later real departure counts.
 * - [onScreenOff] records that the screen went off since the last unlock;
 *   with [AppRelockDelay.SCREEN_OFF] that alone locks.
 *
 * Time comes from [clock], which must be monotonic and keep counting while
 * the phone sleeps (production passes `SystemClock.elapsedRealtime`), so
 * changing the wall clock cannot stretch the time away.
 *
 * Every method is synchronized: lifecycle events arrive on the main thread,
 * the screen-off broadcast and lock checks may come from elsewhere.
 */
class AppLockSession(
    private val clock: () -> Long,
) {
    private var unlocked = false
    private var awaySince: Long? = null
    private var handoffRequestedAt: Long? = null
    private var handoffSince: Long? = null
    private var promptStartedAt: Long? = null
    private var screenOffSinceUnlock = false

    @Synchronized
    fun onUnlocked() {
        unlocked = true
        promptStartedAt = null
        awaySince = null
        handoffSince = null
        handoffRequestedAt = null
        screenOffSinceUnlock = false
    }

    /** A picker the app opens itself is about to come to the front. */
    @Synchronized
    fun requestHandoff() {
        handoffRequestedAt = clock()
    }

    /** The picker asked for by [requestHandoff] did not open: forget the request. */
    @Synchronized
    fun cancelHandoff() {
        handoffRequestedAt = null
    }

    /** The system unlock sheet is about to show (it may open a PIN screen over the app). */
    @Synchronized
    fun onPromptStarted() {
        promptStartedAt = clock()
    }

    /**
     * Whether an unlock sheet is up. A sheet whose result never came back
     * (the system dropped it) stops counting after [HANDOFF_MAX_MS], so a
     * lost callback cannot turn every later departure into a hand-off.
     */
    @Synchronized
    fun isPromptActive(): Boolean = promptActive(clock())

    private fun promptActive(now: Long): Boolean {
        val started = promptStartedAt ?: return false
        return now - started in 0..HANDOFF_MAX_MS
    }

    /**
     * The unlock sheet closed. If the app is still off the screen at this
     * point the user left while the sheet was up (pressed Home): from now
     * on that is time away, not a hand-off.
     */
    @Synchronized
    fun onPromptFinished() {
        promptStartedAt = null
        val since = handoffSince ?: return
        handoffSince = null
        if (awaySince == null) awaySince = since
    }

    /** The app left the screen (not for a configuration change). */
    @Synchronized
    fun onLeft() {
        val now = clock()
        val requested = handoffRequestedAt
        handoffRequestedAt = null
        val pickerHandoff = requested != null && now - requested in 0..HANDOFF_WINDOW_MS
        if (promptActive(now) || pickerHandoff) {
            if (handoffSince == null) handoffSince = now
            return
        }
        if (awaySince == null) awaySince = now
    }

    @Synchronized
    fun onScreenOff() {
        screenOffSinceUnlock = true
        val since = handoffSince ?: return
        handoffSince = null
        if (awaySince == null) awaySince = clock()
    }

    /**
     * The app came back on the screen. Applies the relock rule and resets
     * the away clock; returns whether the app is locked now.
     */
    @Synchronized
    fun onReturned(delay: AppRelockDelay): Boolean {
        val now = clock()
        if (unlocked && expired(delay, now)) unlocked = false
        awaySince = null
        handoffSince = null
        handoffRequestedAt = null
        return !unlocked
    }

    /** Whether the app would show its lock screen if it came to the front now. */
    @Synchronized
    fun isLocked(delay: AppRelockDelay): Boolean = !unlocked || expired(delay, clock())

    private fun expired(
        delay: AppRelockDelay,
        now: Long,
    ): Boolean {
        val limit = delay.awayMillis ?: return screenOffSinceUnlock
        val away = awaySince ?: handoffSince?.takeIf { now - it > HANDOFF_MAX_MS } ?: return false
        return now - away >= limit
    }

    companion object {
        /** A picker request must be followed by leaving the app within this long to count. */
        const val HANDOFF_WINDOW_MS = 5_000L

        /**
         * A hand-off longer than this counts as time away from its start.
         * Two minutes covers taking a photo or picking a contact, and keeps
         * a picker left open (or Home pressed from inside it) from holding
         * the app open for long.
         */
        const val HANDOFF_MAX_MS = 2 * 60_000L
    }
}
