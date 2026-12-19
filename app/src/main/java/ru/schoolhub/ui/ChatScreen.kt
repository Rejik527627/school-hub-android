package ru.schoolhub.ui

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import ru.schoolhub.data.ChatMessageEntity
import ru.schoolhub.sync.TransferProgress
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun ChatScreen(viewModel: HubViewModel) {
    val context = LocalContext.current
    val messages by viewModel.rooms.chatMessages.collectAsStateWithLifecycle()
    val transfers by viewModel.rooms.transfers.collectAsStateWithLifecycle()
    val typingUsers by viewModel.rooms.typingUsers.collectAsStateWithLifecycle()
    val users by viewModel.rooms.roomState.collectAsStateWithLifecycle()
    var draft by remember { mutableStateOf("") }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val name = displayName(context, uri)
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            viewModel.sendAttachment(uri, name, mime, isImage = mime.startsWith("image/"))
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        LazyColumn(
            modifier = Modifier.weight(1f, fill = true),
            reverseLayout = false,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            items(messages, key = { it.messageId }) { message ->
                ChatMessageRow(
                    message = message,
                    isOwn = message.senderId == users.localDeviceId,
                    onOpenAttachment = { openAttachment(context, message) }
                )
            }
        }

        if (typingUsers.any { it != users.localDeviceId }) {
            val names = users.users.filter { it.deviceId in typingUsers && it.deviceId != users.localDeviceId }
                .joinToString { it.nickname }
            Text("$names печатает…", style = MaterialTheme.typography.bodySmall)
        }

        transfers.values.forEach { transfer ->
            TransferRow(transfer, onCancel = { viewModel.cancelTransfer(transfer.transferId) })
        }

        Row(verticalAlignment = Alignment.CenterVertically) {
            GlassTextButton("Фото", onClick = { picker.launch("image/*") })
            GlassTextButton("Файл", onClick = { picker.launch("*/*") })
            OutlinedTextField(
                value = draft,
                onValueChange = {
                    draft = it
                    viewModel.onTyping(it.isNotBlank())
                },
                placeholder = { Text("Сообщение") },
                modifier = Modifier.weight(1f).glassTextField(),
                maxLines = 4,
                shape = RoundedCornerShape(20.dp),
                colors = glassTextFieldColors()
            )
            GlassButton(
                onClick = {
                    viewModel.sendText(draft)
                    draft = ""
                    viewModel.onTyping(false)
                },
                enabled = draft.isNotBlank(),
                modifier = Modifier.padding(start = 4.dp)
            ) {
                Text("➤")
            }
        }
    }
}

@Composable
private fun ChatMessageRow(
    message: ChatMessageEntity,
    isOwn: Boolean,
    onOpenAttachment: () -> Unit
) {
    val background = if (isOwn) MaterialTheme.colorScheme.primaryContainer
    else MaterialTheme.colorScheme.surfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (isOwn) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.Top
    ) {
        if (!isOwn) Avatar(message.nickname)
        Card(
            modifier = Modifier.padding(horizontal = 6.dp),
            shape = RoundedCornerShape(16.dp),
            colors = CardDefaults.cardColors(containerColor = Color.Transparent)
        ) {
            Column(
                Modifier.liquidGlass(RoundedCornerShape(16.dp), background.copy(alpha = 0.62f))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                if (!isOwn) {
                    Text(message.nickname, fontWeight = FontWeight.SemiBold)
                }
                if (message.attachmentPath != null && message.isImage) {
                    LocalImage(message.attachmentPath, onClick = onOpenAttachment)
                } else if (message.attachmentName != null) {
                    GlassTextButton("📎 ${message.attachmentName}", onOpenAttachment)
                }
                if (message.text.isNotBlank() && message.attachmentName == null) {
                    Text(message.text)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        SimpleDateFormat("HH:mm", Locale.getDefault()).format(Date(message.timestamp)),
                        style = MaterialTheme.typography.labelSmall
                    )
                    if (isOwn) {
                        Text(
                            if (message.deliveryState == ChatMessageEntity.DELIVERY_SENT) "Отправлено" else "Отправка…",
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                }
            }
        }
        if (isOwn) Avatar(message.nickname)
    }
}

@Composable
private fun Avatar(nickname: String) {
    val initial = nickname.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "?"
    Text(
        initial,
        modifier = Modifier.size(32.dp)
            .liquidGlass(CircleShape, MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.76f))
            .padding(6.dp),
        style = MaterialTheme.typography.labelLarge
    )
}

@Composable
private fun LocalImage(path: String, onClick: () -> Unit) {
    val bitmap by produceState<android.graphics.Bitmap?>(initialValue = null, path) {
        value = withContext(Dispatchers.IO) { BitmapFactory.decodeFile(path) }
    }
    bitmap?.let {
        Image(
            bitmap = it.asImageBitmap(),
            contentDescription = "Изображение в сообщении",
            contentScale = ContentScale.Crop,
            modifier = Modifier.fillMaxWidth().height(180.dp).padding(vertical = 4.dp)
                .background(MaterialTheme.colorScheme.surfaceVariant, RoundedCornerShape(8.dp))
        )
    } ?: CircularProgressIndicator(Modifier.size(24.dp))
    GlassTextButton("Открыть изображение", onClick)
}

@Composable
private fun TransferRow(transfer: TransferProgress, onCancel: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(vertical = 4.dp).liquidGlass().padding(horizontal = 12.dp, vertical = 6.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                transfer.failed ?: "${if (transfer.isReceiving) "Получение" else "Отправка"}: ${transfer.fileName}",
                modifier = Modifier.weight(1f)
            )
            GlassTextButton("Отмена", onCancel)
        }
        LinearProgressIndicator(
            progress = transfer.fraction,
            modifier = Modifier.fillMaxWidth()
        )
    }
}

private fun displayName(context: android.content.Context, uri: Uri): String {
    val cursor = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
    cursor?.use {
        if (it.moveToFirst()) {
            val index = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (index >= 0) return it.getString(index)
        }
    }
    return uri.lastPathSegment?.substringAfterLast('/') ?: "Вложение"
}

private fun openAttachment(context: android.content.Context, message: ChatMessageEntity) {
    val path = message.attachmentPath ?: return
    try {
        val uri = FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            File(path)
        )
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, message.attachmentMimeType ?: "application/octet-stream")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        context.startActivity(Intent.createChooser(intent, "Открыть вложение"))
    } catch (_: ActivityNotFoundException) {
        // The attachment remains available in the conversation even if no viewer is installed.
    } catch (_: IllegalArgumentException) {
        // The saved attachment may have been removed from app storage.
    }
}
