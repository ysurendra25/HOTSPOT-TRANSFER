package com.twinbridge.yss.data.model

data class AppSettings(
    val themeMode: ThemeMode = ThemeMode.SYSTEM,
    val seedColorKey: String = "blue",
    val customHexColor: String = "",
    val sendDirectory: String = "/sdcard/TwinBridge/send/",
    val receiveDirectory: String = "/sdcard/TwinBridge/receive/",
    val githubUrl: String = "https://github.com/your-repo/twinbridge",  // placeholder
    val lastUsedTransportType: TransportType = TransportType.WIFI,
    val defaultRoleIsSender: Boolean = true
)

enum class ThemeMode { SYSTEM, LIGHT, DARK }
