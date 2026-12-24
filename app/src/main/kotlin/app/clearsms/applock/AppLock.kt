package app.clearsms.applock

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.PowerManager
import android.os.SystemClock
import androidx.biometric.BiometricManager
import androidx.core.content.ContextCompat
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.di.ApplicationScope
import app.clearsms.domain.model.AppRelockDelay
import app.clearsms.notification.NotificationTextPrivacy
import app.clearsms.ui.finance.BalanceUnlock
import app.clearsms.ui.finance.UnlockDecision
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject
import javax.inject.Singleton

/** What the app shows right now, as far as the app lock is concerned. */
enum class AppLockStatus {
    /** The settings have not been read yet: show nothing, not even the inbox. */
    LOADING,

    /** Lock app is off. */
    OFF,

    /** Lock app is on and the app must show its lock screen. */
    LOCKED,

    /** Lock app is on and the session is unlocked. */
    UNLOCKED,

    /**
     * Lock app is on but the phone has no screen lock, so there is nothing
     * to unlock with. The app opens and the inbox says the lock is paused.
     * Removing a screen lock needs the old one, so nobody can use this
     * state to get in.
     */
    PAUSED,
    ;

    /** Whether the app's own screens may be shown. */
    val open: Boolean get() = this == OFF || this == UNLOCKED || this == PAUSED
}

/** The app lock's two settings, read together. */
data class AppLockConfig(
    val enabled: Boolean,
    val relockDelay: AppRelockDelay,
)

/**
 * Process-wide app lock (Settings > Privacy > Lock app, GitHub #192).
 *
 * Owns the [AppLockSession] for the process and turns it, the two settings
 * and the phone's screen-lock state into one [status] the activity draws.
 * [app.clearsms.MainActivity] reports when the app comes on and leaves the
 * screen; a screen-off receiver (registered only while the lock is on)
 * reports the screen turning off; the unlock UI reports a successful unlock.
 *
 * Also answers [NotificationTextPrivacy] for the notifiers: with "Hide
 * message text in notifications" on (and the lock on, not paused), every
 * notification shows the sender only, even one posted while the app is
 * open. A notification keeps the text it was posted with, so one posted
 * with its text while the app was open would still show it after the app
 * locked.
 *
 * The app can have more than one MainActivity (a share from another app
 * opens one in that app's task), so the away clock starts only when the
 * last visible one leaves the screen.
 *
 * Independent of the balance lock ([app.clearsms.ui.finance.BalanceVisibility]):
 * nothing here reveals balances.
 */
@Singleton
class AppLock
    internal constructor(
        private val context: Context,
        private val settings: SettingsRepository,
        scope: CoroutineScope,
        private val session: AppLockSession,
        private val deviceLock: () -> UnlockDecision,
        private val interactive: () -> Boolean = { true },
    ) : NotificationTextPrivacy {
        @Inject
        constructor(
            @ApplicationContext context: Context,
            settings: SettingsRepository,
            @ApplicationScope scope: CoroutineScope,
        ) : this(
            context,
            settings,
            scope,
            AppLockSession(SystemClock::elapsedRealtime),
            {
                BalanceUnlock.decide(BiometricManager.from(context).canAuthenticate(BalanceUnlock.AUTHENTICATORS))
            },
            { context.getSystemService(PowerManager::class.java)?.isInteractive ?: true },
        )

        private val statusFlow = MutableStateFlow(AppLockStatus.LOADING)
        val status: StateFlow<AppLockStatus> = statusFlow

        private val configFlow = MutableStateFlow<AppLockConfig?>(null)

        /** The settings, or null until they have been read. */
        val config: StateFlow<AppLockConfig?> = configFlow

        /**
         * Bumped every time the app comes on the screen locked: the lock
         * screen opens the unlock sheet once per bump ([claimAutoPrompt]).
         */
        private val appearanceFlow = MutableStateFlow(0)
        val appearance: StateFlow<Int> = appearanceFlow

        @Volatile private var deviceSecure = true

        private var claimedAppearance = -1
        private var screenOffReceiver: BroadcastReceiver? = null

        /** How many of the app's activities are on the screen (started, not stopped). */
        @Volatile private var visibleCount = 0

        /** The last activity to stop did so for a configuration change (rotation). */
        private var restartingForConfig = false

        init {
            scope.launch {
                combine(settings.appLockEnabled, settings.appRelockDelay, ::AppLockConfig).collect(::onConfig)
            }
        }

        @Synchronized
        private fun onConfig(new: AppLockConfig) {
            val previous = configFlow.value
            configFlow.value = new
            // Switched on from inside the app (Settings): the person doing it
            // is already here, so the session starts unlocked. The first
            // read of the setting is not a switch: a process that starts
            // with the lock on starts locked.
            if (previous != null && !previous.enabled && new.enabled) session.onUnlocked()
            updateScreenOffReceiver(new.enabled)
            refresh()
        }

        /**
         * An activity came on the screen (onStart). Only the first one to
         * do so counts as the app coming back; an activity restarting after
         * a rotation is not a return either, so the unlock sheet a user
         * cancelled does not open again because they turned the phone.
         */
        @Synchronized
        fun onAppVisible() {
            deviceSecure = deviceLock() != UnlockDecision.NO_DEVICE_LOCK
            visibleCount += 1
            val configRestart = restartingForConfig
            restartingForConfig = false
            if (visibleCount == 1 && !configRestart) {
                session.onReturned(configFlow.value?.relockDelay ?: AppRelockDelay.DEFAULT)
                refresh()
                if (statusFlow.value == AppLockStatus.LOCKED || statusFlow.value == AppLockStatus.LOADING) {
                    appearanceFlow.value += 1
                }
            } else {
                refresh()
            }
        }

        /**
         * An activity left the screen (onStop). The away clock starts when
         * the last one leaves, unless it left for a configuration change.
         */
        @Synchronized
        fun onAppHidden(changingConfigurations: Boolean = false) {
            visibleCount = (visibleCount - 1).coerceAtLeast(0)
            if (visibleCount > 0) return
            if (changingConfigurations) {
                restartingForConfig = true
            } else {
                session.onLeft()
            }
        }

        /** A successful device-lock check on the lock screen. */
        @Synchronized
        fun unlock() {
            session.onUnlocked()
            refresh()
        }

        /**
         * The unlock sheet reported that the phone has no screen lock (it
         * was removed while the lock screen was up): the lock pauses.
         */
        @Synchronized
        fun onDeviceLockMissing() {
            deviceSecure = false
            refresh()
        }

        /** A picker the app opens itself is about to come to the front. */
        fun beforeHandoff() {
            session.requestHandoff()
        }

        /** The picker announced by [beforeHandoff] failed to open. */
        fun handoffFailed() {
            session.cancelHandoff()
        }

        @Synchronized
        fun onPromptStarted() {
            session.onPromptStarted()
        }

        @Synchronized
        fun onPromptFinished() {
            session.onPromptFinished()
        }

        /**
         * Whether the lock screen should open the unlock sheet by itself for
         * [token] (an [appearance] value): once per appearance, and never
         * while a sheet is already up - returning from the sheet's own PIN
         * screen is an appearance too.
         */
        @Synchronized
        fun claimAutoPrompt(token: Int): Boolean {
            // Never as the screen goes dark: a lock that lands then waits
            // for the next return (review round 3).
            if (token <= claimedAppearance || session.isPromptActive() || !interactive()) return false
            claimedAppearance = token
            return true
        }

        /**
         * Whether the app would show its lock screen if it came to the front
         * now - asked when an intent arrives, which on a warm start happens
         * BEFORE onStart applies the relock rule. Unknown settings count as
         * locked, so nothing slips through before they are read.
         */
        @Synchronized
        fun isLockedNow(): Boolean {
            val config = configFlow.value ?: return true
            if (!config.enabled) return false
            if (deviceLock() == UnlockDecision.NO_DEVICE_LOCK) return false
            return session.isLocked(config.relockDelay)
        }

        override suspend fun hideMessageText(): Boolean {
            if (!settings.hideNotificationText.first()) return false
            if (!settings.appLockEnabled.first()) return false
            return deviceLock() != UnlockDecision.NO_DEVICE_LOCK
        }

        /**
         * The screen turned off. Applied at once: the broadcast can arrive
         * after the activity is already back on the screen, and "When the
         * screen turns off" must lock then too.
         */
        @Synchronized
        internal fun onScreenOff() {
            val wasOpen = statusFlow.value.open
            session.onScreenOff()
            val config = configFlow.value
            val locksNow = config != null && config.enabled && deviceSecure && session.isLocked(config.relockDelay)
            // The appearance is bumped BEFORE the status changes: the
            // activity reads both when the status changes. Only with the
            // screen on - a broadcast that arrives as the screen goes dark
            // must not open the unlock sheet; the next onStart does.
            if (wasOpen && locksNow && visibleCount > 0 && interactive()) appearanceFlow.value += 1
            refresh()
        }

        private fun refresh() {
            val config = configFlow.value
            statusFlow.value =
                when {
                    config == null -> AppLockStatus.LOADING
                    !config.enabled -> AppLockStatus.OFF
                    !deviceSecure -> AppLockStatus.PAUSED
                    session.isLocked(config.relockDelay) -> AppLockStatus.LOCKED
                    else -> AppLockStatus.UNLOCKED
                }
        }

        /**
         * The screen-off broadcast cannot be declared in the manifest, so it
         * is registered here for the process, and only while the lock is on
         * (no receiver at all for everyone else).
         */
        private fun updateScreenOffReceiver(enabled: Boolean) {
            val current = screenOffReceiver
            if (enabled && current == null) {
                val receiver =
                    object : BroadcastReceiver() {
                        override fun onReceive(
                            context: Context,
                            intent: Intent,
                        ) {
                            if (intent.action == Intent.ACTION_SCREEN_OFF) onScreenOff()
                        }
                    }
                runCatching {
                    ContextCompat.registerReceiver(
                        context,
                        receiver,
                        IntentFilter(Intent.ACTION_SCREEN_OFF),
                        ContextCompat.RECEIVER_NOT_EXPORTED,
                    )
                    screenOffReceiver = receiver
                }
            } else if (!enabled && current != null) {
                runCatching { context.unregisterReceiver(current) }
                screenOffReceiver = null
            }
        }
    }
