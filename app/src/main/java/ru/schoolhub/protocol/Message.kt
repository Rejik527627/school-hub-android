package ru.schoolhub.protocol

data class UserInfo(
    val deviceId: String,
    val nickname: String
)

data class CharId(
    val deviceId: String,
    val counter: Long
)

data class SnapshotChar(
    val id: CharId,
    val char: String,
    val deleted: Boolean,
    val afterId: CharId?
)

sealed class Message {
    abstract val from: String
    abstract val ts: Long

    data class Hello(
        override val from: String,
        override val ts: Long,
        val pin: String,
        val nickname: String
    ) : Message()

    data class Welcome(
        override val from: String,
        override val ts: Long,
        val roomId: String,
        val users: List<UserInfo>
    ) : Message()

    data class Reject(
        override val from: String,
        override val ts: Long,
        val reason: String
    ) : Message()

    data class Error(
        override val from: String,
        override val ts: Long,
        val reason: String
    ) : Message()

    data class UserJoined(
        override val from: String,
        override val ts: Long,
        val user: UserInfo
    ) : Message()

    data class UserLeft(
        override val from: String,
        override val ts: Long,
        val deviceId: String
    ) : Message()

    data class HostLeft(
        override val from: String,
        override val ts: Long
    ) : Message()

    data class Chat(
        override val from: String,
        override val ts: Long,
        val messageId: String,
        val nickname: String,
        val text: String
    ) : Message()

    data class Typing(
        override val from: String,
        override val ts: Long,
        val isTyping: Boolean
    ) : Message()

    data class FileStart(
        override val from: String,
        override val ts: Long,
        val transferId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val isImage: Boolean
    ) : Message()

    data class FileChunk(
        override val from: String,
        override val ts: Long,
        val transferId: String,
        val index: Int,
        val total: Int,
        val dataBase64: String
    ) : Message()

    data class FileEnd(
        override val from: String,
        override val ts: Long,
        val transferId: String
    ) : Message()

    data class FileCancel(
        override val from: String,
        override val ts: Long,
        val transferId: String,
        val reason: String?
    ) : Message()

    data class Insert(
        override val from: String,
        override val ts: Long,
        val afterId: CharId?,
        val newId: CharId,
        val char: String
    ) : Message()

    data class Delete(
        override val from: String,
        override val ts: Long,
        val id: CharId
    ) : Message()

    data class Snapshot(
        override val from: String,
        override val ts: Long,
        val chars: List<SnapshotChar>,
        val headId: CharId
    ) : Message()

    data class Cursor(
        override val from: String,
        override val ts: Long,
        val id: CharId?
    ) : Message()

    data class Move(
        override val from: String,
        override val ts: Long,
        val cell: Int
    ) : Message()

    data class NewGame(
        override val from: String,
        override val ts: Long
    ) : Message()

    data class GameState(
        override val from: String,
        override val ts: Long,
        val board: List<Int>,
        val turn: String?,
        val winner: String?,
        val playerOneId: String?,
        val playerTwoId: String?
    ) : Message()

    data class Heartbeat(
        override val from: String,
        override val ts: Long
    ) : Message()
}
