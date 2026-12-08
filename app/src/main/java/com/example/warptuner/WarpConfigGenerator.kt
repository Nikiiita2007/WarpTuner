package com.example.warptuner

import java.util.UUID

enum class WarpConfigFormat(val label: String, private val filenamePrefix: String) {
    AMNEZIA_WG("AmneziaWG", "warp-amneziawg"),
    WIREGUARD("WireGuard", "warp-wireguard");

    internal fun newFilename(): String =
        "$filenamePrefix-${UUID.randomUUID().toString().replace("-", "").take(12)}.conf"
}

class GeneratedWarpProfile internal constructor(
    internal val account: WarpAccount,
    val format: WarpConfigFormat,
    val config: String
)

internal suspend fun Store.warpAccountForGeneration(register: suspend () -> WarpAccount): WarpAccount {
    val saved = account.ifBlank { generatorAccount }
    if (saved.isNotBlank()) return decodeWarpAccount(saved)
    return register().also {
        checkedConfig(it, "", "")
        saveGeneratorAccount(it.encode())
    }
}

internal fun generateWarpProfile(
    account: WarpAccount,
    format: WarpConfigFormat,
    template: String,
    endpoint: String
): GeneratedWarpProfile {
    val profileTemplate = when (format) {
        WarpConfigFormat.AMNEZIA_WG -> template
        WarpConfigFormat.WIREGUARD -> ""
    }
    return GeneratedWarpProfile(account, format, checkedConfig(account, profileTemplate, endpoint))
}
