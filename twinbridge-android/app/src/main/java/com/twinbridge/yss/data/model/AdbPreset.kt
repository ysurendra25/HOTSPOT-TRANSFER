package com.twinbridge.yss.data.model

import java.util.UUID

data class AdbPreset(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val commands: List<String>,
    val intervalMs: Long = 0,
    val isEnabled: Boolean = true,
    val isDefault: Boolean = false
) {
    companion object {
        fun defaultPresets(): List<AdbPreset> = listOf(
            AdbPreset(
                name = "设置GPU + SELinux → 继续启动",
                commands = listOf(
                    "fastboot oem set-gpu-preemption 0 androidboot.selinux=permissive",
                    "fastboot continue"
                ),
                intervalMs = 1000,
                isDefault = true
            ),
        )
    }
}

data class AdbLogEntry(
    val timestamp: Long = System.currentTimeMillis(),
    val type: LogType,
    val message: String
)

enum class LogType { INFO, ERROR, COMMAND, OUTPUT }

data class PresetExecution(
    val preset: AdbPreset,
    val isRunning: Boolean = false,
    val lastExecutedAt: Long = 0,
    val nextScheduledAt: Long = 0
)
