package app.clearsms.ui.finance

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.testing.EmptyCashRepository
import app.clearsms.testing.FakeSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/**
 * Settings → Finance → Track cash (PR #191): off by default, Finance carries
 * no cash state at all; on, the wallet's balance is in the wallet's own
 * currency, which follows the home currency only while the wallet is empty.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class FinanceTrackCashTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var settings: FakeSettingsRepository
    private lateinit var cash: EmptyCashRepository
    private val home = MutableStateFlow("EUR")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        settings = FakeSettingsRepository()
        cash = EmptyCashRepository()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel() =
        FinanceViewModel(
            financeRepository = NoDataFinanceRepository(),
            cashRepository = cash,
            homeCurrency = { home },
            settingsRepository = settings,
            messageLookup = { null },
            balanceVisibility = BalanceVisibility(),
            ioDispatcher = dispatcher,
        )

    @Test
    fun `with track cash off finance never reads the cash table`() =
        runTest(dispatcher) {
            cash.entries.value = listOf(entry(50.0, CashEntryKind.IN, "EUR"))
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.uiState.value.trackCash).isFalse()
            assertThat(vm.uiState.value.cashSummary.balance).isEqualTo(0.0)
            assertThat(cash.entries.subscriptionCount.value).isEqualTo(0)
            job.cancel()
        }

    @Test
    fun `an empty wallet speaks the home currency`() =
        runTest(dispatcher) {
            settings.setTrackCash(true)
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }

            assertThat(vm.uiState.value.trackCash).isTrue()
            assertThat(vm.uiState.value.cashCurrency).isEqualTo("EUR")
            job.cancel()
        }

    @Test
    fun `changing the home currency does not hide cash already recorded`() =
        runTest(dispatcher) {
            settings.setTrackCash(true)
            cash.entries.value = listOf(entry(50.0, CashEntryKind.IN, "EUR"), entry(10.0, CashEntryKind.OUT, "EUR"))
            val vm = viewModel()
            val job = launch { vm.uiState.collect {} }

            home.value = "INR"

            assertThat(vm.uiState.value.cashCurrency).isEqualTo("EUR")
            assertThat(vm.uiState.value.cashSummary.balance).isEqualTo(40.0)
            assertThat(vm.uiState.value.cashSummary.otherCurrencyCount).isEqualTo(0)
            job.cancel()
        }

    private fun entry(
        amount: Double,
        kind: CashEntryKind,
        currency: String,
    ) = CashEntryEntity(amount = amount, kind = kind, currency = currency, timestamp = System.currentTimeMillis())
}
