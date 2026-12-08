package com.example.warptuner

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StoreSecretPersistenceTest {
    @Test
    fun encryptionFailureDoesNotOverwriteStoredConfig() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val preferences = context.getSharedPreferences("warptuner", Context.MODE_PRIVATE)
        val original = preferences.getString("cfg", null)
        val existing = "enc1:existing-test-value"
        val store = Store(context, SecretCodec { error("Test Keystore unavailable") })

        try {
            preferences.edit().putString("cfg", existing).commit()
            runCatching { store.cfg = "synthetic-test-config" }
            assertEquals(existing, preferences.getString("cfg", null))
        } finally {
            preferences.edit().putString("cfg", original).commit()
        }
    }

    @Test
    fun legacyTemplateMigratesAndFailedSavePreservesBothSettings() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("warptuner", Context.MODE_PRIVATE)
        val template = prefs.getString("tpl", null)
        val endpoint = prefs.getString("endpoint", null)
        try {
            prefs.edit().putString("tpl", "Jc = 4").putString("endpoint", "example.test:2408").commit()
            assertEquals("Jc = 4", Store(context).template)
            val stored = prefs.getString("tpl", "").orEmpty()
            assertTrue(SecretCodec.isEncrypted(stored))
            val failing = Store(context, SecretCodec { error("Unavailable") })
            assertThrows(SecretStorageException::class.java) { failing.saveConfigSettings("Jc = 5", "") }
            assertEquals(stored, prefs.getString("tpl", null))
            assertEquals("example.test:2408", prefs.getString("endpoint", null))
        } finally {
            prefs.edit().putString("tpl", template).putString("endpoint", endpoint).commit()
        }
    }

    @Test
    fun telegramProxyPasswordIsEncryptedAndSurvivesReopeningTheStore() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("warptuner", Context.MODE_PRIVATE)
        val key = "telegram_proxy_password"
        val original = prefs.getString(key, null)
        try {
            prefs.edit().remove(key).commit()
            val password = Store(context).getOrCreateTelegramProxyPassword()
            assertTrue(password.matches(Regex("[0-9a-f]{32}")))
            assertTrue(SecretCodec.isEncrypted(prefs.getString(key, "").orEmpty()))
            assertEquals(password, Store(context).getOrCreateTelegramProxyPassword())
        } finally {
            prefs.edit().putString(key, original).commit()
        }
    }
}
