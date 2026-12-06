package com.example.warptuner

import android.app.Application
import android.os.SystemClock
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val READY_WAIT_MS = 12000L

internal suspend fun MainViewModel.connectUsingI1(text: String) {
    val ctx = getApplication<Application>()
    val repository = I1FallbackRepository(ctx)
    var shutdownUnconfirmed = false
    try {
        val account = store.account
        val original = store.cfg
        val tuned = text.trim() != original.trim()
        if (tuned && TuneState.ui.value.outcome?.ranked?.any {
                it.config == text && it.matchesProfile(original)
            } != true) {
            notify("Профиль изменился. Повторите подбор для текущего конфига.")
            return
        }
        val alternative = (if (tuned) null else repository.read(account))?.let { value ->
            runCatching { I1Provider.Dynamic(listOf(value)).apply(text, seed = 0) }.getOrNull()
        }?.takeIf { it != text && validateConfig(it) == null }
        WatchdogService.stop(ctx)
        setOperationProgress(0.1f)
        notify("Подключаюсь…")
        var probeFailure = "Связь через WARP не подтверждена."
        val selected = connectAndRememberProfile(
            original = text,
            alternative = alternative,
            verify = { candidate ->
                setOperationProgress(0.2f)
                val status = withContext(Dispatchers.IO) {
                    Engine.up(ctx, applySplit(candidate, store, ctx.packageName))
                }
                setOperationProgress(0.5f)
                notify("Туннель поднят ($status), проверяю связь…")
                val started = SystemClock.elapsedRealtime()
                val ticker = viewModelScope.launch {
                    while (true) {
                        delay(200)
                        val share = ((SystemClock.elapsedRealtime() - started).toFloat() / READY_WAIT_MS)
                            .coerceIn(0f, 1f)
                        setOperationProgress(0.5f + 0.45f * share)
                    }
                }
                try {
                    withContext(Dispatchers.IO) { Prober.waitReady(ctx, READY_WAIT_MS) { probeFailure = it } }
                } finally {
                    ticker.cancel()
                }
            },
            disconnect = {
                val down = try {
                    withContext(Dispatchers.IO) { Engine.down(ctx) == "DOWN" }
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { false }
                shutdownUnconfirmed = !down
                if (!down) notify("Не удалось подтвердить отключение VPN. Проверьте состояние туннеля.")
                down
            },
            retry = {
                setOperationProgress(0.1f)
                notify("Пробую запасной вариант I1…")
            },
            remember = { chosen ->
                if (tuned) {
                    check(store.cfg == original && store.account == account)
                    store.activeCfg = chosen
                } else repository.remember(store, account, original, chosen)
            },
        )
        if (selected == null) {
            notify("$probeFailure Тестовый туннель отключён; сохранённый профиль не изменён.")
        } else {
            setOperationProgress(1f)
            if (!tuned) setCfg(selected)
            notify(if (selected != text) "Подключено через запасной I1. Рабочий вариант сохранён."
                else "Подключено: проверка подтвердила WARP.")
            if (state.value.watchOn) WatchdogService.start(ctx)
        }
    } catch (e: CancellationException) {
        if (!shutdownUnconfirmed) notify("Подключение отменено.")
        throw e
    } catch (_: Exception) {
        if (!shutdownUnconfirmed) notify("Подключение не завершено. Проверьте выбранный профиль и настройки; повтор не выполнен либо тестовый туннель отключён.")
    }
}
