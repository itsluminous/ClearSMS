package app.clearsms.data.repository

import app.clearsms.data.db.CashAtmDismissedEntity
import app.clearsms.data.db.CashEntryDao
import app.clearsms.data.db.CashEntryEntity
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

interface CashRepository {
    fun observeEntries(): Flow<List<CashEntryEntity>>

    fun observeEntriesBetween(
        from: Long,
        to: Long,
    ): Flow<List<CashEntryEntity>>

    fun observeDismissedTransactionIds(): Flow<Set<Long>>

    suspend fun insert(entry: CashEntryEntity): Long

    suspend fun update(entry: CashEntryEntity)

    suspend fun delete(entry: CashEntryEntity)

    suspend fun findBySourceMessageId(messageId: Long): CashEntryEntity?

    suspend fun dismissAtm(messageId: Long)
}

class CashRepositoryImpl
    @Inject
    constructor(
        private val dao: CashEntryDao,
    ) : CashRepository {
        override fun observeEntries(): Flow<List<CashEntryEntity>> = dao.observeAll()

        override fun observeEntriesBetween(
            from: Long,
            to: Long,
        ): Flow<List<CashEntryEntity>> = dao.observeBetween(from, to)

        override fun observeDismissedTransactionIds(): Flow<Set<Long>> =
            dao.observeDismissed().map { rows ->
                rows.mapTo(mutableSetOf()) {
                    it.messageId
                }
            }

        override suspend fun insert(entry: CashEntryEntity): Long = dao.insert(entry)

        override suspend fun update(entry: CashEntryEntity) = dao.update(entry)

        override suspend fun delete(entry: CashEntryEntity) = dao.delete(entry)

        override suspend fun findBySourceMessageId(messageId: Long): CashEntryEntity? = dao.findBySourceMessageId(messageId)

        override suspend fun dismissAtm(messageId: Long) = dao.dismiss(CashAtmDismissedEntity(messageId))
    }
