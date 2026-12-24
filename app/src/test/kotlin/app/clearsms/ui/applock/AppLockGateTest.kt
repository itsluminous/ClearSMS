package app.clearsms.ui.applock

import app.clearsms.applock.AppLockStatus
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.File

/**
 * The lock gate (GitHub #192). Review round 1 (F1, F2): the app's screens
 * leave the composition while locked. Hiding them in place left dialogs,
 * menus and sheets on screen (they draw in windows of their own) and left
 * hidden controls reachable from a keyboard.
 */
class AppLockGateTest {
    @Test
    fun `the app's screens are composed only while the lock is open`() {
        assertThat(AppLockStatus.entries.filter(::composesContent))
            .containsExactly(AppLockStatus.OFF, AppLockStatus.UNLOCKED, AppLockStatus.PAUSED)
    }

    @Test
    fun `the gate keeps saved state across a lock instead of hiding the screens in place`() {
        val source =
            File("src/main/kotlin/app/clearsms/ui/applock/AppLockGate.kt").takeIf { it.exists() }
                ?: File("app/src/main/kotlin/app/clearsms/ui/applock/AppLockGate.kt")
        val text = source.readText()
        assertThat(text).contains("rememberSaveableStateHolder()")
        assertThat(text).contains("if (composesContent(status))")
        assertThat(text).doesNotContain("alpha = 0f")
    }
}
