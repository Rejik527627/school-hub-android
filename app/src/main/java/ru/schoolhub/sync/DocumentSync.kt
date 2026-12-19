package ru.schoolhub.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.schoolhub.protocol.CharId
import ru.schoolhub.protocol.Message
import ru.schoolhub.protocol.SnapshotChar

class DocumentSync(
    private val deviceId: String,
    private val sender: MessageSender
) {
    private val document = RgaDocument(deviceId)
    private val documentMutex = Mutex()
    private val mutableText = MutableStateFlow("")
    private val mutableCursors = MutableStateFlow<Map<String, CharId?>>(emptyMap())
    private val mutableCursorOffsets = MutableStateFlow<Map<String, Int>>(emptyMap())

    val text: StateFlow<String> = mutableText.asStateFlow()
    val cursors: StateFlow<Map<String, CharId?>> = mutableCursors.asStateFlow()
    val cursorOffsets: StateFlow<Map<String, Int>> = mutableCursorOffsets.asStateFlow()

    suspend fun edit(newText: String) = documentMutex.withLock {
        val oldCodePoints = text.value.codePoints().toArray().toList()
        val newCodePoints = newText.codePoints().toArray().toList()
        val currentIds = document.visibleIds()

        var prefix = 0
        while (prefix < oldCodePoints.size && prefix < newCodePoints.size &&
            oldCodePoints[prefix] == newCodePoints[prefix]
        ) {
            prefix++
        }
        var suffix = 0
        while (suffix < oldCodePoints.size - prefix && suffix < newCodePoints.size - prefix &&
            oldCodePoints[oldCodePoints.lastIndex - suffix] == newCodePoints[newCodePoints.lastIndex - suffix]
        ) {
            suffix++
        }

        val deletedIds = currentIds.subList(prefix, oldCodePoints.size - suffix)
        deletedIds.forEach { id ->
            val operation = document.delete(id)
            sender.send(Message.Delete(deviceId, System.currentTimeMillis(), operation.id))
        }

        var afterId = if (prefix == 0) null else currentIds[prefix - 1]
        for (index in prefix until newCodePoints.size - suffix) {
            val char = String(Character.toChars(newCodePoints[index]))
            val operation = document.insert(afterId, char)
            sender.send(
                Message.Insert(
                    from = deviceId,
                    ts = System.currentTimeMillis(),
                    afterId = operation.afterId,
                    newId = operation.newId,
                    char = operation.char
                )
            )
            afterId = operation.newId
        }
        mutableText.value = document.text
        refreshCursorOffsets()
    }

    suspend fun setCursor(id: CharId?) {
        documentMutex.withLock {
            mutableCursors.value = mutableCursors.value + (deviceId to id)
            refreshCursorOffsets()
        }
        sender.send(Message.Cursor(deviceId, System.currentTimeMillis(), id))
    }

    suspend fun setCursorAtVisibleIndex(index: Int) {
        val cursorId = documentMutex.withLock {
            val ids = document.visibleIds()
            when {
                index <= 0 -> null
                index > ids.size -> ids.lastOrNull()
                else -> ids[index - 1]
            }
        }
        setCursor(cursorId)
    }

    suspend fun handle(message: Message) {
        when (message) {
            is Message.Insert -> {
                documentMutex.withLock {
                    document.apply(RgaOperation.Insert(message.afterId, message.newId, message.char))
                    mutableText.value = document.text
                    refreshCursorOffsets()
                }
            }

            is Message.Delete -> {
                documentMutex.withLock {
                    document.apply(RgaOperation.Delete(message.id))
                    mutableText.value = document.text
                    refreshCursorOffsets()
                }
            }

            is Message.Snapshot -> {
                documentMutex.withLock {
                    document.loadSnapshot(RgaSnapshot(message.chars, message.headId))
                    mutableText.value = document.text
                    refreshCursorOffsets()
                }
            }

            is Message.Cursor -> {
                documentMutex.withLock {
                    mutableCursors.value = mutableCursors.value + (message.from to message.id)
                    refreshCursorOffsets()
                }
            }

            else -> Unit
        }
    }

    suspend fun snapshot(from: String): Message.Snapshot {
        val snapshot = documentMutex.withLock { document.snapshot() }
        return Message.Snapshot(
            from = from,
            ts = System.currentTimeMillis(),
            chars = snapshot.chars.map { char ->
                SnapshotChar(char.id, char.char, char.deleted, char.afterId)
            },
            headId = snapshot.headId
        )
    }

    private fun refreshCursorOffsets() {
        val ids = document.visibleIds()
        val text = document.text
        mutableCursorOffsets.value = mutableCursors.value.mapValues { (_, cursorId) ->
            val index = if (cursorId == null) 0 else ids.indexOf(cursorId).let { if (it < 0) 0 else it + 1 }
            text.offsetByCodePoints(0, index.coerceAtMost(text.codePointCount(0, text.length)))
        }
    }
}
