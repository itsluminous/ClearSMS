package app.clearsms.notification

/**
 * Whether a message notification posted now must leave the message text
 * out (Settings > Privacy > Hide message text in notifications, GitHub
 * #192): true only while that setting AND the app lock are on and the app
 * is locked. Served by [app.clearsms.applock.AppLock]; the notifiers take
 * this seam so their tests need no lock at all (the default is "never
 * hide", the behaviour before the setting existed).
 */
fun interface NotificationTextPrivacy {
    suspend fun hideMessageText(): Boolean
}
