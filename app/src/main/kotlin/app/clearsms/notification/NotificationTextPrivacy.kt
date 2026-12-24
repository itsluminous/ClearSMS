package app.clearsms.notification

/**
 * Whether a message notification posted now must leave the message text
 * out (Settings > Privacy > Hide message text in notifications, GitHub
 * #192): true while that setting AND the app lock are on and the lock is
 * not paused. Not tied to the lock state of the moment: a notification
 * keeps its text after the app locks. Served by [app.clearsms.applock.AppLock]; the notifiers take
 * this seam so their tests need no lock at all (the default is "never
 * hide", the behaviour before the setting existed).
 */
fun interface NotificationTextPrivacy {
    suspend fun hideMessageText(): Boolean
}
