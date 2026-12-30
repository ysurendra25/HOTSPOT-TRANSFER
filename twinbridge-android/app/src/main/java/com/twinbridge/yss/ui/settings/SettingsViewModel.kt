package com.twinbridge.yss.ui.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.twinbridge.yss.data.model.ThemeMode
import com.twinbridge.yss.data.repository.SettingsRepository
import kotlinx.coroutines.launch

class SettingsViewModel(val repository: SettingsRepository) : ViewModel() {

    fun setThemeMode(mode: ThemeMode) {
        viewModelScope.launch { repository.setThemeMode(mode) }
    }

    fun setSeedColor(key: String) {
        viewModelScope.launch { repository.setSeedColor(key) }
    }

    fun setDirectories(send: String, receive: String) {
        viewModelScope.launch { repository.setDirectories(send, receive) }
    }
}
