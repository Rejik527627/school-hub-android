package ru.schoolhub.protocol

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

object JsonCodec {
    fun encode(message: Message): String {
        val payload = when (message) {
            is Message.Hello -> JSONObject()
                .put("pin", message.pin)
                .put("nickname", message.nickname)

            is Message.Welcome -> JSONObject()
                .put("roomId", message.roomId)
                .put("users", JSONArray().apply { message.users.forEach { put(it.toJson()) } })

            is Message.Reject -> JSONObject().put("reason", message.reason)
            is Message.Error -> JSONObject().put("reason", message.reason)
            is Message.UserJoined -> JSONObject().put("user", message.user.toJson())
            is Message.UserLeft -> JSONObject().put("deviceId", message.deviceId)
            is Message.HostLeft, is Message.NewGame, is Message.Heartbeat -> JSONObject()

            is Message.Chat -> JSONObject()
                .put("messageId", message.messageId)
                .put("nickname", message.nickname)
                .put("text", message.text)

            is Message.Typing -> JSONObject().put("isTyping", message.isTyping)

            is Message.FileStart -> JSONObject()
                .put("transferId", message.transferId)
                .put("name", message.name)
                .put("mimeType", message.mimeType)
                .put("size", message.size)
                .put("isImage", message.isImage)

            is Message.FileChunk -> JSONObject()
                .put("transferId", message.transferId)
                .put("index", message.index)
                .put("total", message.total)
                .put("data", message.dataBase64)

            is Message.FileEnd -> JSONObject().put("transferId", message.transferId)
            is Message.FileCancel -> JSONObject()
                .put("transferId", message.transferId)
                .put("reason", message.reason ?: JSONObject.NULL)

            is Message.Insert -> JSONObject()
                .put("afterId", message.afterId.toJsonOrNull())
                .put("newId", message.newId.toJson())
                .put("char", message.char)

            is Message.Delete -> JSONObject().put("id", message.id.toJson())

            is Message.Snapshot -> JSONObject()
                .put("chars", JSONArray().apply { message.chars.forEach { put(it.toJson()) } })
                .put("headId", message.headId.toJson())

            is Message.Cursor -> JSONObject().put("id", message.id.toJsonOrNull())
            is Message.Move -> JSONObject().put("cell", message.cell)

            is Message.GameState -> JSONObject()
                .put("board", JSONArray(message.board))
                .put("turn", message.turn ?: JSONObject.NULL)
                .put("winner", message.winner ?: JSONObject.NULL)
                .put("playerOneId", message.playerOneId ?: JSONObject.NULL)
                .put("playerTwoId", message.playerTwoId ?: JSONObject.NULL)
        }

        val type = when (message) {
            is Message.Hello -> "HELLO"
            is Message.Welcome -> "WELCOME"
            is Message.Reject -> "REJECT"
            is Message.Error -> "ERROR"
            is Message.UserJoined -> "USER_JOINED"
            is Message.UserLeft -> "USER_LEFT"
            is Message.HostLeft -> "HOST_LEFT"
            is Message.Chat -> "CHAT"
            is Message.Typing -> "TYPING"
            is Message.FileStart -> "FILE_START"
            is Message.FileChunk -> "FILE_CHUNK"
            is Message.FileEnd -> "FILE_END"
            is Message.FileCancel -> "FILE_CANCEL"
            is Message.Insert -> "INSERT"
            is Message.Delete -> "DELETE"
            is Message.Snapshot -> "SNAPSHOT"
            is Message.Cursor -> "CURSOR"
            is Message.Move -> "MOVE"
            is Message.NewGame -> "NEW_GAME"
            is Message.GameState -> "GAME_STATE"
            is Message.Heartbeat -> "HEARTBEAT"
        }

        return JSONObject()
            .put("type", type)
            .put("from", message.from)
            .put("ts", message.ts)
            .put("payload", payload)
            .toString()
    }

    fun decode(line: String): Message {
        try {
            val envelope = JSONObject(line)
            val type = envelope.getString("type")
            val from = envelope.getString("from")
            val ts = envelope.getLong("ts")
            val payload = envelope.getJSONObject("payload")

            return when (type) {
                "HELLO" -> Message.Hello(from, ts, payload.getString("pin"), payload.getString("nickname"))
                "WELCOME" -> Message.Welcome(
                    from,
                    ts,
                    payload.getString("roomId"),
                    payload.getJSONArray("users").toList { it.toUserInfo() }
                )
                "REJECT" -> Message.Reject(from, ts, payload.getString("reason"))
                "ERROR" -> Message.Error(from, ts, payload.getString("reason"))
                "USER_JOINED" -> Message.UserJoined(from, ts, payload.getJSONObject("user").toUserInfo())
                "USER_LEFT" -> Message.UserLeft(from, ts, payload.getString("deviceId"))
                "HOST_LEFT" -> Message.HostLeft(from, ts)
                "CHAT" -> Message.Chat(
                    from,
                    ts,
                    payload.getString("messageId"),
                    payload.getString("nickname"),
                    payload.getString("text")
                )
                "TYPING" -> Message.Typing(from, ts, payload.getBoolean("isTyping"))
                "FILE_START" -> Message.FileStart(
                    from,
                    ts,
                    payload.getString("transferId"),
                    payload.getString("name"),
                    payload.getString("mimeType"),
                    payload.getLong("size"),
                    payload.getBoolean("isImage")
                )
                "FILE_CHUNK" -> Message.FileChunk(
                    from,
                    ts,
                    payload.getString("transferId"),
                    payload.getInt("index"),
                    payload.getInt("total"),
                    payload.getString("data")
                )
                "FILE_END" -> Message.FileEnd(from, ts, payload.getString("transferId"))
                "FILE_CANCEL" -> Message.FileCancel(
                    from,
                    ts,
                    payload.getString("transferId"),
                    payload.optStringOrNull("reason")
                )
                "INSERT" -> Message.Insert(
                    from,
                    ts,
                    payload.optJSONObject("afterId")?.toCharId(),
                    payload.getJSONObject("newId").toCharId(),
                    payload.getString("char")
                )
                "DELETE" -> Message.Delete(from, ts, payload.getJSONObject("id").toCharId())
                "SNAPSHOT" -> Message.Snapshot(
                    from,
                    ts,
                    payload.getJSONArray("chars").toList { it.toSnapshotChar() },
                    payload.getJSONObject("headId").toCharId()
                )
                "CURSOR" -> Message.Cursor(from, ts, payload.optJSONObject("id")?.toCharId())
                "MOVE" -> Message.Move(from, ts, payload.getInt("cell"))
                "NEW_GAME" -> Message.NewGame(from, ts)
                "GAME_STATE" -> Message.GameState(
                    from = from,
                    ts = ts,
                    board = payload.getJSONArray("board").toIntList(),
                    turn = payload.optStringOrNull("turn"),
                    winner = payload.optStringOrNull("winner"),
                    playerOneId = payload.optStringOrNull("playerOneId"),
                    playerTwoId = payload.optStringOrNull("playerTwoId")
                )
                "HEARTBEAT" -> Message.Heartbeat(from, ts)
                else -> throw ProtocolException("Неизвестный тип сообщения: $type")
            }
        } catch (error: ProtocolException) {
            throw error
        } catch (error: JSONException) {
            throw ProtocolException("Некорректное JSON-сообщение", error)
        } catch (error: IllegalArgumentException) {
            throw ProtocolException("Некорректные данные сообщения", error)
        }
    }

    private fun UserInfo.toJson(): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("nickname", nickname)

    private fun JSONObject.toUserInfo(): UserInfo =
        UserInfo(getString("deviceId"), getString("nickname"))

    private fun CharId.toJson(): JSONObject = JSONObject()
        .put("deviceId", deviceId)
        .put("counter", counter)

    private fun CharId?.toJsonOrNull(): Any = this?.toJson() ?: JSONObject.NULL

    private fun JSONObject.toCharId(): CharId = CharId(getString("deviceId"), getLong("counter"))

    private fun SnapshotChar.toJson(): JSONObject = JSONObject()
        .put("id", id.toJson())
        .put("char", char)
        .put("deleted", deleted)
        .put("afterId", afterId.toJsonOrNull())

    private fun JSONObject.toSnapshotChar(): SnapshotChar =
        SnapshotChar(
            id = getJSONObject("id").toCharId(),
            char = getString("char"),
            deleted = getBoolean("deleted"),
            afterId = optJSONObject("afterId")?.toCharId()
        )

    private fun JSONObject.optStringOrNull(key: String): String? {
        val value = opt(key)
        return if (value == null || value === JSONObject.NULL) null else value.toString()
    }

    private inline fun <T> JSONArray.toList(convert: (JSONObject) -> T): List<T> =
        (0 until length()).map { index -> convert(getJSONObject(index)) }

    private fun JSONArray.toIntList(): List<Int> =
        (0 until length()).map { index -> getInt(index) }
}

class ProtocolException(message: String, cause: Throwable? = null) : IllegalArgumentException(message, cause)
