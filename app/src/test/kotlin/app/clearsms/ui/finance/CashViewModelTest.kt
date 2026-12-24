package app.clearsms.ui.finance

import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.data.repository.CashRepository
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.testing.FakeSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CashViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var cash: FakeCashRepository
    private lateinit var settings: FakeSettingsRepository
    private val home = MutableStateFlow("INR")

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        cash = FakeCashRepository()
        settings = FakeSettingsRepository()
        home.value = "INR"
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `save rejects empty zero negative and ambiguous amounts but accepts a grouped decimal`() =
        runTest(dispatcher) {
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.save(null, "", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "0", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "-1", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "12,5555", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "1,500.50", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isTrue()
            advanceUntilIdle()

            assertThat(
                cash.entries.value
                    .single()
                    .amount,
            ).isEqualTo(1500.50)
            job.cancel()
        }

    @Test
    fun `a new entry is recorded in the home currency, not rupees`() =
        runTest(dispatcher) {
            home.value = "EUR"
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.save(null, "12,50", CashEntryKind.OUT, MerchantCategory.FOOD, null, 1L)).isTrue()
            advanceUntilIdle()

            val saved = cash.entries.value.single()
            assertThat(saved.currency).isEqualTo("EUR")
            assertThat(saved.amount).isEqualTo(12.50)
            job.cancel()
        }

    @Test
    fun `editing keeps the entry's own currency and amount`() =
        runTest(dispatcher) {
            val lkr = CashEntryEntity(id = 3L, amount = 20000.0, kind = CashEntryKind.IN, currency = "LKR", timestamp = 1L)
            cash.entries.value =
                listOf(lkr, CashEntryEntity(id = 4L, amount = 5.0, kind = CashEntryKind.OUT, currency = "INR", timestamp = 2L))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.save(3L, "20000.00", CashEntryKind.IN, MerchantCategory.OTHER, "edited", 1L)).isTrue()
            advanceUntilIdle()

            val edited = cash.entries.value.single { it.id == 3L }
            assertThat(edited.currency).isEqualTo("LKR")
            assertThat(edited.amount).isEqualTo(20000.0)
            assertThat(edited.note).isEqualTo("edited")
            job.cancel()
        }

    @Test
    fun `undo restores the entry each snackbar was raised for`() =
        runTest(dispatcher) {
            val a = CashEntryEntity(id = 1L, amount = 10.0, kind = CashEntryKind.OUT, currency = "INR", timestamp = 1L)
            val b = CashEntryEntity(id = 2L, amount = 20.0, kind = CashEntryKind.OUT, currency = "INR", timestamp = 2L)
            cash.entries.value = listOf(a, b)
            val vm = viewModel()
            val job = collect(vm)

            vm.delete(a)
            vm.delete(b)
            advanceUntilIdle()
            vm.undoDelete(a)
            advanceUntilIdle()

            assertThat(cash.entries.value).containsExactly(a)
            job.cancel()
        }

    @Test
    fun `the wallet keeps its currency and reports the finance currency beside it`() =
        runTest(dispatcher) {
            home.value = "EUR"
            cash.entries.value = listOf(entry(10.0, CashEntryKind.IN).copy(currency = "USD"))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.uiState.value.currency).isEqualTo("USD")
            assertThat(vm.uiState.value.homeCurrency).isEqualTo("EUR")
            job.cancel()
        }

    @Test
    fun `count cash is refused while balances are hidden`() =
        runTest(dispatcher) {
            settings.setShowBalance(false)
            cash.entries.value = listOf(entry(100.0, CashEntryKind.IN))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.uiState.value.loaded).isTrue()
            assertThat(vm.countCash("125", "Cash count")).isFalse()
            advanceUntilIdle()
            assertThat(cash.entries.value).hasSize(1)
            job.cancel()
        }

    @Test
    fun `undo puts back the category and note of the row the screen deleted`() =
        runTest(dispatcher) {
            val food =
                CashEntryEntity(
                    id = 7L,
                    amount = 12.5,
                    kind = CashEntryKind.OUT,
                    currency = "USD",
                    category = MerchantCategory.FOOD,
                    note = "lunch",
                    timestamp = 5L,
                )
            cash.entries.value = listOf(food)
            val vm = viewModel()
            val job = collect(vm)
            val shown =
                vm.uiState.value.entries
                    .single()

            vm.delete(shown)
            advanceUntilIdle()
            vm.undoDelete(shown)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value.entries
                    .single()
                    .category,
            ).isEqualTo(MerchantCategory.FOOD)
            assertThat(
                vm.uiState.value.entries
                    .single()
                    .note,
            ).isEqualTo("lunch")
            job.cancel()
        }

    @Test
    fun `count cash writes signed adjustments, accepts zero and skips an equal count`() =
        runTest(dispatcher) {
            cash.entries.value = listOf(entry(100.0, CashEntryKind.IN))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.countCash("125", "Cash count")).isTrue()
            advanceUntilIdle()
            assertThat(
                cash.entries.value
                    .last()
                    .kind,
            ).isEqualTo(CashEntryKind.ADJUSTMENT_IN)
            assertThat(
                cash.entries.value
                    .last()
                    .amount,
            ).isEqualTo(25.0)

            assertThat(vm.countCash("125", "Cash count")).isTrue()
            advanceUntilIdle()
            assertThat(cash.entries.value).hasSize(2)

            assertThat(vm.countCash("0", "Cash count")).isTrue()
            advanceUntilIdle()
            assertThat(
                cash.entries.value
                    .last()
                    .kind,
            ).isEqualTo(CashEntryKind.ADJUSTMENT_OUT)
            assertThat(
                cash.entries.value
                    .last()
                    .amount,
            ).isEqualTo(125.0)
            job.cancel()
        }

    @Test
    fun `count cash is rejected before the state has loaded`() =
        runTest(dispatcher) {
            assertThat(viewModel().countCash("125", "Cash count")).isFalse()
            assertThat(cash.entries.value).isEmpty()
        }

    @Test
    fun `adjustments move the balance but not the month's in and out`() =
        runTest(dispatcher) {
            cash.entries.value = listOf(entry(250.0, CashEntryKind.OUT), entry(250.0, CashEntryKind.ADJUSTMENT_OUT))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.uiState.value.summary.balance).isEqualTo(-500.0)
            assertThat(vm.uiState.value.summary.monthOut).isEqualTo(250.0)
            job.cancel()
        }

    private fun viewModel(): CashViewModel =
        CashViewModel(
            cashRepository = cash,
            homeCurrency = { home },
            settingsRepository = settings,
            balanceVisibility = BalanceVisibility(),
            ioDispatcher = dispatcher,
        )

    private fun CoroutineScope.collect(vm: CashViewModel): Job = launch { vm.uiState.collect {} }

    private fun entry(
        amount: Double,
        kind: CashEntryKind,
    ): CashEntryEntity =
        CashEntryEntity(
            amount = amount,
            kind = kind,
            currency = "INR",
            timestamp = System.currentTimeMillis(),
        )
}

private class FakeCashRepository : CashRepository {
    val entries = MutableStateFlow<List<CashEntryEntity>>(emptyList())
    private var nextId = 100L

    override fun observeEntries(): Flow<List<CashEntryEntity>> = entries

    override suspend fun insert(entry: CashEntryEntity): Long {
        val persisted = if (entry.id == 0L) entry.copy(id = nextId++) else entry
        entries.value = entries.value.filterNot { it.id == persisted.id } + persisted
        return persisted.id
    }

    override suspend fun update(entry: CashEntryEntity) {
        entries.value = entries.value.map { if (it.id == entry.id) entry else it }
    }

    override suspend fun delete(entry: CashEntryEntity) {
        entries.value = entries.value.filterNot { it.id == entry.id }
    }
}
