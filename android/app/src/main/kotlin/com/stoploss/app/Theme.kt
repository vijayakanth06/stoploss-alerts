package com.stoploss.app

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color

object C {
    val blue = Color(0xFF0B57D0); val blueDark = Color(0xFF8AB4F8)
    val green = Color(0xFF137333); val greenDark = Color(0xFF81C995)
    val red = Color(0xFFC5221F); val redDark = Color(0xFFF28B82)
    val amber = Color(0xFFB06000); val amberDark = Color(0xFFFDD663)
    val tones = listOf(0xFFD3E3FD, 0xFFC4EED0, 0xFFFDE293, 0xFFF6D6D4, 0xFFE9D7FD, 0xFFC2E7FF).map { Color(it) }
}

data class Pal(val up: Color, val down: Color, val warn: Color, val accent: Color, val soft: Color, val mute: Color, val line: Color)

@Composable
fun pal(): Pal {
    val d = isSystemInDarkTheme()
    return if (d) Pal(C.greenDark, C.redDark, C.amberDark, C.blueDark, Color(0xFF1B1D21), Color(0xFF9AA0A6), Color(0xFF25272B))
    else Pal(C.green, C.red, C.amber, C.blue, Color(0xFFF3F5F8), Color(0xFF5F6368), Color(0xFFECEEF1))
}

@Composable
fun StopTheme(content: @Composable () -> Unit) {
    val scheme = if (isSystemInDarkTheme())
        darkColorScheme(primary = C.blueDark, background = Color(0xFF111214), surface = Color(0xFF111214), onPrimary = Color(0xFF0B1D3A))
    else lightColorScheme(primary = C.blue, background = Color.White, surface = Color.White, surfaceContainerLow = Color.White, onPrimary = Color.White)
    MaterialTheme(colorScheme = scheme, content = content)
}

fun toneFor(s: String) = C.tones[s.sumOf { it.code } % C.tones.size]
