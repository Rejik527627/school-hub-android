package ru.schoolhub.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.schoolhub.HubApplication
import ru.schoolhub.protocol.CharId
import ru.schoolhub.room.RoomCoordinator
import ru.schoolhub.transport.DiscoveredHost
import ru.schoolhub.transport.TransportKind

class HubViewModel(application: Application) : AndroidViewModel(application) {
    val rooms: RoomCoordinator = (application as HubApplication).graph.rooms

    private val mutableNickname = MutableStateFlow("")
    private val mutableError = MutableStateFlow<String?>(null)
    private val mutableDiscovering = MutableStateFlow(false)
    private val mutableDarkTheme = MutableStateFlow(false)
    private val discoveryMutex = Mutex()
    val nickname: StateFlow<String> = mutableNickname.asStateFlow()
    val error: StateFlow<String?> = mutableError.asStateFlow()
    val discovering: StateFlow<Boolean> = mutableDiscovering.asStateFlow()
    val darkTheme: StateFlow<Boolean> = mutableDarkTheme.asStateFlow()
    private val nicknameStore = (application as HubApplication).graph.nicknameStore

    private var stopTypingJob: Job? = null
    private var typingSent = false

    init {
        viewModelScope.launch {
            mutableNickname.value = nicknameStore.nickname.first()
            mutableDarkTheme.value = nicknameStore.darkTheme.first()
        }
    }

    fun setNickname(value: String) {
        mutableNickname.value = value.take(24)
    }

    fun clearError() {
        mutableError.value = null
    }

    fun showError(message: String) {
        mutableError.value = message
    }

    fun toggleTheme() = launchSafely {
        val enabled = !mutableDarkTheme.value
        nicknameStore.setDarkTheme(enabled)
        mutableDarkTheme.value = enabled
    }

    fun discover(kind: TransportKind) = launchSafely { scanRooms(kind) }

    fun connectWifi(ssid: String, password: String) = launchSafely {
        val connected = rooms.connectToWifi(ssid.trim(), password)
        if (connected) scanRooms(TransportKind.TCP)
        else mutableError.value = "Подключитесь к точке доступа в настройках Wi-Fi, затем нажмите «Найти комнаты»."
    }

    fun createRoom(
        kind: TransportKind,
        hotspotSsid: String = "",
        hotspotPassword: String = "",
        useSystemHotspot: Boolean = true
    ) = launchSafely {
        rooms.createRoom(
            kind,
            mutableNickname.value,
            hotspotSsid,
            hotspotPassword,
            useSystemHotspot
        )
    }

    fun joinRoom(
        host: DiscoveredHost,
        pin: String
    ) = launchSafely {
        rooms.joinRoom(
            discoveredHost = host,
            pin = pin,
            nickname = mutableNickname.value
        )
    }

    fun sendText(text: String) = launchSafely {
        rooms.sendText(text)
        stopTyping()
    }

    fun sendAttachment(uri: Uri, name: String, mimeType: String, isImage: Boolean) {
        try {
            rooms.sendAttachment(uri, name, mimeType, isImage)
        } catch (error: Exception) {
            mutableError.value = error.message ?: "Не удалось отправить вложение"
        }
    }

    fun cancelTransfer(transferId: String) = launchSafely { rooms.cancelTransfer(transferId) }

    fun editDocument(text: String) = launchSafely { rooms.editDocument(text) }

    fun updateCursorAt(index: Int) = launchSafely { rooms.updateCursorAt(index) }

    fun onTyping(typing: Boolean) {
        if (!typing) {
            stopTyping()
            return
        }
        stopTypingJob?.cancel()
        if (!typingSent) {
            typingSent = true
            launchSafely { rooms.setTyping(true) }
        }
        stopTypingJob = viewModelScope.launch {
            delay(TYPING_TIMEOUT_MS)
            stopTyping()
        }
    }

    fun makeMove(cell: Int) = launchSafely { rooms.makeMove(cell) }
    fun newGame() = launchSafely { rooms.newGame() }
    fun reconnect() = launchSafely { rooms.reconnect() }

    fun leave() = launchSafely {
        rooms.leave()
    }

    override fun onCleared() {
        stopTypingJob?.cancel()
        super.onCleared()
    }

    private fun stopTyping() {
        stopTypingJob?.cancel()
        stopTypingJob = null
        if (typingSent) {
            typingSent = false
            launchSafely { rooms.setTyping(false) }
        }
    }

    private suspend fun scanRooms(kind: TransportKind) {
        discoveryMutex.withLock {
            mutableDiscovering.value = true
            try {
                rooms.discover(kind)
            } finally {
                mutableDiscovering.value = false
            }
        }
    }

    private fun launchSafely(block: suspend () -> Unit) {
        viewModelScope.launch {
            try {
                block()
                mutableError.value = null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                mutableError.value = error.message ?: "Произошла ошибка"
            }
        }
    }

    companion object {
        private const val TYPING_TIMEOUT_MS = 1_200L
    }
}
