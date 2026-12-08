package com.example.warptuner

import android.content.ClipboardManager
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
internal fun TelegramProxyControls(store: Store, busy: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val status by TelegramProxy.status.collectAsState()
    var copied by remember(status) { mutableStateOf(false) }
    val running = status.phase == TelegramProxyPhase.RUNNING
    val password = remember(store, status) { if (running) store.telegramProxyPassword else "" }

    Card(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Прокси для Telegram", style = MaterialTheme.typography.titleMedium)
            if (running) {
                Text("SOCKS5 · $TELEGRAM_PROXY_HOST:$TELEGRAM_PROXY_PORT")
                Text("Имя пользователя — $TELEGRAM_PROXY_USER")
                Text("Введите эти данные в настройках прокси Telegram на этом телефоне.")
                TextButton(enabled = password.isNotEmpty(), onClick = {
                    val clipboard = context.getSystemService(ClipboardManager::class.java)
                    clipboard.setPrimaryClip(sensitiveClip("SOCKS5", password))
                    copied = true
                    scope.launch {
                        delay(CLIP_CLEAR_MS)
                        clearClipIfUnchanged(clipboard, password)
                        copied = false
                    }
                }) { Text(if (copied) "Пароль скопирован" else "Скопировать пароль") }
            } else {
                Text("Подключите WARP в WarpTuner, затем запустите SOCKS5 для Telegram.")
            }
            if (status.message.isNotBlank()) Text(status.message, style = MaterialTheme.typography.bodySmall)
            if (status.phase == TelegramProxyPhase.OFF) {
                ActionButton(enabled = !busy, onClick = { TelegramProxy.start(context) }) { Text("Запустить прокси") }
            } else {
                TextButton(onClick = { TelegramProxy.stop(context, "Прокси остановлен.") }) { Text("Остановить прокси") }
            }
        }
    }
}
