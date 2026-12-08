package com.example.warptuner

import android.webkit.MimeTypeMap
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun WarpConfigScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsState()
    val tuning by TuneState.ui.collectAsState()
    var formatName by rememberSaveable { mutableStateOf(WarpConfigFormat.AMNEZIA_WG.name) }
    var pickingFile by rememberSaveable { mutableStateOf(false) }
    var confirmReplace by rememberSaveable { mutableStateOf(false) }
    val format = WarpConfigFormat.valueOf(formatName)
    val profile = state.generatedWarpProfile?.takeIf { it.format == format }
    val working = state.operation != null || state.exportingWarpProfile
    val busy = working || pickingFile || tuning.running
    // Match the system's MIME mapping so a document provider can keep the .conf extension.
    val configMimeType = remember {
        MimeTypeMap.getSingleton().getMimeTypeFromExtension("conf") ?: "application/octet-stream"
    }
    val createDocument = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument(configMimeType)
    ) { uri ->
        pickingFile = false
        if (uri != null) vm.exportGeneratedWarpConfig(uri)
    }

    BackHandler { if (!working && !pickingFile) onBack() }

    if (confirmReplace) {
        AlertDialog(
            onDismissRequest = { confirmReplace = false },
            title = { Text("Заменить сохранённый профиль?") },
            text = { Text("WarpTuner использует новый профиль при следующем подключении.") },
            confirmButton = {
                TextButton(enabled = !busy && profile != null, onClick = {
                    confirmReplace = false
                    vm.saveGeneratedWarpConfig()
                }) { Text("Заменить") }
            },
            dismissButton = {
                TextButton(onClick = { confirmReplace = false }) { Text("Отмена") }
            }
        )
    }

    Column(
        modifier = Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState()),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TextButton(enabled = !working && !pickingFile, onClick = onBack) { Text("← Назад") }
        Text("Генератор WARP", style = MaterialTheme.typography.headlineSmall)
        Text("Использует сохранённый WARP-аккаунт или регистрирует новое устройство в Cloudflare.")
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WarpConfigFormat.entries.forEach { option ->
                FilterChip(
                    selected = format == option,
                    enabled = !busy,
                    onClick = {
                        formatName = option.name
                        vm.notify("")
                    },
                    label = { Text(option.label) }
                )
            }
        }
        Text(when (format) {
            WarpConfigFormat.AMNEZIA_WG -> "Использует шаблон AmneziaWG и endpoint из настроек."
            WarpConfigFormat.WIREGUARD -> "Использует стандартные поля WireGuard и endpoint из настроек."
        })
        ActionButton(enabled = !busy, onClick = { vm.generateWarpConfig(format) }) {
            Text("Сгенерировать .conf")
        }
        if (working) LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        AnimatedNotice(state.notice, Modifier.fillMaxWidth())
        if (profile != null) {
            ActionButton(enabled = !busy, onClick = {
                if (state.cfg.isBlank()) vm.saveGeneratedWarpConfig() else confirmReplace = true
            }) { Text("Использовать в WarpTuner") }
            Text("Файл .conf содержит приватный ключ WARP.", style = MaterialTheme.typography.bodySmall)
            OutlinedButton(
                enabled = !busy,
                modifier = Modifier.fillMaxWidth(),
                onClick = {
                    pickingFile = true
                    try {
                        createDocument.launch(profile.format.filename)
                    } catch (_: Exception) {
                        pickingFile = false
                        vm.notify("Не удалось открыть окно сохранения файла.")
                    }
                }
            ) { Text("Сохранить .conf в файл") }
        }
    }
}
