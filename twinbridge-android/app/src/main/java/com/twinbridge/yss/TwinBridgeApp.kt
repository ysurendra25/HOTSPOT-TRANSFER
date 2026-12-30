package com.twinbridge.yss

import android.content.Context
import androidx.compose.runtime.*
import com.twinbridge.yss.data.model.ThemeMode
import com.twinbridge.yss.data.repository.AdbRepository
import com.twinbridge.yss.data.repository.SettingsRepository
import com.twinbridge.yss.data.repository.TransferRepository
import com.twinbridge.yss.navigation.AppNavigation
import com.twinbridge.yss.ui.theme.ThemeConfig
import com.twinbridge.yss.ui.theme.TwinBridgeTheme

@Composable
fun TwinBridgeApp(context: Context) {
    val settingsRepository = remember { SettingsRepository(context) }
    val adbRepository = remember { AdbRepository().also { it.init(context) } }
    val transferRepository = remember { TransferRepository().also { it.init(context) } }

    val settings by settingsRepository.settings.collectAsState(
        initial = com.twinbridge.yss.data.model.AppSettings()
    )

    val themeConfig = remember(settings) {
        ThemeConfig(
            mode = when (settings.themeMode) {
                ThemeMode.SYSTEM -> com.twinbridge.yss.ui.theme.ThemeMode.SYSTEM
                ThemeMode.LIGHT -> com.twinbridge.yss.ui.theme.ThemeMode.LIGHT
                ThemeMode.DARK -> com.twinbridge.yss.ui.theme.ThemeMode.DARK
            },
            seedColorKey = settings.seedColorKey
        )
    }

    TwinBridgeTheme(config = themeConfig) {
        AppNavigation(
            adbRepository = adbRepository,
            transferRepository = transferRepository,
            settingsRepository = settingsRepository
        )
    }
}
