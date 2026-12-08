package com.example.warptuner

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONException
import java.io.IOException

enum class AppScreen { ONBOARDING, MAIN, SETTINGS, APPS, WARP_CONFIG }
enum class ForegroundOperation { REGISTERING, CONNECTING, DISCONNECTING, CHECKING, GENERATING_CONFIG, SAVING_CONFIG }

data class MainUiState(
    val screen: AppScreen,
    val cfg: String,
    val notice: String = "",
    val creating: Boolean = false,
    val watchOn: Boolean = true,
    val tuneMode: String = TuneMode.NORMAL.name,
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val operation: ForegroundOperation? = null,
    val generatedWarpProfile: GeneratedWarpProfile? = null,
    val exportingWarpProfile: Boolean = false,
    val operationProgress: Float = 0f
)

class MainViewModel internal constructor(
    app: Application,
    val store: Store,
    private val preferences: MainPreferences
) : AndroidViewModel(app) {
    companion object {
        fun factory(app: Application): ViewModelProvider.Factory =
            object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass == MainViewModel::class.java) {
                        "Unsupported ViewModel: ${modelClass.name}"
                    }
                    val store = Store(app)
                    @Suppress("UNCHECKED_CAST")
                    return MainViewModel(app, store, MainPreferences(StoreSettingsAdapter(store))) as T
                }
            }
    }

    private val ctx: Application get() = getApplication()
    private val operationGate = ForegroundOperationGate()
    private val themePreference = ThemePreference(app)
    private val _state = MutableStateFlow(
        MainUiState(
            screen = preferences.initialScreen,
            cfg = store.cfg,
            watchOn = preferences.watchdog,
            tuneMode = preferences.tuneMode,
            themeMode = themePreference.mode
        )
    )
    val state: StateFlow<MainUiState> = _state.asStateFlow()
    private val _warpExportToLaunch = MutableStateFlow<String?>(null)
    internal val warpExportToLaunch: StateFlow<String?> = _warpExportToLaunch.asStateFlow()

    init {
        if (TuneState.ui.value.outcome == null) {
            store.lastOutcome.takeIf { it.isNotBlank() }?.let(::outcomeFromJson)?.let { o ->
                TuneState.update { it.copy(outcome = o, status = "Последний результат") }
            }
        }
    }

    private fun runOperation(operation: ForegroundOperation, block: suspend () -> Unit) {
        if (TuneState.ui.value.running || !operationGate.tryAcquire()) return
        val token = tunnelOperationCoordinator.tryAcquire()
        if (token == null) {
            operationGate.release()
            notify("Туннель занят другой операцией. Повторите попытку.")
            return
        }
        _state.update {
            it.copy(
                operation = operation,
                creating = operation == ForegroundOperation.REGISTERING,
                operationProgress = 0f
            )
        }
        val job = viewModelScope.launch {
            try {
                block()
            } finally {
                _state.update { it.copy(operation = null, creating = false, operationProgress = 0f) }
            }
        }
        // Completion also runs when the scope was cancelled before the body started.
        job.invokeOnCompletion {
            _state.update { it.copy(operation = null, creating = false, operationProgress = 0f) }
            tunnelOperationCoordinator.release(token)
            operationGate.release()
        }
    }

    fun navigate(screen: AppScreen) {
        _state.update {
            when {
                screen == AppScreen.WARP_CONFIG && it.screen != screen -> it.copy(screen = screen, notice = "")
                screen != AppScreen.WARP_CONFIG && it.screen == AppScreen.WARP_CONFIG ->
                    it.copy(screen = screen, generatedWarpProfile = null, notice = "")
                else -> it.copy(screen = screen)
            }
        }
    }
    fun finishOnboarding() { navigate(preferences.finishOnboarding()) }
    fun setCfg(cfg: String) { _state.update { it.copy(cfg = cfg) } }
    fun notify(message: String) { _state.update { it.copy(notice = message) } }
    fun setOperationProgress(progress: Float) {
        _state.update { it.copy(operationProgress = progress.coerceIn(0f, 1f)) }
    }

    fun setWatch(on: Boolean) {
        if (operationGate.busy || TuneState.ui.value.running) return
        preferences.watchdog = on
        _state.update { it.copy(watchOn = on) }
        if (!on) WatchdogService.stop(ctx)
    }

    fun setTuneMode(name: String) {
        if (operationGate.busy || TuneState.ui.value.running) return
        preferences.setTuneMode(name)
        _state.update { it.copy(tuneMode = name) }
    }

    fun setThemeMode(mode: ThemeMode) {
        themePreference.mode = mode
        _state.update { it.copy(themeMode = mode) }
    }

    fun createAccount() = runOperation(ForegroundOperation.REGISTERING) {
        notify("Регистрация…")
        try {
            val c = createAccountSmart(ctx, store)
            _state.update { it.copy(cfg = c, notice = "Конфиг создан") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notify(friendlyError(e))
        }
    }

    fun generateWarpConfig(format: WarpConfigFormat) = runOperation(ForegroundOperation.GENERATING_CONFIG) {
        notify("Готовлю профиль WARP…")
        try {
            val profile = withContext(Dispatchers.IO) {
                val account = store.warpAccountForGeneration(::registerWarpAccount)
                generateWarpProfile(account, format, store.template, store.endpoint)
            }
            _state.update { it.copy(generatedWarpProfile = profile, notice = "Профиль ${format.label} готов.") }
        } catch (e: CancellationException) {
            throw e
        } catch (_: JSONException) {
            notify("Не удалось прочитать данные сохранённого WARP-аккаунта.")
        } catch (e: InvalidObfuscationTemplate) {
            notify(e.message.orEmpty())
        } catch (_: IllegalArgumentException) {
            notify("Не удалось собрать профиль. Проверьте endpoint и шаблон в настройках.")
        } catch (e: Exception) {
            notify(friendlyError(e))
        }
    }

    fun saveGeneratedWarpConfig() = runOperation(ForegroundOperation.SAVING_CONFIG) {
        val profile = state.value.generatedWarpProfile ?: return@runOperation
        notify("Сохраняю профиль…")
        try {
            withContext(Dispatchers.IO) {
                val context = currentCoroutineContext()
                store.saveRegistration(profile.account.encode(), profile.config) { context.ensureActive() }
            }
            _state.update { it.copy(cfg = profile.config, notice = "Профиль сохранён для следующего подключения.") }
        } catch (_: SecretStorageException) {
            notify("Не удалось безопасно сохранить профиль WARP.")
        }
    }

    fun prepareWarpConfigExport() {
        val profile = state.value.generatedWarpProfile ?: return
        if (state.value.exportingWarpProfile) return
        val filename = profile.format.newFilename()
        restoreWarpConfigExport()
        viewModelScope.launch {
            try {
                withContext(Dispatchers.IO) { store.saveWarpExportDraft(filename, profile.config) }
                _warpExportToLaunch.value = filename
            } catch (_: SecretStorageException) {
                _state.update {
                    it.copy(exportingWarpProfile = false, notice = "Не удалось безопасно подготовить файл к экспорту.")
                }
            }
        }
    }

    internal fun takeWarpExportLaunch(filename: String): Boolean =
        _warpExportToLaunch.compareAndSet(filename, null)

    internal fun restoreWarpConfigExport() {
        _state.update { it.copy(exportingWarpProfile = true, notice = "Выберите место для файла .conf.") }
    }

    internal fun completeWarpConfigExport(
        filename: String,
        uri: Uri?,
        cancelledMessage: String = "Сохранение файла отменено."
    ) {
        _state.update { it.copy(exportingWarpProfile = true, notice = "Сохраняю файл…") }
        viewModelScope.launch {
            val message = try {
                withContext(Dispatchers.IO) {
                    try {
                        if (uri == null) return@withContext cancelledMessage
                        val config = store.readWarpExportDraft(filename)
                            ?: return@withContext "Не удалось восстановить профиль для экспорта. Сгенерируйте его ещё раз."
                        val stream = ctx.contentResolver.openOutputStream(uri, "wt") ?: throw IOException()
                        stream.bufferedWriter(Charsets.UTF_8).use { it.write(config) }
                        "Файл .conf сохранён."
                    } finally {
                        store.clearWarpExportDraft(filename)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                "Не удалось записать файл .conf. Выберите другое место и повторите попытку."
            }
            _state.update { it.copy(exportingWarpProfile = false, notice = message) }
        }
    }

    fun connect(text: String) = runOperation(ForegroundOperation.CONNECTING) {
        connectUsingI1(text)
    }

    fun disconnect() = runOperation(ForegroundOperation.DISCONNECTING) {
        try {
            WatchdogService.stop(ctx)
            val st = withContext(Dispatchers.IO) { Engine.down(ctx) }
            notify("Состояние туннеля: $st")
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notify("Ошибка: ${e.message}")
        }
    }

    fun trace() = runOperation(ForegroundOperation.CHECKING) {
        try {
            notify("Проверяю соединение…")
            notify(withContext(Dispatchers.IO) { Engine.trace(ctx) })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            notify("Проверка не прошла: ${e.message}")
        }
    }

    fun startTune() {
        if (operationGate.busy || TuneState.ui.value.running) return
        try {
            val accepted = requestTuneLaunch(
                handoff = tuneLaunchHandoff,
                scheduleExpiry = { id ->
                    check(Handler(Looper.getMainLooper()).postDelayed({ tuneLaunchHandoff.cancel(id) }, 30_000L))
                },
                saveProfile = { store.cfg = _state.value.cfg },
                stopWatchdog = { WatchdogService.stop(ctx) },
                startService = { id ->
                    checkNotNull(ContextCompat.startForegroundService(
                        ctx, Intent(ctx, TuneService::class.java).putExtra(TuneService.EXTRA_RESERVATION, id)
                    ))
                },
            )
            if (!accepted) notify("Туннель занят другой операцией. Подбор не запущен.")
        } catch (_: SecretStorageException) {
            notify("Не удалось безопасно сохранить конфиг. Подбор не запущен.")
        } catch (_: Exception) {
            notify("Не удалось запустить сервис подбора. Повторите попытку.")
        }
    }

    fun stopTune() {
        ctx.startService(Intent(ctx, TuneService::class.java).setAction(TuneService.ACTION_STOP))
    }
}
