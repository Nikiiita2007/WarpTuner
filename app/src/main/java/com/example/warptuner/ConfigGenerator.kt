package com.example.warptuner

fun buildConfig(a: WarpAccount, template: String, endpointOverride: String): String = buildString {
    appendLine("[Interface]")
    appendLine("PrivateKey = ${a.privateKey}")
    appendLine("Address = ${a.v4}/32, ${a.v6}/128")
    appendLine("DNS = 1.1.1.1, 1.0.0.1")
    appendLine("MTU = 1280")
    template.lines().map { it.trim() }.filter { it.isNotEmpty() }.forEach { appendLine(it) }
    appendLine()
    appendLine("[Peer]")
    appendLine("PublicKey = ${a.peerKey}")
    appendLine("AllowedIPs = 0.0.0.0/0, ::/0")
    appendLine("Endpoint = ${endpointOverride.ifBlank { a.endpoint }}")
    appendLine("PersistentKeepalive = 25")
}
