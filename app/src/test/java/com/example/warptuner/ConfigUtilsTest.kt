package com.example.warptuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ConfigUtilsTest {
    private val account = WarpAccount(
        privateKey = "PRIV",
        v4 = "172.16.0.2",
        v6 = "2606:4700::2",
        peerKey = "PUB",
        endpoint = "engage.cloudflareclient.com:2408"
    )

    private val plainCfg = "[Interface]\nPrivateKey = X\n\n[Peer]\nEndpoint = a:1"

    @Test
    fun generationIsRepeatableAndStaticOutputMatchesExistingFormat() {
        val params = ConfigParams(account, "I1 = <r 16>", "")
        val expected = """
            [Interface]
            PrivateKey = PRIV
            Address = 172.16.0.2/32, 2606:4700::2/128
            DNS = 1.1.1.1, 1.0.0.1
            MTU = 1280
            I1 = <r 16>

            [Peer]
            PublicKey = PUB
            AllowedIPs = 0.0.0.0/0, ::/0
            Endpoint = engage.cloudflareclient.com:2408
            PersistentKeepalive = 25
        """.trimIndent() + "\n"
        assertEquals(expected, ConfigGenerator().generate(params))
        val dynamic = ConfigGenerator(I1Provider.Dynamic(listOf("<r 24>", "<r 32>")))
        val generated = dynamic.generate(params, seed = 187)
        assertEquals(generated, dynamic.generate(params, seed = 187))
        val i1 = requireNotNull(profileI1(generated))
        assertTrue(i1 in listOf("<r 24>", "<r 32>"))
        assertEquals(expected.replace("<r 16>", i1), generated)
    }

    @Test
    fun buildConfig_containsAccountFieldsAndTrimmedTemplate() {
        val lines = buildConfig(account, "Jc = 8\n\n  Jmin = 55 \n", "").lines()
        assertTrue("PrivateKey = PRIV" in lines)
        assertTrue("Address = 172.16.0.2/32, 2606:4700::2/128" in lines)
        assertTrue("Jc = 8" in lines)
        assertTrue("Jmin = 55" in lines)
        assertTrue("PublicKey = PUB" in lines)
        assertTrue("Endpoint = engage.cloudflareclient.com:2408" in lines)
        assertTrue(lines.indexOf("[Interface]") < lines.indexOf("[Peer]"))
    }

    @Test
    fun buildConfig_endpointOverrideReplacesAccountEndpoint() {
        val lines = buildConfig(account, "", "9.9.9.9:4198").lines()
        assertTrue("Endpoint = 9.9.9.9:4198" in lines)
        assertFalse("Endpoint = engage.cloudflareclient.com:2408" in lines)
    }

    @Test
    fun generateWarpProfileUsesTheSameAccountInBothFormats() {
        val key = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        val registered = account.copy(privateKey = key, peerKey = key)
        val endpoint = "192.0.2.1:2408"
        val wireGuard = generateWarpProfile(registered, WarpConfigFormat.WIREGUARD, DEFAULT_TEMPLATE, endpoint)
        val amnezia = generateWarpProfile(registered, WarpConfigFormat.AMNEZIA_WG, DEFAULT_TEMPLATE, endpoint)

        assertEquals(buildConfig(registered, "", endpoint), wireGuard.config)
        assertEquals(buildConfig(registered, DEFAULT_TEMPLATE, endpoint), amnezia.config)
        assertEquals(registered, decodeWarpAccount(registered.encode()))
    }

    @Test
    fun repeatedExportsSuggestDistinctWireGuardCompatibleNames() {
        val validTunnelName = Regex("[a-zA-Z0-9_=+.-]{1,32}")
        val names = WarpConfigFormat.entries.flatMap { format ->
            List(5) { format.newFilename() }
        }
        assertEquals(names.size, names.toSet().size)
        assertTrue(names.all { it.endsWith(".conf") && validTunnelName.matches(it.removeSuffix(".conf")) })
    }

    @Test
    fun amneziaProfileRejectsNonObfuscationFieldsAndSections() {
        for (invalid in listOf("PrivateKey = placeholder", "DNS = 192.0.2.1", "[Peer]", "PostUp = placeholder")) {
            assertThrows(InvalidObfuscationTemplate::class.java) {
                generateWarpProfile(account, WarpConfigFormat.AMNEZIA_WG, invalid, "")
            }
        }
    }

    @Test
    fun generateWarpProfileRejectsMultilineEndpoint() {
        assertThrows(IllegalArgumentException::class.java) {
            generateWarpProfile(account, WarpConfigFormat.WIREGUARD, "", "192.0.2.1:2408\nEndpoint = 192.0.2.2:2408")
        }
    }

    @Test
    fun extractTemplate_keepsOnlyObfuscationLinesOfInterface() {
        val conf = """
            [Interface]
            PrivateKey = X
            Address = 1.2.3.4/32
            DNS = 1.1.1.1
            MTU = 1280
            IncludedApplications = com.example.app
            Jc = 4 # accepted obfuscation field
            Jmin = 40
            S1 = 0
            I1 = <r 40>

            [Peer]
            PublicKey = Y
            Endpoint = a:1
        """.trimIndent()
        assertEquals("Jc = 4\nJmin = 40\nS1 = 0\nI1 = <r 40>", extractTemplate(conf))
    }

    @Test
    fun applySplit_offLeavesConfigUnchanged() {
        assertEquals(plainCfg, applySplit(plainCfg, "off", "a.b", "own"))
    }

    @Test
    fun applySplit_excludeWritesListAndDropsOwnPackage() {
        val out = applySplit(plainCfg, "exclude", "a.b, c.d,own", "own")
        assertEquals("ExcludedApplications = a.b, c.d", out.lines()[1])
    }

    @Test
    fun applySplit_includeAddsOwnPackage() {
        val out = applySplit(plainCfg, "include", "a.b", "own")
        assertEquals("IncludedApplications = a.b, own", out.lines()[1])
    }

    @Test
    fun applySplit_replacesExistingApplicationLines() {
        val withOld = "[Interface]\nExcludedApplications = x\nPrivateKey = X"
        val out = applySplit(withOld, "include", "a.b", "own")
        assertFalse(out.contains("ExcludedApplications"))
        assertEquals(1, out.lines().count { it.startsWith("IncludedApplications") })
    }

    @Test
    fun applySplit_excludeWithoutOtherAppsLeavesConfigUnchanged() {
        assertEquals(plainCfg, applySplit(plainCfg, "exclude", "", "own"))
        assertEquals(plainCfg, applySplit(plainCfg, "exclude", "own", "own"))
    }

    @Test
    fun validateConfig_rejectsEmptyAndVpnLinks() {
        assertNotNull(validateConfig(""))
        assertNotNull(validateConfig("   "))
        val msg = validateConfig("vpn://abcdef")
        assertNotNull(msg)
        assertTrue(msg!!.contains("vpn://"))
    }

    @Test
    fun friendlyError_explainsTypedNetworkFailureWithoutClaimingBlock() {
        val msg = friendlyError(RegistrationNetworkException("register: timeout"))
        assertTrue(msg.contains("API Cloudflare"))
        assertTrue(msg.contains("не подтверждение блокировки"))
        assertFalse(msg.contains("заблокирован доступ к API"))
        assertFalse(msg.contains("register: timeout"))
    }

    @Test
    fun friendlyError_doesNotExposeRawOtherMessagesOrGuessNetworkCause() {
        val msg = friendlyError(RuntimeException("HTTP 403 synthetic-private-value"))
        assertTrue(msg.contains("Не удалось завершить создание конфига"))
        assertFalse(msg.contains("HTTP 403"))
        assertFalse(msg.contains("synthetic-private-value"))
        assertFalse(msg.contains("доверенный VPN"))
    }
}
