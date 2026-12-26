package app.clearsms.data.repository

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import app.clearsms.data.backup.RoomUserRuleStore
import app.clearsms.data.backup.SettingsBackupManager
import app.clearsms.data.db.ClearSmsDatabase
import app.clearsms.data.db.MessageEntity
import app.clearsms.data.prefs.SettingsRepositoryImpl
import app.clearsms.data.rules.RuleImporter
import app.clearsms.domain.model.Category
import app.clearsms.testing.FakeMessageRepository
import app.clearsms.testing.FakeSettingsRepository
import app.clearsms.testing.InMemoryPreferencesDataStore
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/**
 * Archiving off means nothing stays archived ([ArchivingReconciler]), and
 * the switch's old meaning ("hide the pull-down row", stored as
 * `archived_inbox_row` in v0.27.0) never turns archiving off.
 */
@RunWith(RobolectricTestRunner::class)
class ArchivingReconcilerTest {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)

    private fun archived(id: Long) =
        MessageEntity(
            id = id,
            threadId = id,
            sender = "SYNTH$id",
            normalizedSender = "SYNTH$id",
            body = "synthetic archived body $id",
            timestamp = 1_000 * id,
            category = Category.PROMOTIONAL,
            isRead = true,
            isArchived = true,
        )

    @Test
    fun `with archiving off, archived conversations go back to the inbox`() =
        runBlocking {
            val settings = FakeSettingsRepository().apply { archivingEnabled.value = false }
            val messages = FakeMessageRepository().apply { archived.value = listOf(archived(1), archived(2)) }

            assertThat(ArchivingReconciler(settings, messages, scope).reconcile()).isEqualTo(2)
            assertThat(messages.archived.value).isEmpty()
        }

    @Test
    fun `with archiving on nothing is written`() =
        runBlocking {
            val on = FakeSettingsRepository()
            val withArchive = FakeMessageRepository().apply { archived.value = listOf(archived(1)) }
            assertThat(ArchivingReconciler(on, withArchive, scope).reconcile()).isEqualTo(0)
            assertThat(withArchive.unarchiveAllCalls).isEqualTo(0)
            assertThat(withArchive.archived.value).hasSize(1)
        }

    @Test
    fun `at app start with archiving off the archive is emptied`() {
        val settings = FakeSettingsRepository().apply { archivingEnabled.value = false }
        val messages = FakeMessageRepository().apply { archived.value = listOf(archived(1)) }

        // The scope is Unconfined: onAppStart's launch runs to completion here.
        ArchivingReconciler(settings, messages, scope).onAppStart()

        assertThat(messages.archived.value).isEmpty()
    }

    @Test
    fun `stray flags under a thread's newest message are cleared too, so the thread cannot hide later`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val dao = db.messageDao()
                // Thread 1: an older archived message, then a newer one that arrived unarchived.
                dao.insert(archived(1).copy(threadId = 1, timestamp = 1_000))
                dao.insert(archived(2).copy(threadId = 1, timestamp = 2_000, isArchived = false))
                assertThat(dao.observeArchivedCount().first()).isEqualTo(0)
                val settings = FakeSettingsRepository().apply { archivingEnabled.value = false }
                val repo =
                    object : FakeMessageRepository() {
                        override fun observeArchivedCount() = dao.observeArchivedCount()

                        override suspend fun unarchiveAll(): Int = dao.unarchiveAll()

                        override suspend fun anyArchivedFlag(): Boolean = dao.anyArchivedFlag()
                    }

                ArchivingReconciler(settings, repo, scope).reconcile()

                // Deleting the newest message must not leave the thread archived.
                dao.deleteById(2)
                assertThat(dao.observeArchivedCount().first()).isEqualTo(0)
                assertThat(dao.getById(1)?.isArchived).isFalse()
            } finally {
                db.close()
            }
        }

    @Test
    fun `a v0_27 'hide the row' preference does not turn archiving off`() =
        runBlocking {
            val store = InMemoryPreferencesDataStore()
            store.edit { it[booleanPreferencesKey("archived_inbox_row")] = false }

            assertThat(SettingsRepositoryImpl(store).archivingEnabled.first()).isTrue()
        }

    @Test
    fun `an old settings file's archived_inbox_row is skipped and leaves archiving on`() =
        runBlocking {
            val context = ApplicationProvider.getApplicationContext<Context>()
            val db = Room.inMemoryDatabaseBuilder(context, ClearSmsDatabase::class.java).allowMainThreadQueries().build()
            try {
                val json = Json { ignoreUnknownKeys = true }

                fun manager(store: InMemoryPreferencesDataStore) =
                    SettingsBackupManager(
                        store,
                        json,
                        appVersion = "test",
                        userRules = RoomUserRuleStore(db),
                        ruleImporter = RuleImporter(json),
                    )

                // A file from a device with the switch off, the old key spliced
                // back in: what a v0.27.0 "hide the row" backup carried.
                val oldDevice = InMemoryPreferencesDataStore()
                SettingsRepositoryImpl(oldDevice).setArchivingEnabled(false)
                val out = java.io.ByteArrayOutputStream()
                manager(oldDevice).exportTo(out)
                val file = out.toString(Charsets.UTF_8.name())
                assertThat(file).contains("\"archiving_enabled\"")
                val oldFile = file.replaceFirst("\"archiving_enabled\"", "\"archived_inbox_row\"")

                val store = InMemoryPreferencesDataStore()
                val result = manager(store).importFrom(oldFile.byteInputStream())

                assertThat(result.skipped).isAtLeast(1)
                assertThat(SettingsRepositoryImpl(store).archivingEnabled.first()).isTrue()
            } finally {
                db.close()
            }
        }
}
