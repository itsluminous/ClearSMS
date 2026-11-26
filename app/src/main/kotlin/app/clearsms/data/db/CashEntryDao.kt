package app.clearsms.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface CashEntryDao {
    @Query("SELECT * FROM cash_entries ORDER BY timestamp DESC, id DESC")
    fun observeAll(): Flow<List<CashEntryEntity>>

    @Query("SELECT * FROM cash_entries WHERE timestamp >= :from AND timestamp < :to ORDER BY timestamp DESC, id DESC")
    fun observeBetween(
        from: Long,
        to: Long,
    ): Flow<List<CashEntryEntity>>

    @Query("SELECT * FROM cash_entries ORDER BY timestamp DESC, id DESC")
    suspend fun getAll(): List<CashEntryEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insert(entry: CashEntryEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(entries: List<CashEntryEntity>)

    @Update
    suspend fun update(entry: CashEntryEntity)

    @Delete
    suspend fun delete(entry: CashEntryEntity)

    @Query("SELECT * FROM cash_entries WHERE sourceTransactionId = :transactionId LIMIT 1")
    suspend fun findBySourceTransactionId(transactionId: Long): CashEntryEntity?

    @Query("DELETE FROM cash_entries")
    suspend fun deleteAll()

    @Query("SELECT * FROM cash_atm_dismissed ORDER BY dismissedAt DESC")
    fun observeDismissed(): Flow<List<CashAtmDismissedEntity>>

    @Query("SELECT * FROM cash_atm_dismissed")
    suspend fun getDismissed(): List<CashAtmDismissedEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun dismiss(entity: CashAtmDismissedEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertDismissed(entities: List<CashAtmDismissedEntity>)

    @Query("DELETE FROM cash_atm_dismissed")
    suspend fun deleteDismissed()
}
