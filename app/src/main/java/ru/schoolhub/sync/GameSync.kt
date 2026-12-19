package ru.schoolhub.sync

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import ru.schoolhub.protocol.Message

data class TicTacToeState(
    val board: List<Int> = List(9) { 0 },
    val turn: String? = null,
    val winner: String? = null,
    val playerOneId: String? = null,
    val playerTwoId: String? = null
) {
    val isDraw: Boolean get() = winner == DRAW

    companion object {
        const val DRAW = "DRAW"
    }
}

class GameSync(
    private val deviceId: String,
    private val isHost: Boolean,
    private val currentUsers: () -> List<String>,
    private val sender: MessageSender
) {
    private val mutableState = MutableStateFlow(TicTacToeState())
    private val mutex = Mutex()
    val state: StateFlow<TicTacToeState> = mutableState.asStateFlow()

    suspend fun setPlayers(playerOneId: String, playerTwoId: String?) {
        if (!isHost) return
        mutex.withLock {
            val current = mutableState.value
            val next = current.copy(
                playerOneId = playerOneId,
                playerTwoId = playerTwoId,
                turn = current.turn?.takeIf { it == playerOneId || it == playerTwoId }
                    ?: playerOneId
            )
            mutableState.value = next
            publishState()
        }
    }

    suspend fun move(cell: Int) {
        require(cell in 0..8) { "Клетка должна быть от 0 до 8" }
        if (isHost) {
            processMove(deviceId, cell)
        } else {
            sender.send(Message.Move(deviceId, System.currentTimeMillis(), cell))
        }
    }

    suspend fun newGame() {
        require(isHost) { "Начать новую партию может только хост" }
        mutex.withLock {
            val old = mutableState.value
            val users = currentUsers()
            val first = old.playerOneId?.takeIf { it in users } ?: deviceId
            val second = old.playerTwoId?.takeIf { it in users && it != first }
                ?: users.firstOrNull { it != first }
            mutableState.value = TicTacToeState(
                turn = first,
                playerOneId = first,
                playerTwoId = second
            )
            publishState()
        }
    }

    suspend fun handle(message: Message) {
        when (message) {
            is Message.Move -> if (isHost) processMove(message.from, message.cell)
            is Message.NewGame -> if (isHost && message.from == deviceId) newGame()
            is Message.GameState -> if (!isHost) {
                mutableState.value = TicTacToeState(
                    board = message.board,
                    turn = message.turn,
                    winner = message.winner,
                    playerOneId = message.playerOneId,
                    playerTwoId = message.playerTwoId
                )
            }

            else -> Unit
        }
    }

    private suspend fun processMove(playerId: String, cell: Int) = mutex.withLock {
        val current = mutableState.value
        if (cell !in 0..8 || current.playerTwoId == null ||
            current.winner != null || current.board[cell] != 0
        ) return@withLock
        if (playerId != current.turn || playerId !in listOf(current.playerOneId, current.playerTwoId)) return@withLock

        val mark = if (playerId == current.playerOneId) 1 else 2
        val board = current.board.toMutableList().apply { this[cell] = mark }
        val winner = findWinner(board)?.let { if (it == 1) current.playerOneId else current.playerTwoId }
            ?: if (board.none { it == 0 }) TicTacToeState.DRAW else null
        val nextTurn = if (winner == null) {
            if (playerId == current.playerOneId) current.playerTwoId else current.playerOneId
        } else {
            null
        }
        mutableState.value = current.copy(board = board, winner = winner, turn = nextTurn)
        publishState()
    }

    private suspend fun publishState() {
        val current = mutableState.value
        sender.send(
            Message.GameState(
                from = deviceId,
                ts = System.currentTimeMillis(),
                board = current.board,
                turn = current.turn,
                winner = current.winner,
                playerOneId = current.playerOneId,
                playerTwoId = current.playerTwoId
            )
        )
    }

    private fun findWinner(board: List<Int>): Int? {
        val lines = listOf(
            listOf(0, 1, 2), listOf(3, 4, 5), listOf(6, 7, 8),
            listOf(0, 3, 6), listOf(1, 4, 7), listOf(2, 5, 8),
            listOf(0, 4, 8), listOf(2, 4, 6)
        )
        return lines.firstNotNullOfOrNull { line ->
            val value = board[line[0]]
            value.takeIf { it != 0 && line.all { index -> board[index] == value } }
        }
    }
}
