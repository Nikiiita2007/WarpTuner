package com.example.warptuner

import org.amnezia.awg.config.Config
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream

fun extractTemplate(conf: String): String {
    val skip = setOf("privatekey", "address", "dns", "mtu")
    var inIface = false
    val out = mutableListOf<String>()
    for (raw in conf.lines()) {
        val l = raw.trim()
        if (l.startsWith("[")) { inIface = l.equals("[Interface]", true); continue }
        if (!inIface || l.isEmpty()) continue
        if (l.substringBefore("=").trim().lowercase() in skip) continue
        out += l
    }
    return out.joinToString("\n")
}

private fun checkedConfig(account: WarpAccount, template: String, endpoint: String): String {
    require(endpoint.none { it == '\r' || it == '\n' }) { "Endpoint должен занимать одну строку." }
    val config = buildConfig(account, template, endpoint.trim())
    require(validateConfig(config) == null) { "Сгенерирован некорректный конфиг. Проверьте шаблон и endpoint." }
    return config
}

fun rebuildConfig(store: Store): String? {
    val account = store.account
    if (account.isBlank()) return null
    val a = try {
        val j = JSONObject(account)
        WarpAccount(j.getString("priv"), j.getString("v4"), j.getString("v6"), j.getString("pub"), j.getString("ep"))
    } catch (_: JSONException) {
        return null
    }
    val config = try {
        checkedConfig(a, store.template, store.endpoint)
    } catch (_: IllegalArgumentException) {
        return null
    }
    store.cfg = config
    return config
}

fun createAccount(store: Store): String = createAccount(store) {}

internal fun createAccount(store: Store, checkActive: () -> Unit): String {
    checkActive()
    val a = WarpApi.registerCheckingCancellation(checkActive)
    checkActive()
    val config = checkedConfig(a, store.template, store.endpoint)
    val account = JSONObject()
        .put("priv", a.privateKey).put("v4", a.v4).put("v6", a.v6)
        .put("pub", a.peerKey).put("ep", a.endpoint)
        .toString()
    checkActive()
    store.saveRegistration(account, config, checkActive)
    return config
}

fun friendlyError(e: Throwable): String = registrationErrorMessage(e)

fun applySplit(cfg: String, store: Store, ownPkg: String): String =
    applySplit(cfg, store.splitMode, store.splitApps, ownPkg)

fun applySplit(cfg: String, mode: String, appsCsv: String, ownPkg: String): String {
    val lines = cfg.lines()
    val clean = lines.filterNot { l ->
        val k = l.substringBefore("=").trim().lowercase()
        k == "excludedapplications" || k == "includedapplications"
    }
    val apps = appsCsv.split(",").map { it.trim() }.filter { it.isNotEmpty() }.toMutableSet()
    if (mode == "include") apps += ownPkg else apps -= ownPkg
    if (mode == "off" || apps.isEmpty()) {
        return if (clean.size == lines.size) cfg else clean.joinToString("\n")
    }
    val key = if (mode == "include") "IncludedApplications" else "ExcludedApplications"
    val out = mutableListOf<String>()
    var done = false
    for (l in clean) {
        out += l
        if (!done && l.substringBefore('#').trim().equals("[Interface]", ignoreCase = true)) {
            out += "$key = ${apps.joinToString(", ")}"
            done = true
        }
    }
    return out.joinToString("\n")
}

fun validateConfig(raw: String): String? {
    if (raw.length > CONFIG_CHAR_LIMIT) return "Конфиг превышает допустимый размер."
    val t = raw.trim()
    if (t.isEmpty()) return "Нечего импортировать: пусто."
    if (t.startsWith("vpn://")) {
        return "Формат vpn:// не поддерживается. Нужен обычный текст конфига (.conf) с блоками [Interface] и [Peer]."
    }
    return try {
        Config.parse(ByteArrayInputStream(t.toByteArray()))
        null
    } catch (_: Exception) {
        "Конфиг не распознан. Проверьте разделы и значения полей."
    }
}

fun tryImport(raw: String, store: Store): String? {
    validateConfig(raw)?.let { return it }
    try {
        store.importProfile(raw.trim())
    } catch (_: SecretStorageException) {
        return "Не удалось безопасно сохранить конфиг. Импорт отменён."
    }
    return null
}
