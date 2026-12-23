package io.github.tommo1818.t3talkie

import android.app.UiModeManager
import android.content.Context
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialExpressiveTheme
import androidx.compose.material3.MotionScheme
import androidx.compose.material3.Typography
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import com.materialkolor.PaletteStyle
import com.materialkolor.dynamicColorScheme

/** Where the app's colours come from: the phone's wallpaper, or one colour that a whole palette is built around. */
enum class Palette(val seed: Color?) {
    Wallpaper(null), Amber(Color(0xFFF2B84B)), Moss(Color(0xFF5E9C4B)), Sky(Color(0xFF3F8FD2)), Heather(Color(0xFFA765C4));

    @Composable
    fun scheme(dark: Boolean): ColorScheme {
        val context = LocalContext.current
        // The configuration changes when the wallpaper does.
        return remember(this, dark, LocalConfiguration.current) {
            when {
                seed != null -> dynamicColorScheme(seed, isDark = dark, style = PaletteStyle.Vibrant)
                dark -> dynamicDarkColorScheme(context)
                else -> dynamicLightColorScheme(context)
            }
        }
    }

    /** For notifications, where Android adjusts it to stay readable. */
    fun accent(context: Context) = seed?.toArgb() ?: context.getColor(android.R.color.system_accent1_600)
}

enum class Brightness(val mode: Int) {
    Phone(UiModeManager.MODE_NIGHT_AUTO), Light(UiModeManager.MODE_NIGHT_NO), Dark(UiModeManager.MODE_NIGHT_YES)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private val Type = Typography().run {
    copy(
        displayMediumEmphasized = displayMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        displaySmallEmphasized = displaySmallEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineMediumEmphasized = headlineMediumEmphasized.copy(fontWeight = FontWeight.Bold),
        headlineSmallEmphasized = headlineSmallEmphasized.copy(fontWeight = FontWeight.Bold),
        titleLargeEmphasized = titleLargeEmphasized.copy(fontWeight = FontWeight.Bold),
        titleMediumEmphasized = titleMediumEmphasized.copy(fontWeight = FontWeight.Bold),
    )
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
fun TalkieTheme(palette: Palette, content: @Composable () -> Unit) =
    MaterialExpressiveTheme(colorScheme = palette.scheme(isSystemInDarkTheme()), motionScheme = MotionScheme.expressive(), typography = Type, content = content)
