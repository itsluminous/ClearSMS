package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.ReminderEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.repository.FinanceRepository
import app.clearsms.domain.model.AccountType
import app.clearsms.domain.model.AppRelockDelay
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.DelayedSendDelay
import app.clearsms.domain.model.EnabledSections
import app.clearsms.domain.model.FinanceTab
import app.clearsms.domain.model.InboxPill
import app.clearsms.domain.model.LogoBackground
import app.clearsms.domain.model.MerchantCategory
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
import app.clearsms.domain.model.TransactionType
import app.clearsms.testing.EmptyCashRepository
import app.clearsms.ui.alerts.AlertFilter
import app.clearsms.ui.conversation.MessageSelectionAction
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.time.ZonedDateTime

/**
 * The finance summary banner's click behaviour: tapping toggles the inline
 * breakdown, and - because expansion is a disclosure, not a navigation - the
 * pill selection (and the stored default filter) is never disturbed.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FinanceSummaryBannerTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var settings: FakeSettingsRepository
    private lateinit var finance: FakeFinanceRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settings = FakeSettingsRepository()
        finance = FakeFinanceRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() =
        FinanceViewModel(
            financeRepository = finance,
            cashRepository = EmptyCashRepository(),
            homeCurrency = { flowOf("INR") },
            settingsRepository = settings,
            messageLookup = { null },
            balanceVisibility = BalanceVisibility(),
            ioDispatcher = dispatcher,
        )

    @Test
    fun `tapping the banner expands the breakdown and tapping again collapses it`() {
        val vm = viewModel()
        assertThat(vm.summaryExpanded.value).isFalse()

        vm.toggleSummaryBreakdown()
        assertThat(vm.summaryExpanded.value).isTrue()

        vm.toggleSummaryBreakdown()
        assertThat(vm.summaryExpanded.value).isFalse()
    }

    @Test
    fun `expanding the banner never changes the pill selection or the stored default`() =
        runTest(dispatcher) {
            settings.defaultFinanceFilterFlow.value = FinanceTab.CREDIT_CARDS
            val vm = viewModel()
            val tabs = mutableListOf<FinanceTab?>()
            val job = launch { vm.selectedTab.collect { tabs += it } }

            vm.toggleSummaryBreakdown()
            vm.toggleSummaryBreakdown()

            assertThat(vm.selectedTab.value).isEqualTo(FinanceTab.CREDIT_CARDS)
            // The stored default filter was never written to either.
            assertThat(settings.defaultFinanceFilterFlow.value).isEqualTo(FinanceTab.CREDIT_CARDS)
            // Beyond the stateIn default settling to the persisted value, the
            // toggles caused no further tab emissions.
            assertThat(tabs.distinct()).containsExactly(FinanceTab.ACCOUNTS, FinanceTab.CREDIT_CARDS).inOrder()
            job.cancel()
        }

    @Test
    fun `ui state carries the month breakdown the expanded banner shows`() =
        runTest(dispatcher) {
            val now = ZonedDateTime.now()
            val thisMonth = now.toInstant().toEpochMilli()
            val lastYear = now.minusMonths(13).toInstant().toEpochMilli()
            finance.transactions.value =
                listOf(
                    tx(1, 500.0, TransactionType.DEBIT, thisMonth),
                    tx(2, 300.0, TransactionType.DEBIT, thisMonth),
                    tx(3, 1_000.0, TransactionType.CREDIT, thisMonth),
                    tx(4, 9_999.0, TransactionType.DEBIT, lastYear),
                )
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }

            val state = vm.uiState.value
            assertThat(state.monthTxCount).isEqualTo(3)
            assertThat(state.monthDebitCount).isEqualTo(2)
            assertThat(state.monthCreditCount).isEqualTo(1)
            assertThat(state.monthDebits).isEqualTo(800.0)
            assertThat(state.monthCredits).isEqualTo(1_000.0)
            assertThat(state.monthNet).isEqualTo(200.0)
            job.cancel()
        }

    @Test
    fun `summary totals exclude self-transfers and card-bill payments but keep real activity`() =
        runTest(dispatcher) {
            val thisMonth = ZonedDateTime.now().toInstant().toEpochMilli()
            finance.accounts.value =
                listOf(
                    AccountEntity(
                        accountNumber = "5106",
                        bankName = "Axis Bank",
                        type = AccountType.CREDIT_CARD,
                        lastUpdated = thisMonth,
                    ),
                )
            finance.transactions.value =
                listOf(
                    // Real spend + income - counted:
                    tx(1, 500.0, TransactionType.DEBIT, thisMonth),
                    tx(2, 1_000.0, TransactionType.CREDIT, thisMonth),
                    // Bank-side card-bill transfer - excluded:
                    tx(3, 700.0, TransactionType.DEBIT, thisMonth, category = MerchantCategory.TRANSFER),
                    // Card-side "payment received" for the same rupees -
                    // excluded because it carries the card's full identity
                    // (last-4 AND bank), not the tail alone:
                    tx(4, 700.0, TransactionType.CREDIT, thisMonth, account = "5106", bank = "Axis Bank"),
                )
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }

            val state = vm.uiState.value
            assertThat(state.monthDebits).isEqualTo(500.0)
            assertThat(state.monthCredits).isEqualTo(1_000.0)
            assertThat(state.monthNet).isEqualTo(500.0)
            assertThat(state.monthTxCount).isEqualTo(2)
            assertThat(state.monthExcludedCount).isEqualTo(2)
            assertThat(state.monthExcludedTotal).isEqualTo(1_400.0)
            job.cancel()
        }

    @Test
    fun `personal scope filters before pagination and switching back restores all accounts`() =
        runTest(dispatcher) {
            val now = ZonedDateTime.now().toInstant().toEpochMilli()
            val personal = AccountEntity(id = 1, accountNumber = "1234", bankName = "Bank", type = AccountType.SAVINGS, lastUpdated = now)
            val office = AccountEntity(id = 2, accountNumber = "5678", bankName = "Bank", type = AccountType.SAVINGS, lastUpdated = now)
            finance.accounts.value = listOf(personal, office)
            finance.transactions.value =
                (1L..35L).map { id -> tx(id, 1000.0, TransactionType.DEBIT, now, account = "5678").copy(accountId = 2) } +
                (36L..70L).map { id -> tx(id, 10.0, TransactionType.CREDIT, now).copy(accountId = 1) }
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }
            val selection =
                FinanceAccountSelection(
                    scope = FinanceAccountScope.PERSONAL,
                    groups = mapOf(checkNotNull(FinanceAccountKey.from(personal)) to FinanceAccountGroup.PERSONAL),
                )
            vm.saveAccountSelection(selection)
            assertThat(vm.uiState.value.bankAccounts).containsExactly(personal)
            assertThat(vm.uiState.value.monthDebits).isEqualTo(0.0)
            assertThat(vm.uiState.value.monthCredits).isEqualTo(350.0)
            assertThat(vm.uiState.value.latestTransactions).hasSize(30)
            val visibleAccountIds =
                vm.uiState.value.latestTransactions
                    .map { it.accountId }
                    .toSet()
            assertThat(visibleAccountIds).containsExactly(1L)
            assertThat(vm.uiState.value.hasMoreTransactions).isTrue()
            vm.loadMore()
            assertThat(vm.uiState.value.latestTransactions).hasSize(35)
            assertThat(vm.uiState.value.hasMoreTransactions).isFalse()
            vm.saveAccountSelection(selection.copy(scope = FinanceAccountScope.ALL))
            assertThat(vm.uiState.value.bankAccounts).containsExactly(personal, office)
            assertThat(vm.uiState.value.monthDebits).isEqualTo(35000.0)
            assertThat(vm.uiState.value.latestTransactions).hasSize(30)
            job.cancel()
        }

    @Test
    fun `quick tabs retain groups custom selection and names while changing the summary`() =
        runTest(dispatcher) {
            val now = ZonedDateTime.now().toInstant().toEpochMilli()
            val accounts =
                listOf(
                    AccountEntity(id = 1, accountNumber = "1111", bankName = "Bank", type = AccountType.SAVINGS, lastUpdated = now),
                    AccountEntity(id = 2, accountNumber = "2222", bankName = "Bank", type = AccountType.SAVINGS, lastUpdated = now),
                    AccountEntity(id = 3, accountNumber = "3333", bankName = "Bank", type = AccountType.SAVINGS, lastUpdated = now),
                )
            finance.accounts.value = accounts
            finance.transactions.value =
                accounts.map { account ->
                    tx(account.id, account.id * 100.0, TransactionType.CREDIT, now, account = account.accountNumber)
                        .copy(accountId = account.id)
                }
            val selection =
                FinanceAccountSelection(
                    groups =
                        accounts.zip(FinanceAccountGroup.entries).associate { (account, group) ->
                            checkNotNull(FinanceAccountKey.from(account)) to group
                        },
                    customAccounts = setOf(checkNotNull(FinanceAccountKey.from(accounts.first()))),
                    labels = mapOf(FinanceAccountScope.PERSONAL to FinanceScopeLabel("Family", "Papa")),
                )
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }
            vm.saveAccountSelection(selection)
            val cases =
                listOf(
                    FinanceAccountScope.PERSONAL to 100.0,
                    FinanceAccountScope.BUSINESS to 200.0,
                    FinanceAccountScope.OTHER to 300.0,
                    FinanceAccountScope.ALL to 600.0,
                    FinanceAccountScope.CUSTOM to 100.0,
                )
            for ((scope, credits) in cases) {
                vm.selectAccountScope(scope)
                assertThat(vm.uiState.value.monthCredits).isEqualTo(credits)
                assertThat(vm.uiState.value.accountSelection).isEqualTo(selection.copy(scope = scope))
            }
            job.cancel()
        }

    private fun tx(
        id: Long,
        amount: Double,
        type: TransactionType,
        timestamp: Long,
        account: String = "1234",
        bank: String = "Bank",
        category: MerchantCategory = MerchantCategory.OTHER,
    ) = TransactionEntity(
        id = id,
        amount = amount,
        type = type,
        accountNumber = account,
        bankName = bank,
        timestamp = timestamp,
        category = category,
        rawSmsId = id,
    )
}

private class FakeFinanceRepository : FinanceRepository {
    val transactions = MutableStateFlow<List<TransactionEntity>>(emptyList())
    val accounts = MutableStateFlow<List<AccountEntity>>(emptyList())

    override fun observeTransactions(): Flow<List<TransactionEntity>> = transactions

    override fun observeLatestTransactions(limit: Int): Flow<List<TransactionEntity>> = transactions

    override fun observeTransactionsByAccount(
        accountNumber: String,
        bankName: String,
    ): Flow<List<TransactionEntity>> = transactions

    override fun observeTransactionsByAccount(
        accountNumber: String,
        bankName: String,
        limit: Int,
    ): Flow<List<TransactionEntity>> = transactions

    override suspend fun latestTransactionForAccount(
        accountNumber: String,
        bankName: String,
    ): TransactionEntity? = null

    override fun observeAccounts(): Flow<List<AccountEntity>> = accounts

    override fun observeReminders(): Flow<List<ReminderEntity>> = MutableStateFlow(emptyList())

    override fun observeUpcomingReminders(nowMs: Long): Flow<List<ReminderEntity>> = MutableStateFlow(emptyList())

    override fun observePastReminders(nowMs: Long): Flow<List<ReminderEntity>> = MutableStateFlow(emptyList())

    override suspend fun dismissReminder(
        reminderId: Long,
        dismissedAt: Long,
    ) = Unit

    override suspend fun restoreReminder(reminderId: Long) = Unit

    override suspend fun deleteReminderForever(reminderId: Long) = Unit

    override suspend fun clearOlderReminders(nowMs: Long): Int = 0

    override suspend fun addNote(
        transactionId: Long,
        note: String?,
    ) = Unit
}

private class FakeSettingsRepository : SettingsRepository {
    val defaultFinanceFilterFlow = MutableStateFlow(FinanceTab.ACCOUNTS)

    override val enabledSections = MutableStateFlow(EnabledSections())

    override suspend fun setInboxSectionEnabled(value: Boolean) = Unit

    override suspend fun setFinanceSectionEnabled(value: Boolean) = Unit

    override suspend fun setAlertsSectionEnabled(value: Boolean) = Unit

    override val blockedKeywords = MutableStateFlow(emptySet<String>())

    override suspend fun setBlockedKeywords(value: Set<String>) = Unit

    override val blockedSenders = MutableStateFlow(emptySet<String>())

    override suspend fun setBlockedSenders(value: Set<String>) = Unit

    override val mutedSenders = MutableStateFlow(emptySet<String>())

    override suspend fun setMutedSenders(value: Set<String>) = Unit

    override val lastSortedVersionCode = MutableStateFlow(0)

    override suspend fun setLastSortedVersionCode(value: Int) = Unit

    override val theme = MutableStateFlow(ThemeMode.SYSTEM)

    override suspend fun setTheme(value: ThemeMode) = Unit

    override val otpAutoCopy = MutableStateFlow(true)

    override suspend fun setOtpAutoCopy(value: Boolean) = Unit

    override val otpAutoDeletePolicy = MutableStateFlow(OtpAutoDeletePolicy.NEVER)

    override suspend fun setOtpAutoDeletePolicy(value: OtpAutoDeletePolicy) = Unit

    override val otpDisplaySize = MutableStateFlow(OtpDisplaySize.DEFAULT)

    override suspend fun setOtpDisplaySize(value: OtpDisplaySize) = Unit

    override val showTransactionDetails = MutableStateFlow(true)

    override suspend fun setShowTransactionDetails(value: Boolean) = Unit

    override val messageSortOrder = MutableStateFlow(MessageSortOrder.RECEIVED)

    override suspend fun setMessageSortOrder(value: MessageSortOrder) = Unit

    override val recycleBinEnabled = MutableStateFlow(false)

    override val mmsSendingEnabled = MutableStateFlow(true)

    override suspend fun setMmsSendingEnabled(value: Boolean) = Unit

    override val delayedSendEnabled = MutableStateFlow(false)

    override suspend fun setDelayedSendEnabled(value: Boolean) = Unit

    override val delayedSendDelay = MutableStateFlow(DelayedSendDelay.DEFAULT)

    override suspend fun setDelayedSendDelay(value: DelayedSendDelay) = Unit

    override suspend fun setRecycleBinEnabled(value: Boolean) = Unit

    override val archivedInboxRow = MutableStateFlow(true)

    override suspend fun setArchivedInboxRow(value: Boolean) = Unit

    override val showBalance = MutableStateFlow(true)

    override suspend fun setShowBalance(value: Boolean) = Unit

    override val signature = MutableStateFlow("")

    override suspend fun setSignature(value: String) = Unit

    override val onboardingComplete = MutableStateFlow(true)

    override suspend fun setOnboardingComplete(value: Boolean) = Unit

    override val scheduleSendTipShown = MutableStateFlow(false)

    override suspend fun setScheduleSendTipShown(value: Boolean) = Unit

    override val showRichAvatars = MutableStateFlow(true)

    override suspend fun setShowRichAvatars(value: Boolean) = Unit

    override val notificationActions = MutableStateFlow(emptySet<NotificationAction>())

    override suspend fun setNotificationActions(value: Set<NotificationAction>) = Unit

    override val swipeActionStart = MutableStateFlow(SwipeAction.ARCHIVE)

    override suspend fun setSwipeActionStart(value: SwipeAction) = Unit

    override val swipeActionEnd = MutableStateFlow(SwipeAction.DELETE)

    override val swipeDeadZone = MutableStateFlow(SwipeDeadZone.DEFAULT)

    override suspend fun setSwipeDeadZone(value: SwipeDeadZone) = Unit

    override suspend fun setSwipeActionEnd(value: SwipeAction) = Unit

    override val defaultDestination = MutableStateFlow(StartDestination.INBOX)

    override suspend fun setDefaultDestination(value: StartDestination) = Unit

    override val defaultInboxFilter = MutableStateFlow<Category?>(null)

    override suspend fun setDefaultInboxFilter(value: Category?) = Unit

    override val defaultFinanceFilter: Flow<FinanceTab> = defaultFinanceFilterFlow

    override suspend fun setDefaultFinanceFilter(value: FinanceTab) {
        defaultFinanceFilterFlow.value = value
    }

    override val financeCurrency: Flow<String?> = MutableStateFlow(null)

    override suspend fun setFinanceCurrency(value: String?) = Unit

    override val transactionNotifications = MutableStateFlow(true)

    override suspend fun setTransactionNotifications(value: Boolean) = Unit

    override val trackCash = MutableStateFlow(false)

    override suspend fun setTrackCash(value: Boolean) = Unit

    override val conversationShortcuts = MutableStateFlow(true)

    override suspend fun setConversationShortcuts(value: Boolean) = Unit

    override val directCall = MutableStateFlow(false)

    override suspend fun setDirectCall(value: Boolean) = Unit

    override val appLockEnabled = MutableStateFlow(false)

    override suspend fun setAppLockEnabled(value: Boolean) = Unit

    override val appRelockDelay = MutableStateFlow(AppRelockDelay.DEFAULT)

    override suspend fun setAppRelockDelay(value: AppRelockDelay) = Unit

    override val hideNotificationText = MutableStateFlow(false)

    override suspend fun setHideNotificationText(value: Boolean) = Unit

    override val logoBackground = MutableStateFlow(LogoBackground.WHITE)

    override suspend fun setLogoBackground(value: LogoBackground) = Unit

    override val messageTextSize = MutableStateFlow(MessageTextSize.DEFAULT)

    override suspend fun setMessageTextSize(value: MessageTextSize) = Unit

    override val timeFormat = MutableStateFlow(TimeFormat.SYSTEM)

    override suspend fun setTimeFormat(value: TimeFormat) = Unit

    override val inboxPillOrder = MutableStateFlow(InboxPill.entries.toList())

    override suspend fun setInboxPillOrder(value: List<InboxPill>) = Unit

    override val inboxHiddenPills = MutableStateFlow(emptySet<InboxPill>())

    override suspend fun setInboxHiddenPills(value: Set<InboxPill>) = Unit

    override val inboxUnreadToggle = MutableStateFlow(true)

    override suspend fun setInboxUnreadToggle(value: Boolean) = Unit

    override val financePillOrder = MutableStateFlow(FinanceTab.entries.toList())

    override suspend fun setFinancePillOrder(value: List<FinanceTab>) = Unit

    override val financeAccountSelection = MutableStateFlow(FinanceAccountSelection())

    override suspend fun setFinanceAccountSelection(value: FinanceAccountSelection) {
        financeAccountSelection.value = value
    }

    override val financeHiddenPills = MutableStateFlow(emptySet<FinanceTab>())

    override suspend fun setFinanceHiddenPills(value: Set<FinanceTab>) {
        financeHiddenPills.value = value
    }

    override val alertsPillOrder = MutableStateFlow(AlertFilter.entries.toList())

    override suspend fun setAlertsPillOrder(value: List<AlertFilter>) = Unit

    override val alertsHiddenPills = MutableStateFlow(emptySet<AlertFilter>())

    override suspend fun setAlertsHiddenPills(value: Set<AlertFilter>) {
        alertsHiddenPills.value = value
    }

    override val messageSelectionActionOrder = MutableStateFlow(MessageSelectionAction.entries.toList())

    override suspend fun setMessageSelectionActionOrder(value: List<MessageSelectionAction>) {
        messageSelectionActionOrder.value = value
    }

    override val handledOtpMessageId = MutableStateFlow(0L)

    override suspend fun setHandledOtpMessageId(value: Long) = Unit
}
