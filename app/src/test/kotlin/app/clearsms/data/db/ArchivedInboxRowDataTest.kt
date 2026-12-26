package app.clearsms.data.db

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.prefs.SettingsRepositoryImpl
import app.clearsms.domain.model.Category
import app.clearsms.testing.InMemoryPreferencesDataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Archiving is on by default, the DAO feeds the inbox's Archived row one sender per thread, and unarchiving deletes nothing. */
@RunWith(RobolectricTestRunner::class)
class ArchivedInboxRowDataTest {
    @Test
    fun `archiving is on by default`() =
        runBlocking {
            val repo = SettingsRepositoryImpl(InMemoryPreferencesDataStore())
            assertThat(repo.archivingEnabled.first()).isTrue()
            repo.setArchivingEnabled(false)
            assertThat(repo.archivingEnabled.first()).isFalse()
        }

    @Test
    fun `archived senders are one per archived thread, newest first, live rows only`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db =
                Room
                    .inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java)
                    .allowMainThreadQueries()
                    .build()
            try {
                val dao = db.messageDao()

                fun msg(
                    id: Long,
                    thread: Long,
                    archived: Boolean,
                    deletedAt: Long? = null,
                ) = MessageEntity(
                    id = id,
                    threadId = thread,
                    sender = "SENDER$thread",
                    normalizedSender = "SENDER$thread",
                    body = "synthetic $id",
                    timestamp = id,
                    category = Category.PERSONAL,
                    isArchived = archived,
                    deletedAt = deletedAt,
                )
                dao.insert(msg(1, thread = 1, archived = true))
                dao.insert(msg(2, thread = 1, archived = true))
                dao.insert(msg(3, thread = 2, archived = true))
                // Thread 3's newest message is not archived: the thread is back in the inbox.
                dao.insert(msg(4, thread = 3, archived = true))
                dao.insert(msg(5, thread = 3, archived = false))
                // Thread 4 is binned entirely: it represents nothing.
                dao.insert(msg(6, thread = 4, archived = true, deletedAt = 10L))

                assertThat(dao.observeArchivedSenders(limit = 20).first()).containsExactly("SENDER2", "SENDER1").inOrder()
                assertThat(dao.observeArchivedSenders(limit = 1).first()).containsExactly("SENDER2")
                assertThat(dao.observeArchivedCount().first()).isEqualTo(2)

                // Turning archiving off: every flag clears (stray ones on
                // older and binned messages included), and nothing is
                // deleted - every row is still there, binned or not.
                assertThat(dao.anyArchivedFlag()).isTrue()
                assertThat(dao.unarchiveAll()).isEqualTo(5)
                assertThat(dao.anyArchivedFlag()).isFalse()
                assertThat(dao.observeArchivedCount().first()).isEqualTo(0)
                assertThat(dao.observeArchivedSenders(limit = 20).first()).isEmpty()
                val ids = (1L..6L).map { dao.getById(it) }
                assertThat(ids.map { it?.isArchived }).containsExactly(false, false, false, false, false, false)
                assertThat(ids.single { it?.id == 6L }?.deletedAt).isEqualTo(10L)
                // A second pass finds nothing to change.
                assertThat(dao.unarchiveAll()).isEqualTo(0)
            } finally {
                db.close()
            }
        }
}
