package com.example.core

import android.content.Context
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.radjaSettingsStore by preferencesDataStore(name = "radja_settings")

enum class AppThemeMode(val wireValue: String, val labelFr: String) {
    DARK("dark", "Sombre"),
    LIGHT("light", "Clair"),
    SYSTEM("system", "Système");

    companion object {
        fun fromWireValue(value: String?): AppThemeMode =
            entries.firstOrNull { it.wireValue == value } ?: DARK
    }
}

class ThemePreferences(private val context: Context) {
    private val themeKey = stringPreferencesKey("app_theme_mode")

    val themeModeFlow: Flow<AppThemeMode> = context.radjaSettingsStore.data.map { prefs ->
        AppThemeMode.fromWireValue(prefs[themeKey])
    }

    suspend fun setThemeMode(mode: AppThemeMode) {
        context.radjaSettingsStore.edit { prefs ->
            prefs[themeKey] = mode.wireValue
        }
    }
}
