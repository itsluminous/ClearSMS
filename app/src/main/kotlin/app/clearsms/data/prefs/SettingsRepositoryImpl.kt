package app.clearsms.data.prefs

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import app.clearsms.domain.model.AppRelockDelay
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.CurrencyCatalog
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
import app.clearsms.ui.conversation.MessageSelectionAction
import app.clearsms.ui.finance.FinanceAccountSelection
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/** Default [SettingsRepository] over a Preferences [DataStore]. */
class SettingsRepositoryImpl(
    private val dataStore: DataStore<Preferences>,
) : SettingsRepository {
    override val theme: Flow<ThemeMode> =
        dataStore.data.map { it[KEY_THEME].toEnum(ThemeMode.SYSTEM) }

    override suspend fun setTheme(value: ThemeMode) {
        dataStore.edit { it[KEY_THEME] = value.name }
    }

    override val otpAutoCopy: Flow<Boolean> =
        dataStore.data.map { it[KEY_OTP_AUTO_COPY] ?: true }

    override suspend fun setOtpAutoCopy(value: Boolean) {
        dataStore.edit { it[KEY_OTP_AUTO_COPY] = value }
    }

    override val otpAutoDeletePolicy: Flow<OtpAutoDeletePolicy> =
        dataStore.data.map { it[KEY_OTP_AUTO_DELETE].toEnum(OtpAutoDeletePolicy.NEVER) }

    override suspend fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) {
        dataStore.edit { it[KEY_OTP_AUTO_DELETE] = value.name }
    }

    override val otpDisplaySize: Flow<OtpDisplaySize> =
        // fromStored migrates legacy values ("DEFAULT", lettered options) in
        // place; nothing is rewritten until the user picks a new option.
        dataStore.data.map { OtpDisplaySize.fromStored(it[KEY_OTP_DISPLAY_SIZE]) }

    override suspend fun setOtpDisplaySize(value: OtpDisplaySize) {
        dataStore.edit { it[KEY_OTP_DISPLAY_SIZE] = value.name }
    }

    override val showTransactionDetails: Flow<Boolean> =
        // Off by default. The fallback is synthesised at read time and never
        // written: the key lands on disk only through setShowTransactionDetails
        // (the Settings toggle) or a settings-backup restore, so an absent
        // key means "never chosen" and an explicit true from before the
        // default flipped keeps the card on.
        dataStore.data.map { it[KEY_SHOW_TRANSACTION_DETAILS] ?: false }

    override suspend fun setShowTransactionDetails(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_TRANSACTION_DETAILS] = value }
    }

    override val messageSortOrder: Flow<MessageSortOrder> =
        dataStore.data.map { it[KEY_MESSAGE_SORT_ORDER].toEnum(MessageSortOrder.RECEIVED) }

    override suspend fun setMessageSortOrder(value: MessageSortOrder) {
        dataStore.edit { it[KEY_MESSAGE_SORT_ORDER] = value.name }
    }

    override val recycleBinEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_RECYCLE_BIN_ENABLED] ?: true }

    override suspend fun setRecycleBinEnabled(value: Boolean) {
        dataStore.edit { it[KEY_RECYCLE_BIN_ENABLED] = value }
    }

    override val archivedInboxRow: Flow<Boolean> =
        dataStore.data.map { it[KEY_ARCHIVED_INBOX_ROW] ?: true }

    override suspend fun setArchivedInboxRow(value: Boolean) {
        dataStore.edit { it[KEY_ARCHIVED_INBOX_ROW] = value }
    }

    override val showBalance: Flow<Boolean> =
        dataStore.data.map { it[KEY_SHOW_BALANCE] ?: false }

    override suspend fun setShowBalance(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_BALANCE] = value }
    }

    override val delayedSendEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_DELAYED_SEND_ENABLED] ?: false }

    override suspend fun setDelayedSendEnabled(value: Boolean) {
        dataStore.edit { it[KEY_DELAYED_SEND_ENABLED] = value }
    }

    override val delayedSendDelay: Flow<DelayedSendDelay> =
        dataStore.data.map { it[KEY_DELAYED_SEND_DELAY].toEnum(DelayedSendDelay.DEFAULT) }

    override val mmsSendingEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_MMS_SENDING_ENABLED] ?: true }

    override suspend fun setMmsSendingEnabled(value: Boolean) {
        dataStore.edit { it[KEY_MMS_SENDING_ENABLED] = value }
    }

    override suspend fun setDelayedSendDelay(value: DelayedSendDelay) {
        dataStore.edit { it[KEY_DELAYED_SEND_DELAY] = value.name }
    }

    override val signature: Flow<String> =
        dataStore.data.map { it[KEY_SIGNATURE].orEmpty() }

    override suspend fun setSignature(value: String) {
        dataStore.edit { it[KEY_SIGNATURE] = value }
    }

    override val onboardingComplete: Flow<Boolean> =
        dataStore.data.map { it[KEY_ONBOARDING_COMPLETE] ?: false }

    override suspend fun setOnboardingComplete(value: Boolean) {
        dataStore.edit { it[KEY_ONBOARDING_COMPLETE] = value }
    }

    override val showRichAvatars: Flow<Boolean> =
        dataStore.data.map { it[KEY_SHOW_RICH_AVATARS] ?: true }

    override suspend fun setShowRichAvatars(value: Boolean) {
        dataStore.edit { it[KEY_SHOW_RICH_AVATARS] = value }
    }

    override val notificationActions: Flow<Set<NotificationAction>> =
        dataStore.data.map { prefs ->
            prefs[KEY_NOTIFICATION_ACTIONS]?.let { stored ->
                stored
                    .mapNotNull { name ->
                        NotificationAction.entries.firstOrNull { it.name == name }
                    }.toSet()
            } ?: DEFAULT_NOTIFICATION_ACTIONS
        }

    override suspend fun setNotificationActions(value: Set<NotificationAction>) {
        dataStore.edit { prefs ->
            prefs[KEY_NOTIFICATION_ACTIONS] = value.map { it.name }.toSet()
        }
    }

    override val swipeActionStart: Flow<SwipeAction> =
        dataStore.data.map { it[KEY_SWIPE_ACTION_START].toEnum(SwipeAction.ARCHIVE) }

    override suspend fun setSwipeActionStart(value: SwipeAction) {
        dataStore.edit { it[KEY_SWIPE_ACTION_START] = value.name }
    }

    override val swipeActionEnd: Flow<SwipeAction> =
        dataStore.data.map { it[KEY_SWIPE_ACTION_END].toEnum(SwipeAction.DELETE) }

    override suspend fun setSwipeActionEnd(value: SwipeAction) {
        dataStore.edit { it[KEY_SWIPE_ACTION_END] = value.name }
    }

    override val swipeDeadZone: Flow<SwipeDeadZone> =
        // decode is lenient: anything malformed falls back to the default
        // (off), matching how other readers treat unknown stored values.
        dataStore.data.map { SwipeDeadZone.decode(it[KEY_SWIPE_DEAD_ZONE]) }

    override suspend fun setSwipeDeadZone(value: SwipeDeadZone) {
        dataStore.edit { it[KEY_SWIPE_DEAD_ZONE] = value.encode() }
    }

    override val defaultDestination: Flow<StartDestination> =
        dataStore.data.map { it[KEY_DEFAULT_DESTINATION].toEnum(StartDestination.INBOX) }

    override suspend fun setDefaultDestination(value: StartDestination) {
        dataStore.edit { it[KEY_DEFAULT_DESTINATION] = value.name }
    }

    override val enabledSections: Flow<EnabledSections> =
        dataStore.data.map {
            EnabledSections.from(
                inbox = it[KEY_INBOX_SECTION_ENABLED] ?: true,
                finance = it[KEY_FINANCE_SECTION_ENABLED] ?: true,
                alerts = it[KEY_ALERTS_SECTION_ENABLED] ?: true,
            )
        }

    override suspend fun setInboxSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_INBOX_SECTION_ENABLED] = value }
    }

    override suspend fun setFinanceSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_FINANCE_SECTION_ENABLED] = value }
    }

    override suspend fun setAlertsSectionEnabled(value: Boolean) {
        dataStore.edit { it[KEY_ALERTS_SECTION_ENABLED] = value }
    }

    override val defaultInboxFilter: Flow<Category?> =
        dataStore.data.map { prefs ->
            when (val stored = prefs[KEY_DEFAULT_INBOX_FILTER]) {
                // Absent key = the user never chose a default. The old
                // "Important" default was synthesized right here at read time
                // and never written to disk, so an absent key is reliably
                // distinguishable from an explicit Settings choice: existing
                // installs that merely inherited "Important" are fixed by
                // this line alone, with no stored-data migration, while a
                // stored "IMPORTANT" (only ever written by a deliberate
                // Settings tap or a backup restore of one) is preserved.
                null -> null

                FILTER_ALL -> null

                // Unknown value: intent is unrecoverable, fall back to the
                // default (All), matching the lenient-decode convention.
                else -> Category.entries.firstOrNull { it.name == stored }
            }
        }

    override suspend fun setDefaultInboxFilter(value: Category?) {
        dataStore.edit { it[KEY_DEFAULT_INBOX_FILTER] = value?.name ?: FILTER_ALL }
    }

    override val defaultFinanceFilter: Flow<FinanceTab> =
        dataStore.data.map { it[KEY_DEFAULT_FINANCE_FILTER].toEnum(FinanceTab.ACCOUNTS) }

    override suspend fun setDefaultFinanceFilter(value: FinanceTab) {
        dataStore.edit { it[KEY_DEFAULT_FINANCE_FILTER] = value.name }
    }

    override val financeCurrency: Flow<String?> =
        dataStore.data.map { prefs ->
            // Stored as the ISO code, or AUTO_CURRENCY for automatic detection.
            // Only codes the catalog knows are honoured; anything else (a
            // hand-edited backup) heals to automatic rather than forcing a
            // currency the formatter cannot describe.
            prefs[KEY_FINANCE_CURRENCY]
                ?.takeIf { it != AUTO_CURRENCY && CurrencyCatalog.isKnown(it) }
                ?.uppercase()
        }

    override suspend fun setFinanceCurrency(value: String?) {
        dataStore.edit { it[KEY_FINANCE_CURRENCY] = value?.uppercase() ?: AUTO_CURRENCY }
    }

    override val transactionNotifications: Flow<Boolean> =
        dataStore.data.map { it[KEY_TRANSACTION_NOTIFICATIONS] ?: true }

    override suspend fun setTransactionNotifications(value: Boolean) {
        dataStore.edit { it[KEY_TRANSACTION_NOTIFICATIONS] = value }
    }

    override val conversationShortcuts: Flow<Boolean> =
        dataStore.data.map { it[KEY_CONVERSATION_SHORTCUTS] ?: true }

    override suspend fun setConversationShortcuts(value: Boolean) {
        dataStore.edit { it[KEY_CONVERSATION_SHORTCUTS] = value }
    }

    override val trackCash: Flow<Boolean> =
        dataStore.data.map { it[KEY_TRACK_CASH] ?: false }

    override suspend fun setTrackCash(value: Boolean) {
        dataStore.edit { it[KEY_TRACK_CASH] = value }
    }

    override val directCall: Flow<Boolean> =
        dataStore.data.map { it[KEY_DIRECT_CALL] ?: false }

    override suspend fun setDirectCall(value: Boolean) {
        dataStore.edit { it[KEY_DIRECT_CALL] = value }
    }

    override val appLockEnabled: Flow<Boolean> =
        dataStore.data.map { it[KEY_APP_LOCK] ?: false }

    override suspend fun setAppLockEnabled(value: Boolean) {
        dataStore.edit { it[KEY_APP_LOCK] = value }
    }

    override val appRelockDelay: Flow<AppRelockDelay> =
        dataStore.data.map { it[KEY_APP_RELOCK_DELAY].toEnum(AppRelockDelay.DEFAULT) }

    override suspend fun setAppRelockDelay(value: AppRelockDelay) {
        dataStore.edit { it[KEY_APP_RELOCK_DELAY] = value.name }
    }

    override val hideNotificationText: Flow<Boolean> =
        dataStore.data.map { it[KEY_HIDE_NOTIFICATION_TEXT] ?: false }

    override suspend fun setHideNotificationText(value: Boolean) {
        dataStore.edit { it[KEY_HIDE_NOTIFICATION_TEXT] = value }
    }

    override val logoBackground: Flow<LogoBackground> =
        dataStore.data.map { it[KEY_LOGO_BACKGROUND].toEnum(LogoBackground.NONE) }

    override suspend fun setLogoBackground(value: LogoBackground) {
        dataStore.edit { it[KEY_LOGO_BACKGROUND] = value.name }
    }

    override val messageTextSize: Flow<MessageTextSize> =
        dataStore.data.map { it[KEY_MESSAGE_TEXT_SIZE].toEnum(MessageTextSize.DEFAULT) }

    override suspend fun setMessageTextSize(value: MessageTextSize) {
        dataStore.edit { it[KEY_MESSAGE_TEXT_SIZE] = value.name }
    }

    override val timeFormat: Flow<TimeFormat> =
        dataStore.data.map { it[KEY_TIME_FORMAT].toEnum(TimeFormat.SYSTEM) }

    override suspend fun setTimeFormat(value: TimeFormat) {
        dataStore.edit { it[KEY_TIME_FORMAT] = value.name }
    }

    override val scheduleSendTipShown: Flow<Boolean> =
        dataStore.data.map { it[KEY_SCHEDULE_SEND_TIP_SHOWN] ?: false }

    override suspend fun setScheduleSendTipShown(value: Boolean) {
        dataStore.edit { it[KEY_SCHEDULE_SEND_TIP_SHOWN] = value }
    }

    override val handledOtpMessageId: Flow<Long> =
        dataStore.data.map { it[KEY_HANDLED_OTP_MESSAGE_ID] ?: 0L }

    override suspend fun setHandledOtpMessageId(value: Long) {
        dataStore.edit { it[KEY_HANDLED_OTP_MESSAGE_ID] = value }
    }

    override val inboxPillOrder: Flow<List<InboxPill>> =
        dataStore.data.map { it[KEY_INBOX_PILL_ORDER].toEnumOrder() }

    override suspend fun setInboxPillOrder(value: List<InboxPill>) {
        dataStore.edit { it[KEY_INBOX_PILL_ORDER] = value.toStoredOrder() }
    }

    override val inboxHiddenPills: Flow<Set<InboxPill>> =
        dataStore.data.map { it[KEY_INBOX_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setInboxHiddenPills(value: Set<InboxPill>) {
        dataStore.edit { it[KEY_INBOX_HIDDEN_PILLS] = value.toStoredNames() }
    }

    override val inboxUnreadToggle: Flow<Boolean> =
        dataStore.data.map { it[KEY_INBOX_UNREAD_TOGGLE] ?: true }

    override suspend fun setInboxUnreadToggle(value: Boolean) {
        dataStore.edit { it[KEY_INBOX_UNREAD_TOGGLE] = value }
    }

    override val financePillOrder: Flow<List<FinanceTab>> =
        dataStore.data.map { it[KEY_FINANCE_PILL_ORDER].toEnumOrder() }

    override suspend fun setFinancePillOrder(value: List<FinanceTab>) {
        dataStore.edit { it[KEY_FINANCE_PILL_ORDER] = value.toStoredOrder() }
    }

    override val financeHiddenPills: Flow<Set<FinanceTab>> =
        dataStore.data.map { it[KEY_FINANCE_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setFinanceHiddenPills(value: Set<FinanceTab>) {
        dataStore.edit { it[KEY_FINANCE_HIDDEN_PILLS] = value.toStoredNames() }
    }

    override val financeAccountSelection: Flow<FinanceAccountSelection> =
        dataStore.data
            // Any DataStore write re-emits every key; re-decode and rebuild
            // Finance only when this value actually changed.
            .map { it[KEY_FINANCE_ACCOUNT_SELECTION] }
            .distinctUntilChanged()
            .map { FinanceAccountSelectionCodec.decode(it) }

    override suspend fun setFinanceAccountSelection(value: FinanceAccountSelection) {
        dataStore.edit { it[KEY_FINANCE_ACCOUNT_SELECTION] = FinanceAccountSelectionCodec.encode(value) }
    }

    override suspend fun updateFinanceAccountSelection(transform: (FinanceAccountSelection) -> FinanceAccountSelection) {
        dataStore.edit { prefs ->
            val current = FinanceAccountSelectionCodec.decode(prefs[KEY_FINANCE_ACCOUNT_SELECTION])
            prefs[KEY_FINANCE_ACCOUNT_SELECTION] = FinanceAccountSelectionCodec.encode(transform(current))
        }
    }

    override val blockedKeywords: Flow<Set<String>> =
        dataStore.data.map { it[KEY_BLOCKED_KEYWORDS] ?: emptySet() }

    override suspend fun setBlockedKeywords(value: Set<String>) {
        dataStore.edit { it[KEY_BLOCKED_KEYWORDS] = value }
    }

    override val blockedSenders: Flow<Set<String>> =
        dataStore.data.map { it[KEY_BLOCKED_SENDERS] ?: emptySet() }

    override suspend fun setBlockedSenders(value: Set<String>) {
        dataStore.edit { it[KEY_BLOCKED_SENDERS] = value }
    }

    override val mutedSenders: Flow<Set<String>> =
        dataStore.data.map { it[KEY_MUTED_SENDERS] ?: emptySet() }

    override suspend fun setMutedSenders(value: Set<String>) {
        dataStore.edit { it[KEY_MUTED_SENDERS] = value }
    }

    override val alertsPillOrder: Flow<List<AlertFilter>> =
        dataStore.data.map { it[KEY_ALERTS_PILL_ORDER].toEnumOrder() }

    override suspend fun setAlertsPillOrder(value: List<AlertFilter>) {
        dataStore.edit { it[KEY_ALERTS_PILL_ORDER] = value.toStoredOrder() }
    }

    override val alertsHiddenPills: Flow<Set<AlertFilter>> =
        dataStore.data.map { it[KEY_ALERTS_HIDDEN_PILLS].toHiddenPills() }

    override suspend fun setAlertsHiddenPills(value: Set<AlertFilter>) {
        dataStore.edit { it[KEY_ALERTS_HIDDEN_PILLS] = value.toStoredNames() }
    }

    override val messageSelectionActionOrder: Flow<List<MessageSelectionAction>> =
        dataStore.data.map { it[KEY_MESSAGE_SELECTION_ACTION_ORDER].toEnumOrder() }

    override suspend fun setMessageSelectionActionOrder(value: List<MessageSelectionAction>) {
        dataStore.edit { it[KEY_MESSAGE_SELECTION_ACTION_ORDER] = value.toStoredOrder() }
    }

    override val lastSortedVersionCode: Flow<Int> =
        dataStore.data.map { it[KEY_LAST_SORTED_VERSION_CODE] ?: 0 }

    override suspend fun setLastSortedVersionCode(value: Int) {
        dataStore.edit { it[KEY_LAST_SORTED_VERSION_CODE] = value }
    }

    private inline fun <reified T : Enum<T>> String?.toEnum(default: T): T =
        this?.let { name ->
            enumValues<T>().firstOrNull { it.name == name }
        } ?: default

    /**
     * Decodes a delimited list of enum names into a complete pill order:
     * unknown names are dropped, duplicates collapse to the first mention,
     * and every enum entry missing from the stored value is appended in
     * declaration order - a future pill can therefore never be hidden by a
     * stale stored order. Null (nothing stored) yields declaration order.
     */
    private inline fun <reified T : Enum<T>> String?.toEnumOrder(): List<T> {
        val stored =
            this
                ?.split(ORDER_DELIMITER)
                ?.mapNotNull { name -> enumValues<T>().firstOrNull { it.name == name } }
                ?.distinct()
                .orEmpty()
        return stored + enumValues<T>().filter { it !in stored }
    }

    private fun List<Enum<*>>.toStoredOrder(): String = joinToString(ORDER_DELIMITER) { it.name }

    /**
     * Decodes a stored set of enum names into the HIDDEN pills of a screen -
     * the one reader the Inbox, Finance and Alerts hidden sets share.
     * Lenient like the pill order: a name no current pill carries (removed
     * in a later version, or corrupt) is simply dropped, never a crash.
     * Null (nothing stored) means nothing hidden.
     */
    private inline fun <reified T : Enum<T>> Set<String>?.toHiddenPills(): Set<T> =
        orEmpty()
            .mapNotNull { name -> enumValues<T>().firstOrNull { it.name == name } }
            .toSet()

    private fun Set<Enum<*>>.toStoredNames(): Set<String> = map { it.name }.toSet()

    private companion object {
        val KEY_THEME = stringPreferencesKey("theme")
        val KEY_OTP_AUTO_COPY = booleanPreferencesKey("otp_auto_copy")
        val KEY_OTP_AUTO_DELETE = stringPreferencesKey("otp_auto_delete_policy")
        val KEY_OTP_DISPLAY_SIZE = stringPreferencesKey("otp_display_size")
        val KEY_SHOW_TRANSACTION_DETAILS = booleanPreferencesKey("show_transaction_details")
        val KEY_MESSAGE_SORT_ORDER = stringPreferencesKey("message_sort_order")
        val KEY_RECYCLE_BIN_ENABLED = booleanPreferencesKey("recycle_bin_enabled")
        val KEY_ARCHIVED_INBOX_ROW = booleanPreferencesKey("archived_inbox_row")
        val KEY_DELAYED_SEND_ENABLED = booleanPreferencesKey("delayed_send_enabled")
        val KEY_DELAYED_SEND_DELAY = stringPreferencesKey("delayed_send_delay")
        val KEY_MMS_SENDING_ENABLED = booleanPreferencesKey("mms_sending_enabled")
        val KEY_SHOW_BALANCE = booleanPreferencesKey("show_balance")
        val KEY_SIGNATURE = stringPreferencesKey("signature")
        val KEY_ONBOARDING_COMPLETE = booleanPreferencesKey("onboarding_complete")
        val KEY_SHOW_RICH_AVATARS = booleanPreferencesKey("show_rich_avatars")
        val KEY_NOTIFICATION_ACTIONS = stringSetPreferencesKey("notification_actions")
        val KEY_SWIPE_ACTION_START = stringPreferencesKey("swipe_action_start")
        val KEY_SWIPE_ACTION_END = stringPreferencesKey("swipe_action_end")
        val KEY_SWIPE_DEAD_ZONE = stringPreferencesKey("swipe_dead_zone")
        val KEY_DEFAULT_DESTINATION = stringPreferencesKey("default_destination")
        val KEY_INBOX_SECTION_ENABLED = booleanPreferencesKey("inbox_section_enabled")
        val KEY_FINANCE_SECTION_ENABLED = booleanPreferencesKey("finance_section_enabled")
        val KEY_ALERTS_SECTION_ENABLED = booleanPreferencesKey("alerts_section_enabled")
        val KEY_DEFAULT_INBOX_FILTER = stringPreferencesKey("default_inbox_filter")
        val KEY_DEFAULT_FINANCE_FILTER = stringPreferencesKey("default_finance_filter")
        val KEY_FINANCE_CURRENCY = stringPreferencesKey("finance_currency")

        /** Stored value of [KEY_FINANCE_CURRENCY] meaning "detect automatically". */
        const val AUTO_CURRENCY = "AUTO"
        val KEY_TRANSACTION_NOTIFICATIONS = booleanPreferencesKey("transaction_notifications")
        val KEY_CONVERSATION_SHORTCUTS = booleanPreferencesKey("conversation_shortcuts")
        val KEY_TRACK_CASH = booleanPreferencesKey("track_cash")
        val KEY_DIRECT_CALL = booleanPreferencesKey("direct_call")
        val KEY_APP_LOCK = booleanPreferencesKey("app_lock")
        val KEY_APP_RELOCK_DELAY = stringPreferencesKey("app_relock_delay")
        val KEY_HIDE_NOTIFICATION_TEXT = booleanPreferencesKey("hide_notification_text")
        val KEY_LOGO_BACKGROUND = stringPreferencesKey("logo_background")
        val KEY_MESSAGE_TEXT_SIZE = stringPreferencesKey("message_text_size")
        val KEY_TIME_FORMAT = stringPreferencesKey("time_format")
        val KEY_HANDLED_OTP_MESSAGE_ID = longPreferencesKey("handled_otp_message_id")
        val KEY_SCHEDULE_SEND_TIP_SHOWN = booleanPreferencesKey("schedule_send_tip_shown")
        val KEY_INBOX_PILL_ORDER = stringPreferencesKey("inbox_pill_order")
        val KEY_INBOX_HIDDEN_PILLS = stringSetPreferencesKey("inbox_hidden_pills")
        val KEY_INBOX_UNREAD_TOGGLE = booleanPreferencesKey("inbox_unread_toggle")
        val KEY_FINANCE_PILL_ORDER = stringPreferencesKey("finance_pill_order")
        val KEY_FINANCE_HIDDEN_PILLS = stringSetPreferencesKey("finance_hidden_pills")
        val KEY_FINANCE_ACCOUNT_SELECTION = stringPreferencesKey("finance_account_selection")
        val KEY_ALERTS_PILL_ORDER = stringPreferencesKey("alerts_pill_order")
        val KEY_ALERTS_HIDDEN_PILLS = stringSetPreferencesKey("alerts_hidden_pills")
        val KEY_MESSAGE_SELECTION_ACTION_ORDER = stringPreferencesKey("message_selection_action_order")
        val KEY_BLOCKED_KEYWORDS = stringSetPreferencesKey("blocked_keywords")
        val KEY_BLOCKED_SENDERS = stringSetPreferencesKey("blocked_senders")
        val KEY_MUTED_SENDERS = stringSetPreferencesKey("muted_senders")
        val KEY_LAST_SORTED_VERSION_CODE = intPreferencesKey("last_sorted_version_code")

        /** Separator for the stored pill-order enum name lists. */
        const val ORDER_DELIMITER = ","

        /** Sentinel stored when the default inbox filter is All (null). */
        const val FILTER_ALL = "ALL"

        /**
         * Default trio: Mark read + Reply + Delete - exactly fills the
         * platform's 3-action cap with the three most common triage moves
         * (acknowledge, respond, discard). Share exists as an option but is
         * OFF by default: forwarding message text is a deliberate opt-in.
         */
        val DEFAULT_NOTIFICATION_ACTIONS =
            setOf(NotificationAction.MARK_READ, NotificationAction.REPLY, NotificationAction.DELETE)
    }
}
