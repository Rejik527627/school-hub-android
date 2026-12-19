package ru.schoolhub.transport

import kotlinx.coroutines.flow.SharedFlow
import java.io.IOException

enum class TransportKind {
    BLUETOOTH,
    TCP
}

data class DiscoveredHost(
    val id: String,
    val name: String,
    val address: String,
    val kind: TransportKind,
    val roomId: String? = null
)

data class HotspotCredentials(val ssid: String, val password: String)

sealed interface TransportEvent {
    data class PeerConnected(val peerId: String) : TransportEvent
    data class PeerDisconnected(val peerId: String, val cause: String? = null) : TransportEvent
    data class LineReceived(val peerId: String, val line: String) : TransportEvent
    data class Failure(val message: String) : TransportEvent
}

interface Transport {
    val events: SharedFlow<TransportEvent>

    suspend fun startHost(roomId: String)
    suspend fun discover(timeoutMillis: Long = DEFAULT_DISCOVERY_TIMEOUT_MS): List<DiscoveredHost>
    suspend fun connect(host: DiscoveredHost)
    suspend fun send(peerId: String, line: String)
    suspend fun broadcast(line: String)
    suspend fun disconnect(peerId: String)
    suspend fun close()

    companion object {
        const val DEFAULT_DISCOVERY_TIMEOUT_MS = 5_000L
        const val BLUETOOTH_DISCOVERY_TIMEOUT_MS = 20_000L
        const val TCP_PORT = 8888
        const val DISCOVERY_PORT = 8889
    }
}

class TransportException(message: String, cause: Throwable? = null) : IOException(message, cause)
