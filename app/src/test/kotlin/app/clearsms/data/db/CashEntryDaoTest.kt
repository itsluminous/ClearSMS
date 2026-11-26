package app.clearsms.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.domain.model.MerchantCategory
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class CashEntryDaoTest {
    private lateinit var database: ClearSmsDatabase

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        database = Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java).allowMainThreadQueries().build()
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `entries are ordered and source transaction can be found once`() =
        runBlocking {
            val dao = database.cashEntryDao()
            dao.insert(entry(timestamp = 1L, sourceMessageId = 42L))
            dao.insert(entry(timestamp = 2L))

            assertThat(dao.getAll().map { it.timestamp }).containsExactly(2L, 1L).inOrder()
            assertThat(dao.findBySourceMessageId(42L)?.timestamp).isEqualTo(1L)

            dao.insert(entry(timestamp = 3L, sourceMessageId = 42L))
            assertThat(dao.getAll().filter { it.sourceMessageId == 42L }).hasSize(1)
        }

    @Test
    fun `dismissed ATM ids are persisted independently`() =
        runBlocking {
            val dao = database.cashEntryDao()
            dao.dismiss(CashAtmDismissedEntity(messageId = 7L, dismissedAt = 9L))

            assertThat(dao.getDismissed().single().messageId).isEqualTo(7L)
        }

    private fun entry(
        timestamp: Long,
        sourceMessageId: Long? = null,
    ) = CashEntryEntity(
        amount = 100.0,
        kind = CashEntryKind.IN,
        currency = "INR",
        category = MerchantCategory.OTHER,
        timestamp = timestamp,
        sourceMessageId = sourceMessageId,
    )
}
