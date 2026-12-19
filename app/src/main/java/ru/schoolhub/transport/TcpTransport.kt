package ru.schoolhub.transport

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONException
import org.json.JSONObject
import java.io.BufferedReader
import java.io.BufferedWriter
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.Socket
import java.nio.charset.StandardCharsets
import java.util.concurrent.ConcurrentHashMap

class TcpTransport(@Suppress("UNUSED_PARAMETER") context: Context) : Transport {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hostMutex = Mutex()
    private val sockets = ConcurrentHashMap<String, Socket>()
    private val writers = ConcurrentHashMap<String, BufferedWriter>()
    private val writeLocks = ConcurrentHashMap<String, Any>()
    private val mutableEvents = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 128)
    @Volatile
    private var serverSocket: ServerSocket? = null

    @Volatile
    private var discoverySocket: DatagramSocket? = null

    private var acceptJob: Job? = null
    private var discoveryJob: Job? = null
    override val events: SharedFlow<TransportEvent> = mutableEvents

    fun localIpv4Addresses(): List<String> {
        val addresses = mutableListOf<Pair<Int, String>>()
        val interfaces = NetworkInterface.getNetworkInterfaces() ?: return emptyList()
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            if (!networkInterface.isUp || networkInterface.isLoopback) continue
            val interfaceName = networkInterface.name.lowercase()
            if (interfaceName.contains("tun") || interfaceName.contains("vpn")) continue
            val isWifiInterface = interfaceName.contains("ap") ||
                interfaceName.contains("wlan") || interfaceName.contains("wifi")
            val candidates = networkInterface.inetAddresses
            while (candidates.hasMoreElements()) {
                val address = candidates.nextElement()
                if (address !is Inet4Address || address.isAnyLocalAddress ||
                    address.isLoopbackAddress || address.isLinkLocalAddress ||
                    address.isMulticastAddress
                ) continue
                val priority = (if (isWifiInterface) -10 else 0) +
                    (if (address.isSiteLocalAddress) 0 else 5)
                address.hostAddress?.let { addresses += priority to it }
            }
        }
        val wifiAddresses = addresses.filter { it.first < 0 }
        val siteLocalAddresses = addresses.filter { it.first < 5 }
        return (wifiAddresses.ifEmpty { siteLocalAddresses.ifEmpty { addresses } })
            .sortedBy { it.first }
            .map { it.second }
            .distinct()
    }

    override suspend fun startHost(roomId: String) = hostMutex.withLock {
        require(roomId.isNotBlank()) { "Идентификатор комнаты не может быть пустым" }
        closeSockets()
        withContext(Dispatchers.IO) {
            try {
                val listener = ServerSocket().apply {
                    reuseAddress = true
                    bind(InetSocketAddress(Transport.TCP_PORT))
                }
                serverSocket = listener
                val discovery = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(Transport.DISCOVERY_PORT))
                }
                discoverySocket = discovery
                acceptJob = scope.launch { acceptLoop(listener) }
                discoveryJob = scope.launch { answerDiscovery(discovery, roomId) }
            } catch (error: IOException) {
                closeSockets()
                throw TransportException("Не удалось открыть TCP-комнату на порту 8888", error)
            }
        }
    }

    override suspend fun discover(timeoutMillis: Long): List<DiscoveredHost> {
        if (timeoutMillis <= 0L) return emptyList()
        return withContext(Dispatchers.IO) {
            val results = LinkedHashMap<String, DiscoveredHost>()
            val socket = try {
                DatagramSocket().apply {
                    broadcast = true
                    soTimeout = minOf(timeoutMillis, Int.MAX_VALUE.toLong()).toInt().coerceAtLeast(1)
                }
            } catch (error: IOException) {
                throw TransportException("Не удалось начать поиск Wi-Fi-комнат", error)
            }

            socket.use { discovery ->
                val request = DISCOVERY_REQUEST.toByteArray(StandardCharsets.UTF_8)
                val targets = broadcastTargets()
                var sent = 0
                var sendFailure: IOException? = null
                targets.forEach { target ->
                    try {
                        discovery.send(
                            DatagramPacket(
                                request,
                                request.size,
                                target,
                                Transport.DISCOVERY_PORT
                            )
                        )
                        sent++
                    } catch (error: IOException) {
                        sendFailure = error
                    }
                }
                if (sent == 0) throw TransportException("Не удалось отправить UDP-запрос поиска", sendFailure)

                val deadline = System.nanoTime() + timeoutMillis * 1_000_000L
                while (System.nanoTime() < deadline) {
                    val remainingMillis = ((deadline - System.nanoTime()) / 1_000_000L)
                        .coerceAtLeast(1L)
                    discovery.soTimeout = minOf(remainingMillis, Int.MAX_VALUE.toLong()).toInt()
                    val buffer = ByteArray(MAX_DISCOVERY_PACKET_BYTES)
                    val packet = DatagramPacket(buffer, buffer.size)
                    try {
                        discovery.receive(packet)
                    } catch (_: java.net.SocketTimeoutException) {
                        break
                    } catch (error: IOException) {
                        throw TransportException("Ошибка при поиске Wi-Fi-комнат", error)
                    }
                    parseDiscoveryResponse(packet)?.let { host -> results[host.id] = host }
                }
            }
            results.values.toList()
        }
    }

    override suspend fun connect(host: DiscoveredHost) {
        require(host.kind == TransportKind.TCP) { "Ожидался TCP-хост" }
        val socket = withContext(Dispatchers.IO) {
            try {
                Socket().apply {
                    tcpNoDelay = true
                    connect(InetSocketAddress(host.address, Transport.TCP_PORT), CONNECT_TIMEOUT_MS)
                }
            } catch (error: IOException) {
                throw TransportException("Не удалось подключиться к ${host.address}:8888", error)
            }
        }
        registerSocket("${host.address}:${Transport.TCP_PORT}", socket)
    }

    override suspend fun send(peerId: String, line: String) {
        val writer = writers[peerId] ?: throw TransportException("TCP-соединение закрыто")
        val lock = writeLocks.getOrPut(peerId) { Any() }
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                try {
                    writer.write(line)
                    writer.newLine()
                    writer.flush()
                } catch (error: IOException) {
                    throw TransportException("Не удалось отправить сообщение по Wi-Fi", error)
                }
            }
        }
    }

    override suspend fun broadcast(line: String) {
        val currentPeers = sockets.keys.toList()
        var lastFailure: Throwable? = null
        var delivered = 0
        currentPeers.forEach { peerId ->
            try {
                send(peerId, line)
                delivered++
            } catch (error: TransportException) {
                lastFailure = error
                disconnect(peerId)
            }
        }
        if (currentPeers.isNotEmpty() && delivered == 0 && lastFailure != null) {
            throw TransportException("Не удалось отправить сообщение участникам", lastFailure)
        }
    }

    override suspend fun disconnect(peerId: String) {
        writers.remove(peerId)
        writeLocks.remove(peerId)
        closePeerSocket(peerId)
    }

    override suspend fun close() {
        closeSockets()
    }

    private suspend fun acceptLoop(listener: ServerSocket) {
        while (!listener.isClosed && serverSocket === listener) {
            try {
                val socket = listener.accept().apply { tcpNoDelay = true }
                try {
                    registerSocket(socket.remoteSocketAddress.toString(), socket)
                } catch (error: IOException) {
                    try {
                        socket.close()
                    } catch (_: IOException) {
                        // The failed peer socket is no longer usable.
                    }
                    mutableEvents.emit(
                        TransportEvent.Failure(error.message ?: "Не удалось настроить TCP-подключение")
                    )
                }
            } catch (error: IOException) {
                if (!listener.isClosed) {
                    mutableEvents.emit(TransportEvent.Failure(error.message ?: "TCP-сервер остановлен"))
                }
                break
            }
        }
    }

    private suspend fun answerDiscovery(socket: DatagramSocket, roomId: String) {
        val buffer = ByteArray(MAX_DISCOVERY_PACKET_BYTES)
        while (!socket.isClosed && discoverySocket === socket) {
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
                val request = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                if (request != DISCOVERY_REQUEST) continue

                val response = "HUB" + JSONObject()
                    .put("roomId", roomId)
                    .put("ip", findLocalIpv4Address(packet.address))
                    .toString()
                val bytes = response.toByteArray(StandardCharsets.UTF_8)
                socket.send(DatagramPacket(bytes, bytes.size, packet.address, packet.port))
            } catch (error: IOException) {
                if (!socket.isClosed) {
                    mutableEvents.emit(TransportEvent.Failure("Ошибка UDP discovery: ${error.message}"))
                }
                break
            }
        }
    }

    private fun registerSocket(peerId: String, socket: Socket) {
        sockets.put(peerId, socket)?.let { previous ->
            try {
                previous.close()
            } catch (_: IOException) {
                // Replacing a stale connection.
            }
        }
        writers[peerId] = BufferedWriter(OutputStreamWriter(socket.getOutputStream(), StandardCharsets.UTF_8))
        writeLocks[peerId] = Any()
        mutableEvents.tryEmit(TransportEvent.PeerConnected(peerId))
        scope.launch { readLines(peerId, socket) }
    }

    private suspend fun readLines(peerId: String, socket: Socket) {
        var cause: String? = null
        try {
            val reader = BufferedReader(InputStreamReader(socket.getInputStream(), StandardCharsets.UTF_8))
            while (true) {
                val line = readBoundedLine(reader) ?: break
                mutableEvents.emit(TransportEvent.LineReceived(peerId, line))
            }
        } catch (error: IOException) {
            cause = error.message
        } finally {
            if (sockets[peerId] === socket) {
                writers.remove(peerId)
                writeLocks.remove(peerId)
                closePeerSocket(peerId)
                mutableEvents.emit(TransportEvent.PeerDisconnected(peerId, cause))
            }
        }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val line = StringBuilder()
        while (true) {
            val next = reader.read()
            if (next == -1) return if (line.isEmpty()) null else line.toString()
            if (next == '\n'.code) return line.toString().removeSuffix("\r")
            if (line.length >= MAX_LINE_CHARS) throw IOException("Сообщение превышает допустимую длину")
            line.append(next.toChar())
        }
    }

    private fun parseDiscoveryResponse(packet: DatagramPacket): DiscoveredHost? {
        val response = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
        if (!response.startsWith("HUB")) return null
        return try {
            val payload = JSONObject(response.substring(3))
            val ip = payload.getString("ip")
            val roomId = payload.getString("roomId")
            DiscoveredHost(
                id = "$ip:$roomId",
                name = "Комната $roomId",
                address = ip,
                kind = TransportKind.TCP,
                roomId = roomId
            )
        } catch (_: JSONException) {
            null
        }
    }

    private fun findLocalIpv4Address(): String {
        return localIpv4Addresses().firstOrNull()
            ?: throw IOException("Не удалось определить IP-адрес Wi-Fi-точки доступа")
    }

    private fun findLocalIpv4Address(peerAddress: InetAddress): String {
        val interfaces = NetworkInterface.getNetworkInterfaces()
            ?: return findLocalIpv4Address()
        val peerBytes = peerAddress.address
        while (interfaces.hasMoreElements()) {
            val networkInterface = interfaces.nextElement()
            if (!networkInterface.isUp || networkInterface.isLoopback) continue
            networkInterface.interfaceAddresses.forEach { interfaceAddress ->
                val address = interfaceAddress.address
                if (address !is Inet4Address || address.isLoopbackAddress || address.isLinkLocalAddress) {
                    return@forEach
                }
                if (sameSubnet(address.address, peerBytes, interfaceAddress.networkPrefixLength.toInt())) {
                    return address.hostAddress
                        ?: throw IOException("Не удалось определить IP-адрес Wi-Fi-точки доступа")
                }
            }
        }
        return findLocalIpv4Address()
    }

    private fun broadcastTargets(): Set<InetAddress> {
        val targets = LinkedHashSet<InetAddress>()
        val interfaces = NetworkInterface.getNetworkInterfaces()
        if (interfaces != null) {
            while (interfaces.hasMoreElements()) {
                val networkInterface = interfaces.nextElement()
                if (!networkInterface.isUp || networkInterface.isLoopback) continue
                networkInterface.interfaceAddresses.forEach { interfaceAddress ->
                    val address = interfaceAddress.address
                    if (address !is Inet4Address || address.isLoopbackAddress || address.isLinkLocalAddress) {
                        return@forEach
                    }
                    val broadcast = interfaceAddress.broadcast
                        ?: calculateBroadcastAddress(address.address, interfaceAddress.networkPrefixLength.toInt())
                    if (broadcast is Inet4Address && !broadcast.isLoopbackAddress) targets += broadcast
                }
            }
        }
        targets += InetAddress.getByName("255.255.255.255")
        return targets
    }

    private fun calculateBroadcastAddress(address: ByteArray, prefixLength: Int): InetAddress? {
        if (address.size != 4 || prefixLength !in 0..30) return null
        val broadcast = address.copyOf()
        for (index in broadcast.indices) {
            val prefixBitsInByte = (prefixLength - index * 8).coerceIn(0, 8)
            val hostMask = if (prefixBitsInByte == 8) 0 else (1 shl (8 - prefixBitsInByte)) - 1
            broadcast[index] = (broadcast[index].toInt() or hostMask).toByte()
        }
        return InetAddress.getByAddress(broadcast)
    }

    private fun sameSubnet(local: ByteArray, peer: ByteArray, prefixLength: Int): Boolean {
        if (local.size != 4 || peer.size != 4 || prefixLength !in 0..32) return false
        for (index in local.indices) {
            val prefixBitsInByte = (prefixLength - index * 8).coerceIn(0, 8)
            val mask = if (prefixBitsInByte == 0) 0 else (0xFF shl (8 - prefixBitsInByte)) and 0xFF
            if ((local[index].toInt() and 0xFF and mask) != (peer[index].toInt() and 0xFF and mask)) {
                return false
            }
        }
        return true
    }

    private suspend fun closeSockets() {
        acceptJob?.cancel()
        discoveryJob?.cancel()
        acceptJob = null
        discoveryJob = null

        try {
            serverSocket?.close()
        } catch (_: IOException) {
            // Continue closing the remaining resources.
        }
        serverSocket = null
        try {
            discoverySocket?.close()
        } catch (_: IOException) {
            // Continue closing the remaining resources.
        }
        discoverySocket = null
        sockets.keys.toList().forEach { closePeerSocket(it) }
        writers.clear()
        writeLocks.clear()
    }

    private fun closePeerSocket(peerId: String) {
        try {
            sockets.remove(peerId)?.close()
        } catch (_: IOException) {
            // Peer is removed even if already closed.
        }
    }

    companion object {
        private const val DISCOVERY_REQUEST = "HUB_DISCOVER"
        private const val CONNECT_TIMEOUT_MS = 5_000
        private const val MAX_LINE_CHARS = 128 * 1024
        private const val MAX_DISCOVERY_PACKET_BYTES = 2 * 1024
    }
}
