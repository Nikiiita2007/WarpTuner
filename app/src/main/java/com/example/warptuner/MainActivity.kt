package com.example.warptuner

import android.graphics.Color
import android.os.Bundle
import android.webkit.MimeTypeMap
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private companion object {
        const val WARP_EXPORT_FILENAME = "warp_export_filename"
        const val WARP_EXPORT_REQUEST = "warp_config_export"
    }

    private val vm: MainViewModel by viewModels { MainViewModel.factory(application) }
    private var pendingWarpExportFilename: String? = null
    // The document provider uses the MIME type to preserve the .conf extension.
    private val createWarpDocument = activityResultRegistry.register(
        WARP_EXPORT_REQUEST,
        this,
        ActivityResultContracts.CreateDocument(
            MimeTypeMap.getSingleton().getMimeTypeFromExtension("conf") ?: "application/octet-stream"
        )
    ) { uri ->
        val filename = pendingWarpExportFilename ?: return@register
        pendingWarpExportFilename = null
        vm.completeWarpConfigExport(filename, uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingWarpExportFilename = savedInstanceState?.getString(WARP_EXPORT_FILENAME)
        if (pendingWarpExportFilename != null) vm.restoreWarpConfigExport()
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                vm.warpExportToLaunch.collect { filename ->
                    if (filename != null && vm.takeWarpExportLaunch(filename)) {
                        pendingWarpExportFilename = filename
                        try {
                            createWarpDocument.launch(filename)
                        } catch (_: Exception) {
                            pendingWarpExportFilename = null
                            vm.completeWarpConfigExport(filename, null, "Не удалось открыть окно сохранения файла.")
                        }
                    }
                }
            }
        }
        setContent {
            val state by vm.state.collectAsState()
            val dark = state.themeMode.isDark(isSystemInDarkTheme())
            DisposableEffect(dark) {
                val bars = if (dark) {
                    SystemBarStyle.dark(Color.TRANSPARENT)
                } else {
                    SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                }
                enableEdgeToEdge(statusBarStyle = bars, navigationBarStyle = bars)
                onDispose { }
            }
            AppRoot(state.themeMode) { AppNav(vm) }
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(WARP_EXPORT_FILENAME, pendingWarpExportFilename)
    }
}
