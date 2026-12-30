package com.rfandango.haku_x.ui.theme

import android.content.Context
import android.content.res.Configuration
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalRippleConfiguration
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RippleConfiguration
import androidx.compose.material3.RippleDefaults
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.Color
import com.rfandango.haku_x.R
import com.rfandango.haku_x.data.AppPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow

private val HakuXColors = lightColorScheme(
  primary = Color(0xFF236629), onPrimary = Color.White,
  primaryContainer = Color(0xFFD9EFD9), onPrimaryContainer = Color(0xFF16451C),
  secondary = Color(0xFF236629), onSecondary = Color.White,
  secondaryContainer = Color(0xFFD9EFD9), onSecondaryContainer = Color(0xFF16451C),
  background = Color(0xFFF5F7F9), onBackground = Color(0xFF16212C),
  surface = Color(0xFFF5F7F9), onSurface = Color(0xFF16212C),
  surfaceVariant = Color(0xFFE9EFF3), onSurfaceVariant = Color(0xFF4B5A68),
  surfaceContainerLowest = Color.White, surfaceContainerLow = Color(0xFFF5F7F9),
  surfaceContainer = Color(0xFFEDF1F5), surfaceContainerHigh = Color(0xFFE6EBF0),
  surfaceContainerHighest = Color(0xFFDFE5EB),
  outline = Color(0xFF74818C), outlineVariant = Color(0xFFD6DFE6),
  error = Color(0xFFD32F2F),
)

/** The same at night: near-black surfaces, the green lightened to read on them. */
private val HakuXDarkColors = darkColorScheme(
  primary = Color(0xFF81C784),
  onPrimary = Color(0xFF003A0B),
  primaryContainer = Color(0xFF1B5E20),
  onPrimaryContainer = Color(0xFFC8E6C9),
  secondary = Color(0xFF81C784),
  onSecondary = Color(0xFF003A0B),
  secondaryContainer = Color(0xFF23392A),
  onSecondaryContainer = Color(0xFFC8E6C9),
  background = Color(0xFF121212),
  onBackground = Color(0xFFE6E6E6),
  surface = Color(0xFF121212),
  onSurface = Color(0xFFE6E6E6),
  surfaceVariant = Color(0xFF2B2B2B),
  onSurfaceVariant = Color(0xFFB4B8BC),
  surfaceContainerLowest = Color(0xFF0E0E0E),
  surfaceContainerLow = Color(0xFF1A1A1A),
  surfaceContainer = Color(0xFF1F1F1F),
  surfaceContainerHigh = Color(0xFF262626),
  surfaceContainerHighest = Color(0xFF2F2F2F),
  outline = Color(0xFF6E7378),
  outlineVariant = Color(0xFF3A3A3A),
  error = Color(0xFFEF9A9A),
)

private val Graphite = HakuXDarkColors.copy(
  primary = Color(0xFFB6F754), onPrimary = Color(0xFF182408),
  primaryContainer = Color(0xFF283326), onPrimaryContainer = Color(0xFFDBF5B7),
  secondary = Color(0xFFB6F754), onSecondary = Color(0xFF182408),
  secondaryContainer = Color(0xFF283326), onSecondaryContainer = Color(0xFFDBF5B7),
  background = Color(0xFF101418), onBackground = Color(0xFFF4F7FA),
  surface = Color(0xFF101418), onSurface = Color(0xFFF4F7FA),
  surfaceVariant = Color(0xFF222A32), onSurfaceVariant = Color(0xFFAAB5BF),
  surfaceContainerLowest = Color(0xFF0B0F12), surfaceContainerLow = Color(0xFF101418),
  surfaceContainer = Color(0xFF192027), surfaceContainerHigh = Color(0xFF222A32),
  surfaceContainerHighest = Color(0xFF2C3740), outlineVariant = Color(0xFF29323A),
  surfaceTint = Color(0xFFB6F754),
)

private val Oled = HakuXDarkColors.copy(
  primary = Color(0xFF91D4AA), onPrimary = Color(0xFF062715),
  primaryContainer = Color(0xFF10261C), onPrimaryContainer = Color(0xFFC1F1D4),
  secondary = Color(0xFF91D4AA), onSecondary = Color(0xFF062715),
  secondaryContainer = Color(0xFF10261C), onSecondaryContainer = Color(0xFFC1F1D4),
  background = Color.Black, onBackground = Color(0xFFE9EDF1),
  surface = Color.Black, onSurface = Color(0xFFE9EDF1),
  surfaceVariant = Color(0xFF151B19), onSurfaceVariant = Color(0xFFA1B3B0),
  surfaceContainerLowest = Color.Black, surfaceContainerLow = Color.Black,
  surfaceContainer = Color(0xFF0C110F), surfaceContainerHigh = Color(0xFF151B19),
  surfaceContainerHighest = Color(0xFF202925), outlineVariant = Color(0xFF232C2B),
  surfaceTint = Color(0xFF91D4AA),
)

object AppTheme {
  val choices = mapOf(
    AppPrefs.THEME_GRAPHITE to R.string.settings_theme_graphite,
    AppPrefs.THEME_LIGHT to R.string.settings_theme_light,
    "classic" to R.string.classic_theme,
    AppPrefs.THEME_OLED to R.string.settings_theme_oled,
    AppPrefs.THEME_DARK to R.string.settings_theme_dark,
    AppPrefs.THEME_SYSTEM to R.string.settings_theme_system,
  )
  private val _mode = MutableStateFlow(AppPrefs.THEME_GRAPHITE)
  val mode: StateFlow<String> = _mode

  fun load(context: Context) {
    _mode.value = AppPrefs(context).theme
  }

  fun set(context: Context, value: String) {
    AppPrefs(context).theme = value
    _mode.value = value
  }

  /** Dark, for the setting and the phone's own night mode (systemDark). */
  fun isDark(mode: String, systemDark: Boolean) =
    when (mode) {
      AppPrefs.THEME_SYSTEM -> systemDark
      AppPrefs.THEME_LIGHT -> false
      else -> true
    }

  /** Dark, as a view-based screen starts (the game's activity: its menus): the setting, read now. */
  fun isDark(context: Context) = isDark(
    AppPrefs(context).theme,
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES,
  )
}

/** Dark, as the theme setting is now (Compose: followed as it or the phone's night mode changes). */
@Composable
fun appInDarkTheme(): Boolean {
  val mode by AppTheme.mode.collectAsState()
  return AppTheme.isDark(mode, isSystemInDarkTheme())
}

/**
 * What has a controller's (or keyboard's) focus stands out: its highlight at 24 %, Material's 10 % is
 * hard to find on a handheld's screen. Presses and the rest are Material's.
 */
@OptIn(ExperimentalMaterial3Api::class)
private val FocusRipple = RippleDefaults.RippleAlpha.let {
  RippleConfiguration(
    rippleAlpha = RippleAlpha(
      draggedAlpha = it.draggedAlpha,
      focusedAlpha = 0.24f,
      hoveredAlpha = it.hoveredAlpha,
      pressedAlpha = it.pressedAlpha,
    ),
  )
}

internal val LocalAppFullscreen = compositionLocalOf { false }

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HakuXTheme(dark: Boolean = appInDarkTheme(), fullscreen: Boolean = false, content: @Composable () -> Unit) {
  val mode by AppTheme.mode.collectAsState()
  val palette = palette(mode,dark)
  MaterialTheme(colorScheme = palette) {
    CompositionLocalProvider(
      LocalRippleConfiguration provides FocusRipple, LocalAppFullscreen provides fullscreen, content = content,
    )
  }
}

private fun palette(mode:String,dark:Boolean) = when {
    !dark -> HakuXColors
    mode == "classic" -> Graphite.copy(primary = Color(0xffadff2f), onPrimary = Color(0xff122400),
      background = Color(0xff030a03), surface = Color(0xff091407), surfaceContainer = Color(0xff142811),
      primaryContainer = Color(0xff254505), secondaryContainer = Color(0xff263c1a), outline = Color(0xff72ab33))
    mode == AppPrefs.THEME_OLED -> Oled
    mode == AppPrefs.THEME_DARK -> HakuXDarkColors
    else -> Graphite
  }

internal fun gamePalette(ctx:Context) = palette(AppPrefs(ctx).theme,AppTheme.isDark(ctx))
