package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.ui.finance.MonthSummary
import app.clearsms.ui.finance.MonthTotals
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End to end: a merchant or wallet receipt for a card payment, plus the
 * card's own alert, are both stored and the month total counts the money
 * once ([app.clearsms.ui.finance.ReceiptEchoPairing]). Every body is
 * synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class ReceiptEchoDedupTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }
    private val base = 1_785_000_000_000L
    private val minute = 60_000L

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db =
            Room
                .inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, NoopStore),
                json = json,
            )
    }

    @After
    fun tearDown() = db.close()

    private fun cardAlert(
        amount: String = "2500.00",
        last4: String = "1234",
        merchant: String = "SAMPLEPAY",
    ) = "Rs.$amount spent on Example Bank Credit Card XX$last4 at $merchant on 02-08-26."

    private fun cardReceipt(
        amount: String = "2500.00",
        biller: String = "Sample Biller",
    ) = "Your payment of Rs.$amount to $biller from visa credit card has been made successfully."

    private fun walletReceipt(
        amount: String = "2500.00",
        biller: String = "Sample Biller",
    ) = "Your wallet payment of Rs.$amount to $biller was successful."

    private suspend fun totals(): MonthTotals =
        MonthSummary.compute(
            db.transactionDao().getAll(),
            MonthSummary.cardIdentity(db.accountDao().getAll()),
        )

    @Test
    fun `receipt first then card alert are both kept and counted once`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(), base)
            repository.insertIncoming("EXAMPLEBANK", cardAlert(), base + 3 * minute)

            val rows = db.transactionDao().getAll()
            assertThat(rows).hasSize(2)
            assertThat(rows.single { it.accountNumber.isBlank() }.cardPayment).isTrue()
            assertThat(rows.single { it.accountNumber == "1234" }.cardPayment).isTrue()
            assertThat(totals().debits).isEqualTo(2500.0)
        }

    @Test
    fun `card alert first then receipt are counted once`() =
        runBlocking {
            repository.insertIncoming("EXAMPLEBANK", cardAlert(), base)
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(), base + 3 * minute)

            assertThat(db.transactionDao().getAll()).hasSize(2)
            assertThat(totals().debits).isEqualTo(2500.0)
        }

    @Test
    fun `a receipt that names no funding card stays counted`() =
        runBlocking {
            repository.insertIncoming("EXAMPLEBANK", cardAlert(), base)
            repository.insertIncoming("EXAMPLERECEIPT", walletReceipt(), base + 3 * minute)

            assertThat(totals().debits).isEqualTo(5000.0)
        }

    @Test
    fun `same amount thirty minutes apart counts twice`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(), base)
            repository.insertIncoming("EXAMPLEBANK", cardAlert(), base + 30 * minute)

            assertThat(totals().debits).isEqualTo(5000.0)
        }

    @Test
    fun `two card-funded receipts near one card alert are left unpaired`() =
        runBlocking {
            repository.insertIncoming("EXAMPLEBANK", cardAlert(amount = "100.00"), base)
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(amount = "100.00", biller = "Shop A"), base + 2 * minute)
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(amount = "100.00", biller = "Shop B"), base + 6 * minute)

            assertThat(db.transactionDao().getAll()).hasSize(3)
            assertThat(totals().debits).isEqualTo(300.0)
        }

    @Test
    fun `one receipt between two same-amount card spends is left unpaired`() =
        runBlocking {
            repository.insertIncoming("EXAMPLEBANK", cardAlert(amount = "500.00", last4 = "1111"), base)
            repository.insertIncoming("EXAMPLEBANK", cardAlert(amount = "500.00", last4 = "2222"), base + 10 * minute)
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(amount = "500.00"), base + 11 * minute)

            assertThat(totals().debits).isEqualTo(1500.0)
        }

    @Test
    fun `full re-sort keeps both rows, both notes and the single count, in both arrival orders`() =
        runBlocking {
            val receiptA = repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(amount = "700.00"), base)
            val alertA = repository.insertIncoming("EXAMPLEBANK", cardAlert(amount = "700.00"), base + 2 * minute)
            val alertB = repository.insertIncoming("EXAMPLEBANK", cardAlert(amount = "900.00"), base + 60 * minute)
            val receiptB = repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(amount = "900.00"), base + 62 * minute)
            val dao = db.transactionDao()
            for ((message, text) in listOf(receiptA to "ra", alertA to "aa", alertB to "ab", receiptB to "rb")) {
                dao.update(dao.findByRawSmsId(message.id)!!.copy(note = text))
            }
            assertThat(totals().debits).isEqualTo(1600.0)

            repository.recategorizeAll(null) { _, _ -> }

            val rows = dao.getAll()
            assertThat(rows).hasSize(4)
            assertThat(rows.map { it.note }).containsExactly("ra", "aa", "ab", "rb")
            assertThat(rows.map { it.rawSmsId }).containsExactly(receiptA.id, alertA.id, alertB.id, receiptB.id)
            assertThat(totals().debits).isEqualTo(1600.0)
        }

    @Test
    fun `rows stored before the flag existed stay counted until re-sort, then pair`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", cardReceipt(), base)
            repository.insertIncoming("EXAMPLEBANK", cardAlert(), base + 3 * minute)
            // A v24 row reads cardPayment = false (the column default).
            db.openHelper.writableDatabase.execSQL("UPDATE transactions SET cardPayment = 0")
            assertThat(totals().debits).isEqualTo(5000.0)

            repository.recategorizeAll(null) { _, _ -> }

            assertThat(db.transactionDao().getAll()).hasSize(2)
            assertThat(totals().debits).isEqualTo(2500.0)
        }
}
