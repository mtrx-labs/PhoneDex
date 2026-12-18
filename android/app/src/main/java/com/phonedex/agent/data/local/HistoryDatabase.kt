package com.phonedex.agent.data.local

import androidx.room.Dao
import androidx.room.Database
import androidx.room.Entity
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.PrimaryKey
import androidx.room.Query
import androidx.room.RoomDatabase
import kotlinx.coroutines.flow.Flow

@Entity(tableName = "conversation_turns")
data class ConversationTurnEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val sessionId: String,
    val speaker: String,
    val text: String,
    val timestampMs: Long
)

@Entity(tableName = "execution_records")
data class ExecutionRecordEntity(
    @PrimaryKey val id: String,
    val sessionId: String,
    val category: String,
    val title: String,
    val details: String,
    val foregroundApp: String?,
    val screenVersion: Long?,
    val policyDecision: String?,
    val success: Boolean?,
    val timestampMs: Long
)

@Dao
interface HistoryDao {
    @Query("SELECT * FROM conversation_turns ORDER BY timestampMs DESC LIMIT 200")
    fun observeConversations(): Flow<List<ConversationTurnEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertTurn(turn: ConversationTurnEntity)

    @Query("DELETE FROM conversation_turns")
    suspend fun clearConversations()

    @Query("SELECT * FROM execution_records ORDER BY timestampMs DESC LIMIT 300")
    fun observeExecutions(): Flow<List<ExecutionRecordEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertExecution(record: ExecutionRecordEntity)

    @Query("DELETE FROM execution_records")
    suspend fun clearExecutions()
}

@Database(
    entities = [ConversationTurnEntity::class, ExecutionRecordEntity::class],
    version = 1,
    exportSchema = false
)
abstract class HistoryDatabase : RoomDatabase() {
    abstract fun historyDao(): HistoryDao
}
