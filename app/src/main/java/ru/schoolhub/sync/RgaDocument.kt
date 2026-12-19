package ru.schoolhub.sync

import ru.schoolhub.protocol.CharId
import ru.schoolhub.protocol.SnapshotChar

sealed interface RgaOperation {
    data class Insert(
        val afterId: CharId?,
        val newId: CharId,
        val char: String
    ) : RgaOperation

    data class Delete(val id: CharId) : RgaOperation
}

data class RgaSnapshot(
    val chars: List<SnapshotChar>,
    val headId: CharId
)

class RgaDocument(private val deviceId: String) {
    private data class Node(
        val id: CharId,
        val afterId: CharId?,
        val char: String,
        var deleted: Boolean
    )

    private val nodes = LinkedHashMap<CharId, Node>()
    private val pendingDeletes = HashSet<CharId>()
    private var counter = 0L

    init {
        require(deviceId.isNotBlank()) { "deviceId не может быть пустым" }
    }

    val text: String
        get() = orderedNodes().asSequence()
            .filterNot { it.deleted }
            .joinToString(separator = "") { it.char }

    fun insert(afterId: CharId?, char: String): RgaOperation.Insert {
        require(afterId == null || nodes.containsKey(afterId)) { "Позиция вставки неизвестна" }
        require(char.codePointCount(0, char.length) == 1) { "Операция должна содержать один символ" }
        val id = nextId()
        val operation = RgaOperation.Insert(afterId, id, char)
        applyInsert(operation)
        return operation
    }

    fun delete(id: CharId): RgaOperation.Delete {
        val operation = RgaOperation.Delete(id)
        applyDelete(operation)
        return operation
    }

    fun apply(operation: RgaOperation) {
        when (operation) {
            is RgaOperation.Insert -> applyInsert(operation)
            is RgaOperation.Delete -> applyDelete(operation)
        }
    }

    fun visibleIds(): List<CharId> =
        orderedNodes().filterNot { it.deleted }.map { it.id }

    fun snapshot(): RgaSnapshot = RgaSnapshot(
        chars = orderedNodes().map { node ->
            SnapshotChar(
                id = node.id,
                char = node.char,
                deleted = node.deleted,
                afterId = node.afterId
            )
        },
        headId = HEAD_ID
    )

    fun loadSnapshot(snapshot: RgaSnapshot) {
        val restored = LinkedHashMap<CharId, Node>(snapshot.chars.size)
        snapshot.chars.forEach { entry ->
            validateChar(entry.char)
            validateId(entry.id)
            require(entry.id != entry.afterId) { "Символ не может быть родителем самого себя" }
            require(restored.put(
                entry.id,
                Node(entry.id, entry.afterId, entry.char, entry.deleted)
            ) == null) {
                "Snapshot содержит повторяющийся ID"
            }
        }
        require(snapshot.headId == HEAD_ID) { "Snapshot содержит неизвестный headId" }
        restored.values.forEach { node ->
            require(node.afterId == null || restored.containsKey(node.afterId)) {
                "Snapshot содержит отсутствующего родителя"
            }
        }
        require(isAcyclic(restored)) { "Snapshot содержит цикл" }

        nodes.clear()
        nodes.putAll(restored)
        pendingDeletes.clear()
        counter = maxOf(
            counter,
            nodes.keys.asSequence()
                .filter { it.deviceId == deviceId }
                .maxOfOrNull { it.counter } ?: 0L
        )
    }

    private fun applyInsert(operation: RgaOperation.Insert) {
        validateChar(operation.char)
        validateId(operation.newId)
        require(operation.newId != operation.afterId) { "Символ не может быть родителем самого себя" }
        val existing = nodes[operation.newId]
        if (existing != null) {
            require(existing.afterId == operation.afterId && existing.char == operation.char) {
                "Конфликт содержимого для ID ${operation.newId}"
            }
            return
        }

        val node = Node(
            id = operation.newId,
            afterId = operation.afterId,
            char = operation.char,
            deleted = pendingDeletes.remove(operation.newId)
        )
        nodes[operation.newId] = node
        if (operation.newId.deviceId == deviceId) {
            counter = maxOf(counter, operation.newId.counter)
        }
    }

    private fun applyDelete(operation: RgaOperation.Delete) {
        validateId(operation.id)
        val node = nodes[operation.id]
        if (node == null) {
            pendingDeletes += operation.id
        } else {
            node.deleted = true
        }
    }

    private fun nextId(): CharId {
        do {
            counter += 1
            require(counter > 0) { "Счётчик символов исчерпан" }
        } while (nodes.containsKey(CharId(deviceId, counter)))
        return CharId(deviceId, counter)
    }

    private fun orderedNodes(): List<Node> {
        val children = nodes.values.groupBy { it.afterId }
        val comparator = compareBy<Node>({ it.id.deviceId }, { it.id.counter })
        val result = ArrayList<Node>(nodes.size)
        val visited = HashSet<CharId>()

        fun appendChildren(parentId: CharId?) {
            children[parentId].orEmpty().sortedWith(comparator).forEach { node ->
                if (visited.add(node.id)) {
                    result += node
                    appendChildren(node.id)
                }
            }
        }
        appendChildren(null)
        return result
    }

    private fun validateChar(char: String) {
        require(char.codePointCount(0, char.length) == 1) { "Операция должна содержать один символ" }
    }

    private fun validateId(id: CharId) {
        require(id.deviceId.isNotBlank() && id.counter > 0) { "Некорректный ID символа" }
        require(id != HEAD_ID) { "ID головы документа нельзя использовать для символа" }
    }

    private fun isAcyclic(candidate: Map<CharId, Node>): Boolean {
        candidate.keys.forEach { start ->
            val path = HashSet<CharId>()
            var current: CharId? = start
            while (current != null) {
                if (!path.add(current)) return false
                current = candidate[current]?.afterId
            }
        }
        return true
    }

    companion object {
        val HEAD_ID = CharId("", 0)
    }
}
