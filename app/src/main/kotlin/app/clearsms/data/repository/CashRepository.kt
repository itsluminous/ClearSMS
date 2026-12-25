package app.clearsms.data.repository

import app.clearsms.data.db.CashEntryDao
import app.clearsms.data.db.CashEntryEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject

interface CashRepository {
    fun observeEntries(): Flow<List<CashEntryEntity>>

    suspend fun insert(entry: CashEntryEntity): Long

    suspend fun update(entry: CashEntryEntity)

    suspend fun delete(entry: CashEntryEntity)
}

class CashRepositoryImpl
    @Inject
    constructor(
        private val dao: CashEntryDao,
    ) : CashRepository {
        override fun observeEntries(): Flow<List<CashEntryEntity>> = dao.observeAll()

        override suspend fun insert(entry: CashEntryEntity): Long = dao.insert(entry)

        override suspend fun update(entry: CashEntryEntity) = dao.update(entry)

        override suspend fun delete(entry: CashEntryEntity) = dao.delete(entry)
    }
