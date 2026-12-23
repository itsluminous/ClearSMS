package app.clearsms.domain.model

/**
 * When the app lock (Settings > Privacy > Lock app, GitHub #192) asks for
 * the screen lock again after the app has been unlocked.
 *
 * [awayMillis] is how long the app must have been off the screen; null
 * means the time away does not matter and only the screen turning off
 * locks it again ([SCREEN_OFF]). [IMMEDIATELY] is "every time you leave
 * the app": any time away at all.
 *
 * Default [ONE_MINUTE]: long enough to copy a code from another app and
 * come back without a prompt, short enough that a phone put down and
 * picked up by someone else is locked again.
 */
enum class AppRelockDelay(
    val awayMillis: Long?,
) {
    IMMEDIATELY(0L),
    ONE_MINUTE(60_000L),
    FIVE_MINUTES(300_000L),
    FIFTEEN_MINUTES(900_000L),
    SCREEN_OFF(null),
    ;

    /** Whole minutes for the "After N minutes away" label, or null for the other two options. */
    val minutes: Int?
        get() = awayMillis?.takeIf { it > 0L }?.let { (it / 60_000L).toInt() }

    companion object {
        val DEFAULT = ONE_MINUTE
    }
}
