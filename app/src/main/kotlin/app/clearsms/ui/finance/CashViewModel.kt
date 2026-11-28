package app.clearsms.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.repository.CashRepository
import app.clearsms.data.repository.FinanceRepository
import app.clearsms.di.IoDispatcher
import app.clearsms.domain.cash.CashAmountParser
import app.clearsms.domain.cash.CashAtmSuggestion
import app.clearsms.domain.cash.CashAtmSuggestionFilter
import app.clearsms.domain.cash.CashBalanceMath
import app.clearsms.domain.cash.CashSummary
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MerchantCategory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import javax.inject.Inject

enum class CashFilter {
    ALL,
    OUT,
    IN,
}

data class CashDayGroup(
    val date: LocalDate,
    val entries: List<CashEntryEntity>,
    val total: Double,
)

data class CashUiState(
    val entries: List<CashEntryEntity> = emptyList(),
    val groups: List<CashDayGroup> = emptyList(),
    val summary: CashSummary = CashSummary(0.0, 0.0, 0.0, 0),
    val currency: String = CurrencyCatalog.INR_CODE,
    val filter: CashFilter = CashFilter.ALL,
    val atmSuggestions: List<CashAtmSuggestion> = emptyList(),
    val balanceGated: Boolean = false,
    val balancesRevealed: Boolean = true,
    val loaded: Boolean = false,
)

@HiltViewModel
class CashViewModel
    @Inject
    constructor(
        private val cashRepository: CashRepository,
        private val financeRepository: FinanceRepository,
        private val messageLookup: MessageLookup,
        private val settingsRepository: SettingsRepository,
        private val balanceVisibility: BalanceVisibility,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val filter = MutableStateFlow(CashFilter.ALL)
        private var deletedForUndo: CashEntryEntity? = null

        private val currency: Flow<String> = settingsRepository.financeCurrency.map { it ?: CurrencyCatalog.INR_CODE }

        private val atmSuggestions: Flow<List<CashAtmSuggestion>> =
            combine(
                financeRepository.observeTransactions(),
                cashRepository.observeEntries(),
                cashRepository.observeDismissedTransactionIds(),
            ) { transactions, entries, dismissed ->
                Triple(transactions, entries, dismissed)
            }.flatMapLatest { (transactions, entries, dismissed) ->
                flow {
                    val nowMs = System.currentTimeMillis()
                    val candidates =
                        transactions.filter {
                            it.type == app.clearsms.domain.model.TransactionType.DEBIT &&
                                it.timestamp >= nowMs - 60L * 24 * 60 * 60 * 1000 &&
                                it.timestamp <= nowMs
                        }
                    val bodies =
                        candidates
                            .associate { transaction ->
                                transaction.rawSmsId to messageLookup.byId(transaction.rawSmsId)?.body.orEmpty()
                            }
                    emit(
                        CashAtmSuggestionFilter.filter(
                            transactions = candidates,
                            bodies = bodies,
                            linkedMessageIds = entries.mapNotNull { it.sourceMessageId }.toSet(),
                            dismissedMessageIds = dismissed,
                            nowMs = nowMs,
                        ),
                    )
                }
            }.flowOn(ioDispatcher)

        private val coreState =
            combine(cashRepository.observeEntries(), currency, atmSuggestions) { entries, selectedCurrency, suggestions ->
                Triple(entries, selectedCurrency, suggestions)
            }

        val uiState: StateFlow<CashUiState> =
            combine(
                coreState,
                settingsRepository.showBalance,
                balanceVisibility.revealed,
                filter,
            ) { (entries, selectedCurrency, suggestions), showBalance, revealed, selectedFilter ->
                val visible = entries.filter { selectedFilter.matches(it.kind) }
                CashUiState(
                    entries = entries,
                    groups = groups(visible, selectedCurrency),
                    summary = CashBalanceMath.summary(entries, selectedCurrency, Instant.now(), ZoneId.systemDefault()),
                    currency = selectedCurrency,
                    filter = selectedFilter,
                    atmSuggestions = suggestions,
                    balanceGated = !showBalance,
                    balancesRevealed = showBalance || revealed,
                    loaded = true,
                )
            }.flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CashUiState())

        fun setFilter(value: CashFilter) {
            filter.value = value
        }

        /** Returns false without writing when the user entered zero, junk, or a negative amount. */
        fun save(
            entryId: Long?,
            amountText: String,
            kind: CashEntryKind,
            category: MerchantCategory,
            note: String?,
            timestamp: Long,
        ): Boolean {
            val amount = CashAmountParser.parse(amountText, uiState.value.currency) ?: return false
            val old = entryId?.let { id -> uiState.value.entries.firstOrNull { it.id == id } }
            viewModelScope.launch(ioDispatcher) {
                val entry =
                    CashEntryEntity(
                        id = old?.id ?: 0,
                        amount = amount,
                        kind = kind,
                        currency = uiState.value.currency,
                        category = category,
                        note = note?.trim()?.takeIf { it.isNotEmpty() },
                        timestamp = timestamp,
                        createdAt = old?.createdAt ?: System.currentTimeMillis(),
                        sourceMessageId = old?.sourceMessageId,
                    )
                if (old == null) cashRepository.insert(entry) else cashRepository.update(entry)
            }
            return true
        }

        fun delete(entry: CashEntryEntity) {
            deletedForUndo = entry
            viewModelScope.launch(ioDispatcher) { cashRepository.delete(entry) }
        }

        fun undoDelete() {
            val entry = deletedForUndo ?: return
            deletedForUndo = null
            viewModelScope.launch(ioDispatcher) { cashRepository.insert(entry) }
        }

        fun countCash(
            countText: String,
            note: String,
        ): Boolean {
            val state = uiState.value
            if (!state.loaded || !state.balancesRevealed) return false
            val counted = CashAmountParser.parseCount(countText, state.currency) ?: return false
            val kind = CashBalanceMath.adjustmentKind(state.summary.balance, counted) ?: return true
            val amount = CashBalanceMath.adjustmentAmount(state.summary.balance, counted)
            viewModelScope.launch(ioDispatcher) {
                cashRepository.insert(
                    CashEntryEntity(
                        amount = amount,
                        kind = kind,
                        currency = state.currency,
                        category = MerchantCategory.OTHER,
                        note = note,
                        timestamp = System.currentTimeMillis(),
                    ),
                )
            }
            return true
        }

        fun addAtmSuggestion(suggestion: CashAtmSuggestion) {
            viewModelScope.launch(ioDispatcher) {
                if (cashRepository.findBySourceMessageId(suggestion.transaction.rawSmsId) != null) return@launch
                cashRepository.insert(
                    CashEntryEntity(
                        amount = suggestion.transaction.amount,
                        kind = CashEntryKind.IN,
                        currency = suggestion.transaction.currency,
                        category = MerchantCategory.OTHER,
                        note = suggestion.transaction.merchantName,
                        timestamp = suggestion.transaction.timestamp,
                        sourceMessageId = suggestion.transaction.rawSmsId,
                    ),
                )
            }
        }

        fun dismissAtmSuggestion(suggestion: CashAtmSuggestion) {
            viewModelScope.launch(ioDispatcher) { cashRepository.dismissAtm(suggestion.transaction.rawSmsId) }
        }

        fun revealBalances() = balanceVisibility.reveal()

        fun concealBalances() = balanceVisibility.conceal()

        suspend fun defaultCurrency(): String = withContext(ioDispatcher) { currency.first() }

        private fun groups(
            entries: List<CashEntryEntity>,
            selectedCurrency: String,
        ): List<CashDayGroup> =
            entries
                .groupBy { Instant.ofEpochMilli(it.timestamp).atZone(ZoneId.systemDefault()).toLocalDate() }
                .entries
                .sortedByDescending { it.key }
                .map { (date, dayEntries) ->
                    CashDayGroup(
                        date = date,
                        entries = dayEntries.sortedWith(compareByDescending<CashEntryEntity> { it.timestamp }.thenByDescending { it.id }),
                        total = dayEntries.filter { it.currency == selectedCurrency }.sumOf(CashBalanceMath::signedAmount),
                    )
                }

        private fun CashFilter.matches(kind: CashEntryKind): Boolean =
            when (this) {
                CashFilter.ALL -> true
                CashFilter.OUT -> kind == CashEntryKind.OUT || kind == CashEntryKind.ADJUSTMENT_OUT
                CashFilter.IN -> kind == CashEntryKind.IN || kind == CashEntryKind.ADJUSTMENT_IN
            }
    }
