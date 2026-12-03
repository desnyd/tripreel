package com.tripreel.app.ui.theme

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue

/** 外观三档（C9 深色模式）：跟随系统/浅色/深色，持久化 prefs tripreel_ui.theme_mode。 */
object ThemePrefs {
    const val MODE_SYSTEM = 0
    const val MODE_LIGHT = 1
    const val MODE_DARK = 2

    var mode by mutableIntStateOf(MODE_SYSTEM)
        private set

    fun isDark(mode: Int, systemDark: Boolean): Boolean = when (mode) {
        MODE_LIGHT -> false
        MODE_DARK -> true
        else -> systemDark
    }

    fun load(prefs: SharedPreferences) {
        mode = prefs.getInt("theme_mode", MODE_SYSTEM)
    }

    fun set(context: Context, m: Int) {
        mode = m
        context.getSharedPreferences("tripreel_ui", Context.MODE_PRIVATE)
            .edit().putInt("theme_mode", m).apply()
    }
}
