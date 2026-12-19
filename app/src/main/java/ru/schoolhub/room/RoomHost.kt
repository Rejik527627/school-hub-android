package ru.schoolhub.room

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import org.json.JSONException
import ru.schoolhub.protocol.JsonCodec
import ru.schoolhub.protocol.Message
import ru.schoolhub.protocol.ProtocolException
import ru.schoolhub.protocol.UserInfo
import ru.schoolhub.transport.Transport
import ru.schoolhub.transport.TransportEvent
import ru.schoolhub.transport.TransportException
import java.util.concurrent.ConcurrentHashMap

sealed interface RoomHostEvent {
    data class UserJoined(val user: UserInfo) : RoomHostEvent
    data class UserLeft(val user: UserInfo) : RoomHostEvent
    data class MessageReceived(val user: UserInfo, val message: Message) : RoomHostEvent
    data class Failed(val message: String) : RoomHostEvent
}

class RoomHost(
    private val transport: Transport,
    private val roomId: String,
    val pin: String,
    private val host: UserInfo
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val peerUsers = ConcurrentHashMap<String, UserInfo>()
    private val lastActivity = ConcurrentHashMap<String, Long>()
    private val mutableUsers = MutableStateFlow(listOf(host))
    private val mutableEvents = MutableSharedFlow<RoomHostEvent>(extraBufferCapacity = 128)
    private var eventJob: Job? = null
    private var heartbeatJob: Job? = null

    val users: StateFlow<List<UserInfo>> = mutableUsers.asStateFlow()
    val events: SharedFlow<RoomHostEvent> = mutableEvents.asSharedFlow()

    suspend fun start() {
        eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.events.collect { event ->
                when (event) {
                    is TransportEvent.PeerConnected -> Unit
                    is TransportEvent.PeerDisconnected -> removePeer(event.peerId)
                    is TransportEvent.LineReceived -> handleLine(event.peerId, event.line)
                    is TransportEvent.Failure -> mutableEvents.emit(RoomHostEvent.Failed(event.message))
                }
            }
        }
        try {
            transport.startHost(roomId)
            heartbeatJob = scope.launch {
                while (true) {
                    delay(HEARTBEAT_INTERVAL_MS)
                    val now = System.currentTimeMillis()
                    peerUsers.keys.toList().forEach { peerId ->
                        val lastSeen = lastActivity[peerId] ?: now
                        if (now - lastSeen > HEARTBEAT_TIMEOUT_MS) {
                            removePeer(peerId)
                        } else {
                            try {
                                transport.send(
                                    peerId,
                                    JsonCodec.encode(Message.Heartbeat(host.deviceId, now))
                                )
                            } catch (_: TransportException) {
                                removePeer(peerId)
                            }
                        }
                    }
                }
            }
        } catch (error: Exception) {
            eventJob?.cancel()
            eventJob = null
            throw error
        }
    }

    suspend fun sendToAll(message: Message, exceptDeviceId: String? = null) {
        val line = JsonCodec.encode(message)
        peerUsers.entries.toList().forEach { (peerId, user) ->
            if (user.deviceId == exceptDeviceId) return@forEach
            try {
                transport.send(peerId, line)
            } catch (error: TransportException) {
                removePeer(peerId)
            }
        }
    }

    suspend fun sendToUser(deviceId: String, message: Message) {
        val peerId = peerUsers.entries.firstOrNull { it.value.deviceId == deviceId }?.key
            ?: throw TransportException("Участник больше не подключён")
        transport.send(peerId, JsonCodec.encode(message))
    }

    suspend fun close() {
        try {
            sendToAll(Message.HostLeft(host.deviceId, System.currentTimeMillis()))
        } finally {
            eventJob?.cancel()
            heartbeatJob?.cancel()
            peerUsers.keys.toList().forEach { transport.disconnect(it) }
            transport.close()
            scope.cancel()
        }
    }

    private suspend fun handleLine(peerId: String, line: String) {
        val message = try {
            JsonCodec.decode(line)
        } catch (error: IllegalArgumentException) {
            if (peerUsers[peerId] == null) {
                reject(peerId, "Некорректное сообщение")
            } else {
                sendError(peerId, error.message ?: "Некорректное сообщение")
            }
            return
        } catch (error: JSONException) {
            if (peerUsers[peerId] == null) reject(peerId, "Некорректное JSON-сообщение")
            else sendError(peerId, "Некорректное JSON-сообщение")
            return
        }

        val authenticatedUser = peerUsers[peerId]
        if (authenticatedUser == null) {
            if (message !is Message.Hello) {
                reject(peerId, "Сначала выполните вход в комнату")
                return
            }
            acceptHello(peerId, message)
            return
        }

        if (message.from != authenticatedUser.deviceId || message is Message.Hello) {
            sendError(peerId, "Недопустимый отправитель")
            removePeer(peerId)
            transport.disconnect(peerId)
            return
        }
        lastActivity[peerId] = System.currentTimeMillis()
        if (message is Message.Heartbeat) return
        if (message is Message.UserLeft) {
            removePeer(peerId)
            transport.disconnect(peerId)
            return
        }
        val normalized = if (message is Message.Chat) {
            message.copy(nickname = authenticatedUser.nickname)
        } else {
            message
        }
        mutableEvents.emit(RoomHostEvent.MessageReceived(authenticatedUser, normalized))
    }

    private suspend fun acceptHello(peerId: String, hello: Message.Hello) {
        if (hello.pin != pin) {
            reject(peerId, "Неверный PIN")
            return
        }
        val nickname = hello.nickname.trim().take(24)
        if (hello.from.isBlank() || nickname.isBlank()) {
            reject(peerId, "Укажите устройство и никнейм")
            return
        }
        val oldPeer = peerUsers.entries.firstOrNull { it.value.deviceId == hello.from }
        if (oldPeer != null) {
            if (oldPeer.key == peerId) {
                reject(peerId, "Это устройство уже подключено")
                return
            }
            removePeer(oldPeer.key)
            transport.disconnect(oldPeer.key)
        }

        val user = UserInfo(hello.from, nickname)
        peerUsers[peerId] = user
        lastActivity[peerId] = System.currentTimeMillis()
        mutableUsers.value = mutableUsers.value + user
        try {
            transport.send(
                peerId,
                JsonCodec.encode(
                    Message.Welcome(
                        from = host.deviceId,
                        ts = System.currentTimeMillis(),
                        roomId = roomId,
                        users = mutableUsers.value
                    )
                )
            )
            sendToAll(
                Message.UserJoined(host.deviceId, System.currentTimeMillis(), user),
                exceptDeviceId = user.deviceId
            )
            mutableEvents.emit(RoomHostEvent.UserJoined(user))
        } catch (error: TransportException) {
            removePeer(peerId)
        }
    }

    private suspend fun reject(peerId: String, reason: String) {
        try {
            transport.send(
                peerId,
                JsonCodec.encode(Message.Reject(host.deviceId, System.currentTimeMillis(), reason))
            )
        } catch (_: TransportException) {
            // The peer may have already disconnected.
        }
        transport.disconnect(peerId)
    }

    private suspend fun sendError(peerId: String, reason: String) {
        try {
            transport.send(
                peerId,
                JsonCodec.encode(Message.Error(host.deviceId, System.currentTimeMillis(), reason))
            )
        } catch (_: TransportException) {
            // The peer may have already disconnected.
        }
    }

    private suspend fun removePeer(peerId: String) {
        val user = peerUsers.remove(peerId) ?: return
        lastActivity.remove(peerId)
        mutableUsers.value = mutableUsers.value.filterNot { it.deviceId == user.deviceId }
        sendToAll(Message.UserLeft(host.deviceId, System.currentTimeMillis(), user.deviceId))
        mutableEvents.emit(RoomHostEvent.UserLeft(user))
    }

    companion object {
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val HEARTBEAT_TIMEOUT_MS = 15_000L
    }
}
