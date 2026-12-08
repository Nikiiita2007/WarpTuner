package com.example.warptuner

import org.json.JSONException

internal fun MainViewModel.configEditingBlocked(): Boolean =
    state.value.operation != null || TuneState.ui.value.running ||
        tunnelOperationCoordinator.idleSnapshot() == null

internal fun MainViewModel.applyConfigSettings(template: String, endpoint: String): Boolean {
    if (configEditingBlocked()) return false
    val account = store.account
    if (account.isBlank()) return false
    val candidate = try {
        checkedConfig(decodeWarpAccount(account), template, endpoint)
    } catch (_: JSONException) {
        return false
    } catch (e: InvalidObfuscationTemplate) {
        throw e
    } catch (_: IllegalArgumentException) {
        return false
    }
    store.cfg = candidate
    store.template = template
    store.endpoint = endpoint.trim()
    setCfg(candidate)
    return true
}

/** Same validation and normalization as file/clipboard import. Null means success. */
internal fun MainViewModel.saveManualConfig(config: String): String? {
    if (configEditingBlocked()) return "Дождитесь завершения текущей операции."
    val error = tryImport(config, store)
    if (error != null) return error
    setCfg(config.trim())
    return null
}
