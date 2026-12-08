package com.example.warptuner

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException

@Composable
fun SettingsScreen(vm: MainViewModel, onBack: () -> Unit) {
    val state by vm.state.collectAsState()
    val tune by TuneState.ui.collectAsState()
    val busy = state.operation != null || tune.running
    val store = vm.store
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tpl by remember { mutableStateOf(store.template) }
    var ep by remember { mutableStateOf(store.endpoint) }
    var msg by remember { mutableStateOf("") }
    var manualDraft by remember { mutableStateOf<String?>(null) }
    var showRegistrationNotice by remember { mutableStateOf(state.creating) }
    var loadingTemplate by remember { mutableStateOf(false) }
    var templateFileMessage by remember { mutableStateOf("") }
    val templateEditorEnabled = !busy && !loadingTemplate
    val templateFilePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) {
            loadingTemplate = false
            return@rememberLauncherForActivityResult
        }
        loadingTemplate = true
        templateFileMessage = "Читаю шаблон…"
        scope.launch {
            try {
                val template = withContext(Dispatchers.IO) {
                    val coroutineContext = currentCoroutineContext()
                    val input = context.contentResolver.openInputStream(uri) ?: throw IOException()
                    input.use { readObfuscationTemplate(it) { coroutineContext.ensureActive() } }
                }
                templateFileMessage = if (template.isBlank()) {
                    "В разделе [Interface] нет поддерживаемых параметров обфускации."
                } else {
                    tpl = template
                    "Шаблон загружен в редактор."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: ConfigFileTooLargeException) {
                templateFileMessage = "Файл слишком большой. Выберите текстовый .conf размером не более 128 КиБ."
            } catch (_: Exception) {
                templateFileMessage = "Не удалось прочитать файл. Выберите доступный текстовый .conf."
            } finally {
                loadingTemplate = false
            }
        }
    }
    BackHandler { onBack() }
    Column(Modifier.fillMaxSize().padding(16.dp).verticalScroll(rememberScrollState())) {
        TextButton(onClick = onBack) { Text("← Назад") }
        Text("Настройки", style = MaterialTheme.typography.headlineSmall)
        Spacer(Modifier.height(12.dp))
        Text("Оформление", style = MaterialTheme.typography.titleMedium)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            ThemeMode.values().forEach { mode ->
                FilterChip(selected = state.themeMode == mode, onClick = { vm.setThemeMode(mode) }, label = { Text(mode.label) })
            }
        }
        Spacer(Modifier.height(12.dp))
        TelegramProxyControls(store, busy)
        Spacer(Modifier.height(12.dp))
        Text("1. WARP-аккаунт", style = MaterialTheme.typography.titleMedium)
        Text("Приложение регистрирует бесплатное устройство в Cloudflare и собирает конфиг само, если сервис регистрации доступен в вашей сети. Если регистрация не проходит, вставьте готовый конфиг ниже.")
        ActionButton(enabled = !busy, onClick = {
            showRegistrationNotice = true
            vm.createAccount()
        }) { Text("Создать аккаунт и конфиг") }
        Spacer(Modifier.height(12.dp))
        I1FallbackControls(vm, busy)
        Spacer(Modifier.height(12.dp))
        Text("2. Шаблон обфускации", style = MaterialTheme.typography.titleMedium)
        Text("Параметры AmneziaWG из раздела [Interface] файла .conf.")
        OutlinedTextField(value = tpl, onValueChange = {
            tpl = it
            templateFileMessage = ""
        }, enabled = templateEditorEnabled, minLines = 5, modifier = Modifier.fillMaxWidth())
        Row {
            TextButton(enabled = templateEditorEnabled, onClick = {
                tpl = DEFAULT_TEMPLATE
                templateFileMessage = ""
            }) { Text("Сбросить") }
            TextButton(enabled = templateEditorEnabled, onClick = {
                tpl = extractTemplate(manualDraft ?: state.cfg)
                templateFileMessage = ""
            }) { Text("Взять из конфига") }
        }
        OutlinedButton(enabled = templateEditorEnabled, onClick = {
            loadingTemplate = true
            try {
                templateFilePicker.launch(arrayOf("*/*"))
            } catch (_: Exception) {
                loadingTemplate = false
                templateFileMessage = "Не удалось открыть выбор файла."
            }
        }) { Text("Загрузить шаблон из файла") }
        TextButton(enabled = templateEditorEnabled, onClick = {
            templateFileMessage = try {
                vm.saveObfuscationTemplate(tpl)
            } catch (e: InvalidObfuscationTemplate) {
                e.message.orEmpty()
            } catch (_: SecretStorageException) {
                "Не удалось сохранить шаблон в защищённом хранилище."
            }
        }) { Text("Сохранить шаблон") }
        AnimatedNotice(templateFileMessage, Modifier.fillMaxWidth())
        Spacer(Modifier.height(12.dp))
        Text("3. Endpoint (необязательно)", style = MaterialTheme.typography.titleMedium)
        OutlinedTextField(value = ep, onValueChange = { ep = it }, enabled = !busy, singleLine = true, label = { Text("адрес:порт") }, modifier = Modifier.fillMaxWidth())
        ActionButton(enabled = templateEditorEnabled, onClick = {
            showRegistrationNotice = false
            msg = try {
                vm.applyConfigSettings(tpl, ep)
            } catch (e: InvalidObfuscationTemplate) {
                e.message.orEmpty()
            }
        }) { Text("Сохранить и применить") }
        Spacer(Modifier.height(12.dp))
        Text("4. Конфиг вручную", style = MaterialTheme.typography.titleMedium)
        Text("Сохранение переводит приложение в ручной режим: конфиг аккаунта больше не пересобирается.")
        if (!busy) {
            ImportButtons(store, onDone = {
                manualDraft = null
                vm.setCfg(it)
            }, onMsg = {
                showRegistrationNotice = false
                msg = it
            })
        } else {
            Text("Изменение конфигурации недоступно до завершения операции.")
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(value = manualDraft ?: state.cfg, enabled = !busy, minLines = 6, modifier = Modifier.fillMaxWidth(), onValueChange = { manualDraft = it })
        ActionButton(enabled = manualDraft != null && !busy, onClick = {
            showRegistrationNotice = false
            val draft = manualDraft
            if (draft != null) {
                msg = try {
                    val error = vm.saveManualConfig(draft)
                    if (error != null) error else {
                        manualDraft = null
                        "Конфиг проверен и сохранён"
                    }
                } catch (_: SecretStorageException) {
                    "Не удалось безопасно сохранить конфиг. Черновик оставлен в редакторе."
                }
            }
        }) { Text("Сохранить ручной конфиг") }
        val message = if (state.creating || showRegistrationNotice) state.notice else msg
        Spacer(Modifier.height(8.dp))
        AnimatedNotice(message, Modifier.fillMaxWidth())
    }
}
