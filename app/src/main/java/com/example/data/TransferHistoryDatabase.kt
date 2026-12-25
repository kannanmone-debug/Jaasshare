package com.example.data

import android.content.Context
import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "transfer_history")
data class TransferHistoryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fileName: String,
    val fileSizeBytes: Long,
    val mimeType: String,
    val direction: String, // "SENT" or "RECEIVED"
    val peerName: String,
    val peerDeviceType: String, // "MOBILE", "TABLET", or "TV"
    val connectionMethod: String,
    val status: String, // "COMPLETED", "FAILED", "CANCELLED"
    val sha256Hex: String,
    val sha256Verified: Boolean,
    val encrypted: Boolean,
    val savedUri: String?,
    val averageSpeedBps: Long,
    val timestampMillis: Long = System.currentTimeMillis(),
    val errorMessage: String? = null,
    val startTimeMillis: Long = 0L,
    val completedTimeMillis: Long = 0L,
    val activeDurationMillis: Long = 0L,
    val totalDurationMillis: Long = 0L,
    val peakSpeedBps: Long = 0L
)

@Dao
interface TransferHistoryDao {
    @Query("SELECT * FROM transfer_history ORDER BY timestampMillis DESC")
    fun getAllHistory(): Flow<List<TransferHistoryEntity>>

    @Query("SELECT * FROM transfer_history WHERE direction = :direction ORDER BY timestampMillis DESC")
    fun getHistoryByDirection(direction: String): Flow<List<TransferHistoryEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(entry: TransferHistoryEntity): Long

    @Query("DELETE FROM transfer_history WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM transfer_history")
    suspend fun clearAll()
}

@Database(
    entities = [TransferHistoryEntity::class],
    version = 2,
    exportSchema = false
)
abstract class JaasShareDatabase : RoomDatabase() {
    abstract fun transferHistoryDao(): TransferHistoryDao

    companion object {
        val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE transfer_history ADD COLUMN startTimeMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transfer_history ADD COLUMN completedTimeMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transfer_history ADD COLUMN activeDurationMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transfer_history ADD COLUMN totalDurationMillis INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE transfer_history ADD COLUMN peakSpeedBps INTEGER NOT NULL DEFAULT 0")
            }
        }

        @Volatile
        private var INSTANCE: JaasShareDatabase? = null

        fun getInstance(context: Context): JaasShareDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: Room.databaseBuilder(
                    context.applicationContext,
                    JaasShareDatabase::class.java,
                    "jaas_share_local.db"
                ).addMigrations(MIGRATION_1_2)
                    .fallbackToDestructiveMigration(dropAllTables = true)
                    .build()
                    .also { INSTANCE = it }
            }
        }
    }
}

class TransferHistoryRepository(private val dao: TransferHistoryDao) {
    val allHistory: Flow<List<TransferHistoryEntity>> = dao.getAllHistory()

    fun getByDirection(direction: String): Flow<List<TransferHistoryEntity>> =
        dao.getHistoryByDirection(direction)

    suspend fun recordTransfer(entry: TransferHistoryEntity): Long = dao.insert(entry)

    suspend fun deleteEntry(id: Long) = dao.deleteById(id)

    suspend fun clearHistory() = dao.clearAll()
}
