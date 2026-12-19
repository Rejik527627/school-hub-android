package ru.schoolhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.schoolhub.room.RoomConnectionStatus

@Composable
fun RoomScreen(viewModel: HubViewModel, onLeave: () -> Unit) {
    val room by viewModel.rooms.roomState.collectAsStateWithLifecycle()
    var selectedTab by remember { mutableIntStateOf(0) }
    val tabs = listOf("Чат", "Документ", "Игра")

    Column(Modifier.fillMaxSize()) {
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(
                    if (room.isHost) "Ваша комната" else "Комната",
                    style = MaterialTheme.typography.titleLarge
                )
                Text(connectionLabel(room.status), style = MaterialTheme.typography.bodySmall)
            }
            if (room.status == RoomConnectionStatus.RECONNECT_REQUIRED) {
                GlassTextButton("Переподключиться", viewModel::reconnect)
            }
            GlassTextButton("Выйти", onLeave)
        }

        if (room.isHost && room.pin != null) {
            Card(
                Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).liquidGlass(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                colors = CardDefaults.cardColors(containerColor = androidx.compose.ui.graphics.Color.Transparent)
            ) {
                Column(Modifier.padding(12.dp)) {
                    Text(
                        "Данные для второго устройства",
                        style = MaterialTheme.typography.titleMedium
                    )
                    if (room.transportKind == ru.schoolhub.transport.TransportKind.TCP) {
                        Text("Точка доступа: ${room.hotspotSsid.orEmpty()}")
                        Text("Пароль: ${room.hotspotPassword?.ifBlank { "без пароля" } ?: "не указан"}")
                        Text("На втором устройстве подключитесь к этой сети и выберите «Wi-Fi».")
                        Text("Адрес для ручного подключения (порт 8888):")
                        if (room.hostAddresses.isEmpty()) {
                            Text("IP пока не обнаружен; попробуйте автопоиск после подключения к точке.")
                        } else {
                            room.hostAddresses.forEach { address ->
                                Text(
                                    "$address:${ru.schoolhub.transport.Transport.TCP_PORT}",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                    } else {
                        Text("Подключитесь к комнате через Bluetooth.")
                    }
                    Text("PIN для входа: ${room.pin}")
                }
            }
        }
        LazyRow(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(room.users, key = { it.deviceId }) { user ->
                Text(
                    user.nickname + if (user.deviceId == room.localDeviceId) " (вы)" else "",
                        modifier = Modifier.padding(vertical = 8.dp, horizontal = 4.dp)
                            .liquidGlass(androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                            .padding(horizontal = 10.dp, vertical = 6.dp),
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        room.error?.let {
            Text(it, color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(horizontal = 16.dp))
        }
        if (room.status == RoomConnectionStatus.CLOSED) {
            Column(Modifier.fillMaxSize().padding(24.dp), verticalArrangement = Arrangement.Center) {
                Text("Комната закрыта", style = MaterialTheme.typography.headlineSmall)
                Text("Хост завершил комнату. Создайте новую или присоединитесь к другой.")
                GlassButton(onClick = onLeave) { Text("На главную") }
            }
        } else {
            LiquidTabBar(tabs, selectedTab, onSelected = { selectedTab = it }, modifier = Modifier.padding(horizontal = 12.dp))
            when (selectedTab) {
                0 -> ChatScreen(viewModel)
                1 -> DocumentScreen(viewModel)
                else -> GameScreen(viewModel)
            }
        }
    }
}

private fun connectionLabel(status: RoomConnectionStatus): String =
    when (status) {
        RoomConnectionStatus.IDLE -> "Нет комнаты"
        RoomConnectionStatus.STARTING -> "Создаём комнату…"
        RoomConnectionStatus.WAITING -> "Ожидаем участников"
        RoomConnectionStatus.CONNECTING -> "Подключаемся…"
        RoomConnectionStatus.CONNECTED -> "На связи"
        RoomConnectionStatus.RECONNECTING -> "Связь потеряна, переподключаемся…"
        RoomConnectionStatus.RECONNECT_REQUIRED -> "Не удалось подключиться"
        RoomConnectionStatus.CLOSED -> "Комната закрыта"
        RoomConnectionStatus.ERROR -> "Ошибка"
    }
