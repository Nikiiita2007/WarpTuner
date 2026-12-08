package com.example.warptuner

import org.amnezia.awg.config.Config
import org.json.JSONException
import org.json.JSONObject
import java.io.ByteArrayInputStream

private val obfuscationFields = setOf(
    "jc", "jmin", "jmax",
    "s1", "s2", "s3", "s4", "h1", "h2", "h3", "h4",
    "i1", "i2", "i3", "i4", "i5",
    "j1", "j2", "j3", "itime"
)

private fun isObfuscationField(line: String): Boolean =
    line.substringBefore('=', "").trim().lowercase() in obfuscationFields

internal class InvalidObfuscationTemplate : IllegalArgumentException(
    "В шаблоне разрешены только параметры обфускации AmneziaWG."
)

fun buildConfig(a: WarpAccount, template: String, endpointOverride: String): String = buildString {
    val accountFields = listOf(a.privateKey, a.v4, a.v6, a.peerKey, a.endpoint, endpointOverride)
    require(accountFields.none { value -> value.any { it == '\r' || it == '\n' } }) {
        "Поля WARP-аккаунта и endpoint должны занимать по одной строке."
    }
    val templateLines = template.lineSequence()
        .map { it.substringBefore('#').trim() }
        .filter { it.isNotEmpty() }
        .toList()
    if (templateLines.any { !isObfuscationField(it) }) throw InvalidObfuscationTemplate()

    appendLine("[Interface]")
    appendLine("PrivateKey = ${a.privateKey}")
    appendLine("Address = ${a.v4}/32, ${a.v6}/128")
    appendLine("DNS = 1.1.1.1, 1.0.0.1")
    appendLine("MTU = 1280")
    templateLines.forEach { appendLine(it) }
    appendLine()
    appendLine("[Peer]")
    appendLine("PublicKey = ${a.peerKey}")
    appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    appendLine("Endpoint = ${endpointOverride.trim().ifBlank { a.endpoint }}")
    appendLine("PersistentKeepalive = 25")
}

fun extractTemplate(conf: String): String {
    var inIface = false
    val out = mutableListOf<String>()
    for (raw in conf.lines()) {
        val l = raw.substringBefore('#').trim()
        if (l.startsWith("[")) { inIface = l.equals("[Interface]", true); continue }
        if (inIface && isObfuscationField(l)) out += l
    }
    return out.joinToString("\n")
}

internal fun checkedConfig(account: WarpAccount, template: String, endpoint: String): String {
    val config = buildConfig(account, template, endpoint)
    require(validateConfig(config) == null) { "Сгенерирован некорректный конфиг. Проверьте шаблон и endpoint." }
    return config
}

fun rebuildConfig(store: Store): String? {
    val account = store.account
    if (account.isBlank()) return null
    val a = try {
        decodeWarpAccount(account)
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

internal fun decodeWarpAccount(encoded: String): WarpAccount {
    val json = JSONObject(encoded)
    return WarpAccount(
        json.getString("priv"), json.getString("v4"), json.getString("v6"),
        json.getString("pub"), json.getString("ep")
    )
}

internal fun WarpAccount.encode(): String = JSONObject()
    .put("priv", privateKey).put("v4", v4).put("v6", v6)
    .put("pub", peerKey).put("ep", endpoint)
    .toString()

fun createAccount(store: Store): String = createAccount(store) {}

internal fun createAccount(store: Store, checkActive: () -> Unit): String {
    checkActive()
    val a = WarpApi.registerCheckingCancellation(checkActive)
    checkActive()
    val config = checkedConfig(a, store.template, store.endpoint)
    store.saveRegistration(a.encode(), config, checkActive)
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
        if (!done && l.trim().equals("[Interface]", ignoreCase = true)) {
            out += "$key = ${apps.joinToString(", ")}"
            done = true
        }
    }
    return out.joinToString("\n")
}

fun validateConfig(raw: String): String? {
    val t = raw.trim()
    if (t.isEmpty()) return "Нечего импортировать: пусто."
    if (t.startsWith("vpn://")) {
        return "Формат vpn:// не поддерживается. Нужен обычный текст конфига (.conf) с блоками [Interface] и [Peer]."
    }
    return try {
        Config.parse(ByteArrayInputStream(t.toByteArray()))
        null
    } catch (e: Throwable) {
        "Конфиг не распознан: ${e.message}"
    }
}

fun tryImport(raw: String, store: Store): String? {
    validateConfig(raw)?.let { return it }
    try {
        store.cfg = raw.trim()
    } catch (_: SecretStorageException) {
        return "Не удалось безопасно сохранить конфиг. Импорт отменён."
    }
    store.account = ""
    return null
}
