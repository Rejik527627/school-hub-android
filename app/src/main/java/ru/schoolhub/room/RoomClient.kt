package ru.schoolhub.room

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import org.json.JSONException
import ru.schoolhub.protocol.JsonCodec
import ru.schoolhub.protocol.Message
import ru.schoolhub.protocol.UserInfo
import ru.schoolhub.transport.DiscoveredHost
import ru.schoolhub.transport.Transport
import ru.schoolhub.transport.TransportEvent
import ru.schoolhub.transport.TransportException
import ru.schoolhub.transport.TransportKind
import java.util.concurrent.atomic.AtomicLong

class RoomClient(
    private val transport: Transport,
    private val host: DiscoveredHost,
    private val pin: String,
    private val self: UserInfo
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutableState = MutableStateFlow(
        RoomState(
            status = RoomConnectionStatus.CONNECTING,
            isHost = false,
            transportKind = host.kind,
            users = listOf(self)
        )
    )
    private val mutableMessages = MutableSharedFlow<Message>(extraBufferCapacity = 128)
    private var eventJob: Job? = null
    private var reconnectJob: Job? = null
    private var connectJob: Job? = null
    private var heartbeatJob: Job? = null
    private val lastHostActivity = AtomicLong(0L)
    private var welcome: CompletableDeferred<Message.Welcome>? = null
    @Volatile
    private var peerId: String = clientPeerId(host)
    @Volatile
    private var authenticated = false
    @Volatile
    private var explicitlyClosed = false

    val state: StateFlow<RoomState> = mutableState.asStateFlow()
    val messages: SharedFlow<Message> = mutableMessages.asSharedFlow()

    fun start() {
        if (eventJob != null) return
        eventJob = scope.launch(start = CoroutineStart.UNDISPATCHED) {
            transport.events.collect { event ->
                when (event) {
                    is TransportEvent.LineReceived -> if (event.peerId == peerId) handleLine(event.line)
                    is TransportEvent.PeerDisconnected -> if (event.peerId == peerId) onDisconnected(event.cause)
                    is TransportEvent.Failure -> {
                        mutableState.value = mutableState.value.copy(error = event.message)
                    }

                    is TransportEvent.PeerConnected -> Unit
                }
            }
        }
        heartbeatJob = scope.launch {
            while (true) {
                delay(HEARTBEAT_INTERVAL_MS)
                if (!authenticated) continue
                val now = System.currentTimeMillis()
                if (now - lastHostActivity.get() > HEARTBEAT_TIMEOUT_MS) {
                    onDisconnected("Нет связи с хостом")
                    continue
                }
                try {
                    transport.send(peerId, JsonCodec.encode(Message.Heartbeat(self.deviceId, now)))
                } catch (error: TransportException) {
                    onDisconnected(error.message)
                }
            }
        }
        connectJob = scope.launch { connectWithRetry(isReconnect = false) }
    }

    suspend fun send(message: Message) {
        if (!authenticated) throw TransportException("Комната ещё не подключена")
        transport.send(peerId, JsonCodec.encode(message))
    }

    suspend fun reconnectManually() {
        if (mutableState.value.status == RoomConnectionStatus.CLOSED) {
            mutableState.value = mutableState.value.copy(error = "Хост закрыл комнату")
            return
        }
        reconnectJob?.cancel()
        reconnectJob = scope.launch { connectWithRetry(isReconnect = true) }
    }

    suspend fun close() {
        explicitlyClosed = true
        connectJob?.cancel()
        reconnectJob?.cancel()
        if (authenticated) {
            try {
                transport.send(
                    peerId,
                    JsonCodec.encode(Message.UserLeft(self.deviceId, System.currentTimeMillis(), self.deviceId))
                )
            } catch (_: TransportException) {
                // Closing the socket still informs the host that this client left.
            }
        }
        authenticated = false
        heartbeatJob?.cancel()
        eventJob?.cancel()
        transport.close()
        scope.cancel()
    }

    private suspend fun connectWithRetry(isReconnect: Boolean) {
        val waits = if (isReconnect) RETRY_BACKOFF_MS else listOf(0L) + RETRY_BACKOFF_MS
        var lastError = "Не удалось подключиться к комнате"
        for ((index, waitMillis) in waits.withIndex()) {
            if (explicitlyClosed) return
            if (waitMillis > 0) delay(waitMillis)
            mutableState.value = mutableState.value.copy(
                status = if (isReconnect) RoomConnectionStatus.RECONNECTING else RoomConnectionStatus.CONNECTING,
                reconnectAttempt = index + 1,
                error = null
            )
            try {
                connectOnce()
                return
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                lastError = error.message ?: lastError
                if (error is InvalidPinException) break
            }
        }
        mutableState.value = mutableState.value.copy(
            status = RoomConnectionStatus.RECONNECT_REQUIRED,
            reconnectAttempt = if (isReconnect) RETRY_BACKOFF_MS.size else 0,
            error = lastError
        )
    }

    private suspend fun connectOnce() {
        authenticated = false
        welcome = CompletableDeferred()
        transport.disconnect(peerId)
        transport.connect(host)
        peerId = clientPeerId(host)
        transport.send(
            peerId,
            JsonCodec.encode(
                Message.Hello(
                    from = self.deviceId,
                    ts = System.currentTimeMillis(),
                    pin = pin,
                    nickname = self.nickname
                )
            )
        )
        val message = withTimeout(HANDSHAKE_TIMEOUT_MS) { welcome!!.await() }
        authenticated = true
        lastHostActivity.set(System.currentTimeMillis())
        mutableState.value = mutableState.value.copy(
            status = RoomConnectionStatus.CONNECTED,
            roomId = message.roomId,
            users = message.users,
            error = null,
            reconnectAttempt = 0
        )
    }

    private suspend fun handleLine(line: String) {
        val message = try {
            JsonCodec.decode(line)
        } catch (error: JSONException) {
            mutableState.value = mutableState.value.copy(error = "Хост прислал некорректное сообщение")
            return
        } catch (error: IllegalArgumentException) {
            mutableState.value = mutableState.value.copy(error = error.message ?: "Некорректное сообщение")
            return
        }
        lastHostActivity.set(System.currentTimeMillis())
        when (message) {
            is Message.Welcome -> welcome?.complete(message)
            is Message.Reject -> {
                welcome?.completeExceptionally(
                    if (message.reason.contains("PIN", ignoreCase = true)) InvalidPinException(message.reason)
                    else TransportException(message.reason)
                )
                mutableState.value = mutableState.value.copy(error = message.reason)
            }
            is Message.Error -> {
                mutableState.value = mutableState.value.copy(error = message.reason)
                mutableMessages.emit(message)
            }
            is Message.HostLeft -> {
                authenticated = false
                heartbeatJob?.cancel()
                mutableState.value = mutableState.value.copy(
                    status = RoomConnectionStatus.CLOSED,
                    error = "Комната закрыта"
                )
                mutableMessages.emit(message)
            }
            is Message.UserJoined -> {
                mutableState.value = mutableState.value.copy(users = (mutableState.value.users + message.user).distinctBy { it.deviceId })
                mutableMessages.emit(message)
            }
            is Message.UserLeft -> {
                mutableState.value = mutableState.value.copy(
                    users = mutableState.value.users.filterNot { it.deviceId == message.deviceId }
                )
                mutableMessages.emit(message)
            }
            is Message.Heartbeat -> Unit
            else -> mutableMessages.emit(message)
        }
    }

    private suspend fun onDisconnected(cause: String?) {
        if (explicitlyClosed || mutableState.value.status == RoomConnectionStatus.CLOSED) return
        val hadConnection = authenticated
        authenticated = false
        if (hadConnection) {
            transport.disconnect(peerId)
            mutableState.value = mutableState.value.copy(
                status = RoomConnectionStatus.RECONNECTING,
                error = cause ?: "Связь с хостом потеряна"
            )
            if (reconnectJob?.isActive != true) {
                reconnectJob = scope.launch { connectWithRetry(isReconnect = true) }
            }
        }
    }

    private fun clientPeerId(host: DiscoveredHost): String =
        if (host.kind == TransportKind.TCP) "${host.address}:${Transport.TCP_PORT}" else host.address

    private class InvalidPinException(message: String) : IllegalStateException(message)

    companion object {
        private const val HANDSHAKE_TIMEOUT_MS = 15_000L
        private const val HEARTBEAT_INTERVAL_MS = 5_000L
        private const val HEARTBEAT_TIMEOUT_MS = 15_000L
        private val RETRY_BACKOFF_MS = listOf(1_000L, 3_000L, 9_000L)
    }
}
