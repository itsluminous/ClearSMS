package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.TransactionEntity
import app.clearsms.data.rules.BundledRuleLoader
import app.clearsms.data.rules.RuleEngine
import app.clearsms.domain.categorizer.ContactLookup
import app.clearsms.domain.categorizer.MessageCategorizer
import app.clearsms.domain.categorizer.SenderIdLookup
import app.clearsms.domain.model.Category
import app.clearsms.domain.model.TransactionType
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
 * SBI "has a debit by NACH" / "by transfer" alerts over the REAL bundled
 * rules. The message names the account, so the debit must land on the SBI
 * account with its balance, not as an orphan row with an empty account.
 * Message text is SYNTHETIC.
 */
@RunWith(RobolectricTestRunner::class)
class SbiNachIngestionTest {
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
    fun tearDown() {
        db.close()
    }

    @Test
    fun `a debit by NACH lands on the SBI account with its balance`() =
        runBlocking {
            val entity =
                repository.insertIncoming(
                    "VM-SBIINB-S",
                    "Dear Customer, Your A/C XXXXX123456 has a debit by NACH of Rs 1,500.00 on 03/12/26. " +
                        "Avl Bal Rs 12,345.67. Download YONO - SBI",
                    1_000L,
                )
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)

            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(1500.0)
            assertThat(tx.accountNumber).isEqualTo("3456")
            assertThat(tx.bankName).isEqualTo("State Bank of India")

            val account = db.accountDao().getAll().single()
            assertThat(account.bankName).isEqualTo("State Bank of India")
            assertThat(account.accountNumber).isEqualTo("3456")
            assertThat(account.lastKnownBalance).isEqualTo(12345.67)
            assertThat(tx.accountId).isEqualTo(account.id)
        }

    @Test
    fun `a debit by transfer lands on the SBI account with its balance`() =
        runBlocking {
            repository.insertIncoming(
                "VM-SBIINB-S",
                "Dear Customer, Your A/C XXXXX123456 has a debit by transfer of Rs 250.00 on 03/12/26. " +
                    "Avl Bal Rs 999.00 - SBI",
                1_000L,
            )
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.amount).isEqualTo(250.0)
            assertThat(tx.accountNumber).isEqualTo("3456")

            val account = db.accountDao().getAll().single()
            assertThat(account.accountNumber).isEqualTo("3456")
            assertThat(account.lastKnownBalance).isEqualTo(999.0)
        }

    private suspend fun debitFor(accountToken: String): TransactionEntity {
        repository.insertIncoming(
            "VM-SBIINB-S",
            "Dear Customer, Your $accountToken has a debit by NACH of Rs 250.00 on 03/12/26. " +
                "Avl Bal Rs 999.00 - SBI",
            1_000L,
        )
        return db.transactionDao().getAll().single()
    }

    @Test
    fun `other ways of writing the account still give the debit and its tail`() =
        runBlocking {
            val expected =
                mapOf(
                    "A/c no. XXXXX123456" to "3456",
                    "A/C XX456" to "456",
                    "A/C XXXXXXXXXXXXXX3456" to "3456",
                    "A/CXXXXX123456" to "3456",
                    "Ac XXXXX123456" to "3456",
                    "account XXXXX123456" to "3456",
                )
            for ((token, tail) in expected) {
                db.clearAllTables()
                val tx = debitFor(token)
                assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
                assertThat(tx.amount).isEqualTo(250.0)
                assertThat(tx.accountNumber).isEqualTo(tail)
            }
        }

    @Test
    fun `an account written in a way the rule does not read is still a debit`() =
        runBlocking {
            for (token in listOf("Acct XXXXX123456", "A/C XXXXXXXXXXXXXXXXXXX3456")) {
                db.clearAllTables()
                val tx = debitFor(token)
                assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
                assertThat(tx.amount).isEqualTo(250.0)
            }
        }

    @Test
    fun `a debit with no account token is still a debit`() =
        runBlocking {
            val tx = debitFor("savings")
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(250.0)
            assertThat(tx.balance).isEqualTo(999.0)
        }
}
