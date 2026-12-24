package app.clearsms.ui.applock

import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/**
 * What the app's own screens tell the app lock before they hand the screen
 * to something the app opened itself (GitHub #192): the camera, the photo
 * and file pickers, the contact picker, and the system unlock sheet. Those
 * do not count as leaving the app, so coming back from them never shows
 * the lock screen. The default does nothing - every screen keeps working
 * where no lock is wired in (previews, tests).
 */
interface AppLockHandoff {
    /** A picker is about to open. */
    fun beforePicker()

    /** The picker announced by [beforePicker] could not open. */
    fun pickerFailed()

    /** The system unlock sheet is about to open (it may cover the app with a PIN screen). */
    fun promptStarted()

    /** The unlock sheet closed, whatever its result. */
    fun promptFinished()

    companion object {
        val None: AppLockHandoff =
            object : AppLockHandoff {
                override fun beforePicker() = Unit

                override fun pickerFailed() = Unit

                override fun promptStarted() = Unit

                override fun promptFinished() = Unit
            }
    }
}

val LocalAppLockHandoff = staticCompositionLocalOf { AppLockHandoff.None }

/**
 * True while Lock app is on but paused because the phone has no screen
 * lock: the inbox shows a banner saying so.
 */
val LocalAppLockPaused = compositionLocalOf { false }
