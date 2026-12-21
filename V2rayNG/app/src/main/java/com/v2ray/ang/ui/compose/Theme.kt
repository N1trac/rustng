package com.v2ray.ang.ui.compose

import android.app.Activity
import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.MmkvManager
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

private val LightColor = lightColorScheme(
    primary = Color(0xFF6850A4),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFEBDDFF),
    onPrimaryContainer = Color(0xFF27154D),
    secondary = Color(0xFF914463),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFFFD9E6),
    onSecondaryContainer = Color(0xFF3D0922),
    tertiary = Color(0xFF116969),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFA4F1EA),
    onTertiaryContainer = Color(0xFF002020),
    error = Color(0xFFBA1A1A), // Red
    errorContainer = Color(0xFFFFDAD6), // Light Red
    onError = Color(0xFFFFFFFF), // White
    onErrorContainer = Color(0xFF410002), // Dark Red
    background = Color(0xFFFFF8FC),
    onBackground = Color(0xFF211A2B),
    surface = Color(0xFFFFF8FC),
    onSurface = Color(0xFF211A2B),
    surfaceVariant = Color(0xFFECE1F2),
    onSurfaceVariant = Color(0xFF4D4458),
    outline = Color(0xFF7B7086),
    outlineVariant = Color(0xFFCFC2D9),
    inverseSurface = Color(0xFF362F41),
    inverseOnSurface = Color(0xFFF8EEFF),
    inversePrimary = Color(0xFFD2BBFF),
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFF6850A4),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFBF1FC),
    surfaceContainer = Color(0xFFF6EAFB),
    surfaceContainerHigh = Color(0xFFF0E4F7),
    surfaceContainerHighest = Color(0xFFEADFF2),
)

private val DarkColor = darkColorScheme(
    primary = Color(0xFFD2BBFF),
    onPrimary = Color(0xFF38245F),
    primaryContainer = Color(0xFF4F3A7A),
    onPrimaryContainer = Color(0xFFEBDDFF),
    secondary = Color(0xFFFFB0CE),
    onSecondary = Color(0xFF581937),
    secondaryContainer = Color(0xFF75304D),
    onSecondaryContainer = Color(0xFFFFD9E6),
    tertiary = Color(0xFF86D5CE),
    onTertiary = Color(0xFF003737),
    tertiaryContainer = Color(0xFF00504E),
    onTertiaryContainer = Color(0xFFA4F1EA),
    error = Color(0xFFFFB4AB), // Light Red
    errorContainer = Color(0xFF93000A), // Dark Red
    onError = Color(0xFF690005), // Deep Red
    onErrorContainer = Color(0xFFFFDAD6), // Light Red
    background = Color(0xFF16121E),
    onBackground = Color(0xFFECE1F5),
    surface = Color(0xFF16121E),
    onSurface = Color(0xFFECE1F5),
    surfaceVariant = Color(0xFF4D4458),
    onSurfaceVariant = Color(0xFFD0C4DB),
    outline = Color(0xFF998EA7),
    outlineVariant = Color(0xFF50465D),
    inverseSurface = Color(0xFFECE1F5),
    inverseOnSurface = Color(0xFF362F41),
    inversePrimary = Color(0xFF6850A4),
    scrim = Color(0xFF000000), // Black
    surfaceTint = Color(0xFFD2BBFF),
    surfaceContainerLowest = Color(0xFF110D18),
    surfaceContainerLow = Color(0xFF1E1828),
    surfaceContainer = Color(0xFF241D30),
    surfaceContainerHigh = Color(0xFF30273D),
    surfaceContainerHighest = Color(0xFF3C324A),
)

// Semantic Colors
val colorPing = Color(0xFF009966) // Green
val colorPingRed = Color(0xFFFF0099) // Pink Red
val colorConfigType = Color(0xFFf97910) // Orange
val colorFabActive = Color(0xFFf97910) // Orange
val colorFabInactiveLight = Color(0xFF9C9C9C) // Gray
val colorFabInactiveDark = Color(0xFF646464) // Dark Gray
val dividerColorLight = Color(0xFFE0E0E0) // Light Gray
val dividerColorDark = Color(0xFF424242) // Dark Gray

// Toast Colors 85%
val toastNormalBgLight = Color(0xD9353A3E) // Dark Gray
val toastNormalBgDark = Color(0xD94A4F54) // Darker Gray
val toastSuccessBg = Color(0xD9388E3C) // Green
val toastErrorBg = Color(0xD9D50000) // Red
val toastInfoBg = Color(0xD93F51B5) // Indigo Blue
val toastIconCircleBg = Color(0x33FFFFFF) // Semi-transparent White
val toastTextColor = Color.White // White

object ThemeManager {
    private val _themeMode = MutableStateFlow(
        MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "0") ?: "0"
    )
    val themeMode: StateFlow<String> = _themeMode.asStateFlow()

    private val _dynamicColorEnabled = MutableStateFlow(
        MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    )
    val dynamicColorEnabled: StateFlow<Boolean> = _dynamicColorEnabled.asStateFlow()

    fun setThemeMode(mode: String) {
        MmkvManager.encodeSettings(AppConfig.PREF_UI_MODE_NIGHT, mode)
        _themeMode.value = mode
    }

    fun setDynamicColorEnabled(enabled: Boolean) {
        MmkvManager.encodeSettings(AppConfig.PREF_DYNAMIC_COLOR, enabled)
        _dynamicColorEnabled.value = enabled
    }

    fun refresh() {
        _themeMode.value =
            MmkvManager.decodeSettingsString(AppConfig.PREF_UI_MODE_NIGHT, "0") ?: "0"
        _dynamicColorEnabled.value =
            MmkvManager.decodeSettingsBool(AppConfig.PREF_DYNAMIC_COLOR, false)
    }
}

@Composable
fun resolveDarkTheme(): Boolean {
    val mode by ThemeManager.themeMode.collectAsState()
    return when (mode) {
        "1" -> false
        "2", "3" -> true
        else -> isSystemInDarkTheme()
    }
}

val LocalDarkTheme = compositionLocalOf { false }

@Composable
fun AppTheme(
    darkTheme: Boolean = resolveDarkTheme(),
    content: @Composable () -> Unit
) {
    val dynamicColor by ThemeManager.dynamicColorEnabled.collectAsState()
    val context = LocalContext.current
    val mode by ThemeManager.themeMode.collectAsState()
    val palette = when {
        dynamicColor && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
        }

        darkTheme -> DarkColor
        else -> LightColor
    }
    val colorScheme = if (mode == "3" && darkTheme) {
        palette.copy(background = Color.Black, surface = Color.Black, surfaceDim = Color.Black,
            surfaceContainerLowest = Color.Black, surfaceContainerLow = Color(0xFF101010),
            surfaceContainer = Color(0xFF171717), surfaceContainerHigh = Color(0xFF202020))
    } else palette
    val snackbarController = rememberAppSnackbarController()

    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val activity = view.context as? Activity ?: return@SideEffect
            val window = activity.window
            WindowCompat.getInsetsController(window, view).apply {
                isAppearanceLightStatusBars = !darkTheme
                isAppearanceLightNavigationBars = !darkTheme
            }
        }
    }

    CompositionLocalProvider(
        LocalDarkTheme provides darkTheme,
        LocalAppSnackbar provides snackbarController
    ) {
        MaterialTheme(
            colorScheme = colorScheme
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                AppSnackbarBridge(controller = snackbarController)
                content()
                AppSnackbarHost(hostState = snackbarController.hostState)
            }
        }
    }
}
