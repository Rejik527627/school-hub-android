package ru.schoolhub.data

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "chat_messages")
data class ChatMessageEntity(
    @PrimaryKey val messageId: String,
    val roomId: String,
    val senderId: String,
    val nickname: String,
    val text: String,
    val timestamp: Long,
    val attachmentName: String? = null,
    val attachmentPath: String? = null,
    val attachmentMimeType: String? = null,
    val isImage: Boolean = false,
    val deliveryState: String = DELIVERY_PENDING
) {
    companion object {
        const val DELIVERY_PENDING = "pending"
        const val DELIVERY_SENT = "sent"
    }
}
