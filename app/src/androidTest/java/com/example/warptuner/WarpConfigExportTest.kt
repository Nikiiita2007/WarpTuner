package com.example.warptuner

import android.app.Application
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class WarpConfigExportTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val prefs = app.getSharedPreferences("warptuner", Context.MODE_PRIVATE)
    private val store = Store(app)
    private val key = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
    private val account = WarpAccount(key, "172.16.0.2", "fd00::2", key, "192.0.2.1:2408")
    private lateinit var originalPreferences: Map<String, String?>

    @Before fun savePreferences() {
        val keys = listOf("account", "cfg", "generator_account", "warp_export_filename", "warp_export_config")
        originalPreferences = keys.associateWith { prefs.getString(it, null) }
        val editor = prefs.edit()
        keys.forEach { editor.remove(it) }
        assertTrue(editor.commit())
    }

    @After fun restorePreferences() {
        val editor = prefs.edit()
        originalPreferences.forEach { (name, value) ->
            if (value == null) editor.remove(name) else editor.putString(name, value)
        }
        assertTrue(editor.commit())
    }

    @Test fun exportCompletesWithARecreatedViewModelAndClearsTheDraft() {
        val config = buildConfig(account, "", "")
        val filename = WarpConfigFormat.WIREGUARD.newFilename()
        store.saveWarpExportDraft(filename, config)
        assertTrue(SecretCodec.isEncrypted(prefs.getString("warp_export_config", "").orEmpty()))
        val destination = File.createTempFile("warp-export", ".conf", app.cacheDir)
        try {
            val restored = finishExport(filename, Uri.fromFile(destination))
            assertEquals("Файл .conf сохранён.", restored.notice)
            assertEquals(config, destination.readText())
            assertNull(Store(app).readWarpExportDraft(filename))
        } finally {
            destination.delete()
        }
    }

    @Test fun staleResultLeavesAnotherDraftAndCancellationClearsTheMatchingDraft() {
        val format = WarpConfigFormat.WIREGUARD
        val filename = format.newFilename()
        val config = buildConfig(account, "", "")
        store.saveWarpExportDraft(filename, config)

        finishExport(format.newFilename(), null)
        assertEquals(config, Store(app).readWarpExportDraft(filename))
        assertEquals("Сохранение файла отменено.", finishExport(filename, null).notice)
        assertNull(Store(app).readWarpExportDraft(filename))
    }

    @Test fun generatingForExportReusesTheRegistrationWithoutReplacingAnImportedProfile() = runBlocking {
        val imported = buildConfig(account, "", "192.0.2.2:2408")
        store.cfg = imported

        assertEquals(account, store.warpAccountForGeneration { account })
        val reopened = Store(app)
        assertEquals(account, reopened.warpAccountForGeneration { error("Unexpected registration") })
        assertEquals(imported, reopened.cfg)
        assertEquals("", reopened.account)
        assertTrue(SecretCodec.isEncrypted(prefs.getString("generator_account", "").orEmpty()))
    }

    private fun finishExport(filename: String, uri: Uri?): MainUiState {
        val store = Store(app)
        val vm = MainViewModel(app, store, MainPreferences(StoreSettingsAdapter(store)))
        assertNull(vm.state.value.generatedWarpProfile)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            vm.restoreWarpConfigExport()
            vm.completeWarpConfigExport(filename, uri)
        }
        return runBlocking { withTimeout(5_000) { vm.state.first { !it.exportingWarpProfile } } }
    }
}
