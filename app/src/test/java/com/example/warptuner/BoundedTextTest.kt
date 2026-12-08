package com.example.warptuner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test

class BoundedTextTest {
    @Test fun acceptsExactLimitAcrossReads() {
        val text = "a".repeat(8192)
        assertEquals(text, text.reader().readBounded(text.length))
    }

    @Test fun rejectsOversizeWithoutReturningPartialConfiguration() {
        assertThrows(TextLimitExceeded::class.java) {
            "a".repeat(8193).reader().readBounded(8192)
        }
    }

    @Test fun commentedInterfaceStillAppliesSplitRouting() {
        val cfg = "[Interface] # local\n[Peer]"
        val routed = applySplit(cfg, "include", "app.selected", "app.own")
        assertEquals("[Interface] # local\nIncludedApplications = app.selected, app.own\n[Peer]", routed)
    }

    @Test fun onlySuccessfulResultsFromTheCurrentProfileCanBeUsed() {
        val base = "[Interface]\nAddress = 192.0.2.1/32\n[Peer]\nEndpoint = example.test:2408"
        val params = Params(4, 20, 40)
        val result = TuneResult("test", params, true, 0.0, 0.0, 1.0, emptyMap(), 1.0, Tuner.applyParams(base, params))
        assertTrue(result.matchesProfile(base))
        assertFalse(result.copy(ok = false).matchesProfile(base))
        assertFalse(result.matchesProfile(base.replace("192.0.2.1", "192.0.2.2")))
    }
}
