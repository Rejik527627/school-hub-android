package ru.schoolhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

@Composable
fun HomeScreen(
    viewModel: HubViewModel,
    onCreate: () -> Unit,
    onJoin: () -> Unit
) {
    val nickname by viewModel.nickname.collectAsStateWithLifecycle()
    val error by viewModel.error.collectAsStateWithLifecycle()
    val darkTheme by viewModel.darkTheme.collectAsStateWithLifecycle()

    Column(
        modifier = Modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        GlassTextButton(
            text = if (darkTheme) "☀  Светлая тема" else "☾  Тёмная тема",
            onClick = viewModel::toggleTheme,
            selected = darkTheme,
            modifier = Modifier.align(Alignment.Start)
        )
        Spacer(Modifier.weight(1f))
        Column(
            modifier = Modifier.fillMaxWidth()
                .liquidGlass()
                .padding(24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                "Школьный хаб",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                "Общайтесь и играйте рядом — без интернета.",
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyLarge
            )
            Spacer(Modifier.height(6.dp))
            OutlinedTextField(
                value = nickname,
                onValueChange = viewModel::setNickname,
                label = { Text("Ваш никнейм") },
                singleLine = true,
                modifier = Modifier.fillMaxWidth().glassTextField(),
                shape = androidx.compose.foundation.shape.RoundedCornerShape(20.dp),
                colors = glassTextFieldColors()
            )
            if (error != null) {
                Text(error.orEmpty(), color = MaterialTheme.colorScheme.error)
                GlassTextButton(text = "Скрыть", onClick = viewModel::clearError)
            }
            Spacer(Modifier.height(4.dp))
            GlassButton(onClick = onCreate, modifier = Modifier.fillMaxWidth()) {
                Text("Создать комнату")
            }
            GlassTextButton(
                text = "Присоединиться к комнате",
                onClick = onJoin,
                modifier = Modifier.fillMaxWidth()
            )
        }
        Spacer(Modifier.weight(1f))
    }
}
