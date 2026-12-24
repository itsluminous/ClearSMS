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

    @Query("DELETE FROM cash_entries")
    suspend fun deleteAll()
}
