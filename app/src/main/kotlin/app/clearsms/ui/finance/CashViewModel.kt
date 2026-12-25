package app.clearsms.ui.finance

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.data.prefs.HomeCurrency
import app.clearsms.data.prefs.SettingsRepository
import app.clearsms.data.repository.CashRepository
import app.clearsms.di.IoDispatcher
import app.clearsms.domain.cash.CashAmountInput
import app.clearsms.domain.cash.CashBalanceMath
import app.clearsms.domain.cash.CashSummary
import app.clearsms.domain.model.CurrencyCatalog
import app.clearsms.domain.model.MerchantCategory
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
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
    /** The wallet's currency: new entries are recorded in it (see [CashBalanceMath.walletCurrency]). */
    val currency: String = CurrencyCatalog.INR_CODE,
    /** The Finance home currency; differs from [currency] once the Settings currency changed after cash was recorded. */
    val homeCurrency: String = CurrencyCatalog.INR_CODE,
    val filter: CashFilter = CashFilter.ALL,
    val balanceGated: Boolean = false,
    val balancesRevealed: Boolean = true,
    val loaded: Boolean = false,
)

@HiltViewModel
class CashViewModel
    @Inject
    constructor(
        private val cashRepository: CashRepository,
        private val homeCurrency: HomeCurrency,
        private val settingsRepository: SettingsRepository,
        private val balanceVisibility: BalanceVisibility,
        @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
    ) : ViewModel() {
        private val filter = MutableStateFlow(CashFilter.ALL)

        val uiState: StateFlow<CashUiState> =
            combine(
                cashRepository.observeEntries(),
                homeCurrency.observe(),
                settingsRepository.showBalance,
                balanceVisibility.revealed,
                filter,
            ) { entries, home, showBalance, revealed, selectedFilter ->
                val currency = CashBalanceMath.walletCurrency(entries, home)
                val visible = entries.filter { selectedFilter.matches(it.kind) }
                CashUiState(
                    entries = entries,
                    groups = groups(visible, currency),
                    summary = CashBalanceMath.summary(entries, currency, Instant.now(), ZoneId.systemDefault()),
                    currency = currency,
                    homeCurrency = home,
                    filter = selectedFilter,
                    balanceGated = !showBalance,
                    balancesRevealed = showBalance || revealed,
                    loaded = true,
                )
            }.flowOn(ioDispatcher)
                .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), CashUiState())

        fun setFilter(value: CashFilter) {
            filter.value = value
        }

        /**
         * Returns false without writing when the amount is blank, zero, junk
         * or ambiguous. An edit keeps the entry's own currency and parses the
         * amount in it; a new entry is recorded in the wallet's currency.
         */
        fun save(
            entryId: Long?,
            amountText: String,
            kind: CashEntryKind,
            category: MerchantCategory,
            note: String?,
            timestamp: Long,
        ): Boolean {
            val state = uiState.value
            if (!state.loaded) return false
            val old = entryId?.let { id -> state.entries.firstOrNull { it.id == id } }
            val currency = old?.currency ?: state.currency
            val amount = CashAmountInput.parse(amountText, currency) ?: return false
            val entry =
                CashEntryEntity(
                    id = old?.id ?: 0,
                    amount = amount,
                    kind = kind,
                    currency = currency,
                    category = category,
                    note = note?.trim()?.takeIf { it.isNotEmpty() },
                    timestamp = timestamp,
                    createdAt = old?.createdAt ?: System.currentTimeMillis(),
                )
            viewModelScope.launch(ioDispatcher) {
                if (old == null) cashRepository.insert(entry) else cashRepository.update(entry)
            }
            return true
        }

        fun delete(entry: CashEntryEntity) {
            viewModelScope.launch(ioDispatcher) { cashRepository.delete(entry) }
        }

        /** Puts back the exact row that was deleted; each snackbar undoes its own entry. */
        fun undoDelete(entry: CashEntryEntity) {
            viewModelScope.launch(ioDispatcher) { cashRepository.insert(entry) }
        }

        /** Records an adjustment so the balance matches the counted cash; zero counts too. */
        fun countCash(
            countText: String,
            note: String,
        ): Boolean {
            val state = uiState.value
            if (!state.loaded || !state.balancesRevealed) return false
            val counted = CashAmountInput.parseNonNegative(countText, state.currency) ?: return false
            val kind = CashBalanceMath.adjustmentKind(state.summary.balance, counted, state.currency) ?: return true
            val amount = CashBalanceMath.adjustmentAmount(state.summary.balance, counted)
            // The same cap as a typed entry, so a restore never drops the correction.
            if (amount > CashAmountInput.MAX_AMOUNT) return false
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

        fun revealBalances() = balanceVisibility.reveal()

        fun concealBalances() = balanceVisibility.conceal()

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
                CashFilter.OUT -> !kind.isIn
                CashFilter.IN -> kind.isIn
            }
    }
