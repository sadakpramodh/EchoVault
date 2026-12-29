package com.echovault.app

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext

private val LightEchoVaultColors = lightColorScheme(
    primary = Color(0xFF4C5BC5),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFE1E5FF),
    onPrimaryContainer = Color(0xFF111A50),
    secondary = Color(0xFF31675D),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFB6EEE1),
    onSecondaryContainer = Color(0xFF002019),
    tertiary = Color(0xFF9B4F3D),
    onTertiary = Color.White,
    tertiaryContainer = Color(0xFFFFDBD1),
    onTertiaryContainer = Color(0xFF3B0904),
    background = Color(0xFFF7F6F1),
    surface = Color(0xFFFFFDF8),
    surfaceVariant = Color(0xFFE7E5EF),
    onSurface = Color(0xFF1A1B22),
    onSurfaceVariant = Color(0xFF464650),
    outline = Color(0xFF777782),
    error = Color(0xFFBA1A1A),
)

private val DarkEchoVaultColors = darkColorScheme(
    primary = Color(0xFFBAC3FF),
    onPrimary = Color(0xFF202B85),
    primaryContainer = Color(0xFF3745A0),
    onPrimaryContainer = Color(0xFFE1E5FF),
    secondary = Color(0xFF9AD2C5),
    onSecondary = Color(0xFF00382F),
    secondaryContainer = Color(0xFF1C4F46),
    onSecondaryContainer = Color(0xFFB6EEE1),
    tertiary = Color(0xFFFFB5A0),
    onTertiary = Color(0xFF5E1608),
    tertiaryContainer = Color(0xFF7D3525),
    onTertiaryContainer = Color(0xFFFFDBD1),
    background = Color(0xFF111217),
    surface = Color(0xFF17181E),
    surfaceVariant = Color(0xFF454650),
    onSurface = Color(0xFFE3E1EA),
    onSurfaceVariant = Color(0xFFC6C5D0),
    outline = Color(0xFF90909B),
    error = Color(0xFFFFB4AB),
)

@Composable
internal fun EchoVaultTheme(content: @Composable () -> Unit) {
    val context = LocalContext.current
    val darkTheme = isSystemInDarkTheme()
    val colorScheme = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else if (darkTheme) {
        DarkEchoVaultColors
    } else {
        LightEchoVaultColors
    }

    MaterialTheme(
        colorScheme = colorScheme,
        content = content,
    )
}
