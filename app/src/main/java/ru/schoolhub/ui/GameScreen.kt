package ru.schoolhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.schoolhub.sync.TicTacToeState

@Composable
fun GameScreen(viewModel: HubViewModel) {
    val game by viewModel.rooms.gameState.collectAsStateWithLifecycle()
    val room by viewModel.rooms.roomState.collectAsStateWithLifecycle()
    val localId = room.localDeviceId
    val playerOne = room.users.firstOrNull { it.deviceId == game.playerOneId }?.nickname ?: "Игрок 1"
    val playerTwo = room.users.firstOrNull { it.deviceId == game.playerTwoId }?.nickname ?: "Игрок 2"
    val status = when {
        game.winner == TicTacToeState.DRAW -> "Ничья"
        game.winner != null -> "Победил ${room.users.firstOrNull { it.deviceId == game.winner }?.nickname ?: game.winner}"
        game.playerTwoId == null -> "Ожидаем второго игрока"
        game.turn == game.playerOneId -> "Ходит $playerOne"
        game.turn == game.playerTwoId -> "Ходит $playerTwo"
        else -> "Ожидание хода"
    }
    val canMove = game.turn == localId && game.playerTwoId != null && game.winner == null

    Column(
        modifier = Modifier.fillMaxWidth().padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text("Крестики-нолики", style = MaterialTheme.typography.titleLarge)
        Text(status, style = MaterialTheme.typography.titleMedium)
        Text("$playerOne: ×   ·   $playerTwo: ○", style = MaterialTheme.typography.bodyMedium)
        repeat(3) { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                repeat(3) { column ->
                    val cell = row * 3 + column
                    val label = when (game.board[cell]) {
                        1 -> "×"
                        2 -> "○"
                        else -> ""
                    }
                    OutlinedButton(
                        onClick = { viewModel.makeMove(cell) },
                        enabled = canMove && game.board[cell] == 0,
                        modifier = Modifier.weight(1f).aspectRatio(1f)
                            .liquidGlass(androidx.compose.foundation.shape.RoundedCornerShape(24.dp)),
                        shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp)
                    ) {
                        Text(label, style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
                    }
                }
            }
        }
        if (room.isHost) {
            GlassButton(onClick = viewModel::newGame, modifier = Modifier.fillMaxWidth()) {
                Text("Новая партия")
            }
        }
    }
}
