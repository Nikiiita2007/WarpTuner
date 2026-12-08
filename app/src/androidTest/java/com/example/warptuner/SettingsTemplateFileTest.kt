package com.example.warptuner

import android.app.Activity
import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.core.app.ActivityOptionsCompat
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

@RunWith(AndroidJUnit4::class)
class SettingsTemplateFileTest {
    @get:Rule val compose = createComposeRule()

    @Test fun fileUpdatesOnlyTheDraftUntilSettingsAreApplied() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val preferences = app.getSharedPreferences("warptuner", Context.MODE_PRIVATE)
        val originalValues = listOf("account", "cfg", "endpoint", "tpl")
            .associateWith { preferences.getString(it, null) }
        val store = Store(app)
        val key = "AQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQEBAQE="
        val account = WarpAccount(key, "172.16.0.2", "fd00::2", key, "192.0.2.1:2408")
        val endpoint = "192.0.2.2:2408"
        val originalProfile = buildConfig(account, DEFAULT_TEMPLATE, endpoint)
        val selectedTemplate = DEFAULT_TEMPLATE.replace("Jc = 8", "Jc = 4")
        val source = File.createTempFile("obfuscation", ".conf", app.cacheDir)
        try {
            store.saveRegistration(account.encode(), originalProfile) {}
            store.template = DEFAULT_TEMPLATE
            store.endpoint = endpoint
            source.writeText(
                "[Interface]\nPrivateKey = synthetic-other-key\n$selectedTemplate\n" +
                    "[Peer]\nEndpoint = 192.0.2.3:2408"
            )
            val owner = object : ActivityResultRegistryOwner {
                override val activityResultRegistry = object : ActivityResultRegistry() {
                    override fun <I, O> onLaunch(
                        requestCode: Int,
                        contract: ActivityResultContract<I, O>,
                        input: I,
                        options: ActivityOptionsCompat?
                    ) {
                        assertEquals(Intent.ACTION_OPEN_DOCUMENT, contract.createIntent(app, input).action)
                        dispatchResult(requestCode, Activity.RESULT_OK, Intent().setData(Uri.fromFile(source)))
                    }
                }
            }
            val vm = MainViewModel(app, store, MainPreferences(StoreSettingsAdapter(store)))
            compose.setContent {
                CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                    MaterialTheme { SettingsScreen(vm, onBack = {}) }
                }
            }
            compose.onNodeWithText("Загрузить шаблон из файла").performScrollTo().performClick()
            compose.waitUntil(5_000) {
                compose.onAllNodesWithText("Шаблон загружен в редактор.").fetchSemanticsNodes().isNotEmpty()
            }
            compose.runOnIdle {
                assertEquals(originalProfile, store.cfg)
                assertEquals(account.encode(), store.account)
                assertEquals(endpoint, store.endpoint)
                assertEquals(DEFAULT_TEMPLATE, store.template)
            }

            compose.onNodeWithText("Сохранить и применить").performScrollTo().performClick()
            compose.runOnIdle {
                assertEquals(buildConfig(account, selectedTemplate, endpoint), store.cfg)
                assertEquals(account.encode(), store.account)
                assertEquals(endpoint, store.endpoint)
                assertEquals(selectedTemplate, store.template)
            }
        } finally {
            source.delete()
            preferences.edit().apply {
                originalValues.forEach { (name, value) ->
                    if (value == null) remove(name) else putString(name, value)
                }
            }.commit()
        }
    }
}
