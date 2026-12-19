package ru.schoolhub.data

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

private val Context.userPreferences by preferencesDataStore(name = "user_preferences")

class NicknameStore(private val context: Context) {
    private val nicknameKey = stringPreferencesKey("nickname")
    private val darkThemeKey = booleanPreferencesKey("dark_theme")

    val nickname: Flow<String>
        get() = context.userPreferences.data.map { preferences ->
            preferences[nicknameKey].orEmpty()
        }

    val darkTheme: Flow<Boolean>
        get() = context.userPreferences.data.map { preferences ->
            preferences[darkThemeKey] ?: false
        }

    suspend fun setNickname(nickname: String) {
        context.userPreferences.edit { preferences ->
            preferences[nicknameKey] = nickname.trim().take(MAX_NICKNAME_LENGTH)
        }
    }

    suspend fun setDarkTheme(enabled: Boolean) {
        context.userPreferences.edit { preferences ->
            preferences[darkThemeKey] = enabled
        }
    }

    companion object {
        const val MAX_NICKNAME_LENGTH = 24
    }
}
