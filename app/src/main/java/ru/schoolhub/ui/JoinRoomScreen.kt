package ru.schoolhub.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.schoolhub.transport.DiscoveredHost
import ru.schoolhub.transport.Transport
import ru.schoolhub.transport.normalizeIpv4Address
import ru.schoolhub.transport.TransportKind

@Composable
fun JoinRoomScreen(
    viewModel: HubViewModel,
    onScan: (TransportKind) -> Unit,
    onConnectWifi: (String, String) -> Unit,
    onJoin: (DiscoveredHost, String) -> Unit,
    onBack: () -> Unit
) {
    var kind by remember { mutableStateOf(TransportKind.BLUETOOTH) }
    var selectedHost by remember { mutableStateOf<DiscoveredHost?>(null) }
    var pin by rememberSaveable { mutableStateOf("") }
    var ssid by rememberSaveable { mutableStateOf("") }
    var password by rememberSaveable { mutableStateOf("") }
    var hostIp by rememberSaveable { mutableStateOf("") }
    val hosts by viewModel.rooms.discoveredHosts.collectAsStateWithLifecycle()
    val roomState by viewModel.rooms.roomState.collectAsStateWithLifecycle()
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val discovering by viewModel.discovering.collectAsStateWithLifecycle()

    LaunchedEffect(kind) {
        onScan(kind)
    }

    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(16.dp)) {
        Text("Присоединиться", style = MaterialTheme.typography.headlineMedium)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            GlassChoice("Bluetooth", kind == TransportKind.BLUETOOTH, onSelect = {
                kind = TransportKind.BLUETOOTH
                selectedHost = null
            })
            GlassChoice("Wi-Fi", kind == TransportKind.TCP, onSelect = {
                kind = TransportKind.TCP
                selectedHost = null
            })
        }
        if (kind == TransportKind.TCP) {
            OutlinedTextField(
                ssid,
                { ssid = it },
                label = { Text("Имя точки доступа хоста") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().glassTextField(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                colors = glassTextFieldColors()
            )
            OutlinedTextField(
                password,
                { password = it },
                label = { Text("Пароль точки доступа") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().glassTextField(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                colors = glassTextFieldColors()
            )
            GlassButton(
                onClick = { onConnectWifi(ssid, password) },
                enabled = ssid.isNotBlank(),
                primary = false,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Подключиться и найти комнаты")
            }
            Text(
                "Если поиск не сработал, введите IP, показанный на экране хоста. Порт 8888 добавится автоматически.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = hostIp,
                onValueChange = {
                    hostIp = it.filter { char -> char.isDigit() || char == '.' }.take(15)
                    if (selectedHost?.id?.startsWith("manual:") == true) selectedHost = null
                },
                label = { Text("IP хоста, например 192.168.43.1") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                modifier = Modifier.fillMaxWidth().glassTextField(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                colors = glassTextFieldColors()
            )
            GlassButton(
                onClick = {
                    normalizeIpv4Address(hostIp)?.let { address ->
                        selectedHost = DiscoveredHost(
                            id = "manual:$address",
                            name = "Хост $address",
                            address = address,
                            kind = TransportKind.TCP
                        )
                    }
                },
                enabled = normalizeIpv4Address(hostIp) != null,
                primary = false,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text("Выбрать IP-адрес")
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            GlassButton(onClick = { onScan(kind) }, enabled = !discovering, modifier = Modifier.weight(1f)) {
                Text(if (discovering) "Ищем комнаты…" else "Найти комнаты")
            }
            GlassTextButton("Назад", onBack, modifier = Modifier.weight(1f))
        }
        if (roomState.error != null) {
            Text(roomState.error.orEmpty(), color = MaterialTheme.colorScheme.error)
        }
        Text("Найденные устройства", style = MaterialTheme.typography.titleMedium)
        LazyColumn(Modifier.fillMaxWidth().heightIn(max = 180.dp)) {
            items(hosts.filter { it.kind == kind }, key = { it.id }) { host ->
                Card(
                    modifier = Modifier.fillMaxWidth().padding(vertical = 4.dp)
                        .liquidGlass()
                        .clickable { selectedHost = host },
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
                    colors = CardDefaults.cardColors(containerColor = Color.Transparent)
                ) {
                    Column(Modifier.padding(12.dp)) {
                        Text(host.name, style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (host.kind == TransportKind.TCP) "${host.address}:${Transport.TCP_PORT}"
                            else host.address,
                            style = MaterialTheme.typography.bodySmall
                        )
                        if (selectedHost?.id == host.id) {
                            Text("Выбрано", color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }
        }
        if (kind == TransportKind.TCP && hosts.none { it.kind == TransportKind.TCP }) {
            Text(
                "Подключитесь к точке доступа хоста. Поиск комнат запустится автоматически.",
                style = MaterialTheme.typography.bodySmall
            )
        }
        OutlinedTextField(
            value = pin,
            onValueChange = { pin = it.filter(Char::isDigit).take(4) },
            label = { Text("PIN-подтверждение (4 цифры)") },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
            singleLine = true,
            modifier = Modifier.fillMaxWidth().glassTextField(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
            colors = glassTextFieldColors()
        )
        if (nickname.isBlank()) {
            Text("Укажите никнейм на главном экране.", color = MaterialTheme.colorScheme.error)
        }
        selectedHost?.let { host ->
            Text(
                "Выбрано: ${host.name} · ${host.address}",
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodySmall
            )
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Spacer(Modifier.height(8.dp))
        GlassButton(
            onClick = { selectedHost?.let { onJoin(it, pin) } },
            enabled = pin.length == 4 && nickname.isNotBlank() &&
                selectedHost != null,
            modifier = Modifier.fillMaxWidth()
        ) {
            Text(
                if (selectedHost?.id?.startsWith("manual:") == true) {
                    "Подключиться по IP и PIN"
                } else {
                    "Подтвердить PIN и войти"
                }
            )
        }
    }
}
