package app.clearsms.ui.finance

import androidx.lifecycle.SavedStateHandle
import app.clearsms.data.db.AccountEntity
import app.clearsms.data.db.ReminderEntity
import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.repository.FinanceRepository
import app.clearsms.domain.model.AccountType
import app.clearsms.domain.model.TransactionType
import app.clearsms.testing.FakeSettingsRepository
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Before
import org.junit.Test

/** The account-group row and editor on the account detail screen. */
@OptIn(ExperimentalCoroutinesApi::class)
class AccountDetailGroupTest {
    private val dispatcher = StandardTestDispatcher()
    private val settings = FakeSettingsRepository()

    @Before
    fun setUp() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun viewModel(
        number: String = "4321",
        bank: String = "HDFC Bank",
    ) = AccountDetailViewModel(
        savedStateHandle = SavedStateHandle(mapOf("accountNumber" to number, "bank" to bank)),
        financeRepository = FakeAccountFinanceRepository(),
        settingsRepository = settings,
        messageLookup = { null },
        balanceVisibility = BalanceVisibility(),
        ioDispatcher = dispatcher,
    )

    @Test
    fun `saving writes the group and nickname under the account's own key`() =
        runTest(dispatcher) {
            val vm = viewModel()
            val collector = launch { vm.uiState.collect {} }
            assertThat(vm.uiState.value.canGroup).isTrue()

            vm.saveGroup(FinanceAccountGroup.BUSINESS, "  Shop  ")
            val state = vm.uiState.first { it.group != null }
            assertThat(state.group).isEqualTo(FinanceAccountGroup.BUSINESS)
            assertThat(state.nickname).isEqualTo("Shop")

            // The key matches the one the Finance tab derives from the account row.
            val row = AccountEntity(accountNumber = "4321", bankName = "HDFC Bank", type = AccountType.SAVINGS, lastUpdated = 0L)
            val stored = settings.financeAccountSelection.value
            assertThat(stored.groupOf(FinanceAccountKey.from(row))).isEqualTo(FinanceAccountGroup.BUSINESS)
            assertThat(stored.accountLabel(row)).isEqualTo("Shop")

            vm.saveGroup(null, "")
            val cleared = vm.uiState.first { it.group == null }
            assertThat(cleared.nickname).isEmpty()
            assertThat(settings.financeAccountSelection.value.groups).isEmpty()
            assertThat(settings.financeAccountSelection.value.accountLabels).isEmpty()
            collector.cancel()
        }

    @Test
    fun `an unknown bank account cannot be grouped and saving writes nothing`() =
        runTest(dispatcher) {
            val vm = viewModel(bank = "")
            assertThat(vm.uiState.value.canGroup).isFalse()
            vm.saveGroup(FinanceAccountGroup.PERSONAL, "x")
            dispatcher.scheduler.advanceUntilIdle()
            assertThat(settings.financeAccountSelection.value).isEqualTo(FinanceAccountSelection())
        }

    @Test
    fun `the group row is known before any data loads`() {
        // Carried by the initial state, so the row is in the list from the
        // first frame and the screen does not open scrolled past it.
        assertThat(viewModel().uiState.value.canGroup).isTrue()
    }
}
