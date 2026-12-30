package app.clearsms.data.repository

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.SubCategory
import app.clearsms.domain.model.TransactionType
import app.clearsms.domain.parser.CurrencyContext
import app.clearsms.domain.parser.TransactionParser
import app.clearsms.testing.InMemoryPreferencesDataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * End to end through [MessageRepositoryImpl] with the bundled rules:
 * Bangladesh bank and MFS SMS reach Finance as typed BDT transactions,
 * TallyPay verification codes land as OTPs, and cancelled/balance notices
 * stay bank alerts without fabricating transactions. Every message is synthetic.
 */
@RunWith(RobolectricTestRunner::class)
class BangladeshRulesIngestionTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java).allowMainThreadQueries().build()
        val parser = TransactionParser { CurrencyContext(deviceCurrency = "BDT") }
        repository =
            MessageRepositoryImpl(
                database = db,
                categorizer =
                    MessageCategorizer(
                        ruleEngine = RuleEngine(currencyOf = parser::currencyOf),
                        senderIdLookup = SenderIdLookup { null },
                        contactLookup = ContactLookup { false },
                        transactionParser = parser,
                    ),
                bundledRuleLoader = BundledRuleLoader(context, db.ruleDao(), json, InMemoryPreferencesDataStore()),
                json = json,
                transactionParser = parser,
            )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a Prime Bank debit becomes a BDT debit transaction`() =
        runBlocking<Unit> {
            val m =
                repository.insertIncoming(
                    "PRIMEBANK",
                    "BDT1,250.00 has been debited from A/c 100200****123 on 03-Dec-26. " +
                        "Your current balance is BDT 15,000.50",
                    1_796_000_000_000L,
                )
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(1250.0)
            assertThat(tx.currency).isEqualTo("BDT")
            assertThat(tx.accountNumber).isEqualTo("123")
        }

    @Test
    fun `a bKash Tk payment becomes a BDT debit transaction`() =
        runBlocking<Unit> {
            val m =
                repository.insertIncoming(
                    "bKash",
                    "Payment of Tk 3,000.00 to DEMO MERCHANT-RM12345 is successful. " +
                        "Balance Tk 12,400.00. TrxID ABC1234567 at 17/12/2026 12:51",
                    1_796_000_000_000L,
                )
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(3000.0)
            assertThat(tx.currency).isEqualTo("BDT")
        }

    @Test
    fun `an Islami Bank ATM withdrawal with OTP advisory still records a debit`() =
        runBlocking<Unit> {
            val m =
                repository.insertIncoming(
                    "Islami Bank",
                    "Dear IBB PLC CH\n\nWithdrawn 1500.00 BDT\n\nATM/CRM: IBCR1234\n\n" +
                        "at 29.06.26 19:54\n\nCard ***5678\n\nAvl Bal: 500.76 BDT\n\n" +
                        "Help:16259\n\n\nNever Share Card no/OTP/PIN to anyone",
                    1_796_000_000_000L,
                )
            assertThat(m.category).isEqualTo(Category.IMPORTANT)
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(1500.0)
            assertThat(tx.currency).isEqualTo("BDT")
            assertThat(tx.accountNumber).isEqualTo("5678")
        }

    @Test
    fun `a cancelled EBL QR notice and Islami Bank balance notice create no transactions`() =
        runBlocking<Unit> {
            val cancelled =
                repository.insertIncoming(
                    "EBL",
                    "QR txn BDT 400 through EBL Skybanking at BANGLA QR PAYMENT from Card 400000**1234 " +
                        "on 22-Dec-26 10:03:26 AM BST has been cancelled. EBL Helpline 16230",
                    1_796_000_000_000L,
                )
            val balance =
                repository.insertIncoming(
                    "Islami Bank",
                    "Dear IBBPLC customer, Your A/C *SMSA-123* at Demo Br,Dhaka, " +
                        "as on 30/06/2026 at 11:59 PM Balance is 100.76, Helpline-16259",
                    1_796_000_060_000L,
                )
            assertThat(cancelled.subCategory).isEqualTo(SubCategory.BANK_ALERT)
            assertThat(balance.subCategory).isEqualTo(SubCategory.BANK_ALERT)
            assertThat(db.transactionDao().getAll()).isEmpty()
        }

    @Test
    fun `a TallyPay verification SMS lands as an OTP with its code`() =
        runBlocking<Unit> {
            val m =
                repository.insertIncoming(
                    "TallyPay",
                    "<#> 778899 is your TallyPay mobile verification code.\n\nDemoHash123",
                    1_796_000_000_000L,
                )
            assertThat(m.category).isEqualTo(Category.OTP)
            assertThat(m.extractedOtp).isEqualTo("778899")
            assertThat(db.transactionDao().getAll()).isEmpty()
        }
}
