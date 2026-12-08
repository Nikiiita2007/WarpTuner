package com.example.warptuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class ConfigFileReaderTest {
    @Test fun readsOnlyObfuscationFromInterfaceWithBomAndCrLf() {
        val file = "\uFEFF" + listOf(
            "[Interface]",
            "PrivateKey = synthetic-key",
            "Address = 192.0.2.2/32",
            "Jc = 4 # comment",
            "I1 = <r 32>",
            "[Peer]",
            "Endpoint = 192.0.2.1:2408",
            "Jc = 9"
        ).joinToString("\r\n")

        assertEquals("Jc = 4\nI1 = <r 32>", file.byteInputStream().use { readObfuscationTemplate(it) })
    }

    @Test fun plainWireGuardFileHasNoTemplate() {
        val file = "[Interface]\nPrivateKey = synthetic-key\n[Peer]\nEndpoint = 192.0.2.1:2408"
        assertEquals("", file.byteInputStream().use { readObfuscationTemplate(it) })
    }

    @Test fun oversizedFileDoesNotReturnAnExtractedPrefix() {
        val prefix = "[Interface]\nJc = 4\n#"
        val atLimit = prefix.padEnd(128 * 1024, 'x')
        assertEquals("Jc = 4", atLimit.byteInputStream().use { readObfuscationTemplate(it) })
        assertThrows(ConfigFileTooLargeException::class.java) {
            (atLimit + "x").byteInputStream().use { readObfuscationTemplate(it) }
        }
    }
}
