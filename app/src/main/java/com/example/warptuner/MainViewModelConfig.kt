package com.example.warptuner

internal fun MainViewModel.configEditingBlocked(): Boolean =
    state.value.operation != null || TuneState.ui.value.running ||
        tunnelOperationCoordinator.idleSnapshot() == null

internal fun MainViewModel.applyConfigSettings(template: String, endpoint: String): String {
    if (endpoint.any { it == '\r' || it == '\n' }) return "Введите endpoint в одну строку."
    if (configEditingBlocked()) return "Дождитесь завершения текущей операции."
    val token = tunnelOperationCoordinator.tryAcquire()
        ?: return "Дождитесь завершения текущей операции."
    try {
        try {
            store.saveConfigSettings(template, endpoint.trim())
        } catch (_: SecretStorageException) {
            return "Не удалось сохранить настройки в защищённом хранилище."
        }
        if (store.account.isBlank()) return "Настройки сохранены. Для их применения нужен WARP-аккаунт."
        val config = rebuildConfig(store)
            ?: return "Настройки сохранены. Не удалось собрать конфиг. Проверьте шаблон и endpoint."
        setCfg(config)
        return "Шаблон и endpoint применены к конфигу аккаунта."
    } catch (_: SecretStorageException) {
        return "Настройки сохранены. Не удалось записать конфиг в защищённое хранилище."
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
