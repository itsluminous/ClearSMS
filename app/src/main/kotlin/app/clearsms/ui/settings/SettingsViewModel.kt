package app.clearsms.ui.settings

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.WorkInfo
import androidx.work.WorkManager
import app.clearsms.data.backup.BackupManager
import app.clearsms.data.backup.RestoreResult
import app.clearsms.data.backup.SettingsBackupManager
import app.clearsms.data.backup.SettingsRestoreResult
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.repository.ArchivingReconciler
import app.clearsms.data.repository.MessageRepository
import app.clearsms.data.repository.SenderBlocker
import app.clearsms.data.repository.SenderMuter
import app.clearsms.di.IoDispatcher
import app.clearsms.diagnostics.Diag
import app.clearsms.diagnostics.DiagField.Companion.flag
import app.clearsms.domain.model.AppRelockDelay
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.DelayedSendDelay
import app.clearsms.domain.model.EnabledSections
import app.clearsms.domain.model.FinanceTab
import app.clearsms.domain.model.InboxPill
import app.clearsms.domain.model.LogoBackground
import app.clearsms.domain.model.MessageSortOrder
import app.clearsms.domain.model.MessageTextSize
import app.clearsms.domain.model.NotificationAction
import app.clearsms.domain.model.OtpAutoDeletePolicy
import app.clearsms.domain.model.OtpDisplaySize
import app.clearsms.domain.model.StartDestination
import app.clearsms.domain.model.SwipeAction
import app.clearsms.domain.model.SwipeDeadZone
import app.clearsms.domain.model.ThemeMode
import app.clearsms.domain.model.TimeFormat
import app.clearsms.ui.alerts.AlertFilter
import app.clearsms.ui.common.BackupFrequency
import app.clearsms.ui.common.UiPrefs
import app.clearsms.ui.composemsg.ContactSuggestion
import app.clearsms.ui.composemsg.ContactSuggestions
import app.clearsms.ui.composemsg.contactSuggestionFeed
import app.clearsms.ui.conversation.ConversationSelectionBarLayout
import app.clearsms.ui.conversation.MessageSelectionAction
import app.clearsms.ui.finance.BalanceVisibility
import app.clearsms.ui.inbox.InboxPillConfig
import app.clearsms.ui.navigation.PillConfig
import app.clearsms.work.BackupWorker
import app.clearsms.work.RecategorizeWorker
import app.clearsms.work.ReminderAlarmScheduler
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import javax.inject.Inject

data class SettingsUiState(
    val theme: ThemeMode = ThemeMode.SYSTEM,
    val dynamicColor: Boolean = true,
    /** Parsed card under a tapped bank/OTP bubble; default OFF (mirrors the repository). */
    val showTransactionDetails: Boolean = false,
    /** Conversations/messages ordered by received (default) or sent time. */
    val messageSortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
    /** Recycle bin for deleted messages (30-day retention); default ON. */
    val recycleBinEnabled: Boolean = true,
    /** Archiving on: inbox Archive actions and the pull-down Archived row (issue #184); default ON. */
    val archivingEnabled: Boolean = true,
    val showRichAvatars: Boolean = true,
    /** Privacy gate: false masks Finance balances behind the device lock. */
    val showBalance: Boolean = true,
    val deliveryReports: Boolean = false,
    /** Auto-fold accented letters on send when it makes the SMS cheaper; default OFF. */
    val stripAccents: Boolean = false,
    /** Hold each Send for a cancellable delay (GitHub #40); default OFF per the maintainer. */
    val delayedSendEnabled: Boolean = false,
    val delayedSendDelay: DelayedSendDelay = DelayedSendDelay.DEFAULT,
    val mmsSendingEnabled: Boolean = true,
    val notificationActions: Set<NotificationAction> = setOf(NotificationAction.MARK_READ, NotificationAction.REPLY),
    val transactionNotifications: Boolean = true,
    val conversationShortcuts: Boolean = true,
    /**
     * Direct call (opt-in, default OFF): the Call button places the call
     * instead of opening the dialer. Only ever true while CALL_PHONE is
     * granted - see [SettingsViewModel.setDirectCall].
     */
    val directCall: Boolean = false,
    val logoBackground: LogoBackground = LogoBackground.NONE,
    val messageTextSize: MessageTextSize = MessageTextSize.DEFAULT,
    val timeFormat: TimeFormat = TimeFormat.SYSTEM,
    val swipeActionStart: SwipeAction = SwipeAction.ARCHIVE,
    val swipeActionEnd: SwipeAction = SwipeAction.DELETE,
    /** Per-row band where a swipe never starts; off by default. */
    val swipeDeadZone: SwipeDeadZone = SwipeDeadZone.DEFAULT,
    val defaultDestination: StartDestination = StartDestination.INBOX,
    /** Which top-level sections (tabs) are enabled; a view choice only. */
    val sections: EnabledSections = EnabledSections(),
    val defaultInboxFilter: Category? = null,
    val defaultFinanceFilter: FinanceTab = FinanceTab.ACCOUNTS,
    /** Forced parsing currency (ISO code), or null for automatic detection. */
    val financeCurrency: String? = null,
    /** Track cash on hand (PR #191); off by default. */
    val trackCash: Boolean = false,
    val otpAutoCopy: Boolean = true,
    val otpAutoDeletePolicy: OtpAutoDeletePolicy = OtpAutoDeletePolicy.NEVER,
    val otpDisplaySize: OtpDisplaySize = OtpDisplaySize.DEFAULT,
    val signature: String = "",
    val backupFrequency: BackupFrequency = BackupFrequency.OFF,
    /** SAF tree uri of the automatic-backup directory; null until the user picks one. */
    val backupDirectoryUri: String? = null,
    /** Raised by the worker when the chosen directory vanished or its grant was revoked. */
    val backupDirectoryError: Boolean = false,
    val blockedSenders: List<String> = emptyList(),
    /** Muted senders, normalized and sorted - what the muted-senders dialog lists. */
    val mutedSenders: List<String> = emptyList(),
    /** Keywords that route matching incoming messages straight to the bin. */
    val blockedKeywords: List<String> = emptyList(),
    /** Non-null while a manual re-sort is enqueued/running (drives the inline progress row). */
    val sortProgress: SortProgress? = null,
    val busy: Boolean = false,
)

/** The app lock's three settings (Settings > Privacy, GitHub #192). */
data class PrivacySettings(
    val appLockEnabled: Boolean = false,
    val relockDelay: AppRelockDelay = AppRelockDelay.DEFAULT,
    val hideNotificationText: Boolean = false,
)

/** Progress of the manual "Sort messages again" run, mirrored from WorkManager. */
data class SortProgress(
    val processed: Int,
    val total: Int,
)

/** One-off outcomes surfaced as snackbars. */
sealed interface SettingsEvent {
    data object BackupDone : SettingsEvent

    data object BackupFailed : SettingsEvent

    /** Directory picker cancelled while enabling a frequency: automatic backups stay off. */
    data object BackupDirectoryDeclined : SettingsEvent

    /** Restore succeeded; carries per-table counts and any defaulted/skipped tallies. */
    data class RestoreDone(
        val result: RestoreResult,
        /** Archived conversations the restore put back in the inbox because archiving is off. */
        val unarchived: Int,
    ) : SettingsEvent

    /** Restore failed; [reason] is a human-readable cause when known. */
    data class RestoreFailed(
        val reason: String? = null,
    ) : SettingsEvent

    data object SettingsBackupDone : SettingsEvent

    data object SettingsBackupFailed : SettingsEvent

    /** Settings restore succeeded; carries applied/skipped entry counts. */
    data class SettingsRestoreDone(
        val result: SettingsRestoreResult,
        /** Archived conversations the restore put back in the inbox because archiving is off. */
        val unarchived: Int,
    ) : SettingsEvent

    /** Settings restore failed: not a settings backup, or unreadable. */
    data object SettingsRestoreFailed : SettingsEvent

    /**
     * A mute was refused because the sender is BLOCKED: blocked senders
     * are already binned and silent, so a mute would be a dead entry.
     */
    data object MuteRefusedBlocked : SettingsEvent

    /** Manual re-sort finished; [count] messages were re-categorized. */
    data class SortDone(
        val count: Int,
    ) : SettingsEvent

    /** Archiving was turned off and [count] archived conversations went back to the inbox. */
    data class ArchivingTurnedOff(
        val count: Int,
    ) : SettingsEvent

    /** Manual OTP cleanup finished; [count] messages were deleted. */
    data class OtpCleared(
        val count: Int,
    ) : SettingsEvent

    /** Manual OTP cleanup found nothing matching the chosen range. */
    data object OtpClearEmpty : SettingsEvent

    /**
     * A section toggle was refused because it targeted the LAST enabled
     * section - the user is told why instead of watching a dead switch.
     */
    data object LastSectionKept : SettingsEvent

    /**
     * Direct call could not be switched on because the CALL_PHONE request
     * was denied: the toggle stays OFF and the user is told why, instead of
     * a switch that reads ON while the permission it needs is missing.
     */
    data object DirectCallDenied : SettingsEvent

    /**
     * Direct call was switched OFF because the CALL_PHONE grant had been
     * revoked (system settings) since it was enabled - the stored value
     * follows the grant, so the toggle never lies.
     */
    data object DirectCallRevoked : SettingsEvent
}

/**
 * A requested-but-unconfirmed manual OTP cleanup: the count backs the
 * confirmation dialog, and the cutoff is frozen at request time so the
 * confirmed deletion targets exactly what was counted.
 */
data class PendingOtpClear(
    val range: ClearOtpRange,
    val cutoffMs: Long,
    val count: Int,
)

@HiltViewModel
class SettingsViewModel
    @Inject
    constructor(
        @ApplicationContext private val context: Context,
        private val settings: SettingsRepository,
        private val uiPrefs: UiPrefs,
        private val messageRepository: MessageRepository,
        private val senderBlocker: SenderBlocker,
        private val senderMuter: SenderMuter,
        private val contactSuggestions: ContactSuggestions,
        private val backupManager: BackupManager,
        private val settingsBackupManager: SettingsBackupManager,
        private val workManager: WorkManager,
        private val balanceVisibility: BalanceVisibility,
        private val reminderAlarmScheduler: ReminderAlarmScheduler,
        private val archivingReconciler: ArchivingReconciler,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val busy = MutableStateFlow(false)

        /** Current text in the block dialog's sender field (drives autocomplete). */
        private val senderQuery = MutableStateFlow("")

        /** Non-null while the OTP-cleanup confirmation dialog should be showing. */
        private val pendingOtpClearFlow = MutableStateFlow<PendingOtpClear?>(null)
        val pendingOtpClear: StateFlow<PendingOtpClear?> = pendingOtpClearFlow

        /**
         * Non-null while turning archiving off waits for the user's answer:
         * how many conversations are archived (and would go back to the
         * inbox).
         */
        private val pendingArchivingOffFlow = MutableStateFlow<Int?>(null)
        val pendingArchivingOff: StateFlow<Int?> = pendingArchivingOffFlow

        private val events = MutableSharedFlow<SettingsEvent>()
        val eventFlow: SharedFlow<SettingsEvent> = events

        /**
         * The manual re-sort run, observed straight from WorkManager - the
         * ViewModel never owns the work, so progress survives navigation and
         * process death exactly like the initial import.
         */
        private val sortWorkInfo: Flow<WorkInfo?> =
            workManager
                .getWorkInfosForUniqueWorkFlow(RecategorizeWorker.WORK_NAME)
                .map { infos -> infos.firstOrNull() }

        private val sortProgress: Flow<SortProgress?> =
            sortWorkInfo.map { info ->
                when (info?.state) {
                    WorkInfo.State.ENQUEUED, WorkInfo.State.RUNNING, WorkInfo.State.BLOCKED -> {
                        SortProgress(
                            processed = info.progress.getInt(RecategorizeWorker.PROGRESS_PROCESSED, 0),
                            total = info.progress.getInt(RecategorizeWorker.PROGRESS_TOTAL, 0),
                        )
                    }

                    else -> {
                        null
                    }
                }
            }

        init {
            // Direct call follows the CALL_PHONE grant: a stored ON whose
            // permission was revoked in system settings since is switched
            // back OFF (and explained) the moment Settings observes it, so
            // the toggle never reads ON for a call the device would refuse.
            // The call surfaces re-check the grant at call time regardless.
            viewModelScope.launch(ioDispatcher) {
                settings.directCall.collect { on ->
                    if (on && !DirectCall.isPermitted(context)) {
                        settings.setDirectCall(false)
                        // This runs during the screen's first composition,
                        // before its LaunchedEffect collects eventFlow; a
                        // SharedFlow without replay drops an emit nobody is
                        // collecting, which silenced this very explanation
                        // on device. Wait for the audience, then speak.
                        events.subscriptionCount.first { it > 0 }
                        events.emit(SettingsEvent.DirectCallRevoked)
                    }
                }
            }
            // Completion snackbar: emitted once when a run observed active in
            // THIS session finishes successfully (a stale SUCCEEDED record
            // from a previous session stays silent).
            viewModelScope.launch {
                var sawActiveRun = false
                sortWorkInfo.collect { info ->
                    when {
                        info == null -> {
                            Unit
                        }

                        !info.state.isFinished -> {
                            sawActiveRun = true
                        }

                        info.state == WorkInfo.State.SUCCEEDED && sawActiveRun -> {
                            sawActiveRun = false
                            events.emit(
                                SettingsEvent.SortDone(info.outputData.getInt(RecategorizeWorker.OUTPUT_COUNT, 0)),
                            )
                        }

                        else -> {
                            sawActiveRun = false
                        }
                    }
                }
            }
        }

        private data class AppearanceState(
            val theme: ThemeMode,
            val dynamicColor: Boolean,
            val showTransactionDetails: Boolean,
            val showRichAvatars: Boolean,
            val showBalance: Boolean,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val logoBackground: LogoBackground = LogoBackground.NONE,
            /** Filled by the third combine stage. */
            val recycleBinEnabled: Boolean = true,
            val archivingEnabled: Boolean = true,
            /** Filled by the fourth combine stage. */
            val messageSortOrder: MessageSortOrder = MessageSortOrder.RECEIVED,
            /** Filled by the fifth combine stage (GitHub #157). */
            val messageTextSize: MessageTextSize = MessageTextSize.DEFAULT,
            /** Filled by the sixth combine stage (GitHub #158). */
            val timeFormat: TimeFormat = TimeFormat.SYSTEM,
        )

        private data class NotificationState(
            val deliveryReports: Boolean,
            val notificationActions: Set<NotificationAction>,
            val transactionNotifications: Boolean,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val stripAccents: Boolean = false,
            val conversationShortcuts: Boolean = true,
            /** Filled by the third combine stage. */
            val delayedSendEnabled: Boolean = false,
            val delayedSendDelay: DelayedSendDelay = DelayedSendDelay.DEFAULT,
            /** Filled by the fourth combine stage. */
            val mmsSendingEnabled: Boolean = true,
            /** Filled by the fifth combine stage. */
            val directCall: Boolean = false,
        )

        private data class GestureStartupState(
            val swipeStart: SwipeAction,
            val swipeEnd: SwipeAction,
            val destination: StartDestination,
            val inboxFilter: Category?,
            val financeFilter: FinanceTab,
            /** Filled by the second combine stage (combine() maxes out at 5 flows). */
            val swipeDeadZone: SwipeDeadZone = SwipeDeadZone.DEFAULT,
            /** Filled by the third combine stage. */
            val sections: EnabledSections = EnabledSections(),
            /** Filled by the fourth combine stage. */
            val financeCurrency: String? = null,
            val trackCash: Boolean = false,
        )

        private val appearance =
            combine(
                settings.theme,
                uiPrefs.dynamicColor,
                settings.showTransactionDetails,
                settings.showRichAvatars,
                settings.showBalance,
                ::AppearanceState,
            ).combine(settings.logoBackground) { appearance, logoBackground ->
                appearance.copy(logoBackground = logoBackground)
            }.combine(
                combine(settings.recycleBinEnabled, settings.archivingEnabled, ::Pair),
            ) { appearance, (binEnabled, archiving) ->
                appearance.copy(recycleBinEnabled = binEnabled, archivingEnabled = archiving)
            }.combine(settings.messageSortOrder) { appearance, sortOrder ->
                appearance.copy(messageSortOrder = sortOrder)
            }.combine(settings.messageTextSize) { appearance, textSize ->
                appearance.copy(messageTextSize = textSize)
            }.combine(settings.timeFormat) { appearance, timeFormat ->
                appearance.copy(timeFormat = timeFormat)
            }
        private val notifications =
            combine(
                uiPrefs.deliveryReports,
                settings.notificationActions,
                settings.transactionNotifications,
                ::NotificationState,
            ).combine(
                combine(uiPrefs.stripAccents, settings.conversationShortcuts, ::Pair),
            ) { notifications, (strip, shortcuts) ->
                notifications.copy(stripAccents = strip, conversationShortcuts = shortcuts)
            }.combine(
                combine(settings.delayedSendEnabled, settings.delayedSendDelay, ::Pair),
            ) { notifications, (enabled, delay) ->
                notifications.copy(delayedSendEnabled = enabled, delayedSendDelay = delay)
            }.combine(settings.mmsSendingEnabled) { notifications, mmsSending ->
                notifications.copy(mmsSendingEnabled = mmsSending)
            }.combine(settings.directCall) { notifications, direct ->
                notifications.copy(directCall = direct)
            }
        private val gestureStartup =
            combine(
                settings.swipeActionStart,
                settings.swipeActionEnd,
                settings.defaultDestination,
                settings.defaultInboxFilter,
                settings.defaultFinanceFilter,
                ::GestureStartupState,
            ).combine(settings.swipeDeadZone) { gestures, zone ->
                gestures.copy(swipeDeadZone = zone)
            }.combine(settings.enabledSections) { gestures, sections ->
                gestures.copy(sections = sections)
            }.combine(settings.financeCurrency) { gestures, currency ->
                gestures.copy(financeCurrency = currency)
            }.combine(settings.trackCash) { gestures, trackCash ->
                gestures.copy(trackCash = trackCash)
            }
        private val otp =
            combine(settings.otpAutoCopy, settings.otpAutoDeletePolicy, settings.otpDisplaySize, ::Triple)

        private data class OtherState(
            val signature: String,
            val backupFrequency: BackupFrequency,
            val blockedSenders: Set<String>,
            val backupDirectoryUri: String?,
            val backupDirectoryError: Boolean,
            /** Filled by the later combine stages (combine() maxes out at 5 flows). */
            val blockedKeywords: Set<String> = emptySet(),
            val mutedSenders: Set<String> = emptySet(),
        )

        private val other =
            combine(
                settings.signature,
                uiPrefs.backupFrequency,
                settings.blockedSenders,
                uiPrefs.backupDirectoryUri,
                uiPrefs.backupDirectoryError,
                ::OtherState,
            ).combine(settings.blockedKeywords) { other, keywords ->
                other.copy(blockedKeywords = keywords)
            }.combine(settings.mutedSenders) { other, muted ->
                other.copy(mutedSenders = muted)
            }

        val uiState: StateFlow<SettingsUiState> =
            combine(
                combine(appearance, gestureStartup, ::Pair),
                notifications,
                otp,
                other,
                combine(sortProgress, busy, ::Pair),
            ) {
                (appearanceState, gestures),
                notificationState,
                (autoCopy, autoDelete, size),
                otherState,
                (sortState, isBusy),
                ->
                SettingsUiState(
                    theme = appearanceState.theme,
                    dynamicColor = appearanceState.dynamicColor,
                    showTransactionDetails = appearanceState.showTransactionDetails,
                    messageSortOrder = appearanceState.messageSortOrder,
                    recycleBinEnabled = appearanceState.recycleBinEnabled,
                    archivingEnabled = appearanceState.archivingEnabled,
                    showRichAvatars = appearanceState.showRichAvatars,
                    logoBackground = appearanceState.logoBackground,
                    messageTextSize = appearanceState.messageTextSize,
                    timeFormat = appearanceState.timeFormat,
                    showBalance = appearanceState.showBalance,
                    deliveryReports = notificationState.deliveryReports,
                    stripAccents = notificationState.stripAccents,
                    delayedSendEnabled = notificationState.delayedSendEnabled,
                    delayedSendDelay = notificationState.delayedSendDelay,
                    mmsSendingEnabled = notificationState.mmsSendingEnabled,
                    notificationActions = notificationState.notificationActions,
                    transactionNotifications = notificationState.transactionNotifications,
                    conversationShortcuts = notificationState.conversationShortcuts,
                    directCall = notificationState.directCall,
                    swipeActionStart = gestures.swipeStart,
                    swipeActionEnd = gestures.swipeEnd,
                    swipeDeadZone = gestures.swipeDeadZone,
                    defaultDestination = gestures.destination,
                    sections = gestures.sections,
                    defaultInboxFilter = gestures.inboxFilter,
                    defaultFinanceFilter = gestures.financeFilter,
                    financeCurrency = gestures.financeCurrency,
                    trackCash = gestures.trackCash,
                    otpAutoCopy = autoCopy,
                    otpAutoDeletePolicy = autoDelete,
                    otpDisplaySize = size,
                    signature = otherState.signature,
                    backupFrequency = otherState.backupFrequency,
                    backupDirectoryUri = otherState.backupDirectoryUri,
                    backupDirectoryError = otherState.backupDirectoryError,
                    blockedSenders = otherState.blockedSenders.sorted(),
                    blockedKeywords = otherState.blockedKeywords.sorted(),
                    mutedSenders = otherState.mutedSenders.sorted(),
                    sortProgress = sortState,
                    busy = isBusy,
                )
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), SettingsUiState())

        fun setTheme(value: ThemeMode) = launchIo { settings.setTheme(value) }

        fun setDynamicColor(value: Boolean) = launchIo { uiPrefs.setDynamicColor(value) }

        fun setShowTransactionDetails(value: Boolean) = launchIo { settings.setShowTransactionDetails(value) }

        fun setMessageSortOrder(value: MessageSortOrder) = launchIo { settings.setMessageSortOrder(value) }

        fun setRecycleBinEnabled(value: Boolean) = launchIo { settings.setRecycleBinEnabled(value) }

        /**
         * Settings -> Messages -> Archived messages. ON turns archiving on at
         * once. OFF puts every archived conversation back in the inbox, so
         * with at least one archived it only ASKS first: the count backs the
         * confirmation dialog via [pendingArchivingOff] and nothing changes
         * until [confirmArchivingOff]. With nothing archived it turns off
         * straight away (clearing any stray flag on older messages, which
         * moves no conversation).
         */
        fun setArchivingEnabled(value: Boolean) =
            launchIo {
                if (value) {
                    pendingArchivingOffFlow.value = null
                    settings.setArchivingEnabled(true)
                    return@launchIo
                }
                val archived = messageRepository.observeArchivedCount().first()
                if (archived > 0) {
                    pendingArchivingOffFlow.value = archived
                } else {
                    turnArchivingOff()
                }
            }

        /** The user agreed: unarchive everything, then turn archiving off, and say so. */
        fun confirmArchivingOff() {
            if (pendingArchivingOffFlow.value == null) return
            pendingArchivingOffFlow.value = null
            launchIo {
                // Leaving Settings mid-write must not stop half way: both
                // writes finish once the user has agreed. The notice reports
                // what actually moved, not the dialog's earlier count.
                val moved = withContext(NonCancellable) { turnArchivingOff() }
                events.emit(SettingsEvent.ArchivingTurnedOff(moved))
            }
        }

        /** The user cancelled: archiving stays on and nothing changes. */
        fun dismissArchivingOff() {
            pendingArchivingOffFlow.value = null
        }

        /**
         * Unarchive first, switch off second: if the unarchive fails the
         * switch stays on, so no conversation is left archived where
         * nothing would show it.
         */
        private suspend fun turnArchivingOff(): Int {
            val moved = archivingReconciler.unarchiveEverything()
            settings.setArchivingEnabled(false)
            return moved
        }

        // After a restore ArchivingReconciler.reconcile() runs: archiving
        // off means nothing may stay archived, so a restored archived
        // conversation (a message backup restored while off, or a settings
        // backup that turns archiving off) goes back to the inbox instead of
        // disappearing from it, and the snackbar says how many did.
        // Restoring IS the user's choice of those settings and messages, so
        // it does not ask again. Only the archived flag changes.

        fun setShowRichAvatars(value: Boolean) = launchIo { settings.setShowRichAvatars(value) }

        /**
         * Any write to the balance gate drops the session reveal first, so a
         * previously unlocked session can never survive an OFF→ON→OFF cycle:
         * turning the setting off re-masks immediately.
         */
        fun setShowBalance(value: Boolean) =
            launchIo {
                balanceVisibility.conceal()
                settings.setShowBalance(value)
            }

        /** The Privacy rows' state, read on its own so the main state's combine stays as it is. */
        val privacy: StateFlow<PrivacySettings> =
            combine(settings.appLockEnabled, settings.appRelockDelay, settings.hideNotificationText, ::PrivacySettings)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PrivacySettings())

        /**
         * The screen checks that the phone has a screen lock before it asks
         * for ON (see SettingsRowsHost); switching off needs nothing.
         */
        fun setAppLockEnabled(value: Boolean) = launchIo { settings.setAppLockEnabled(value) }

        fun setAppRelockDelay(value: AppRelockDelay) = launchIo { settings.setAppRelockDelay(value) }

        fun setHideNotificationText(value: Boolean) = launchIo { settings.setHideNotificationText(value) }

        fun setNotificationActions(value: Set<NotificationAction>) = launchIo { settings.setNotificationActions(value) }

        fun setTransactionNotifications(value: Boolean) = launchIo { settings.setTransactionNotifications(value) }

        fun setConversationShortcuts(value: Boolean) = launchIo { settings.setConversationShortcuts(value) }

        fun setTrackCash(value: Boolean) = launchIo { settings.setTrackCash(value) }

        /**
         * Direct call may only ever be stored ON while CALL_PHONE is granted.
         * The screen requests the permission first (Activity result API) and
         * then calls this with the user's INTENT (true), never the dialog's
         * answer: the grant is re-read HERE, from the package manager, so
         * there is one source of truth and no caller can store a true the
         * device cannot honour. A denied or missing grant leaves the
         * preference OFF and explains why via [SettingsEvent.DirectCallDenied]
         * - a denial must never look like a switch that does nothing. OFF is
         * always accepted.
         */
        fun setDirectCall(value: Boolean) =
            launchIo {
                if (value && !DirectCall.isPermitted(context)) {
                    settings.setDirectCall(false)
                    events.emit(SettingsEvent.DirectCallDenied)
                } else {
                    settings.setDirectCall(value)
                }
            }

        fun setLogoBackground(value: LogoBackground) = launchIo { settings.setLogoBackground(value) }

        fun setMessageTextSize(value: MessageTextSize) = launchIo { settings.setMessageTextSize(value) }

        fun setTimeFormat(value: TimeFormat) = launchIo { settings.setTimeFormat(value) }

        fun setInboxPillOrder(value: List<InboxPill>) = launchIo { settings.setInboxPillOrder(value) }

        fun setInboxHiddenPills(value: Set<InboxPill>) = launchIo { settings.setInboxHiddenPills(value) }

        fun setInboxUnreadToggle(value: Boolean) = launchIo { settings.setInboxUnreadToggle(value) }

        fun setFinancePillOrder(value: List<FinanceTab>) = launchIo { settings.setFinancePillOrder(value) }

        fun setFinanceHiddenPills(value: Set<FinanceTab>) = launchIo { settings.setFinanceHiddenPills(value) }

        fun setAlertsPillOrder(value: List<AlertFilter>) = launchIo { settings.setAlertsPillOrder(value) }

        fun setAlertsHiddenPills(value: Set<AlertFilter>) = launchIo { settings.setAlertsHiddenPills(value) }

        fun resetInboxPillOrder() = setInboxPillOrder(InboxPill.entries.toList())

        fun resetFinancePillOrder() = setFinancePillOrder(FinanceTab.entries.toList())

        fun resetAlertsPillOrder() = setAlertsPillOrder(AlertFilter.entries.toList())

        fun setSelectionActionOrder(value: List<MessageSelectionAction>) = launchIo { settings.setMessageSelectionActionOrder(value) }

        fun resetSelectionActionOrder() = setSelectionActionOrder(ConversationSelectionBarLayout.defaultOrder)

        fun setSwipeActionStart(value: SwipeAction) = launchIo { settings.setSwipeActionStart(value) }

        fun setSwipeActionEnd(value: SwipeAction) = launchIo { settings.setSwipeActionEnd(value) }

        fun setSwipeDeadZone(value: SwipeDeadZone) = launchIo { settings.setSwipeDeadZone(value) }

        fun setDefaultDestination(value: StartDestination) = launchIo { settings.setDefaultDestination(value) }

        /**
         * Enables/disables a whole section (tab). The last-enabled guard is
         * enforced HERE, against the freshly read state: disabling the only
         * remaining section is refused and explained via
         * [SettingsEvent.LastSectionKept] rather than left as a switch that
         * silently snaps back. Disabling is a view choice - ingestion and
         * extraction keep running for the hidden section.
         */
        fun setSectionEnabled(
            tab: StartDestination,
            value: Boolean,
        ) = launchIo {
            if (!value && !settings.enabledSections.first().canDisable(tab)) {
                events.emit(SettingsEvent.LastSectionKept)
                return@launchIo
            }
            when (tab) {
                StartDestination.INBOX -> {
                    settings.setInboxSectionEnabled(value)
                }

                StartDestination.FINANCE -> {
                    settings.setFinanceSectionEnabled(value)
                }

                StartDestination.ALERTS -> {
                    settings.setAlertsSectionEnabled(value)
                    // Alerts off must stop the WAKE-UPS, not just the
                    // notification: cancel every registered bill-due alarm.
                    // Re-enabling re-registers them from the reminders that
                    // kept being parsed while the section was hidden.
                    if (value) reminderAlarmScheduler.rescheduleAll() else reminderAlarmScheduler.cancelUpcoming()
                }
            }
        }

        fun setDefaultInboxFilter(value: Category?) = launchIo { settings.setDefaultInboxFilter(value) }

        fun setDefaultFinanceFilter(value: FinanceTab) = launchIo { settings.setDefaultFinanceFilter(value) }

        fun setFinanceCurrency(value: String?) = launchIo { settings.setFinanceCurrency(value) }

        fun setDeliveryReports(value: Boolean) = launchIo { uiPrefs.setDeliveryReports(value) }

        fun setStripAccents(value: Boolean) = launchIo { uiPrefs.setStripAccents(value) }

        fun setDelayedSendEnabled(value: Boolean) = launchIo { settings.setDelayedSendEnabled(value) }

        fun setMmsSendingEnabled(value: Boolean) = launchIo { settings.setMmsSendingEnabled(value) }

        fun setDelayedSendDelay(value: DelayedSendDelay) = launchIo { settings.setDelayedSendDelay(value) }

        /** Current pill order per screen, for the reorder dialogs. */
        val inboxPillOrder: StateFlow<List<InboxPill>> =
            settings.inboxPillOrder
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxPill.entries.toList())

        /** Order + hidden set together, for the Inbox pill rows and dialogs. */
        val inboxPills: StateFlow<InboxPillConfig> =
            combine(settings.inboxPillOrder, settings.inboxHiddenPills, ::InboxPillConfig)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), InboxPillConfig())

        val inboxUnreadToggle: StateFlow<Boolean> =
            settings.inboxUnreadToggle
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

        /**
         * Order + hidden set for the Finance and Alerts pills, resolved by
         * the same [PillConfig] the Inbox uses - the reorder and visibility
         * dialogs of all three screens read one shape.
         */
        val financePills: StateFlow<PillConfig<FinanceTab>> =
            combine(settings.financePillOrder, settings.financeHiddenPills) { order, hidden ->
                PillConfig(FinanceTab.entries.toList(), order, hidden)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PillConfig(FinanceTab.entries.toList()))

        val alertsPills: StateFlow<PillConfig<AlertFilter>> =
            combine(settings.alertsPillOrder, settings.alertsHiddenPills) { order, hidden ->
                PillConfig(AlertFilter.entries.toList(), order, hidden)
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), PillConfig(AlertFilter.entries.toList()))

        /**
         * The conversation selection-bar actions in the user's order (issue
         * #61), resolved by the same [PillConfig] as the pills - order only,
         * the hidden set is always empty, every action stays reachable.
         */
        val selectionActions: StateFlow<PillConfig<MessageSelectionAction>> =
            settings.messageSelectionActionOrder
                .map { order -> PillConfig(MessageSelectionAction.entries.toList(), order) }
                .stateIn(
                    viewModelScope,
                    SharingStarted.WhileSubscribed(5_000),
                    PillConfig(MessageSelectionAction.entries.toList()),
                )

        fun setOtpAutoCopy(value: Boolean) = launchIo { settings.setOtpAutoCopy(value) }

        fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) = launchIo { settings.setOtpAutoDeletePolicy(value) }

        fun setOtpDisplaySize(value: OtpDisplaySize) = launchIo { settings.setOtpDisplaySize(value) }

        fun setSignature(value: String) = launchIo { settings.setSignature(value) }

        /** Non-null while the directory picker is out for a frequency the user just requested. */
        private val pendingBackupFrequencyFlow = MutableStateFlow<BackupFrequency?>(null)
        val pendingBackupFrequency: StateFlow<BackupFrequency?> = pendingBackupFrequencyFlow

        /**
         * Frequency dialog selection: DAILY/WEEKLY only activate once a
         * backup directory is granted. With no directory yet, the setting is
         * NOT written - the screen launches the tree picker and the outcome
         * of [onBackupDirectoryPicked] decides.
         */
        fun requestBackupFrequency(value: BackupFrequency) {
            launchIo {
                val hasDirectory = uiPrefs.backupDirectoryUri.first() != null
                when (val outcome = BackupDirectoryGate.onFrequencySelected(value, hasDirectory)) {
                    is BackupDirectoryGate.FrequencyOutcome.Apply -> {
                        applyBackupFrequency(outcome.frequency)
                    }

                    is BackupDirectoryGate.FrequencyOutcome.NeedDirectory -> {
                        pendingBackupFrequencyFlow.value = outcome.pending
                    }
                }
            }
        }

        /**
         * Result of the SAF tree picker (the screen has already taken the
         * persistable permission for a non-null [treeUri]). A grant stores
         * the directory, clears any stale worker error, and activates the
         * pending frequency; a cancel leaves the frequency at OFF and tells
         * the user why.
         */
        fun onBackupDirectoryPicked(treeUri: String?) {
            val pending = pendingBackupFrequencyFlow.value
            pendingBackupFrequencyFlow.value = null
            launchIo {
                when (val outcome = BackupDirectoryGate.onDirectoryPicked(treeUri != null, pending)) {
                    is BackupDirectoryGate.PickOutcome.ActivatePending -> {
                        uiPrefs.setBackupDirectoryUri(treeUri)
                        uiPrefs.setBackupDirectoryError(false)
                        applyBackupFrequency(outcome.frequency)
                    }

                    BackupDirectoryGate.PickOutcome.LocationUpdated -> {
                        uiPrefs.setBackupDirectoryUri(treeUri)
                        uiPrefs.setBackupDirectoryError(false)
                    }

                    BackupDirectoryGate.PickOutcome.RevertedToOff -> {
                        events.emit(SettingsEvent.BackupDirectoryDeclined)
                    }

                    BackupDirectoryGate.PickOutcome.Dismissed -> {
                        Unit
                    }
                }
            }
        }

        private suspend fun applyBackupFrequency(value: BackupFrequency) {
            uiPrefs.setBackupFrequency(value)
            // The setting is only honored if it actually drives the
            // schedule: OFF cancels the periodic work, DAILY/WEEKLY enqueue it.
            BackupWorker.applyFrequency(context, value)
        }

        /**
         * Contact autocomplete for the block dialog's sender field, sharing
         * [ContactSuggestions] and compose's 200 ms debounce so both surfaces
         * behave identically. Blocking also accepts bare sender IDs
         * ("JIOPAY"), which simply match no contact - a pick is never
         * required. Without READ_CONTACTS the query fails soft to empty.
         */
        val senderSuggestions: StateFlow<List<ContactSuggestion>> =
            contactSuggestionFeed(senderQuery, contactSuggestions::search)
                .flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

        fun onSenderQueryChange(value: String) {
            senderQuery.value = value
        }

        /** Clears the list after a pick (or when the dialog closes). */
        fun clearSenderSuggestions() {
            senderQuery.value = ""
        }

        fun blockSender(sender: String) = launchIo { senderBlocker.block(sender) }

        fun unblockSender(sender: String) = launchIo { senderBlocker.unblock(sender) }

        /**
         * Mutes [sender] through [SenderMuter] - the same path the inbox and
         * conversation overflows use. A blocked sender is refused and the
         * refusal is said out loud ([SettingsEvent.MuteRefusedBlocked]): a
         * silently ignored Add press would look like a bug.
         */
        fun muteSender(sender: String) =
            launchIo {
                if (!senderMuter.mute(sender)) events.emit(SettingsEvent.MuteRefusedBlocked)
            }

        fun unmuteSender(sender: String) = launchIo { senderMuter.unmute(sender) }

        /**
         * Adds a validated keyword (the dialog runs
         * [app.clearsms.data.prefs.BlockedKeywords.validate] before calling
         * this - blank/1-char keywords and the 100-keyword cap are refused
         * there with an honest message).
         */
        fun addBlockedKeyword(keyword: String) =
            launchIo {
                settings.setBlockedKeywords(settings.blockedKeywords.first() + keyword.trim())
            }

        fun removeBlockedKeyword(keyword: String) =
            launchIo {
                settings.setBlockedKeywords(settings.blockedKeywords.first() - keyword)
            }

        fun backupTo(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    context.contentResolver.openOutputStream(uri)?.use { backupManager.exportTo(it) }
                    events.emit(SettingsEvent.BackupDone)
                } catch (e: Exception) {
                    // BackupManager logs its own progress; a failure to even
                    // open the chosen document (SAF) would otherwise leave
                    // only a toast behind.
                    Diag.e(TAG, "manual backup failed", e, flag("settings", false))
                    events.emit(SettingsEvent.BackupFailed)
                } finally {
                    busy.value = false
                }
            }
        }

        fun restoreFrom(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    // Import and reconcile finish together even if Settings
                    // closes mid-restore: a restore that committed must not
                    // skip the reconcile. The app-start reconcile covers
                    // process death.
                    val (result, moved) =
                        withContext(NonCancellable) {
                            val restored = context.contentResolver.openInputStream(uri)?.use { backupManager.importFrom(it) }
                            restored to (if (restored != null) archivingReconciler.reconcile() else 0)
                        }
                    if (result != null) {
                        // One snackbar: a second event would wait behind the first.
                        events.emit(SettingsEvent.RestoreDone(result, unarchived = moved))
                    } else {
                        events.emit(SettingsEvent.RestoreFailed())
                    }
                } catch (e: IllegalArgumentException) {
                    // Validation failures (bad file, newer format) carry a reason.
                    events.emit(SettingsEvent.RestoreFailed(e.message))
                } catch (e: Exception) {
                    Diag.e(TAG, "restore failed", e, flag("settings", false))
                    events.emit(SettingsEvent.RestoreFailed())
                } finally {
                    busy.value = false
                }
            }
        }

        /** Settings → Backup & restore → Back up settings. */
        fun backupSettingsTo(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    context.contentResolver.openOutputStream(uri)?.use { settingsBackupManager.exportTo(it) }
                    events.emit(SettingsEvent.SettingsBackupDone)
                } catch (e: Exception) {
                    Diag.e(TAG, "manual backup failed", e, flag("settings", true))
                    events.emit(SettingsEvent.SettingsBackupFailed)
                } finally {
                    busy.value = false
                }
            }
        }

        /**
         * Settings → Backup & restore → Restore settings. Applied values
         * take effect immediately: every settings Flow re-emits from the
         * DataStore write, so the theme flips live.
         */
        fun restoreSettingsFrom(uri: Uri) {
            launchIo {
                busy.value = true
                try {
                    // As for the message restore: import and reconcile together.
                    val (result, moved) =
                        withContext(NonCancellable) {
                            val restored = context.contentResolver.openInputStream(uri)?.use { settingsBackupManager.importFrom(it) }
                            restored to (if (restored != null) archivingReconciler.reconcile() else 0)
                        }
                    if (result != null) {
                        events.emit(SettingsEvent.SettingsRestoreDone(result, unarchived = moved))
                    } else {
                        events.emit(SettingsEvent.SettingsRestoreFailed)
                    }
                } catch (e: Exception) {
                    Diag.e(TAG, "restore failed", e, flag("settings", true))
                    events.emit(SettingsEvent.SettingsRestoreFailed)
                } finally {
                    busy.value = false
                }
            }
        }

        /**
         * Settings → Sort: enqueues the re-categorization worker (unique,
         * KEEP - a tap while one is running is a no-op). Progress flows back
         * through [sortWorkInfo]; this ViewModel never runs the work itself.
         */
        fun sortInboxAgain() {
            RecategorizeWorker.enqueue(workManager)
        }

        /** Cancels a running re-sort; committed pages stay consistent. */
        fun cancelSort() {
            RecategorizeWorker.cancel(workManager)
        }

        /**
         * Settings → OTP → Clear older OTPs: counts the matching messages
         * first. A non-empty match raises the confirmation dialog via
         * [pendingOtpClear]; an empty one reports straight to a snackbar.
         * Nothing is deleted (and nothing is persisted) until [confirmClearOtp].
         */
        fun requestClearOtp(range: ClearOtpRange) {
            launchIo {
                val cutoff = range.cutoffMs(System.currentTimeMillis())
                val count = messageRepository.countOtpOlderThan(cutoff)
                if (count == 0) {
                    events.emit(SettingsEvent.OtpClearEmpty)
                } else {
                    pendingOtpClearFlow.value = PendingOtpClear(range, cutoff, count)
                }
            }
        }

        /** Runs the confirmed one-shot OTP cleanup and reports how many were deleted. */
        fun confirmClearOtp() {
            val pending = pendingOtpClearFlow.value ?: return
            pendingOtpClearFlow.value = null
            launchIo {
                busy.value = true
                try {
                    val deleted = messageRepository.deleteOtpOlderThan(pending.cutoffMs)
                    events.emit(SettingsEvent.OtpCleared(deleted))
                } finally {
                    busy.value = false
                }
            }
        }

        fun dismissClearOtp() {
            pendingOtpClearFlow.value = null
        }

        private fun launchIo(block: suspend () -> Unit) {
            viewModelScope.launch(ioDispatcher) { block() }
        }

        private companion object {
            const val TAG = "Settings"
        }
    }
