package ru.schoolhub.sync

import android.content.ContentResolver
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.Base64
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import ru.schoolhub.data.ChatDao
import ru.schoolhub.data.ChatMessageEntity
import ru.schoolhub.protocol.Message
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.max
import kotlin.math.roundToInt

fun interface MessageSender {
    suspend fun send(message: Message)
}

data class TransferProgress(
    val transferId: String,
    val fileName: String,
    val bytesSent: Long,
    val totalBytes: Long,
    val isReceiving: Boolean,
    val failed: String? = null
) {
    val fraction: Float
        get() = if (totalBytes <= 0L) 1f else (bytesSent.toFloat() / totalBytes).coerceIn(0f, 1f)
}

class ChatSync(
    context: Context,
    private val roomId: String,
    private val deviceId: String,
    private val nickname: String,
    private val chatDao: ChatDao,
    private val sender: MessageSender,
    private val resolveNickname: (String) -> String
) {
    private data class IncomingTransfer(
        val senderId: String,
        val name: String,
        val mimeType: String,
        val size: Long,
        val isImage: Boolean,
        val bytes: ByteArrayOutputStream = ByteArrayOutputStream(),
        var nextChunk: Int = 0,
        var totalChunks: Int = 0
    )

    private val appContext = context.applicationContext
    private val contentResolver: ContentResolver = appContext.contentResolver
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val incoming = ConcurrentHashMap<String, IncomingTransfer>()
    private val remotelyCancelled = ConcurrentHashMap.newKeySet<String>()
    private val mutableTransfers = MutableStateFlow<Map<String, TransferProgress>>(emptyMap())

    val messages = chatDao.observeRoom(roomId)
    val transfers: StateFlow<Map<String, TransferProgress>> = mutableTransfers.asStateFlow()

    suspend fun sendText(text: String) {
        val normalized = text.trim()
        require(normalized.isNotEmpty()) { "Введите сообщение" }
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        chatDao.upsert(
            ChatMessageEntity(
                messageId = id,
                roomId = roomId,
                senderId = deviceId,
                nickname = nickname,
                text = normalized,
                timestamp = now
            )
        )
        sender.send(Message.Chat(deviceId, now, id, nickname, normalized))
    }

    fun sendAttachment(uri: Uri, name: String, mimeType: String, isImage: Boolean): String {
        val transferId = UUID.randomUUID().toString()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            var startSent = false
            try {
                val bytes = withContext(Dispatchers.IO) { readAttachment(uri, isImage) }
                val maximum = if (isImage) MAX_IMAGE_BYTES else MAX_FILE_BYTES
                if (bytes.size > maximum) {
                    throw IOException(
                        if (isImage) "Изображение после сжатия превышает 2 МБ" else "Файл превышает 5 МБ"
                    )
                }
                val sentName = safeFileName(if (isImage) ensureJpegName(name) else name)
                val sentMime = if (isImage) "image/jpeg" else mimeType.ifBlank { "application/octet-stream" }
                mutableTransfers.value = mutableTransfers.value + (
                    transferId to TransferProgress(transferId, sentName, 0, bytes.size.toLong(), false)
                )
                val now = System.currentTimeMillis()
                val attachmentDirectory = File(appContext.filesDir, "attachments").apply { mkdirs() }
                val localFile = File(attachmentDirectory, "$transferId-$sentName").apply { writeBytes(bytes) }
                chatDao.upsert(
                    ChatMessageEntity(
                        messageId = transferId,
                        roomId = roomId,
                        senderId = deviceId,
                        nickname = nickname,
                        text = sentName,
                        timestamp = now,
                        attachmentName = sentName,
                        attachmentPath = localFile.absolutePath,
                        attachmentMimeType = sentMime,
                        isImage = isImage
                    )
                )
                val chunkCount = (bytes.size + CHUNK_BYTES - 1) / CHUNK_BYTES
                sender.send(
                    Message.FileStart(
                        deviceId, now, transferId, sentName, sentMime, bytes.size.toLong(), isImage
                    )
                )
                startSent = true
                var offset = 0
                repeat(chunkCount) { index ->
                    val end = minOf(offset + CHUNK_BYTES, bytes.size)
                    val chunkBytes = bytes.copyOfRange(offset, end)
                    sender.send(
                        Message.FileChunk(
                            deviceId,
                            System.currentTimeMillis(),
                            transferId,
                            index,
                            chunkCount,
                            Base64.encodeToString(chunkBytes, Base64.NO_WRAP)
                        )
                    )
                    mutableTransfers.value = mutableTransfers.value + (
                        transferId to TransferProgress(
                            transferId, sentName, end.toLong(),
                            bytes.size.toLong(), false
                        )
                    )
                    offset = end
                }
                sender.send(Message.FileEnd(deviceId, System.currentTimeMillis(), transferId))
                chatDao.setDeliveryState(transferId, ChatMessageEntity.DELIVERY_SENT)
                mutableTransfers.value = mutableTransfers.value - transferId
            } catch (cancelled: CancellationException) {
                if (startSent && !remotelyCancelled.remove(transferId)) {
                    withContext(NonCancellable) {
                        try {
                            sender.send(
                                Message.FileCancel(
                                    deviceId,
                                    System.currentTimeMillis(),
                                    transferId,
                                    "Отменено отправителем"
                                )
                            )
                        } catch (_: Exception) {
                            // Cancellation remains local if the connection is already gone.
                        }
                    }
                }
                mutableTransfers.value = mutableTransfers.value - transferId
                throw cancelled
            } catch (error: Exception) {
                if (startSent) {
                    withContext(NonCancellable) {
                        try {
                            sender.send(
                                Message.FileCancel(
                                    deviceId,
                                    System.currentTimeMillis(),
                                    transferId,
                                    error.message ?: "Передача прервана"
                                )
                            )
                        } catch (_: Exception) {
                            // The connection may already have been lost.
                        }
                    }
                }
                mutableTransfers.value = mutableTransfers.value + (
                    transferId to TransferProgress(
                        transferId,
                        name,
                        0,
                        0,
                        false,
                        error.message ?: "Не удалось отправить файл"
                    )
                )
            } finally {
                activeJobs.remove(transferId)
            }
        }
        activeJobs[transferId] = job
        job.start()
        return transferId
    }

    suspend fun cancelTransfer(transferId: String) {
        activeJobs[transferId]?.cancel(CancellationException("Отправка отменена"))
        if (incoming.remove(transferId) != null) {
            try {
                sender.send(
                    Message.FileCancel(
                        deviceId,
                        System.currentTimeMillis(),
                        transferId,
                        "Отменено получателем"
                    )
                )
            } catch (_: Exception) {
                // The receiver can still cancel locally if the sender has disconnected.
            }
        }
        mutableTransfers.value = mutableTransfers.value - transferId
    }

    suspend fun handle(message: Message) {
        when (message) {
            is Message.Chat -> {
                chatDao.upsert(
                    ChatMessageEntity(
                        messageId = message.messageId,
                        roomId = roomId,
                        senderId = message.from,
                        nickname = message.nickname,
                        text = message.text,
                        timestamp = message.ts,
                        deliveryState = ChatMessageEntity.DELIVERY_SENT
                    )
                )
            }

            is Message.FileStart -> if (message.from != deviceId) receiveStart(message)
            is Message.FileChunk -> if (message.from != deviceId) receiveChunk(message)
            is Message.FileEnd -> if (message.from == deviceId) {
                chatDao.setDeliveryState(message.transferId, ChatMessageEntity.DELIVERY_SENT)
                mutableTransfers.value = mutableTransfers.value - message.transferId
            } else {
                receiveEnd(message)
            }
            is Message.FileCancel -> {
                incoming.remove(message.transferId)
                if (message.from != deviceId && activeJobs.containsKey(message.transferId)) {
                    remotelyCancelled += message.transferId
                    activeJobs[message.transferId]?.cancel(
                        CancellationException(message.reason ?: "Получатель отменил передачу")
                    )
                }
                mutableTransfers.value = mutableTransfers.value - message.transferId
            }

            else -> Unit
        }
    }

    fun close() {
        activeJobs.values.forEach { it.cancel() }
        activeJobs.clear()
        incoming.clear()
        remotelyCancelled.clear()
        scope.cancel()
    }

    private suspend fun receiveStart(message: Message.FileStart) {
        val limit = if (message.isImage) MAX_IMAGE_BYTES else MAX_FILE_BYTES
        require(message.size in 0..limit.toLong()) { "Отправленный файл превышает лимит" }
        require(incoming[message.transferId] == null) { "Передача файла уже началась" }
        incoming[message.transferId] = IncomingTransfer(
            senderId = message.from,
            name = safeFileName(message.name),
            mimeType = message.mimeType,
            size = message.size,
            isImage = message.isImage
        )
        mutableTransfers.value = mutableTransfers.value + (
            message.transferId to TransferProgress(
                message.transferId, message.name, 0, message.size, true
            )
        )
    }

    private suspend fun receiveChunk(message: Message.FileChunk) {
        val transfer = incoming[message.transferId] ?: return
        require(message.index == transfer.nextChunk) { "Нарушен порядок блоков файла" }
        require(message.total > 0 && message.index < message.total) { "Некорректный блок файла" }
        val expectedTotal = ((transfer.size + CHUNK_BYTES - 1) / CHUNK_BYTES).toInt()
        require(message.total == expectedTotal) { "Некорректное число блоков файла" }
        if (transfer.totalChunks == 0) transfer.totalChunks = message.total
        require(transfer.totalChunks == message.total) { "Изменилось число блоков файла" }
        val data = try {
            Base64.decode(message.dataBase64, Base64.DEFAULT)
        } catch (error: IllegalArgumentException) {
            throw IOException("Некорректный блок файла", error)
        }
        require(data.size <= CHUNK_BYTES) { "Блок файла превышает допустимый размер" }
        require(transfer.bytes.size().toLong() + data.size <= transfer.size) { "Получен лишний объём данных" }
        transfer.bytes.write(data)
        transfer.nextChunk++
        mutableTransfers.value = mutableTransfers.value + (
            message.transferId to TransferProgress(
                message.transferId, transfer.name, transfer.bytes.size().toLong(), transfer.size, true
            )
        )
    }

    private suspend fun receiveEnd(message: Message.FileEnd) {
        val transfer = incoming.remove(message.transferId) ?: return
        val bytes = transfer.bytes.toByteArray()
        require(bytes.size.toLong() == transfer.size) { "Файл получен не полностью" }
        if (transfer.totalChunks > 0) require(transfer.nextChunk == transfer.totalChunks) {
            "Получены не все блоки файла"
        }
        val destination = File(appContext.filesDir, "attachments").apply { mkdirs() }
        val file = File(destination, "${message.transferId}-${transfer.name}")
        file.writeBytes(bytes)
        chatDao.upsert(
            ChatMessageEntity(
                messageId = message.transferId,
                roomId = roomId,
                senderId = transfer.senderId,
                nickname = resolveNickname(transfer.senderId),
                text = transfer.name,
                timestamp = message.ts,
                attachmentName = transfer.name,
                attachmentPath = file.absolutePath,
                attachmentMimeType = transfer.mimeType,
                isImage = transfer.isImage,
                deliveryState = ChatMessageEntity.DELIVERY_SENT
            )
        )
        mutableTransfers.value = mutableTransfers.value - message.transferId
    }

    private fun readAttachment(uri: Uri, isImage: Boolean): ByteArray =
        if (isImage) compressImage(uri) else {
            val input = contentResolver.openInputStream(uri)
                ?: throw IOException("Не удалось открыть выбранный файл")
            input.use { stream ->
                val output = ByteArrayOutputStream()
                val buffer = ByteArray(8 * 1024)
                var total = 0
                while (true) {
                    val count = stream.read(buffer)
                    if (count < 0) break
                    total += count
                    if (total > MAX_FILE_BYTES) throw IOException("Файл превышает 5 МБ")
                    output.write(buffer, 0, count)
                }
                output.toByteArray()
            }
        }

    private fun compressImage(uri: Uri): ByteArray {
        val input = contentResolver.openInputStream(uri)
            ?: throw IOException("Не удалось открыть выбранное изображение")
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        input.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) throw IOException("Формат изображения не поддерживается")

        var sample = 1
        while (max(bounds.outWidth / sample, bounds.outHeight / sample) > MAX_IMAGE_SIDE * 2) sample *= 2
        val decodeOptions = BitmapFactory.Options().apply { inSampleSize = sample }
        val bitmapInput = contentResolver.openInputStream(uri)
            ?: throw IOException("Не удалось прочитать изображение")
        val decoded = bitmapInput.use { BitmapFactory.decodeStream(it, null, decodeOptions) }
            ?: throw IOException("Не удалось декодировать изображение")

        var current = decoded
        try {
            while (true) {
                val longest = max(current.width, current.height)
                if (longest > MAX_IMAGE_SIDE) {
                    val scale = MAX_IMAGE_SIDE.toFloat() / longest
                    val scaled = Bitmap.createScaledBitmap(
                        current,
                        (current.width * scale).roundToInt().coerceAtLeast(1),
                        (current.height * scale).roundToInt().coerceAtLeast(1),
                        true
                    )
                    if (current !== decoded) current.recycle()
                    current = scaled
                }
                val output = ByteArrayOutputStream()
                current.compress(Bitmap.CompressFormat.JPEG, 80, output)
                val bytes = output.toByteArray()
                if (bytes.size <= MAX_IMAGE_BYTES) return bytes
                if (max(current.width, current.height) <= 256) {
                    throw IOException("Изображение после сжатия превышает 2 МБ")
                }
                val scaled = Bitmap.createScaledBitmap(
                    current,
                    (current.width * 0.8f).roundToInt().coerceAtLeast(1),
                    (current.height * 0.8f).roundToInt().coerceAtLeast(1),
                    true
                )
                if (current !== decoded) current.recycle()
                current = scaled
            }
        } finally {
            if (!decoded.isRecycled) decoded.recycle()
            if (current !== decoded && !current.isRecycled) current.recycle()
        }
    }

    private fun ensureJpegName(name: String): String =
        (name.substringBeforeLast('.', name)).takeIf { it.isNotBlank() }?.plus(".jpg") ?: "image.jpg"

    private fun safeFileName(name: String): String =
        name.substringAfterLast('/').substringAfterLast('\\').take(120).ifBlank { "attachment" }

    companion object {
        const val MAX_IMAGE_SIDE = 1024
        const val MAX_IMAGE_BYTES = 2 * 1024 * 1024
        const val MAX_FILE_BYTES = 5 * 1024 * 1024
        const val CHUNK_BYTES = 12 * 1024
    }
}
