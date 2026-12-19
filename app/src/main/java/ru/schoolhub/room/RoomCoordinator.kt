package ru.schoolhub.room

import android.content.Context
import android.net.Uri
import android.provider.Settings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import ru.schoolhub.data.ChatDao
import ru.schoolhub.data.ChatMessageEntity
import ru.schoolhub.data.NicknameStore
import ru.schoolhub.protocol.Message
import ru.schoolhub.protocol.UserInfo
import ru.schoolhub.sync.ChatSync
import ru.schoolhub.sync.DocumentSync
import ru.schoolhub.sync.GameSync
import ru.schoolhub.sync.MessageSender
import ru.schoolhub.sync.TicTacToeState
import ru.schoolhub.sync.TransferProgress
import ru.schoolhub.transport.BluetoothTransport
import ru.schoolhub.transport.DiscoveredHost
import ru.schoolhub.transport.TcpTransport
import ru.schoolhub.transport.Transport
import ru.schoolhub.transport.TransportException
import ru.schoolhub.transport.TransportKind
import ru.schoolhub.transport.HotspotCredentials
import ru.schoolhub.transport.WifiHotspotController
import ru.schoolhub.transport.WifiNetworkConnector
import java.io.IOException
import java.security.SecureRandom
import java.util.Locale
import java.util.UUID

class RoomCoordinator(
    context: Context,
    private val chatDao: ChatDao,
    private val nicknameStore: NicknameStore
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val deviceId: String = Settings.Secure.getString(
        appContext.contentResolver,
        Settings.Secure.ANDROID_ID
    )?.takeIf { it.isNotBlank() } ?: UUID.randomUUID().toString()

    private val mutableRoomState = MutableStateFlow(RoomState())
    private val mutableHosts = MutableStateFlow<List<DiscoveredHost>>(emptyList())
    private val mutableMessages = MutableStateFlow<List<ChatMessageEntity>>(emptyList())
    private val mutableDocument = MutableStateFlow("")
    private val mutableCursors = MutableStateFlow<Map<String, ru.schoolhub.protocol.CharId?>>(emptyMap())
    private val mutableGame = MutableStateFlow(TicTacToeState())
    private val mutableTransfers = MutableStateFlow<Map<String, TransferProgress>>(emptyMap())
    private val mutableTypingUsers = MutableStateFlow<Set<String>>(emptySet())

    private var host: RoomHost? = null
    private var client: RoomClient? = null
    private var hotspotController: WifiHotspotController? = null
    private var wifiNetworkConnector: WifiNetworkConnector? = null
    private var roomId: String? = null
    private var self: UserInfo? = null
    private var chatSync: ChatSync? = null
    private var documentSync: DocumentSync? = null
    private var gameSync: GameSync? = null
    private val sessionJobs = mutableListOf<Job>()

    val roomState: StateFlow<RoomState> = mutableRoomState.asStateFlow()
    val discoveredHosts: StateFlow<List<DiscoveredHost>> = mutableHosts.asStateFlow()
    val chatMessages: StateFlow<List<ChatMessageEntity>> = mutableMessages.asStateFlow()
    val documentText: StateFlow<String> = mutableDocument.asStateFlow()
    val documentCursors: StateFlow<Map<String, ru.schoolhub.protocol.CharId?>> = mutableCursors.asStateFlow()
    private val mutableCursorOffsets = MutableStateFlow<Map<String, Int>>(emptyMap())
    val documentCursorOffsets: StateFlow<Map<String, Int>> = mutableCursorOffsets.asStateFlow()
    val gameState: StateFlow<TicTacToeState> = mutableGame.asStateFlow()
    val transfers: StateFlow<Map<String, TransferProgress>> = mutableTransfers.asStateFlow()
    val typingUsers: StateFlow<Set<String>> = mutableTypingUsers.asStateFlow()
    val localDeviceId: String get() = deviceId

    suspend fun discover(kind: TransportKind) {
        mutableRoomState.value = mutableRoomState.value.copy(error = null)
        mutableHosts.value = emptyList()
        val discoveryTransport = createTransport(kind)
        try {
            val timeout = if (kind == TransportKind.BLUETOOTH) {
                Transport.BLUETOOTH_DISCOVERY_TIMEOUT_MS
            } else {
                Transport.DEFAULT_DISCOVERY_TIMEOUT_MS
            }
            val hosts = discoveryTransport.discover(timeout)
            mutableHosts.value = hosts
            if (hosts.isEmpty()) {
                mutableRoomState.value = mutableRoomState.value.copy(
                    error = if (kind == TransportKind.BLUETOOTH) {
                        "Комнаты не найдены. Проверьте, что Bluetooth-комната открыта и устройство хоста доступно для обнаружения."
                    } else {
                        "Комнаты не найдены. Убедитесь, что подключены к точке доступа хоста."
                    }
                )
            }
        } catch (error: Exception) {
            mutableRoomState.value = mutableRoomState.value.copy(
                error = error.message ?: "Не удалось найти комнаты"
            )
        } finally {
            discoveryTransport.close()
        }
    }

    suspend fun createRoom(
        kind: TransportKind,
        nickname: String,
        hotspotSsid: String = "",
        hotspotPassword: String = "",
        useSystemHotspot: Boolean = true
    ) {
        leave()
        val normalizedNickname = nickname.trim().take(24)
        require(normalizedNickname.isNotBlank()) { "Укажите никнейм" }
        var hotspot = if (kind == TransportKind.TCP && !useSystemHotspot) {
            val ssid = hotspotSsid.trim()
            require(ssid.isNotBlank()) { "Укажите имя точки доступа Wi-Fi" }
            require(hotspotPassword.isBlank() || hotspotPassword.length in 8..63) {
                "Пароль точки доступа должен быть пустым или содержать от 8 до 63 символов"
            }
            HotspotCredentials(ssid, hotspotPassword)
        } else {
            null
        }
        nicknameStore.setNickname(normalizedNickname)
        val id = UUID.randomUUID().toString()
        val pin = "%04d".format(Locale.ROOT, SecureRandom().nextInt(10_000))
        val currentSelf = UserInfo(deviceId, normalizedNickname)
        val newTransport = createTransport(kind)
        val roomHost = RoomHost(newTransport, id, pin, currentSelf)
        roomId = id
        self = currentSelf
        host = roomHost
        mutableRoomState.value = RoomState(
            status = RoomConnectionStatus.STARTING,
            roomId = id,
            pin = pin,
            isHost = true,
            transportKind = kind,
            users = listOf(currentSelf),
            localDeviceId = currentSelf.deviceId
        )

        try {
            chatDao.clearRoom(id)
            createSyncs(id, currentSelf, isHost = true)
            if (kind == TransportKind.TCP && useSystemHotspot) {
                hotspot = WifiHotspotController(appContext)
                    .also { hotspotController = it }
                    .start()
            }
            roomHost.start()
            val hostAddresses = if (kind == TransportKind.TCP) {
                try {
                    (newTransport as TcpTransport).localIpv4Addresses()
                } catch (_: IOException) {
                    emptyList()
                }
            } else {
                emptyList()
            }
            mutableRoomState.value = mutableRoomState.value.copy(
                status = RoomConnectionStatus.WAITING,
                hotspotSsid = hotspot?.ssid,
                hotspotPassword = hotspot?.password,
                hostAddresses = hostAddresses,
                error = if (kind == TransportKind.TCP && hostAddresses.isEmpty()) {
                    "Автопоиск работает, но IP-адрес не определён. Проверьте подключение по Wi-Fi."
                } else {
                    null
                }
            )
            observeHost(roomHost)
        } catch (error: Exception) {
            closeActiveSession()
            mutableRoomState.value = RoomState(
                status = RoomConnectionStatus.ERROR,
                error = error.message ?: "Не удалось создать комнату",
                isHost = true,
                transportKind = kind
            )
            throw error
        }
    }

    suspend fun joinRoom(
        discoveredHost: DiscoveredHost,
        pin: String,
        nickname: String,
    ) {
        leave()
        require(pin.matches(Regex("\\d{4}"))) { "Введите четырёхзначный PIN" }
        val normalizedNickname = nickname.trim().take(24)
        require(normalizedNickname.isNotBlank()) { "Укажите никнейм" }
        nicknameStore.setNickname(normalizedNickname)
        val selectedHost = discoveredHost
        val currentSelf = UserInfo(deviceId, normalizedNickname)
        val id = selectedHost.roomId ?: selectedHost.id
        val newTransport = createTransport(selectedHost.kind)
        val roomClient = RoomClient(newTransport, selectedHost, pin, currentSelf)
        roomId = id
        self = currentSelf
        client = roomClient
        mutableRoomState.value = RoomState(
            status = RoomConnectionStatus.CONNECTING,
            roomId = id,
            isHost = false,
            transportKind = selectedHost.kind,
            users = listOf(currentSelf),
            localDeviceId = currentSelf.deviceId
        )
        chatDao.clearRoom(id)
        createSyncs(id, currentSelf, isHost = false)
        observeClient(roomClient)
        roomClient.start()
    }

    suspend fun sendText(text: String) {
        chatSync?.sendText(text) ?: throw TransportException("Сначала подключитесь к комнате")
    }

    fun sendAttachment(uri: Uri, name: String, mimeType: String, isImage: Boolean): String =
        chatSync?.sendAttachment(uri, name, mimeType, isImage)
            ?: throw TransportException("Сначала подключитесь к комнате")

    suspend fun cancelTransfer(transferId: String) {
        chatSync?.cancelTransfer(transferId)
    }

    suspend fun setTyping(isTyping: Boolean) {
        val currentSelf = self ?: return
        if (host != null) {
            mutableTypingUsers.value = if (isTyping) {
                mutableTypingUsers.value + currentSelf.deviceId
            } else {
                mutableTypingUsers.value - currentSelf.deviceId
            }
        }
        sendOutgoing(Message.Typing(currentSelf.deviceId, System.currentTimeMillis(), isTyping))
    }

    suspend fun editDocument(text: String) {
        documentSync?.edit(text) ?: throw TransportException("Сначала подключитесь к комнате")
    }

    suspend fun updateCursor(id: ru.schoolhub.protocol.CharId?) {
        documentSync?.setCursor(id)
    }

    suspend fun updateCursorAt(index: Int) {
        documentSync?.setCursorAtVisibleIndex(index)
    }

    suspend fun makeMove(cell: Int) {
        gameSync?.move(cell) ?: throw TransportException("Сначала подключитесь к комнате")
    }

    suspend fun newGame() {
        gameSync?.newGame() ?: throw TransportException("Сначала подключитесь к комнате")
    }

    suspend fun reconnect() {
        client?.reconnectManually()
    }

    suspend fun connectToWifi(ssid: String, password: String): Boolean {
        val connector = wifiNetworkConnector ?: WifiNetworkConnector(appContext).also {
            wifiNetworkConnector = it
        }
        return connector.connect(ssid, password)
    }

    suspend fun leave() {
        val activeRoomId = roomId
        try {
            host?.close()
            client?.close()
        } finally {
            closeSyncs()
            if (activeRoomId != null) chatDao.clearRoom(activeRoomId)
            hotspotController?.close()
            hotspotController = null
            wifiNetworkConnector?.close()
            wifiNetworkConnector = null
            host = null
            client = null
            roomId = null
            self = null
            mutableMessages.value = emptyList()
            mutableDocument.value = ""
            mutableCursors.value = emptyMap()
            mutableCursorOffsets.value = emptyMap()
            mutableGame.value = TicTacToeState()
            mutableTransfers.value = emptyMap()
            mutableTypingUsers.value = emptySet()
            mutableRoomState.value = RoomState()
        }
    }

    fun close() {
        scope.launch {
            try {
                leave()
            } finally {
                scope.cancel()
            }
        }
    }

    private fun createTransport(kind: TransportKind): Transport =
        when (kind) {
            TransportKind.BLUETOOTH -> BluetoothTransport(appContext)
            TransportKind.TCP -> TcpTransport(appContext)
        }

    private suspend fun createSyncs(id: String, currentSelf: UserInfo, isHost: Boolean) {
        closeSyncs()
        val sender = MessageSender { message -> sendOutgoing(message) }
        val chat = ChatSync(
            context = appContext,
            roomId = id,
            deviceId = currentSelf.deviceId,
            nickname = currentSelf.nickname,
            chatDao = chatDao,
            sender = sender,
            resolveNickname = { userId ->
                mutableRoomState.value.users.firstOrNull { it.deviceId == userId }?.nickname ?: userId
            }
        )
        val document = DocumentSync(currentSelf.deviceId, sender)
        val game = GameSync(
            deviceId = currentSelf.deviceId,
            isHost = isHost,
            currentUsers = { mutableRoomState.value.users.map { it.deviceId } },
            sender = sender
        )
        chatSync = chat
        documentSync = document
        gameSync = game
        mutableDocument.value = document.text.value
        mutableCursors.value = document.cursors.value
        mutableCursorOffsets.value = document.cursorOffsets.value
        mutableGame.value = game.state.value
        mutableTransfers.value = chat.transfers.value
        sessionJobs += scope.launch {
            chat.messages.collect { mutableMessages.value = it }
        }
        sessionJobs += scope.launch {
            document.text.collect { mutableDocument.value = it }
        }
        sessionJobs += scope.launch {
            document.cursors.collect { mutableCursors.value = it }
        }
        sessionJobs += scope.launch {
            document.cursorOffsets.collect { mutableCursorOffsets.value = it }
        }
        sessionJobs += scope.launch {
            game.state.collect { mutableGame.value = it }
        }
        sessionJobs += scope.launch {
            chat.transfers.collect { mutableTransfers.value = it }
        }
    }

    private fun observeHost(roomHost: RoomHost) {
        sessionJobs += scope.launch {
            roomHost.users.collect { users ->
                mutableRoomState.value = mutableRoomState.value.copy(users = users)
                val hostId = self?.deviceId ?: return@collect
                gameSync?.setPlayers(hostId, users.firstOrNull { it.deviceId != hostId }?.deviceId)
            }
        }
        sessionJobs += scope.launch {
            roomHost.events.collect { event ->
                when (event) {
                    is RoomHostEvent.UserJoined -> {
                        documentSync?.let { roomHost.sendToUser(event.user.deviceId, it.snapshot(self!!.deviceId)) }
                        gameSync?.let { sync ->
                            val game = sync.state.value
                            roomHost.sendToUser(
                                event.user.deviceId,
                                Message.GameState(
                                    self!!.deviceId,
                                    System.currentTimeMillis(),
                                    game.board,
                                    game.turn,
                                    game.winner,
                                    game.playerOneId,
                                    game.playerTwoId
                                )
                            )
                        }
                    }

                    is RoomHostEvent.UserLeft -> {
                        mutableTypingUsers.value = mutableTypingUsers.value - event.user.deviceId
                    }
                    is RoomHostEvent.MessageReceived -> handleHostMessage(roomHost, event.user, event.message)
                    is RoomHostEvent.Failed -> {
                        mutableRoomState.value = mutableRoomState.value.copy(error = event.message)
                    }
                }
            }
        }
    }

    private fun observeClient(roomClient: RoomClient) {
        sessionJobs += scope.launch {
            roomClient.state.collect { state ->
                mutableRoomState.value = state
            }
        }
        sessionJobs += scope.launch {
            roomClient.messages.collect { message ->
                when (message) {
                    is Message.UserJoined, is Message.HostLeft -> Unit
                    is Message.UserLeft -> {
                        mutableTypingUsers.value = mutableTypingUsers.value - message.deviceId
                    }
                    is Message.Typing -> {
                        mutableTypingUsers.value = if (message.isTyping) {
                            mutableTypingUsers.value + message.from
                        } else {
                            mutableTypingUsers.value - message.from
                        }
                    }
                    else -> dispatchToSyncs(message)
                }
            }
        }
    }

    private suspend fun handleHostMessage(roomHost: RoomHost, user: UserInfo, message: Message) {
        try {
        when (message) {
            is Message.Chat,
            is Message.FileStart,
            is Message.FileChunk,
            is Message.FileEnd,
            is Message.FileCancel -> {
                chatSync?.handle(message)
                roomHost.sendToAll(message)
            }

            is Message.Typing -> {
                mutableTypingUsers.value = if (message.isTyping) {
                    mutableTypingUsers.value + message.from
                } else {
                    mutableTypingUsers.value - message.from
                }
                roomHost.sendToAll(message)
            }

            is Message.Insert, is Message.Delete, is Message.Cursor -> {
                documentSync?.handle(message)
                roomHost.sendToAll(message)
            }

            is Message.Move -> gameSync?.handle(message)
            is Message.Heartbeat -> Unit
            else -> Unit
        }
        } catch (error: Exception) {
            mutableRoomState.value = mutableRoomState.value.copy(
                error = error.message ?: "Не удалось обработать сообщение участника"
            )
            try {
                roomHost.sendToUser(
                    user.deviceId,
                    Message.Error(
                        self?.deviceId.orEmpty(),
                        System.currentTimeMillis(),
                        error.message ?: "Сообщение отклонено"
                    )
                )
            } catch (_: Exception) {
                // The client may have disconnected while the invalid message was handled.
            }
        }
    }

    private suspend fun dispatchToSyncs(message: Message) {
        try {
            chatSync?.handle(message)
            documentSync?.handle(message)
            gameSync?.handle(message)
        } catch (error: Exception) {
            mutableRoomState.value = mutableRoomState.value.copy(
                error = error.message ?: "Не удалось обработать сообщение"
            )
        }
    }

    private suspend fun sendOutgoing(message: Message) {
        val activeHost = host
        if (activeHost != null) {
            when (message) {
                is Message.Chat,
                is Message.FileStart,
                is Message.FileChunk,
                is Message.FileEnd,
                is Message.FileCancel,
                is Message.Typing -> chatSync?.handle(message)

                is Message.Move -> gameSync?.handle(message)
                else -> Unit
            }
            activeHost.sendToAll(message)
            return
        }
        client?.send(message) ?: throw TransportException("Комната не подключена")
    }

    private suspend fun closeActiveSession() {
        var closeError: Exception? = null
        try {
            host?.close()
        } catch (error: Exception) {
            closeError = error
        }
        try {
            client?.close()
        } catch (error: Exception) {
            if (closeError == null) closeError = error else closeError.addSuppressed(error)
        }
        closeSyncs()
        hotspotController?.close()
        hotspotController = null
        wifiNetworkConnector?.close()
        wifiNetworkConnector = null
        host = null
        client = null
        roomId = null
        self = null
        if (closeError != null) {
            mutableRoomState.value = mutableRoomState.value.copy(error = closeError.message)
        }
    }

    private fun closeSyncs() {
        sessionJobs.forEach { it.cancel() }
        sessionJobs.clear()
        chatSync?.close()
        chatSync = null
        documentSync = null
        gameSync = null
    }

}
