package app.clearsms.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.prefs.HomeCurrency
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.repository.CashRepository
import app.clearsms.data.repository.FinanceRepository
import app.clearsms.di.IoDispatcher
import app.clearsms.domain.cash.CashBalanceMath
import app.clearsms.domain.cash.CashSummary
import app.clearsms.domain.model.AccountType
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.FinanceTab
import app.clearsms.ui.navigation.PillConfig
import app.clearsms.ui.navigation.activePill
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.YearMonth
import java.time.ZoneId
import javax.inject.Inject

/** One credit card with its derived display figures (see [CreditCardFigures]). */
data class CreditCardItem(
    val account: AccountEntity,
    val figures: CardFigures,
)

data class FinanceUiState(
    val monthNet: Double = 0.0,
    val monthDebits: Double = 0.0,
    val monthCredits: Double = 0.0,
    /** Counted transactions inside the current month (all / debit / credit). */
    val monthTxCount: Int = 0,
    val monthDebitCount: Int = 0,
    val monthCreditCount: Int = 0,
    /** Rows excluded from the totals (self-transfers, card-bill payments). */
    val monthExcludedCount: Int = 0,
    val monthExcludedTotal: Double = 0.0,
    /** ISO code every month figure is in (the month's dominant currency). */
    val monthCurrency: String = CurrencyCatalog.INR_CODE,
    /** Counted rows in other currencies - reported beside the total, never summed into it. */
    val monthOtherCurrencyCount: Int = 0,
    val bankAccounts: List<AccountEntity> = emptyList(),
    /** Accounts with no update for over a year - behind "Show older". */
    val staleBankAccounts: List<AccountEntity> = emptyList(),
    val creditCards: List<CreditCardItem> = emptyList(),
    /** Cards with no update for over a year - behind "Show older". */
    val staleCreditCards: List<CreditCardItem> = emptyList(),
    val cardsAboveSafeLimit: Int = 0,
    /** Bounded page of newest transactions - grows via "load more". */
    val latestTransactions: List<TransactionEntity> = emptyList(),
    /** All prepaid-recharge transactions, newest first (Recharges pill). */
    val rechargeTransactions: List<TransactionEntity> = emptyList(),
    /** True while more transactions exist beyond the current page. */
    val hasMoreTransactions: Boolean = false,
    /** True while the next requested page is still resolving. */
    val isLoadingMore: Boolean = false,
    /** Badge counts per pill: accounts / cards / transactions this month. */
    val pillCounts: Map<FinanceTab, Int> = emptyMap(),
    /**
     * Pill order and hidden set configured in Settings, resolved by the
     * mechanism shared with the Inbox and Alerts rows: [PillConfig.visible]
     * is what the row renders, [PillConfig.showsRow] false removes the row.
     */
    val pills: PillConfig<FinanceTab> = PillConfig(FinanceTab.entries.toList()),
    /** Mirrors Settings → Appearance → Show logos and contact photos. */
    val showRichAvatars: Boolean = true,
    /** True when Settings → Privacy → Show balance is OFF (masking active). */
    val balanceGated: Boolean = false,
    /** True when balances may render: setting ON, or unlocked this session. */
    val balancesRevealed: Boolean = true,
    /**
     * Which account group the "This month" figures count, after
     * [FinanceAccountSelection.effectiveScope]: ALL unless the user picked a
     * group that still holds an account. Only the month figures follow it;
     * the account, card and transaction lists always show everything.
     */
    val monthScope: FinanceAccountScope = FinanceAccountScope.ALL,
    /** Groups holding at least one account. Empty = no scope selector at all. */
    val usedGroups: List<FinanceAccountGroup> = emptyList(),
    /** Account nicknames, shown under the bank name on account rows. */
    val accountSelection: FinanceAccountSelection = FinanceAccountSelection(),
    /** Settings → Finance → Track cash. Off by default: Finance shows no cash at all. */
    val trackCash: Boolean = false,
    /** The cash wallet's figures; only meaningful while [trackCash] is on. */
    val cashSummary: CashSummary = CashSummary(0.0, 0.0, 0.0, 0),
    val cashCurrency: String = CurrencyCatalog.INR_CODE,
    val loaded: Boolean = false,
)

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class FinanceViewModel
    @Inject
    constructor(
        private val financeRepository: FinanceRepository,
        private val cashRepository: CashRepository,
        private val homeCurrency: HomeCurrency,
        private val settingsRepository: SettingsRepository,
        private val messageLookup: MessageLookup,
        private val balanceVisibility: BalanceVisibility,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        /**
         * Pill selection for this session. Opens on the user's chosen
         * default (Settings → Finance → Default Finance filter); a pill tap
         * overrides it for the current session only, so browsing the pills
         * never rewrites the deliberately chosen default.
         */
        private val tabOverride = MutableStateFlow<FinanceTab?>(null)

        /** The Settings-side pill customisation (order + hidden set), resolved for rendering. */
        private val pillConfig: Flow<PillConfig<FinanceTab>> =
            combine(settingsRepository.financePillOrder, settingsRepository.financeHiddenPills) { order, hidden ->
                PillConfig(FinanceTab.entries.toList(), order, hidden)
            }

        /**
         * The tab whose section the screen shows, constrained to the VISIBLE
         * pills by the shared [activePill] guard: a hidden pill can never
         * stay selected (a default filter pointing at a hidden tab, or hiding
         * the tab currently open). Unlike the Inbox and Alerts, Finance has
         * no unfiltered view - the pills are tabs over different sections -
         * so the fallback is the first visible tab, and null (no section,
         * month summary only) once every pill is hidden. The raw selection is
         * kept as chosen, so un-hiding the pill restores it.
         */
        val selectedTab: StateFlow<FinanceTab?> =
            combine(settingsRepository.defaultFinanceFilter, tabOverride, pillConfig) { default, override, config ->
                activePill(override ?: default, config.visible, fallback = config.visible.firstOrNull())
            }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FinanceTab.ACCOUNTS)

        /** Growing LIMIT for the latest-transactions page. */
        private val txLimit = MutableStateFlow(TransactionPaging.PAGE_SIZE)
        private val loadingMore = MutableStateFlow(false)

        /**
         * Whether the month-summary banner shows its inline breakdown.
         * Deliberately separate from [selectedTab]: expanding the banner is a
         * disclosure gesture, not a navigation, so it never disturbs the
         * persisted pill selection.
         */
        private val summaryExpandedFlow = MutableStateFlow(false)
        val summaryExpanded: StateFlow<Boolean> = summaryExpandedFlow

        /** Toggles the summary banner's inline breakdown open/closed. */
        fun toggleSummaryBreakdown() {
            summaryExpandedFlow.value = !summaryExpandedFlow.value
        }

        /**
         * "Show older" disclosure per section - deliberately NOT persisted:
         * dormant rows should re-collapse on the next session, the state
         * only survives recomposition and config changes within one.
         */
        private val showOlderAccountsFlow = MutableStateFlow(false)
        val showOlderAccounts: StateFlow<Boolean> = showOlderAccountsFlow

        private val showOlderCardsFlow = MutableStateFlow(false)
        val showOlderCards: StateFlow<Boolean> = showOlderCardsFlow

        fun toggleShowOlderAccounts() {
            showOlderAccountsFlow.value = !showOlderAccountsFlow.value
        }

        fun toggleShowOlderCards() {
            showOlderCardsFlow.value = !showOlderCardsFlow.value
        }

        private val baseUiState: Flow<FinanceUiState> =
            combine(
                txLimit
                    .flatMapLatest { limit ->
                        combine(
                            financeRepository.observeTransactions(),
                            financeRepository.observeAccounts(),
                            financeRepository.observeLatestTransactions(limit),
                            settingsRepository.financeAccountSelection,
                        ) { transactions, accounts, page, selection ->
                            buildState(transactions, accounts, page, selection)
                        }
                    }.onEach { state ->
                        // The stored scope points at a group no live account
                        // is in (its accounts were removed): the card already
                        // shows All accounts, and the selector is gone, so
                        // store ALL too. Otherwise grouping an account later
                        // would narrow the figures without the user choosing it.
                        val stored = state.accountSelection.scope
                        if (stored != FinanceAccountScope.ALL && state.monthScope == FinanceAccountScope.ALL) {
                            viewModelScope.launch(ioDispatcher) {
                                settingsRepository.updateFinanceAccountSelection {
                                    if (it.scope == stored) it.copy(scope = FinanceAccountScope.ALL) else it
                                }
                            }
                        }
                        // The requested page arrived (or the list is exhausted) - clear the pending flag.
                        val satisfied = state.latestTransactions.size >= txLimit.value || !state.hasMoreTransactions
                        if (satisfied) loadingMore.value = false
                    },
                loadingMore,
                settingsRepository.showRichAvatars,
                settingsRepository.showBalance,
                balanceVisibility.revealed,
            ) { state, pending, richAvatars, showBalance, revealed ->
                state.copy(
                    isLoadingMore =
                        pending &&
                            state.hasMoreTransactions &&
                            state.latestTransactions.size < txLimit.value,
                    showRichAvatars = richAvatars,
                    balanceGated = !showBalance,
                    balancesRevealed = showBalance || revealed,
                )
            }.flowOn(ioDispatcher)

        /**
         * The cash wallet, read only while Track cash is on: a user who never
         * turns it on never touches the cash table and gets no cash state.
         */
        private val cashState: Flow<CashWallet?> =
            settingsRepository.trackCash.flatMapLatest { enabled ->
                if (!enabled) {
                    flowOf(null)
                } else {
                    combine(cashRepository.observeEntries(), homeCurrency.observe()) { entries, home ->
                        val currency = CashBalanceMath.walletCurrency(entries, home)
                        CashWallet(currency, CashBalanceMath.summary(entries, currency, Instant.now(), ZoneId.systemDefault()))
                    }.flowOn(ioDispatcher)
                }
            }

        val uiState: StateFlow<FinanceUiState> =
            baseUiState
                .combine(cashState) { state, wallet ->
                    if (wallet == null) {
                        state.copy(trackCash = false)
                    } else {
                        state.copy(trackCash = true, cashCurrency = wallet.currency, cashSummary = wallet.summary)
                    }
                }.combine(pillConfig) { state, pills -> state.copy(pills = pills) }
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FinanceUiState())

        private fun buildState(
            transactions: List<TransactionEntity>,
            accounts: List<AccountEntity>,
            page: List<TransactionEntity>,
            selection: FinanceAccountSelection,
        ): FinanceUiState {
            val zone = ZoneId.systemDefault()
            val currentMonth = YearMonth.now(zone)
            // Account groups narrow the month figures only. With no group in
            // use (every existing user) monthScope is ALL and this is the
            // full transaction list, as before.
            val monthScope = selection.effectiveScope(accounts)
            val scopedTransactions =
                monthScope.group?.let { group ->
                    FinanceAccountFilter.transactionsIn(group, accounts, transactions, selection)
                } ?: transactions
            val monthTxs =
                scopedTransactions.filter {
                    YearMonth.from(Instant.ofEpochMilli(it.timestamp).atZone(zone)) == currentMonth
                }
            val cards =
                accounts
                    .filter { it.type == AccountType.CREDIT_CARD }
                    .map { account ->
                        CreditCardItem(
                            account = account,
                            figures =
                                CreditCardFigures.compute(
                                    availableLimit = account.availableLimit,
                                    lastKnownBalance = account.lastKnownBalance,
                                    totalLimit = account.creditLimit,
                                ),
                        )
                    }
            val total = transactions.size
            // Headline totals go through MonthSummary so self-transfers and
            // card-bill payments are not double counted (see its kdoc).
            val monthStart =
                currentMonth
                    .atDay(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            val nextMonthStart =
                currentMonth
                    .plusMonths(1)
                    .atDay(1)
                    .atStartOfDay(zone)
                    .toInstant()
                    .toEpochMilli()
            val pairingRows =
                transactions.filter {
                    it.timestamp >= monthStart - ReceiptEchoPairing.WINDOW_MS &&
                        it.timestamp < nextMonthStart + ReceiptEchoPairing.WINDOW_MS
                }
            val monthTotals = MonthSummary.compute(monthTxs, MonthSummary.cardIdentity(accounts), pairingRows)
            val nowMs = System.currentTimeMillis()
            val accountSplit =
                StaleAccounts.partition(
                    items = accounts.filter { it.type != AccountType.CREDIT_CARD },
                    nowMs = nowMs,
                ) { it.lastUpdated }
            val cardSplit = StaleAccounts.partition(items = cards, nowMs = nowMs) { it.account.lastUpdated }
            return FinanceUiState(
                monthNet = monthTotals.net,
                monthDebits = monthTotals.debits,
                monthCredits = monthTotals.credits,
                monthTxCount = monthTotals.txCount,
                monthDebitCount = monthTotals.debitCount,
                monthCreditCount = monthTotals.creditCount,
                monthExcludedCount = monthTotals.excludedCount,
                monthExcludedTotal = monthTotals.excludedTotal,
                monthCurrency = monthTotals.currency,
                monthOtherCurrencyCount = monthTotals.otherCurrencyCount,
                bankAccounts = accountSplit.active,
                staleBankAccounts = accountSplit.stale,
                creditCards = cardSplit.active,
                staleCreditCards = cardSplit.stale,
                cardsAboveSafeLimit = Utilization.countAboveSafeLimit(cards.map { it.figures.utilization }),
                latestTransactions = page,
                rechargeTransactions =
                    transactions
                        .filter(RechargeTransactions::isRecharge)
                        .sortedByDescending { it.timestamp },
                hasMoreTransactions = TransactionPaging.hasMore(shown = page.size, total = total),
                isLoadingMore = false,
                pillCounts = FinancePills.counts(accounts, transactions, currentMonth, zone),
                monthScope = monthScope,
                usedGroups = selection.usedGroups(accounts),
                accountSelection = selection,
                loaded = true,
            )
        }

        /** Appends the next page of transactions to the list. */
        fun loadMore() {
            loadingMore.value = true
            txLimit.value = TransactionPaging.nextLimit(txLimit.value)
        }

        /** Loads the full SMS body behind a transaction for the expanded row. */
        suspend fun smsBodyFor(rawSmsId: Long): String? =
            withContext(ioDispatcher) {
                messageLookup.byId(rawSmsId)?.body
            }

        /** Conversation target for the SMS behind [rawSmsId]; null when it was deleted. */
        suspend fun sourceMessageFor(rawSmsId: Long): MessageRef? =
            withContext(ioDispatcher) {
                SourceMessageResolver.resolve(messageLookup.byId(rawSmsId))
            }

        /** Conversation target for the message behind an account's most recent update. */
        suspend fun sourceMessageForAccount(account: AccountEntity): MessageRef? =
            withContext(ioDispatcher) {
                val latest = financeRepository.latestTransactionForAccount(account.accountNumber, account.bankName)
                SourceMessageResolver.resolve(latest?.let { messageLookup.byId(it.rawSmsId) })
            }

        /** Chooses which account group the month figures count. */
        fun setMonthScope(scope: FinanceAccountScope) {
            viewModelScope.launch(ioDispatcher) {
                settingsRepository.updateFinanceAccountSelection { it.copy(scope = scope) }
            }
        }

        fun setTab(tab: FinanceTab) {
            tabOverride.value = tab
        }

        /** Called only after a successful device-lock authentication. */
        fun revealBalances() = balanceVisibility.reveal()

        /** Re-masks immediately (eye tap while revealed); no auth needed to hide. */
        fun concealBalances() = balanceVisibility.conceal()
    }

private data class CashWallet(
    val currency: String,
    val summary: CashSummary,
)
