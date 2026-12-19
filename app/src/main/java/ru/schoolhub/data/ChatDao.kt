package ru.schoolhub.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ChatDao {
    @Query("SELECT * FROM chat_messages WHERE roomId = :roomId ORDER BY timestamp, messageId")
    fun observeRoom(roomId: String): Flow<List<ChatMessageEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(message: ChatMessageEntity)

    @Query("UPDATE chat_messages SET deliveryState = :state WHERE messageId = :messageId")
    suspend fun setDeliveryState(messageId: String, state: String)

    @Query("DELETE FROM chat_messages WHERE roomId = :roomId")
    suspend fun clearRoom(roomId: String)
}
