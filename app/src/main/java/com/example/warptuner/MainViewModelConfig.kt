package com.example.warptuner

import org.amnezia.awg.config.InetEndpoint
import org.json.JSONException

internal fun MainViewModel.configEditingBlocked(): Boolean =
    state.value.operation != null || TuneState.ui.value.running ||
        tunnelOperationCoordinator.idleSnapshot() == null

internal fun MainViewModel.saveObfuscationTemplate(template: String): String {
    if (configEditingBlocked()) return "Дождитесь завершения текущей операции."
    validatedObfuscationLines(template)
    store.template = template
    return "Шаблон сохранён."
}

internal fun MainViewModel.applyConfigSettings(template: String, endpoint: String): String {
    if (endpoint.any { it == '\r' || it == '\n' }) return "Введите endpoint в одну строку."
    if (configEditingBlocked()) return "Дождитесь завершения текущей операции."
    val normalizedEndpoint = endpoint.trim()
    if (normalizedEndpoint.isNotEmpty()) {
        val parsed = try {
            InetEndpoint.parse(normalizedEndpoint)
        } catch (_: Exception) {
            return "Проверьте endpoint. Нужен адрес с портом."
        }
        if (parsed.host.isNullOrBlank() || parsed.port !in 1..65535) return "Проверьте endpoint. Нужен адрес с портом."
    }
    val token = tunnelOperationCoordinator.tryAcquire()
        ?: return "Дождитесь завершения текущей операции."
    try {
        validatedObfuscationLines(template)
        val account = store.account
        val registered = try {
            if (account.isBlank()) null else decodeWarpAccount(account)
        } catch (_: JSONException) {
            null
        }
        if (registered == null) {
            store.saveConfigSettings(template, normalizedEndpoint)
            return "Настройки сохранены. Для их применения нужен WARP-аккаунт."
        }
        val config = try {
            checkedConfig(registered, template, normalizedEndpoint)
        } catch (_: IllegalArgumentException) {
            return "Проверьте шаблон и endpoint. Настройки не сохранены."
        }
        store.saveConfigSettings(template, normalizedEndpoint, config)
        setCfg(config)
        return "Шаблон и endpoint применены к конфигу аккаунта."
    } catch (_: SecretStorageException) {
        return "Не удалось сохранить настройки в защищённом хранилище."
    } finally {
        tunnelOperationCoordinator.release(token)
    }
}

/** Same validation and normalization as file/clipboard import. Null means success. */
internal fun MainViewModel.saveManualConfig(config: String): String? {
    if (configEditingBlocked()) return "Дождитесь завершения текущей операции."
    val error = tryImport(config, store)
    if (error != null) return error
    setCfg(config.trim())
    return null
}
