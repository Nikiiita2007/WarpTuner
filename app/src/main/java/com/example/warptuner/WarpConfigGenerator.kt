package com.example.warptuner

enum class WarpConfigFormat(val label: String, val filename: String) {
    AMNEZIA_WG("AmneziaWG", "warp-amneziawg.conf"),
    WIREGUARD("WireGuard", "warp-wireguard.conf")
}

class GeneratedWarpProfile internal constructor(
    internal val account: WarpAccount,
    val format: WarpConfigFormat,
    val config: String
)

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
