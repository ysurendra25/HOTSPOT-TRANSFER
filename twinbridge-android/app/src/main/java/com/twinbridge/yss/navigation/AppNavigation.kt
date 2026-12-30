package com.twinbridge.yss.navigation

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.SwapHoriz
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.TransformOrigin
import com.twinbridge.yss.data.repository.AdbRepository
import com.twinbridge.yss.data.repository.SettingsRepository
import com.twinbridge.yss.data.repository.TransferRepository
import com.twinbridge.yss.ui.adb.AdbScreen
import com.twinbridge.yss.ui.components.AnimatedBottomBar
import com.twinbridge.yss.ui.components.NavItem
import com.twinbridge.yss.ui.settings.SettingsScreen
import com.twinbridge.yss.ui.theme.SpringBouncy
import com.twinbridge.yss.ui.theme.SpringSmooth
import com.twinbridge.yss.ui.transfer.TransferScreen

@Composable
fun AppNavigation(
    adbRepository: AdbRepository,
    transferRepository: TransferRepository,
    settingsRepository: SettingsRepository
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    val screens = listOf("adb", "transfer", "settings")

    val navItems = listOf(
        NavItem("ADB调试", Icons.Default.Build, "adb"),
        NavItem("文件传输", Icons.Default.SwapHoriz, "transfer"),
        NavItem("设置", Icons.Default.Settings, "settings"),
    )

    Scaffold(
        bottomBar = {
            AnimatedBottomBar(
                items = navItems,
                selectedIndex = selectedTab,
                onItemSelected = { selectedTab = it }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedContent(
                targetState = selectedTab,
                transitionSpec = {
                    val dir = if (targetState > initialState) 1 else -1

                    // 主页面：缩放 + 淡入淡出 + 水平位移
                    val enter = fadeIn(animationSpec = tween(280, easing = EaseOutCubic)) +
                        slideInHorizontally(
                            animationSpec = tween(400, easing = EaseOutCubic),
                            initialOffsetX = { fullWidth -> dir * fullWidth / 5 }
                        ) +
                        scaleIn(
                            animationSpec = tween(350, easing = EaseOutCubic),
                            initialScale = 0.94f,
                            transformOrigin = TransformOrigin(0.5f, 0.3f)
                        )

                    val exit = fadeOut(animationSpec = tween(180, easing = EaseInCubic)) +
                        slideOutHorizontally(
                            animationSpec = tween(250, easing = EaseInCubic),
                            targetOffsetX = { fullWidth -> -dir * fullWidth / 6 }
                        ) +
                        scaleOut(
                            animationSpec = tween(200, easing = EaseInCubic),
                            targetScale = 0.96f
                        )

                    enter togetherWith exit
                },
                label = "tab_content"
            ) { index ->
                when (index) {
                    0 -> AdbScreen(repository = adbRepository)
                    1 -> TransferScreen(repository = transferRepository)
                    2 -> SettingsScreen(repository = settingsRepository)
                }
            }
        }
    }
}
