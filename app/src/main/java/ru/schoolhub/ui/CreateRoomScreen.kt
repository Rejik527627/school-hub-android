package ru.schoolhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ru.schoolhub.transport.TransportKind

@Composable
fun CreateRoomScreen(
    viewModel: HubViewModel,
    onCreate: (TransportKind, String, String, Boolean) -> Unit,
    onOpenWifiSettings: () -> Unit,
    onBack: () -> Unit
) {
    var kind by remember { mutableStateOf(TransportKind.BLUETOOTH) }
    var useSystemHotspot by rememberSaveable { mutableStateOf(true) }
    var hotspotSsid by rememberSaveable { mutableStateOf("") }
    var hotspotPassword by rememberSaveable { mutableStateOf("") }
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text("Создать комнату", style = MaterialTheme.typography.headlineMedium)
        Spacer(Modifier.height(4.dp))
        TransportChoice("Bluetooth", kind == TransportKind.BLUETOOTH) {
            kind = TransportKind.BLUETOOTH
        }
        TransportChoice("Wi-Fi-точка доступа", kind == TransportKind.TCP) {
            kind = TransportKind.TCP
        }
        Text(
            if (kind == TransportKind.BLUETOOTH) {
                "Устройство станет видимым для подключения по Bluetooth."
            } else {
                "Рекомендуемый режим сам создаёт локальную точку доступа и показывает данные для второго телефона."
            },
            style = MaterialTheme.typography.bodyMedium
        )
        if (kind == TransportKind.TCP) {
            TransportChoice(
                "Создать временную точку автоматически",
                useSystemHotspot
            ) { useSystemHotspot = true }
            TransportChoice(
                "Использовать свою точку доступа",
                !useSystemHotspot
            ) { useSystemHotspot = false }
            if (useSystemHotspot) {
                Text(
                    "Android назначит имя и пароль автоматически. Выключите другую активную точку доступа, если она мешает.",
                    style = MaterialTheme.typography.bodySmall
                )
            } else {
                Text(
                    "Сначала настройте точку доступа в Android. Приложение не может менять системные данные напрямую.",
                    style = MaterialTheme.typography.bodySmall
                )
                GlassTextButton("Открыть настройки сети", onOpenWifiSettings)
                OutlinedTextField(
                    value = hotspotSsid,
                    onValueChange = { hotspotSsid = it.take(32) },
                    label = { Text("Имя точки доступа") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth().glassTextField(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    colors = glassTextFieldColors()
                )
                OutlinedTextField(
                    value = hotspotPassword,
                    onValueChange = { hotspotPassword = it.take(63) },
                    label = { Text("Пароль точки доступа (можно пустой)") },
                    singleLine = true,
                    visualTransformation = PasswordVisualTransformation(),
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password),
                    modifier = Modifier.fillMaxWidth().glassTextField(),
                    shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                    colors = glassTextFieldColors()
                )
            }
        }
        if (nickname.isBlank()) {
            Spacer(Modifier.height(12.dp))
            Text("Сначала укажите никнейм на главном экране.", color = MaterialTheme.colorScheme.error)
        }
        error?.let {
            Spacer(Modifier.height(12.dp))
            Text(it, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.height(24.dp))
        GlassButton(
            onClick = {
                viewModel.clearError()
                when {
                    nickname.isBlank() -> viewModel.showError("Сначала укажите никнейм.")
                    kind == TransportKind.TCP && !useSystemHotspot && hotspotSsid.isBlank() ->
                        viewModel.showError("Укажите имя точки доступа, включённой в настройках Android.")
                    kind == TransportKind.TCP && !useSystemHotspot &&
                        hotspotPassword.isNotBlank() && hotspotPassword.length < 8 ->
                        viewModel.showError("Пароль точки доступа должен содержать не менее 8 символов.")
                    else -> onCreate(kind, hotspotSsid, hotspotPassword, useSystemHotspot)
                }
            },
            modifier = Modifier.fillMaxWidth()
        ) {
            Text("Создать")
        }
        GlassTextButton("Назад", onBack, modifier = Modifier.fillMaxWidth())
    }
}

@Composable
internal fun TransportChoice(label: String, selected: Boolean, onSelect: () -> Unit) {
    GlassChoice(label, selected, onSelect, modifier = Modifier.fillMaxWidth())
}
