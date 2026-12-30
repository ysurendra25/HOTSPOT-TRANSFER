package com.twinbridge.yss.data.repository

import android.content.Context
import com.twinbridge.yss.data.model.AppSettings
import com.twinbridge.yss.data.model.ThemeMode
import com.twinbridge.yss.data.model.TransportType
import com.twinbridge.yss.data.preferences.PreferencesStore
import kotlinx.coroutines.flow.Flow

class SettingsRepository(context: Context) {
    private val store = PreferencesStore(context)

    val settings: Flow<AppSettings> = store.settings

    suspend fun setThemeMode(mode: ThemeMode) = store.updateThemeMode(mode)
    suspend fun setSeedColor(key: String) = store.updateSeedColor(key)
    suspend fun setCustomHexColor(hex: String) = store.updateCustomHexColor(hex)
    suspend fun setDirectories(send: String, receive: String) = store.updateDirectories(send, receive)
    suspend fun setTransportType(type: TransportType) = store.updateTransportType(type)
    suspend fun setDefaultRole(isSender: Boolean) = store.updateDefaultRole(isSender)
}
