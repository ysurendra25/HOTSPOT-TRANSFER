package com.twinbridge.yss.ui.adb

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.twinbridge.yss.data.model.AdbLogEntry
import com.twinbridge.yss.data.model.AdbPreset
import com.twinbridge.yss.data.repository.AdbRepository
import kotlinx.coroutines.launch

class AdbViewModel(private val repository: AdbRepository) : ViewModel() {

    fun addPreset(name: String, commands: List<String>, intervalMs: Long) {
        repository.addPreset(AdbPreset(name = name, commands = commands, intervalMs = intervalMs))
    }

    fun togglePreset(id: String) = repository.togglePreset(id)

    fun runPreset(preset: AdbPreset) {
        viewModelScope.launch { repository.runPreset(preset) }
    }

    fun stopExecution() = repository.stopExecution()

    fun removePreset(id: String) = repository.removePreset(id)

    fun clearLogs() = repository.clearLogs()
}
