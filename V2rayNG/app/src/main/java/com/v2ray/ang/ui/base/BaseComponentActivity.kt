package com.v2ray.ang.ui.base

import android.os.Build
import android.os.Bundle
import android.view.Display
import android.view.Window
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.runtime.Composable
import com.v2ray.ang.handler.AppLocaleManager
import com.v2ray.ang.ui.compose.AppTheme

abstract class BaseComponentActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AppLocaleManager.onActivityCreated(this)
        enableEdgeToEdge()
        setContent {
            AppTheme {
                ScreenContent()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        val activityDisplay = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            display
        } else {
            legacyDisplay()
        }
        activityDisplay?.let { window.requestFastestDisplayMode(it) }
    }

    // Activity.display is available from API 30. Remove this fallback when minSdk reaches 30.
    @Suppress("DEPRECATION")
    private fun legacyDisplay(): Display = windowManager.defaultDisplay

    @Composable
    protected abstract fun ScreenContent()
}
internal fun Window.requestFastestDisplayMode(display: Display) {
    val current = display.mode
    val fastest = display.supportedModes
        .filter { it.physicalWidth == current.physicalWidth && it.physicalHeight == current.physicalHeight }
        .maxByOrNull { it.refreshRate } ?: return

    val params = attributes
    if (params.preferredDisplayModeId != fastest.modeId) {
        params.preferredDisplayModeId = fastest.modeId
        attributes = params
    }
}
