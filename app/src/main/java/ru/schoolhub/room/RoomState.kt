package ru.schoolhub.room

import ru.schoolhub.protocol.UserInfo
import ru.schoolhub.transport.TransportKind

enum class RoomConnectionStatus {
    IDLE,
    STARTING,
    WAITING,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    RECONNECT_REQUIRED,
    CLOSED,
    ERROR
}

data class RoomState(
    val status: RoomConnectionStatus = RoomConnectionStatus.IDLE,
    val roomId: String? = null,
    val pin: String? = null,
    val isHost: Boolean = false,
    val transportKind: TransportKind? = null,
    val users: List<UserInfo> = emptyList(),
    val error: String? = null,
    val reconnectAttempt: Int = 0,
    val hotspotSsid: String? = null,
    val hotspotPassword: String? = null,
    val hostAddresses: List<String> = emptyList(),
    val localDeviceId: String? = null
)
