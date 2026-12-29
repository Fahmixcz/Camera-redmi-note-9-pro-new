package com.luminacam.app.ui

import android.content.Context
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.preferencesDataStore
import kotlinx.coroutines.flow.map

private val Context.dataStore by preferencesDataStore("settings")

class ThemePreferences(private val context: Context) {
    private val iosKey = booleanPreferencesKey("ios_theme")

    val ios = context.dataStore.data.map { it[iosKey] ?: true }

    suspend fun toggle() {
        context.dataStore.edit { it[iosKey] = it[iosKey] == false }
    }
}
