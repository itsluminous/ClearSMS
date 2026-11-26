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

/** Repository coverage for merchant/biller receipts echoing an account alert. */
@RunWith(RobolectricTestRunner::class)
class ReceiptEchoDedupTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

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

    private fun receiptBody(reference: String = "SYNTH123456") =
        "Your wallet payment of Rs.2500.00 to Sample Merchant was successful. Ref $reference."

    private fun accountBody(reference: String = "SYNTH123456") =
        "Rs.2500.00 debited from Example Bank card XX1234 on 02-08-26. Ref $reference."

    @Test
    fun `receipt first is collapsed onto the card account and keeps receipt merchant`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", receiptBody(), 1_000L)
            val alert = repository.insertIncoming("EXAMPLEBANK", accountBody(), 2 * 60 * 1000L)

            val transaction = db.transactionDao().getAll().single()
            assertThat(transaction.accountNumber).isEqualTo("1234")
            assertThat(transaction.bankName).isEqualTo("EXAMPLEBANK")
            assertThat(transaction.accountId).isNotNull()
            assertThat(transaction.merchantName).isEqualTo("Sample Merchant")
            assertThat(transaction.rawSmsId).isEqualTo(alert.id)
            assertThat(db.accountDao().getAll()).hasSize(1)
        }

    @Test
    fun `alert first is collapsed when the receipt arrives second`() =
        runBlocking {
            val alert = repository.insertIncoming("EXAMPLEBANK", accountBody(), 1_000L)
            repository.insertIncoming("EXAMPLERECEIPT", receiptBody(), 2 * 60 * 1000L)

            val transaction = db.transactionDao().getAll().single()
            assertThat(transaction.accountNumber).isEqualTo("1234")
            assertThat(transaction.rawSmsId).isEqualTo(alert.id)
            assertThat(transaction.merchantName).isEqualTo("Sample Merchant")
        }

    @Test
    fun `same amount thirty minutes apart stays two rows`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", receiptBody(), 1_000L)
            repository.insertIncoming("EXAMPLEBANK", accountBody(), 30 * 60 * 1000L)

            assertThat(db.transactionDao().getAll()).hasSize(2)
        }

    @Test
    fun `different valid references stay two rows`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", receiptBody("SYNTH111111"), 1_000L)
            repository.insertIncoming("EXAMPLEBANK", accountBody("SYNTH222222"), 2 * 60 * 1000L)

            assertThat(db.transactionDao().getAll()).hasSize(2)
        }

    @Test
    fun `receipt without a matching alert stays as its own row`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPT", receiptBody(), 1_000L)

            val transaction = db.transactionDao().getAll().single()
            assertThat(transaction.accountNumber).isEmpty()
            assertThat(transaction.bankName).isEmpty()
        }

    @Test
    fun `re-sorting both arrival orders leaves one account-linked row per pair`() =
        runBlocking {
            repository.insertIncoming("EXAMPLERECEIPTA", receiptBody("SYNTH333333"), 1_000L)
            repository.insertIncoming("EXAMPLEBANKA", accountBody("SYNTH333333"), 2 * 60 * 1000L)
            repository.insertIncoming("EXAMPLEBANKB", accountBody("SYNTH444444"), 10 * 60 * 1000L)
            repository.insertIncoming("EXAMPLERECEIPTB", receiptBody("SYNTH444444"), 12 * 60 * 1000L)

            repository.recategorizeSenderCore("EXAMPLERECEIPTA")
            repository.recategorizeSenderCore("EXAMPLEBANKA")
            repository.recategorizeSenderCore("EXAMPLEBANKB")
            repository.recategorizeSenderCore("EXAMPLERECEIPTB")

            val transactions = db.transactionDao().getAll()
            assertThat(transactions).hasSize(2)
            assertThat(transactions.map { it.accountNumber }).containsExactly("1234", "1234")
            assertThat(transactions.map { it.rawSmsId }.distinct()).hasSize(2)
        }
}
