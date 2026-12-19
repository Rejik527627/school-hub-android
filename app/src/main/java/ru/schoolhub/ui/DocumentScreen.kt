package ru.schoolhub.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.OffsetMapping
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.input.TransformedText
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle

private val CursorPalette = listOf(
    Color(0xFFB3261E),
    Color(0xFF006C4C),
    Color(0xFF6750A4),
    Color(0xFF8A4F00),
    Color(0xFF0061A4),
    Color(0xFF984061)
)

@Composable
fun DocumentScreen(viewModel: HubViewModel) {
    val text by viewModel.rooms.documentText.collectAsStateWithLifecycle()
    val cursors by viewModel.rooms.documentCursors.collectAsStateWithLifecycle()
    val cursorOffsets by viewModel.rooms.documentCursorOffsets.collectAsStateWithLifecycle()
    val room by viewModel.rooms.roomState.collectAsStateWithLifecycle()
    var fieldValue by remember { mutableStateOf(TextFieldValue(text)) }

    LaunchedEffect(text) {
        if (fieldValue.text != text) {
            fieldValue = fieldValue.copy(
                text = text,
                selection = androidx.compose.ui.text.TextRange(
                    fieldValue.selection.end.coerceIn(0, text.length)
                )
            )
        }
    }

    val cursorColors = remember(cursorOffsets, room.localDeviceId) {
        cursorOffsets.filterKeys { it != room.localDeviceId }
            .mapValues { (id, _) -> CursorPalette[(id.hashCode() and Int.MAX_VALUE) % CursorPalette.size] }
    }
    val transformation = remember(cursorOffsets, cursorColors, text) {
        CursorHighlightTransformation(cursorOffsets, cursorColors)
    }

    Column(Modifier.fillMaxSize().padding(12.dp)) {
        Text("Общий документ", style = MaterialTheme.typography.titleLarge)
        Text(
            "Изменения рассылаются сразу. Удалённые символы остаются в структуре синхронизации.",
            style = MaterialTheme.typography.bodySmall
        )
        OutlinedTextField(
            value = fieldValue,
            onValueChange = { value ->
                fieldValue = value
                viewModel.editDocument(value.text)
                val caret = value.selection.end.coerceIn(0, value.text.length)
                val codePointIndex = value.text.codePointCount(0, caret)
                viewModel.updateCursorAt(codePointIndex)
            },
            modifier = Modifier.fillMaxWidth().weight(1f).padding(top = 12.dp).glassTextField(),
            shape = androidx.compose.foundation.shape.RoundedCornerShape(24.dp),
            colors = glassTextFieldColors(),
            textStyle = TextStyle(fontFamily = FontFamily.Monospace),
            visualTransformation = transformation,
            placeholder = { Text("Начните писать…") }
        )
        val remoteCursors = cursors.filterKeys { it != room.localDeviceId }
        if (remoteCursors.isNotEmpty()) {
            Text("Курсоры участников", style = MaterialTheme.typography.titleSmall)
            Row(
                modifier = Modifier.fillMaxWidth().verticalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                remoteCursors.forEach { (deviceId, _) ->
                    val nickname = room.users.firstOrNull { it.deviceId == deviceId }?.nickname ?: deviceId
                    Text(
                        "$nickname · позиция ${(cursorOffsets[deviceId] ?: 0) + 1}",
                        color = cursorColors[deviceId] ?: MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }
    }
}

private class CursorHighlightTransformation(
    private val offsets: Map<String, Int>,
    private val colors: Map<String, Color>
) : VisualTransformation {
    override fun filter(text: AnnotatedString): TransformedText {
        val builder = AnnotatedString.Builder(text)
        offsets.forEach { (deviceId, offset) ->
            val color = colors[deviceId] ?: return@forEach
            val index = offset.coerceIn(0, text.length)
            if (index > 0) {
                builder.addStyle(
                    SpanStyle(background = color.copy(alpha = 0.35f)),
                    (index - 1).coerceAtLeast(0),
                    index
                )
            }
        }
        return TransformedText(builder.toAnnotatedString(), OffsetMapping.Identity)
    }
}
