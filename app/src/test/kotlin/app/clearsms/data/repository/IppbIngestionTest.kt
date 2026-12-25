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
 * India Post Payments Bank (sender IPBMSG). Its alerts carry an account tail
 * but only an "-IPPB" signature, never a "...Bank" name the body resolver
 * could use, so before IPPB was a curated issuer the sender id failed the
 * plausible-issuer gate: the debit was stored with a blank bank and no
 * account card ever appeared in Finance. Message text is SYNTHETIC.
 */
@RunWith(RobolectricTestRunner::class)
class IppbIngestionTest {
    private lateinit var db: ClearSmsDatabase
    private lateinit var repository: MessageRepositoryImpl
    private val json = Json { ignoreUnknownKeys = true }

    private object NoopStore : DataStore<Preferences> {
        override val data: Flow<Preferences> = flowOf(emptyPreferences())

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences = emptyPreferences()
    }

    private val smsCharges =
        "Rs.1.77 is debited to A/C XX1234 towards SMS Alert charges for JUL-SEP 2026. " +
            "Avl Bal: Rs. 1000.00 on 01-10-2026 10:00:00-IPPB"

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
    fun `ippb sms charge debit creates the IPPB account with its balance`() =
        runBlocking {
            val entity = repository.insertIncoming("VM-IPBMSG-S", smsCharges, 1_000L)
            assertThat(entity.category).isEqualTo(Category.IMPORTANT)

            val tx = db.transactionDao().getAll().single()
            assertThat(tx.type).isEqualTo(TransactionType.DEBIT)
            assertThat(tx.amount).isEqualTo(1.77)
            assertThat(tx.accountNumber).isEqualTo("1234")
            assertThat(tx.bankName).isEqualTo("India Post Payments Bank")

            val account = db.accountDao().getAll().single()
            assertThat(account.bankName).isEqualTo("India Post Payments Bank")
            assertThat(account.accountNumber).isEqualTo("1234")
            assertThat(account.lastKnownBalance).isEqualTo(1000.0)
        }

    @Test
    fun `another bank's debit that names IPPB as the payee stays on the sender's bank`() =
        runBlocking {
            // The bank is the payee here, not the account's own bank: the
            // debit belongs to the ICICI account that sent the alert.
            repository.insertIncoming(
                "VM-ICICIB-S",
                "Rs 500.00 debited from your account XX3333 and credited to India Post Payments Bank " +
                    "A/c XX2222 on 05-12-26. Ref 512345678906",
                1_000L,
            )
            val tx = db.transactionDao().getAll().single()
            assertThat(tx.bankName).isEqualTo("ICICI Bank")
            assertThat(tx.accountNumber).isEqualTo("3333")
            val account = db.accountDao().getAll().single()
            assertThat(account.bankName).isEqualTo("ICICI Bank")
        }
}
