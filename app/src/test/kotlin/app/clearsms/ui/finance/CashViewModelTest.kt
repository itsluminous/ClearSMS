package app.clearsms.ui.finance

import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.CashEntryEntity
import app.clearsms.data.db.CashEntryKind
import app.clearsms.data.db.ReminderEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.repository.CashRepository
import app.clearsms.data.repository.FinanceRepository
import app.clearsms.domain.cash.CashAtmSuggestion
import app.clearsms.domain.model.MerchantCategory
import app.clearsms.domain.model.TransactionType
import app.clearsms.testing.FakeSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class CashViewModelTest {
    private val dispatcher = UnconfinedTestDispatcher()
    private lateinit var cash: FakeCashRepository
    private lateinit var settings: FakeSettingsRepository

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
        cash = FakeCashRepository()
        settings = FakeSettingsRepository().also { it.financeCurrency.value = "INR" }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `save rejects empty zero and negative amounts but accepts grouped decimal`() =
        runTest(dispatcher) {
            val vm = viewModel()

            assertThat(vm.save(null, "", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "0", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "-1", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isFalse()
            assertThat(vm.save(null, "1,500.50", CashEntryKind.OUT, MerchantCategory.OTHER, null, 1L)).isTrue()
            advanceUntilIdle()

            assertThat(
                cash.entries.value
                    .single()
                    .amount,
            ).isEqualTo(1500.50)
        }

    @Test
    fun `cash uses Finance's INR fallback when no currency override is set`() =
        runTest(dispatcher) {
            settings.financeCurrency.value = null

            assertThat(viewModel().defaultCurrency()).isEqualTo("INR")
        }

    @Test
    fun `save and add another keeps the sheet open`() {
        val source = File("src/main/kotlin/app/clearsms/ui/finance/CashScreen.kt").readText()

        assertThat(source).contains("onSaved = { another ->")
        assertThat(source).contains("if (another) editingId = null else showSheet = false")
    }

    @Test
    fun `undo delete restores the exact entry`() =
        runTest(dispatcher) {
            val entry =
                CashEntryEntity(
                    id = 7L,
                    amount = 125.25,
                    kind = CashEntryKind.OUT,
                    currency = "USD",
                    category = MerchantCategory.FOOD,
                    note = "Lunch",
                    timestamp = 1234L,
                    createdAt = 5678L,
                    sourceMessageId = 91L,
                )
            cash.entries.value = listOf(entry)
            val vm = viewModel()
            val job = collect(vm)

            vm.delete(entry)
            advanceUntilIdle()
            vm.undoDelete()
            advanceUntilIdle()

            assertThat(cash.entries.value).containsExactly(entry)
            job.cancel()
        }

    @Test
    fun `count cash writes signed adjustments and skips an equal count`() =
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
            job.cancel()
        }

    @Test
    fun `count cash is rejected before the state has loaded`() =
        runTest(dispatcher) {
            assertThat(viewModel().countCash("125", "Cash count")).isFalse()
            assertThat(cash.entries.value).isEmpty()
        }

    @Test
    fun `count cash writes an adjustment out when the count is lower`() =
        runTest(dispatcher) {
            cash.entries.value = listOf(entry(100.0, CashEntryKind.IN))
            val vm = viewModel()
            val job = collect(vm)

            assertThat(vm.countCash("75", "Cash count")).isTrue()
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
            ).isEqualTo(25.0)
            job.cancel()
        }

    @Test
    fun `ATM suggestions use message bodies and exclude linked dismissed and old transactions`() =
        runTest(dispatcher) {
            val now = System.currentTimeMillis()
            val linked = transaction(1L, now - 1_000L)
            val dismissed = transaction(2L, now - 2_000L)
            val old = transaction(3L, now - 61L * 24 * 60 * 60 * 1000)
            val good = transaction(4L, now - 3_000L)
            cash.entries.value = listOf(entry(500.0, CashEntryKind.IN, sourceMessageId = linked.rawSmsId))
            cash.dismissed.value = setOf(dismissed.id)
            val vm =
                viewModel(
                    transactions = listOf(linked, dismissed, old, good),
                    bodies =
                        mapOf(
                            linked.rawSmsId to "ATM withdrawal",
                            dismissed.rawSmsId to "ATM withdrawal",
                            old.rawSmsId to "ATM withdrawal",
                            good.rawSmsId to "POS/ATM Transaction Rs 3053.27 From A/C No XXXXXXXXXX368",
                        ),
                )
            val job = collect(vm)
            advanceUntilIdle()

            assertThat(
                vm.uiState.value
                    .atmSuggestions
                    .map { it.transaction.id },
            ).containsExactly(good.id)
            job.cancel()
        }

    @Test
    fun `double tapping an ATM suggestion creates one linked cash entry`() =
        runTest(dispatcher) {
            val transaction = transaction(8L, System.currentTimeMillis())
            val vm = viewModel()
            val job = collect(vm)
            val suggestion = CashAtmSuggestion(transaction, "ATM withdrawal")

            vm.addAtmSuggestion(suggestion)
            vm.addAtmSuggestion(suggestion)
            advanceUntilIdle()

            assertThat(cash.entries.value).hasSize(1)
            assertThat(
                cash.entries.value
                    .single()
                    .sourceMessageId,
            ).isEqualTo(transaction.rawSmsId)
            job.cancel()
        }

    private fun viewModel(
        transactions: List<TransactionEntity> = emptyList(),
        bodies: Map<Long, String> = emptyMap(),
    ): CashViewModel =
        CashViewModel(
            cashRepository = cash,
            financeRepository = CashFakeFinanceRepository(transactions),
            messageLookup = MessageLookup { id -> bodies[id]?.let { body -> message(id, body) } },
            settingsRepository = settings,
            balanceVisibility = BalanceVisibility(),
            ioDispatcher = dispatcher,
        )

    private fun CoroutineScope.collect(vm: CashViewModel): Job = launch { vm.uiState.collect {} }

    private fun entry(
        amount: Double,
        kind: CashEntryKind,
        sourceMessageId: Long? = null,
    ): CashEntryEntity =
        CashEntryEntity(
            amount = amount,
            kind = kind,
            currency = "INR",
            timestamp = System.currentTimeMillis(),
            sourceMessageId = sourceMessageId,
        )

    private fun transaction(
        id: Long,
        timestamp: Long,
    ): TransactionEntity =
        TransactionEntity(
            id = id,
            amount = 500.0,
            type = TransactionType.DEBIT,
            accountNumber = "1234",
            bankName = "Test Bank",
            timestamp = timestamp,
            category = MerchantCategory.OTHER,
            rawSmsId = id,
        )

    private fun message(
        id: Long,
        body: String,
    ): app.clearsms.data.db.MessageEntity =
        app.clearsms.data.db.MessageEntity(
            id = id,
            threadId = 1L,
            sender = "BANK",
            normalizedSender = "BANK",
            body = body,
            timestamp = id,
            category = app.clearsms.domain.model.Category.IMPORTANT,
        )
}

private class FakeCashRepository : CashRepository {
    val entries = MutableStateFlow<List<CashEntryEntity>>(emptyList())
    val dismissed = MutableStateFlow<Set<Long>>(emptySet())
    private var nextId = 1L

    override fun observeEntries(): Flow<List<CashEntryEntity>> = entries

    override fun observeEntriesBetween(
        from: Long,
        to: Long,
    ): Flow<List<CashEntryEntity>> = entries

    override fun observeDismissedTransactionIds(): Flow<Set<Long>> = dismissed

    override suspend fun insert(entry: CashEntryEntity): Long {
        entry.sourceMessageId?.let { messageId ->
            entries.value.firstOrNull { it.sourceMessageId == messageId }?.let { return it.id }
        }
        val persisted = if (entry.id == 0L) entry.copy(id = nextId++) else entry
        nextId = maxOf(nextId, persisted.id + 1)
        entries.value = (entries.value.filterNot { it.id == persisted.id } + persisted)
        return persisted.id
    }

    override suspend fun update(entry: CashEntryEntity) {
        entries.value = entries.value.map { if (it.id == entry.id) entry else it }
    }

    override suspend fun delete(entry: CashEntryEntity) {
        entries.value = entries.value.filterNot { it.id == entry.id }
    }

    override suspend fun findBySourceMessageId(messageId: Long): CashEntryEntity? =
        entries.value.firstOrNull { it.sourceMessageId == messageId }

    override suspend fun dismissAtm(messageId: Long) {
        dismissed.value = dismissed.value + messageId
    }
}

private class CashFakeFinanceRepository(
    transactions: List<TransactionEntity>,
) : FinanceRepository {
    private val transactions = MutableStateFlow(transactions)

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

    override fun observeAccounts(): Flow<List<AccountEntity>> = MutableStateFlow(emptyList())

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
