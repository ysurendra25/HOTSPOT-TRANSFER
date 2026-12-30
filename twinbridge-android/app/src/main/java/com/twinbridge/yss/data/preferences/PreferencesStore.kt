package com.twinbridge.yss.data.preferences

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import androidx.datastore.preferences.preferencesDataStore
import com.twinbridge.yss.data.model.AppSettings
import com.twinbridge.yss.data.model.ThemeMode
import com.twinbridge.yss.data.model.TransportType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

val Context.dataStore: DataStore<Preferences> by preferencesDataStore(name = "twinbridge_settings")

object PreferenceKeys {
    val THEME_MODE = stringPreferencesKey("theme_mode")
    val SEED_COLOR_KEY = stringPreferencesKey("seed_color_key")
    val CUSTOM_HEX_COLOR = stringPreferencesKey("custom_hex_color")
    val SEND_DIRECTORY = stringPreferencesKey("send_directory")
    val RECEIVE_DIRECTORY = stringPreferencesKey("receive_directory")
    val GITHUB_URL = stringPreferencesKey("github_url")
    val LAST_TRANSPORT_TYPE = stringPreferencesKey("last_transport_type")
    val DEFAULT_ROLE_IS_SENDER = booleanPreferencesKey("default_role_is_sender")
}

class PreferencesStore(private val context: Context) {

    val settings: Flow<AppSettings> = context.dataStore.data.map { prefs ->
        AppSettings(
            themeMode = try { ThemeMode.valueOf(prefs[PreferenceKeys.THEME_MODE] ?: "SYSTEM") } catch (_: Exception) { ThemeMode.SYSTEM },
            seedColorKey = prefs[PreferenceKeys.SEED_COLOR_KEY] ?: "blue",
            customHexColor = prefs[PreferenceKeys.CUSTOM_HEX_COLOR] ?: "",
            sendDirectory = prefs[PreferenceKeys.SEND_DIRECTORY] ?: "/sdcard/TwinBridge/send/",
            receiveDirectory = prefs[PreferenceKeys.RECEIVE_DIRECTORY] ?: "/sdcard/TwinBridge/receive/",
            githubUrl = prefs[PreferenceKeys.GITHUB_URL] ?: "https://github.com/your-repo/twinbridge",
            lastUsedTransportType = try { TransportType.valueOf(prefs[PreferenceKeys.LAST_TRANSPORT_TYPE] ?: "WIFI") } catch (_: Exception) { TransportType.WIFI },
            defaultRoleIsSender = prefs[PreferenceKeys.DEFAULT_ROLE_IS_SENDER] ?: true,
        )
    }

    suspend fun updateThemeMode(mode: ThemeMode) {
        context.dataStore.edit { it[PreferenceKeys.THEME_MODE] = mode.name }
    }

    suspend fun updateSeedColor(key: String) {
        context.dataStore.edit { it[PreferenceKeys.SEED_COLOR_KEY] = key }
    }

    suspend fun updateCustomHexColor(hex: String) {
        context.dataStore.edit { it[PreferenceKeys.CUSTOM_HEX_COLOR] = hex }
    }

    suspend fun updateDirectories(send: String, receive: String) {
        context.dataStore.edit {
            it[PreferenceKeys.SEND_DIRECTORY] = send
            it[PreferenceKeys.RECEIVE_DIRECTORY] = receive
        }
    }

    suspend fun updateTransportType(type: TransportType) {
        context.dataStore.edit { it[PreferenceKeys.LAST_TRANSPORT_TYPE] = type.name }
    }

    suspend fun updateDefaultRole(isSender: Boolean) {
        context.dataStore.edit { it[PreferenceKeys.DEFAULT_ROLE_IS_SENDER] = isSender }
    }
}
