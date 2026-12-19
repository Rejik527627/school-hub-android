package ru.schoolhub.transport

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothServerSocket
import android.bluetooth.BluetoothSocket
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.BufferedReader
import java.io.IOException
import java.io.InputStreamReader
import java.io.OutputStreamWriter
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

class BluetoothTransport(context: Context) : Transport {
    private val appContext = context.applicationContext
    private val adapter: BluetoothAdapter? =
        appContext.getSystemService(BluetoothManager::class.java)?.adapter
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val hostMutex = Mutex()
    private val sockets = ConcurrentHashMap<String, BluetoothSocket>()
    private val writers = ConcurrentHashMap<String, OutputStreamWriter>()
    private val writeLocks = ConcurrentHashMap<String, Any>()
    private val mutableEvents = MutableSharedFlow<TransportEvent>(extraBufferCapacity = 128)

    @Volatile
    private var serverSocket: BluetoothServerSocket? = null

    private var acceptJob: Job? = null

    override val events: SharedFlow<TransportEvent> = mutableEvents

    override suspend fun startHost(@Suppress("UNUSED_PARAMETER") roomId: String) = hostMutex.withLock {
        requireConnectPermission()
        requireAdvertisePermission()
        closeServerSocket()

        val bluetoothAdapter = requireAdapter()
        if (!bluetoothAdapter.isEnabled) {
            throw TransportException("Включите Bluetooth, чтобы создать комнату")
        }

        val listener = try {
            bluetoothAdapter.listenUsingInsecureRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
        } catch (insecureError: IOException) {
            try {
                bluetoothAdapter.listenUsingRfcommWithServiceRecord(SERVICE_NAME, SERVICE_UUID)
            } catch (secureError: IOException) {
                secureError.addSuppressed(insecureError)
                throw TransportException("Не удалось открыть Bluetooth-сервер", secureError)
            }
        } catch (securityError: SecurityException) {
            throw TransportException("Нет разрешения на подключение по Bluetooth", securityError)
        }

        serverSocket = listener
        acceptJob = scope.launch { acceptLoop(listener) }
    }

    override suspend fun discover(timeoutMillis: Long): List<DiscoveredHost> {
        requireScanPermission()
        requireConnectPermission()
        val bluetoothAdapter = requireAdapter()
        if (!bluetoothAdapter.isEnabled) {
            throw TransportException("Включите Bluetooth, чтобы искать комнаты")
        }
        if (timeoutMillis <= 0L) return emptyList()

        return withContext(Dispatchers.IO) {
            bluetoothAdapter.cancelDiscovery()
            val found = LinkedHashMap<String, DiscoveredHost>()
            val discoveryFlow = callbackFlow {
                val candidates = LinkedHashMap<String, BluetoothDevice>()
                val receiver = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        when (intent.action) {
                            BluetoothDevice.ACTION_FOUND -> {
                                val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    intent.getParcelableExtra(
                                        BluetoothDevice.EXTRA_DEVICE,
                                        BluetoothDevice::class.java
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                                }
                                if (device != null) {
                                    trySend(
                                        DiscoveredHost(
                                            id = device.address,
                                            name = device.name ?: "Bluetooth-устройство",
                                            address = device.address,
                                            kind = TransportKind.BLUETOOTH
                                        )
                                    )
                                    candidates[device.address] = device
                                }
                            }

                            BluetoothDevice.ACTION_UUID -> {
                                val device = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    intent.getParcelableExtra(
                                        BluetoothDevice.EXTRA_DEVICE,
                                        BluetoothDevice::class.java
                                    )
                                } else {
                                    @Suppress("DEPRECATION")
                                    intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                                }
                                val uuids = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    intent.getParcelableArrayExtra(
                                        BluetoothDevice.EXTRA_UUID,
                                        ParcelUuid::class.java
                                    )?.toList()
                                } else {
                                    @Suppress("DEPRECATION")
                                    intent.getParcelableArrayExtra(BluetoothDevice.EXTRA_UUID)
                                        ?.filterIsInstance<ParcelUuid>()
                                }
                                if (device != null && uuids?.any { it.uuid == SERVICE_UUID } == true) {
                                    trySend(
                                        DiscoveredHost(
                                            id = device.address,
                                            name = device.name ?: "Школьный хаб",
                                            address = device.address,
                                            kind = TransportKind.BLUETOOTH
                                        )
                                    )
                                }
                            }

                            BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> {
                                candidates.values.forEach { device ->
                                    try {
                                        device.fetchUuidsWithSdp()
                                    } catch (_: SecurityException) {
                                        mutableEvents.tryEmit(
                                            TransportEvent.Failure("Нет разрешения на поиск Bluetooth-комнат")
                                        )
                                    }
                                }
                                if (candidates.isEmpty()) {
                                    close()
                                } else {
                                    launch {
                                        delay(SDP_LOOKUP_GRACE_MS)
                                        close()
                                    }
                                }
                            }
                        }
                    }
                }
                val filter = IntentFilter().apply {
                    addAction(BluetoothDevice.ACTION_FOUND)
                    addAction(BluetoothDevice.ACTION_UUID)
                    addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED)
                }
                ContextCompat.registerReceiver(
                    appContext,
                    receiver,
                    filter,
                    ContextCompat.RECEIVER_EXPORTED
                )
                if (!bluetoothAdapter.startDiscovery()) {
                    appContext.unregisterReceiver(receiver)
                    close(TransportException("Не удалось начать поиск Bluetooth-устройств"))
                    return@callbackFlow
                }
                awaitClose {
                    try {
                        bluetoothAdapter.cancelDiscovery()
                    } catch (_: SecurityException) {
                        // The permission is checked before discovery starts.
                    }
                    try {
                        appContext.unregisterReceiver(receiver)
                    } catch (_: IllegalArgumentException) {
                        // Discovery can finish before the collector is cancelled.
                    }
                }
            }

            try {
                kotlinx.coroutines.withTimeoutOrNull(timeoutMillis) {
                    discoveryFlow.collect { host -> found[host.id] = host }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                throw TransportException("Не удалось выполнить поиск Bluetooth-устройств", error)
            }
            found.values.toList()
        }
    }

    override suspend fun connect(host: DiscoveredHost) {
        requireConnectPermission()
        requireScanPermission()
        require(host.kind == TransportKind.BLUETOOTH) { "Ожидался Bluetooth-хост" }
        val bluetoothAdapter = requireAdapter()
        val device = try {
            bluetoothAdapter.getRemoteDevice(host.address)
        } catch (error: IllegalArgumentException) {
            throw TransportException("Некорректный адрес Bluetooth-устройства", error)
        }

        withContext(Dispatchers.IO) {
            bluetoothAdapter.cancelDiscovery()
            val socket = tryConnect(device, insecure = true)
                ?: tryConnect(device, insecure = false)
                ?: throw TransportException("Не удалось подключиться к Bluetooth-комнате")
            registerSocket(host.address, socket)
        }
    }

    override suspend fun send(peerId: String, line: String) {
        val writer = writers[peerId] ?: throw TransportException("Bluetooth-соединение закрыто")
        val lock = writeLocks.getOrPut(peerId) { Any() }
        withContext(Dispatchers.IO) {
            synchronized(lock) {
                try {
                    writer.write(line)
                    writer.write('\n'.code)
                    writer.flush()
                } catch (error: IOException) {
                    throw TransportException("Не удалось отправить сообщение по Bluetooth", error)
                }
            }
        }
    }

    override suspend fun broadcast(line: String) {
        val peerCount = sockets.size
        if (peerCount == 0) return
        val failures = mutableListOf<Throwable>()
        sockets.keys.toList().forEach { peerId ->
            try {
                send(peerId, line)
            } catch (error: TransportException) {
                failures += error
                disconnect(peerId)
            }
        }
        if (failures.size == peerCount) {
            throw TransportException("Не удалось отправить сообщение участникам", failures.first())
        }
    }

    override suspend fun disconnect(peerId: String) {
        val socket = sockets.remove(peerId)
        writers.remove(peerId)
        writeLocks.remove(peerId)
        try {
            socket?.close()
        } catch (_: IOException) {
            // The peer is removed even if its socket was already closed.
        }
    }

    override suspend fun close() {
        acceptJob?.cancel()
        acceptJob = null
        closeServerSocket()
        sockets.keys.toList().forEach { disconnect(it) }
    }

    private suspend fun acceptLoop(listener: BluetoothServerSocket) {
        while (serverSocket === listener) {
            try {
                val socket = listener.accept()
                try {
                    if (sockets.size >= MAX_CLIENTS) {
                        socket.close()
                    } else {
                        registerSocket(socket.remoteDevice.address, socket)
                    }
                } catch (error: IOException) {
                    try {
                        socket.close()
                    } catch (_: IOException) {
                        // The failed peer socket is no longer usable.
                    }
                    mutableEvents.emit(
                        TransportEvent.Failure(error.message ?: "Не удалось настроить Bluetooth-подключение")
                    )
                }
            } catch (error: IOException) {
                if (serverSocket === listener) {
                    mutableEvents.emit(
                        TransportEvent.Failure(error.message ?: "Не удалось принять Bluetooth-подключение")
                    )
                    closeServerSocket()
                }
                break
            } catch (error: SecurityException) {
                if (serverSocket === listener) {
                    mutableEvents.emit(TransportEvent.Failure("Нет разрешения Bluetooth"))
                    closeServerSocket()
                }
                break
            }
        }
    }

    private fun registerSocket(peerId: String, socket: BluetoothSocket) {
        sockets.put(peerId, socket)?.let { previous ->
            try {
                previous.close()
            } catch (_: IOException) {
                // Replacing a stale connection.
            }
        }
        writers[peerId] = OutputStreamWriter(socket.outputStream, StandardCharsets.UTF_8)
        writeLocks[peerId] = Any()
        mutableEvents.tryEmit(TransportEvent.PeerConnected(peerId))
        scope.launch { readLines(peerId, socket) }
    }

    private suspend fun readLines(peerId: String, socket: BluetoothSocket) {
        var cause: String? = null
        try {
            val reader = BufferedReader(InputStreamReader(socket.inputStream, StandardCharsets.UTF_8))
            while (true) {
                val line = readBoundedLine(reader) ?: break
                mutableEvents.emit(TransportEvent.LineReceived(peerId, line))
            }
        } catch (error: IOException) {
            cause = error.message
        } finally {
            if (sockets[peerId] === socket) {
                sockets.remove(peerId)
                writers.remove(peerId)
                writeLocks.remove(peerId)
                try {
                    socket.close()
                } catch (_: IOException) {
                    // The connection is already gone.
                }
                mutableEvents.emit(TransportEvent.PeerDisconnected(peerId, cause))
            }
        }
    }

    private fun tryConnect(device: BluetoothDevice, insecure: Boolean): BluetoothSocket? {
        val socket = try {
            if (insecure) {
                device.createInsecureRfcommSocketToServiceRecord(SERVICE_UUID)
            } else {
                device.createRfcommSocketToServiceRecord(SERVICE_UUID)
            }
        } catch (error: IOException) {
            return null
        } catch (error: SecurityException) {
            throw TransportException("Нет разрешения на подключение по Bluetooth", error)
        }

        return try {
            requireAdapter().cancelDiscovery()
            socket.connect()
            socket
        } catch (error: IOException) {
            try {
                socket.close()
            } catch (_: IOException) {
                // Ignore a failed socket close.
            }
            null
        } catch (error: SecurityException) {
            try {
                socket.close()
            } catch (_: IOException) {
                // Ignore a failed socket close.
            }
            throw TransportException("Нет разрешения на подключение по Bluetooth", error)
        }
    }

    private fun readBoundedLine(reader: BufferedReader): String? {
        val line = StringBuilder()
        while (true) {
            val next = reader.read()
            if (next == -1) return if (line.isEmpty()) null else line.toString()
            if (next == '\n'.code) return line.toString().removeSuffix("\r")
            if (line.length >= MAX_LINE_CHARS) {
                throw IOException("Сообщение превышает допустимую длину")
            }
            line.append(next.toChar())
        }
    }

    private suspend fun closeServerSocket() {
        val socket = serverSocket
        serverSocket = null
        try {
            socket?.close()
        } catch (_: IOException) {
            // The listener is closed even when accept was already interrupted.
        }
        acceptJob?.cancel()
        acceptJob = null
    }

    private fun requireAdapter(): BluetoothAdapter =
        adapter ?: throw TransportException("На устройстве нет Bluetooth")

    private fun requireConnectPermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasPermission(Manifest.permission.BLUETOOTH_CONNECT)
        ) {
            throw TransportException("Разрешите доступ к ближайшим устройствам (Bluetooth)")
        }
    }

    private fun requireAdvertisePermission() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            !hasPermission(Manifest.permission.BLUETOOTH_ADVERTISE)
        ) {
            throw TransportException("Разрешите обнаружение устройства по Bluetooth")
        }
    }

    private fun requireScanPermission() {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            Manifest.permission.BLUETOOTH_SCAN
        } else {
            Manifest.permission.ACCESS_FINE_LOCATION
        }
        if (!hasPermission(permission)) {
            throw TransportException("Разрешите поиск устройств поблизости")
        }
    }

    private fun hasPermission(permission: String): Boolean =
        ContextCompat.checkSelfPermission(appContext, permission) == PackageManager.PERMISSION_GRANTED

    companion object {
        val SERVICE_UUID: UUID = UUID.fromString("6ba7b811-9dad-11d1-80b4-00c04fd430c8")
        private const val SERVICE_NAME = "SchoolHub"
        private const val MAX_LINE_CHARS = 128 * 1024
        private const val MAX_CLIENTS = 7
        private const val SDP_LOOKUP_GRACE_MS = 5_000L
    }
}
