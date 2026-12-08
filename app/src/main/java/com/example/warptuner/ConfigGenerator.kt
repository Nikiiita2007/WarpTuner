package com.example.warptuner

import kotlin.random.Random

internal data class ConfigParams(val account: WarpAccount, val template: String, val endpoint: String)

internal sealed interface I1Provider {
    fun apply(profile: String, seed: Long): String

    object Static : I1Provider {
        override fun apply(profile: String, seed: Long): String = profile
    }

    /** Choose among user-provided alternatives. Verification still happens on connection. */
    class Dynamic(values: List<String>) : I1Provider {
        private val alternatives = values.distinct().also { require(it.isNotEmpty()) }

        override fun apply(profile: String, seed: Long): String =
            profileWithI1(profile, alternatives.random(Random(seed)))
    }
}

internal class ConfigGenerator(private val i1: I1Provider = I1Provider.Static) {
    fun generate(params: ConfigParams, seed: Long = 0, templateVersion: Int = 1): String {
        require(templateVersion == 1) { "Unsupported template version" }
        val (a, template, endpointOverride) = params
        val accountFields = listOf(a.privateKey, a.v4, a.v6, a.peerKey, a.endpoint, endpointOverride)
        require(accountFields.none { value -> value.any { it == '\r' || it == '\n' } }) {
            "Поля WARP-аккаунта и endpoint должны занимать по одной строке."
        }
        val templateLines = validatedObfuscationLines(template)
        val profile = buildString {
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
        return i1.apply(profile, seed)
    }
}

fun buildConfig(a: WarpAccount, template: String, endpointOverride: String): String =
    ConfigGenerator().generate(ConfigParams(a, template, endpointOverride))
