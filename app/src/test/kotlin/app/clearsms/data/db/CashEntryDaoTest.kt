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
    fun `entries come back newest first and an update keeps the row`() =
        runBlocking {
            val dao = database.cashEntryDao()
            val first = dao.insert(entry(timestamp = 1L))
            dao.insert(entry(timestamp = 2L))

            assertThat(dao.getAll().map { it.timestamp }).containsExactly(2L, 1L).inOrder()

            dao.update(entry(timestamp = 1L).copy(id = first, amount = 42.0))
            assertThat(dao.getAll().single { it.id == first }.amount).isEqualTo(42.0)
        }

    @Test
    fun `a deleted entry can be put back with its own id`() =
        runBlocking {
            val dao = database.cashEntryDao()
            val id = dao.insert(entry(timestamp = 5L))
            val stored = dao.getAll().single()

            dao.delete(stored)
            assertThat(dao.getAll()).isEmpty()
            dao.insert(stored)

            assertThat(dao.getAll().single().id).isEqualTo(id)
        }

    private fun entry(timestamp: Long) =
        CashEntryEntity(
            amount = 100.0,
            kind = CashEntryKind.IN,
            currency = "INR",
            category = MerchantCategory.OTHER,
            timestamp = timestamp,
        )
}
