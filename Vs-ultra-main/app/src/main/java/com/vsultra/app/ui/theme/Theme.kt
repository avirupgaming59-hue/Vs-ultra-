package com.vsultra.app.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vsultra.app.R

enum class ThemePreset(val label: String, val isDark: Boolean) {
    VSCODE_DARK("VS Code Dark+", true),
    PURE_AMOLED("Pure AMOLED Black", true),
    VSCODE_LIGHT("VS Code Light+", false),
    GITHUB_DARK("GitHub Dark", true),
    MONOKAI_PRO("Monokai Pro", true),
    DRACULA("Dracula", true),
    MATERIAL_DYNAMIC("Material Dynamic", true),
}

@Immutable
data class VsExtraColors(
    val editorBg: Color,
    val surfaceContainer: Color,
    val terminalBg: Color,
    val success: Color,
    val warning: Color,
    val textMuted: Color,
    val outlineSubtle: Color,
)

val LocalVsExtraColors = staticCompositionLocalOf {
    VsExtraColors(
        editorBg = Color(0xFF0E1014),
        surfaceContainer = Color(0xFF1D2026),
        terminalBg = Color(0xFF0A0C10),
        success = Color(0xFF3FB950),
        warning = Color(0xFFD29922),
        textMuted = Color(0xFF8B949E),
        outlineSubtle = Color(0xFF2B303A),
    )
}

val JakartaSansFamily = FontFamily(Font(R.font.plus_jakarta_sans, FontWeight.Normal))
val JetBrainsMonoFamily = FontFamily(Font(R.font.jetbrains_mono, FontWeight.Normal))

val AppTypography = Typography(
    headlineMedium = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.Bold, fontSize = 22.sp, lineHeight = 28.sp),
    titleLarge = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.Bold, fontSize = 18.sp, lineHeight = 24.sp),
    titleMedium = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, lineHeight = 20.sp),
    bodyLarge = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.Normal, fontSize = 14.sp, lineHeight = 20.sp),
    bodyMedium = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.Normal, fontSize = 13.sp, lineHeight = 18.sp),
    bodySmall = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.Normal, fontSize = 11.sp, lineHeight = 15.sp),
    labelLarge = TextStyle(fontFamily = JakartaSansFamily, fontWeight = FontWeight.SemiBold, fontSize = 13.sp, lineHeight = 18.sp),
    labelMedium = TextStyle(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Medium, fontSize = 11.sp, lineHeight = 15.sp),
    labelSmall = TextStyle(fontFamily = JetBrainsMonoFamily, fontWeight = FontWeight.Normal, fontSize = 10.sp, lineHeight = 14.sp),
)

val AppShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(14.dp),
    large = RoundedCornerShape(18.dp),
    extraLarge = RoundedCornerShape(24.dp),
)

private fun presetSchemeAndExtra(preset: ThemePreset, isSystemDark: Boolean): Pair<ColorScheme, VsExtraColors> =
    when (preset) {
        ThemePreset.VSCODE_DARK -> darkColorScheme(
            primary = Color(0xFF4FC1FF),
            onPrimary = Color(0xFF00273B),
            primaryContainer = Color(0xFF16374A),
            onPrimaryContainer = Color(0xFFCDEEFF),
            secondary = Color(0xFF7CE38B),
            onSecondary = Color(0xFF003212),
            background = Color(0xFF111317),
            onBackground = Color(0xFFE6EDF3),
            surface = Color(0xFF16191F),
            onSurface = Color(0xFFE6EDF3),
            surfaceVariant = Color(0xFF1F242D),
            onSurfaceVariant = Color(0xFF9BA3B0),
            outline = Color(0xFF2D333E),
            error = Color(0xFFF85149),
        ) to VsExtraColors(
            editorBg = Color(0xFF0D0F13),
            surfaceContainer = Color(0xFF1C2028),
            terminalBg = Color(0xFF090B0E),
            success = Color(0xFF3FB950),
            warning = Color(0xFFE3B341),
            textMuted = Color(0xFF8B949E),
            outlineSubtle = Color(0xFF282E38),
        )

        ThemePreset.PURE_AMOLED -> darkColorScheme(
            primary = Color(0xFF38BDF8),
            onPrimary = Color(0xFF001E2E),
            primaryContainer = Color(0xFF0C2A3B),
            onPrimaryContainer = Color(0xFFD0F0FF),
            secondary = Color(0xFF34D399),
            background = Color(0xFF000000),
            onBackground = Color(0xFFF4F6F8),
            surface = Color(0xFF08090B),
            onSurface = Color(0xFFF4F6F8),
            surfaceVariant = Color(0xFF111318),
            onSurfaceVariant = Color(0xFF94A3B8),
            outline = Color(0xFF1E222B),
            error = Color(0xFFFB7185),
        ) to VsExtraColors(
            editorBg = Color(0xFF000000),
            surfaceContainer = Color(0xFF0D0F14),
            terminalBg = Color(0xFF000000),
            success = Color(0xFF10B981),
            warning = Color(0xFFFBBF24),
            textMuted = Color(0xFF94A3B8),
            outlineSubtle = Color(0xFF1C2029),
        )

        ThemePreset.VSCODE_LIGHT -> lightColorScheme(
            primary = Color(0xFF0066B8),
            onPrimary = Color(0xFFFFFFFF),
            primaryContainer = Color(0xFFD7ECFF),
            onPrimaryContainer = Color(0xFF001E38),
            secondary = Color(0xFF0F766E),
            background = Color(0xFFF6F8FA),
            onBackground = Color(0xFF1F2328),
            surface = Color(0xFFFFFFFF),
            onSurface = Color(0xFF1F2328),
            surfaceVariant = Color(0xFFECEFF4),
            onSurfaceVariant = Color(0xFF57606A),
            outline = Color(0xFFD0D7DE),
            error = Color(0xFFCF222E),
        ) to VsExtraColors(
            editorBg = Color(0xFFFFFFFF),
            surfaceContainer = Color(0xFFF0F3F6),
            terminalBg = Color(0xFF1B1F24),
            success = Color(0xFF1A7F37),
            warning = Color(0xFF9A6700),
            textMuted = Color(0xFF656D76),
            outlineSubtle = Color(0xFFD8DEE4),
        )

        ThemePreset.GITHUB_DARK -> darkColorScheme(
            primary = Color(0xFF58A6FF),
            onPrimary = Color(0xFF001C3A),
            primaryContainer = Color(0xFF132D4A),
            onPrimaryContainer = Color(0xFFD8EAFE),
            secondary = Color(0xFF3FB950),
            background = Color(0xFF0D1117),
            onBackground = Color(0xFFF0F6FC),
            surface = Color(0xFF161B22),
            onSurface = Color(0xFFF0F6FC),
            surfaceVariant = Color(0xFF21262D),
            onSurfaceVariant = Color(0xFF8B949E),
            outline = Color(0xFF30363D),
            error = Color(0xFFF85149),
        ) to VsExtraColors(
            editorBg = Color(0xFF090D12),
            surfaceContainer = Color(0xFF1B212A),
            terminalBg = Color(0xFF070A0F),
            success = Color(0xFF3FB950),
            warning = Color(0xFFD29922),
            textMuted = Color(0xFF8B949E),
            outlineSubtle = Color(0xFF30363D),
        )

        ThemePreset.MONOKAI_PRO -> darkColorScheme(
            primary = Color(0xFFFFD866),
            onPrimary = Color(0xFF2C2300),
            primaryContainer = Color(0xFF3E3519),
            onPrimaryContainer = Color(0xFFFFF2C2),
            secondary = Color(0xFFA9DC76),
            background = Color(0xFF221F22),
            onBackground = Color(0xFFFCFCFA),
            surface = Color(0xFF2D2A2E),
            onSurface = Color(0xFFFCFCFA),
            surfaceVariant = Color(0xFF3A363C),
            onSurfaceVariant = Color(0xFFC1C0C0),
            outline = Color(0xFF49454B),
            error = Color(0xFFFF6188),
        ) to VsExtraColors(
            editorBg = Color(0xFF19181A),
            surfaceContainer = Color(0xFF333035),
            terminalBg = Color(0xFF161417),
            success = Color(0xFFA9DC76),
            warning = Color(0xFFFC9867),
            textMuted = Color(0xFF939293),
            outlineSubtle = Color(0xFF454047),
        )

        ThemePreset.DRACULA -> darkColorScheme(
            primary = Color(0xFFBD93F9),
            onPrimary = Color(0xFF200A3C),
            primaryContainer = Color(0xFF372852),
            onPrimaryContainer = Color(0xFFEDE0FF),
            secondary = Color(0xFF50FA7B),
            background = Color(0xFF21222C),
            onBackground = Color(0xFFF8F8F2),
            surface = Color(0xFF282A36),
            onSurface = Color(0xFFF8F8F2),
            surfaceVariant = Color(0xFF343746),
            onSurfaceVariant = Color(0xFFBFBFBF),
            outline = Color(0xFF44475A),
            error = Color(0xFFFF5555),
        ) to VsExtraColors(
            editorBg = Color(0xFF1A1B24),
            surfaceContainer = Color(0xFF303342),
            terminalBg = Color(0xFF161720),
            success = Color(0xFF50FA7B),
            warning = Color(0xFFF1FA8C),
            textMuted = Color(0xFF9AA3C7),
            outlineSubtle = Color(0xFF44475A),
        )

        ThemePreset.MATERIAL_DYNAMIC -> {
            if (isSystemDark) presetSchemeAndExtra(ThemePreset.VSCODE_DARK, true)
            else presetSchemeAndExtra(ThemePreset.VSCODE_LIGHT, false)
        }
    }

@Composable
fun VsUltraTheme(
    preset: ThemePreset = ThemePreset.VSCODE_DARK,
    content: @Composable () -> Unit,
) {
    val systemDark = isSystemInDarkTheme()
    val context = LocalContext.current
    val (fallbackScheme, extra) = presetSchemeAndExtra(preset, systemDark)
    val colorScheme = if (preset == ThemePreset.MATERIAL_DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (systemDark) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        fallbackScheme
    }

    CompositionLocalProvider(LocalVsExtraColors provides extra) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = AppTypography,
            shapes = AppShapes,
            content = content,
        )
    }
}
