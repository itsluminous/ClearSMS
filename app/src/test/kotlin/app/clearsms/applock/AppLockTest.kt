package app.clearsms.applock

import android.content.Context
import android.content.Intent
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.prefs.SettingsRepositoryImpl
import app.clearsms.domain.model.AppRelockDelay
import app.clearsms.testing.FakeSettingsRepository
import app.clearsms.testing.InMemoryPreferencesDataStore
import app.clearsms.ui.finance.BalanceVisibility
import app.clearsms.ui.finance.UnlockDecision
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.shadows.ShadowLooper

/**
 * The process-wide app lock (GitHub #192): what the activity is told to
 * draw, when the unlock sheet opens by itself, what notifications may show,
 * and that it never touches the balance lock.
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class AppLockTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val settings = FakeSettingsRepository()
    private var now = 5_000_000L
    private var deviceLock = UnlockDecision.PROMPT
    private var screenOn = true
    private val scope = CoroutineScope(UnconfinedTestDispatcher())

    private fun lock(): AppLock = AppLock(context, settings, scope, AppLockSession { now }, { deviceLock }, { screenOn })

    private fun enabledLock(delay: AppRelockDelay = AppRelockDelay.ONE_MINUTE): AppLock {
        settings.appLockEnabled.value = true
        settings.appRelockDelay.value = delay
        return lock()
    }

    @Test
    fun `the lock is off by default`() =
        runBlocking {
            // The real repository's defaults, not the fake's.
            val repo = SettingsRepositoryImpl(InMemoryPreferencesDataStore())
            assertThat(repo.appLockEnabled.first()).isFalse()
            assertThat(repo.appRelockDelay.first()).isEqualTo(AppRelockDelay.ONE_MINUTE)
            assertThat(repo.hideNotificationText.first()).isFalse()

            val appLock = lock()
            appLock.onAppVisible()
            assertThat(appLock.status.value).isEqualTo(AppLockStatus.OFF)
            assertThat(appLock.isLockedNow()).isFalse()
        }

    @Test
    fun `with the lock on a cold launch is locked`() {
        val appLock = enabledLock()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        assertThat(appLock.isLockedNow()).isTrue()
    }

    @Test
    fun `unlocking opens the app and the timeout locks it again`() {
        val appLock = enabledLock(AppRelockDelay.ONE_MINUTE)
        appLock.onAppVisible()
        appLock.unlock()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)

        appLock.onAppHidden()
        now += 30_000L
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)

        appLock.onAppHidden()
        now += 61_000L
        // A notification tap arrives before onStart: already locked.
        assertThat(appLock.isLockedNow()).isTrue()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `cancel keeps the lock and the sheet opens by itself once per appearance`() {
        val appLock = enabledLock()
        appLock.onAppVisible()
        val first = appLock.appearance.value
        assertThat(appLock.claimAutoPrompt(first)).isTrue()
        appLock.onPromptStarted()
        // Recomposition, rotation: the same appearance never prompts twice.
        assertThat(appLock.claimAutoPrompt(first)).isFalse()
        // Cancel: the sheet closes without an unlock.
        appLock.onPromptFinished()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        assertThat(appLock.claimAutoPrompt(first)).isFalse()

        // Leaving and coming back is a new appearance: the sheet opens again.
        appLock.onAppHidden()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isTrue()
    }

    @Test
    fun `returning from the sheet's own PIN screen does not open a second sheet`() {
        val appLock = enabledLock()
        appLock.onAppVisible()
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isTrue()
        appLock.onPromptStarted()
        appLock.onAppHidden()
        appLock.onAppVisible()
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isFalse()
        appLock.onPromptFinished()
        appLock.unlock()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)
    }

    @Test
    fun `pickers the app opens do not lock it again`() {
        val appLock = enabledLock(AppRelockDelay.IMMEDIATELY)
        appLock.onAppVisible()
        appLock.unlock()
        appLock.beforeHandoff()
        appLock.onAppHidden()
        now += 90_000L
        assertThat(appLock.isLockedNow()).isFalse()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)

        // A real departure afterwards still locks.
        appLock.onAppHidden()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `screen off locks with the screen-off option`() {
        val appLock = enabledLock(AppRelockDelay.SCREEN_OFF)
        appLock.onAppVisible()
        appLock.unlock()
        appLock.onAppHidden()
        context.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
        ShadowLooper.idleMainLooper()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `switching the lock on from inside the app does not lock the user out at once`() {
        val appLock = lock()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.OFF)
        settings.appLockEnabled.value = true
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)
        settings.appLockEnabled.value = false
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.OFF)
    }

    @Test
    fun `no screen lock on the phone pauses the lock`() {
        deviceLock = UnlockDecision.NO_DEVICE_LOCK
        val appLock = enabledLock()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.PAUSED)
        assertThat(appLock.status.value.open).isTrue()
        assertThat(appLock.isLockedNow()).isFalse()

        // A screen lock set again: the lock resumes, locked.
        deviceLock = UnlockDecision.PROMPT
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `an unavailable check keeps the app locked`() {
        deviceLock = UnlockDecision.UNAVAILABLE
        val appLock = enabledLock()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `notification text is hidden whenever the lock is on and the user asked`() =
        runBlocking {
            val appLock = enabledLock()
            // Locked, but the user did not ask: text shows as before.
            assertThat(appLock.hideMessageText()).isFalse()

            settings.hideNotificationText.value = true
            assertThat(appLock.hideMessageText()).isTrue()

            // Review round 2, R2-F1: also while the app is open and
            // unlocked. A notification keeps the text it was posted with,
            // so one posted now would still show it once the app locks.
            appLock.onAppVisible()
            appLock.unlock()
            assertThat(appLock.hideMessageText()).isTrue()

            appLock.onAppHidden()
            now += 61_000L
            assertThat(appLock.hideMessageText()).isTrue()

            // The app lock off: the setting alone hides nothing.
            settings.appLockEnabled.value = false
            assertThat(appLock.hideMessageText()).isFalse()

            // Paused (no screen lock): nothing to unlock, so nothing hidden.
            settings.appLockEnabled.value = true
            deviceLock = UnlockDecision.NO_DEVICE_LOCK
            assertThat(appLock.hideMessageText()).isFalse()
        }

    @Test
    fun `notification text is hidden during the relock delay too`() =
        runBlocking {
            // Review round 1, F4: text posted during the relock delay would
            // still show after the app locked.
            settings.hideNotificationText.value = true
            val appLock = enabledLock(AppRelockDelay.FIFTEEN_MINUTES)
            appLock.onAppVisible()
            appLock.unlock()
            appLock.onAppHidden()
            now += 1_000L
            assertThat(appLock.isLockedNow()).isFalse()
            assertThat(appLock.hideMessageText()).isTrue()
        }

    @Test
    fun `switching between two of the app's screens is not leaving`() {
        // Review round 1, F5: a share opens a second MainActivity in the
        // sharing app's task. The new one starts before the old one stops.
        val appLock = enabledLock(AppRelockDelay.IMMEDIATELY)
        appLock.onAppVisible()
        appLock.unlock()
        appLock.onAppVisible()
        appLock.onAppHidden()
        now += 120_000L
        assertThat(appLock.isLockedNow()).isFalse()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)
        // The last one leaving is leaving.
        appLock.onAppHidden()
        assertThat(appLock.isLockedNow()).isTrue()
    }

    @Test
    fun `a rotation on the lock screen does not open the sheet again`() {
        // Review round 1, F11.
        val appLock = enabledLock()
        appLock.onAppVisible()
        val first = appLock.appearance.value
        assertThat(appLock.claimAutoPrompt(first)).isTrue()
        // Cancel, then rotate.
        appLock.onAppHidden(changingConfigurations = true)
        appLock.onAppVisible()
        assertThat(appLock.appearance.value).isEqualTo(first)
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isFalse()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        // A real return opens it again.
        appLock.onAppHidden()
        appLock.onAppVisible()
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isTrue()
    }

    @Test
    fun `a rotation is not time away`() {
        val appLock = enabledLock(AppRelockDelay.IMMEDIATELY)
        appLock.onAppVisible()
        appLock.unlock()
        appLock.onAppHidden(changingConfigurations = true)
        now += 10_000L
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.UNLOCKED)
    }

    @Test
    fun `a screen-off that arrives while the app is on the screen locks it at once`() {
        // Review round 1, F6: the broadcast can be delivered after onStart.
        val appLock = enabledLock(AppRelockDelay.SCREEN_OFF)
        appLock.onAppVisible()
        appLock.unlock()
        val before = appLock.appearance.value
        // Review round 2, R2-F2: the appearance must already be bumped when
        // the status changes, since the activity reads both at that moment.
        var seenAppearance = -1
        val watcher =
            scope.launch {
                appLock.status.collect { if (it == AppLockStatus.LOCKED) seenAppearance = appLock.appearance.value }
            }
        appLock.onScreenOff()
        watcher.cancel()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        assertThat(seenAppearance).isGreaterThan(before)
    }

    @Test
    fun `a screen-off as the screen goes dark does not open the unlock sheet`() {
        val appLock = enabledLock(AppRelockDelay.SCREEN_OFF)
        appLock.onAppVisible()
        appLock.unlock()
        val before = appLock.appearance.value
        screenOn = false
        appLock.onScreenOff()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
        assertThat(appLock.appearance.value).isEqualTo(before)
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isFalse()
        // The return after the screen comes back opens it.
        screenOn = true
        appLock.onAppHidden()
        appLock.onAppVisible()
        assertThat(appLock.claimAutoPrompt(appLock.appearance.value)).isTrue()
    }

    @Test
    fun `a picker that failed to open does not excuse the next departure`() {
        // Review round 1, F7.
        val appLock = enabledLock(AppRelockDelay.IMMEDIATELY)
        appLock.onAppVisible()
        appLock.unlock()
        appLock.beforeHandoff()
        appLock.handoffFailed()
        appLock.onAppHidden()
        assertThat(appLock.isLockedNow()).isTrue()
    }

    @Test
    fun `the app lock and the balance lock stay separate`() {
        val balance = BalanceVisibility()
        val appLock = enabledLock()
        appLock.onAppVisible()
        appLock.unlock()
        // Unlocking the app shows no balances...
        assertThat(balance.revealed.value).isFalse()
        // ...and revealing balances does not unlock a locked app.
        appLock.onAppHidden()
        now += 61_000L
        balance.reveal()
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOCKED)
    }

    @Test
    fun `nothing is shown before the settings are read`() {
        // Settings that have not been read yet: the activity draws nothing,
        // and an intent that arrives now waits.
        val unread =
            object : SettingsRepository by settings {
                override val appLockEnabled = MutableSharedFlow<Boolean>()
            }
        val appLock = AppLock(context, unread, scope, AppLockSession { now }, { deviceLock })
        appLock.onAppVisible()
        assertThat(appLock.status.value).isEqualTo(AppLockStatus.LOADING)
        assertThat(appLock.status.value.open).isFalse()
        assertThat(appLock.isLockedNow()).isTrue()
    }
}
