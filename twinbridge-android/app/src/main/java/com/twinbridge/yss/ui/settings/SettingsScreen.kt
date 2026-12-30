package com.twinbridge.yss.ui.settings

import android.content.Intent
import android.net.Uri
import android.provider.DocumentsContract
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.twinbridge.yss.data.model.ThemeMode
import com.twinbridge.yss.data.repository.SettingsRepository
import com.twinbridge.yss.ui.components.SmoothCard
import com.twinbridge.yss.ui.theme.*
import kotlinx.coroutines.launch

@Composable
fun SettingsScreen(repository: SettingsRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val settings by repository.settings.collectAsState(
        initial = com.twinbridge.yss.data.model.AppSettings()
    )

    var expandedTheme by remember { mutableStateOf(true) }
    var expandedDirs by remember { mutableStateOf(false) }
    var expandedAbout by remember { mutableStateOf(false) }

    // Directory pickers
    val pickSendDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { u ->
            val path = uriToPath(u)
            if (path != null) scope.launch { repository.setDirectories(path, settings.receiveDirectory) }
        }
    }
    val pickReceiveDir = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        uri?.let { u ->
            val path = uriToPath(u)
            if (path != null) scope.launch { repository.setDirectories(settings.sendDirectory, path) }
        }
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(vertical = 16.dp)
    ) {
        item {
            AnimatedVisibility(visible = true, enter = fadeInDown()) {
                Text(
                    "设置",
                    style = MaterialTheme.typography.headlineMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }

        // Theme Section
        item {
            AnimatedVisibility(visible = true, enter = fadeInUp(delay = 60)) {
                SmoothCard {
                    SettingsSection(
                        title = "主题设置",
                        icon = Icons.Default.Palette,
                        expanded = expandedTheme,
                        onToggle = { expandedTheme = !expandedTheme }
                    ) {
                        Text("主题模式", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            ThemeMode.entries.forEach { mode ->
                                val selected = settings.themeMode == mode
                                val chipScale by animateFloatAsState(
                                    targetValue = if (selected) 1.05f else 1f,
                                    animationSpec = SpringSnappy
                                )
                                FilterChip(
                                    selected = selected,
                                    onClick = { scope.launch { repository.setThemeMode(mode) } },
                                    label = {
                                        Text(
                                            when (mode) {
                                                ThemeMode.SYSTEM -> "跟随系统"
                                                ThemeMode.LIGHT -> "浅色"
                                                ThemeMode.DARK -> "深色"
                                            },
                                            modifier = Modifier.scale(chipScale)
                                        )
                                    },
                                    leadingIcon = {
                                        Icon(
                                            when (mode) {
                                                ThemeMode.SYSTEM -> Icons.Default.PhoneAndroid
                                                ThemeMode.LIGHT -> Icons.Default.LightMode
                                                ThemeMode.DARK -> Icons.Default.DarkMode
                                            },
                                            null, Modifier.size(16.dp)
                                        )
                                    }
                                )
                            }
                        }

                        Spacer(Modifier.height(16.dp))
                        Text("主题颜色", style = MaterialTheme.typography.labelLarge)
                        Spacer(Modifier.height(8.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            ThemeColors.keys.take(6).forEach { key ->
                                val (light, _) = ThemeColors[key]!!
                                val selected = settings.seedColorKey == key
                                val dotScale by animateFloatAsState(
                                    targetValue = if (selected) 1f else 0.8f,
                                    animationSpec = SpringBouncy
                                )
                                Box(
                                    modifier = Modifier
                                        .scale(dotScale)
                                        .size(36.dp)
                                        .clip(CircleShape)
                                        .background(light)
                                        .clickable {
                                            scope.launch { repository.setSeedColor(key) }
                                        }
                                        .then(
                                            if (selected) Modifier
                                                .padding(3.dp)
                                                .clip(CircleShape)
                                                .border(3.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                            else Modifier
                                        )
                                )
                            }
                            // Custom hex button
                            IconButton(
                                onClick = { },
                                modifier = Modifier
                                    .size(36.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.surfaceContainerHighest)
                            ) {
                                Icon(Icons.Default.Add, null, modifier = Modifier.size(18.dp))
                            }
                        }
                    }
                }
            }
        }

        // Directory settings
        item {
            AnimatedVisibility(visible = true, enter = fadeInUp(delay = 120)) {
                SmoothCard {
                    SettingsSection(
                        title = "目录设置",
                        icon = Icons.Default.Folder,
                        expanded = expandedDirs,
                        onToggle = { expandedDirs = !expandedDirs }
                    ) {
                        // 发送目录
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { pickSendDir.launch(null) }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Upload, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("发送默认目录", style = MaterialTheme.typography.bodyMedium)
                                Text(settings.sendDirectory, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        HorizontalDivider()
                        // 接收目录
                        Row(
                            modifier = Modifier.fillMaxWidth()
                                .clickable { pickReceiveDir.launch(null) }
                                .padding(vertical = 12.dp, horizontal = 4.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Download, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Column(Modifier.weight(1f)) {
                                Text("接收默认目录", style = MaterialTheme.typography.bodyMedium)
                                Text(settings.receiveDirectory, style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Icon(Icons.Default.ChevronRight, null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
        }

        // About section
        item {
            AnimatedVisibility(visible = true, enter = fadeInUp(delay = 180)) {
                SmoothCard {
                    SettingsSection(
                        title = "关于",
                        icon = Icons.Default.Info,
                        expanded = expandedAbout,
                        onToggle = { expandedAbout = !expandedAbout }
                    ) {
                        Text("TwinBridge — 双机互联工具", style = MaterialTheme.typography.bodyMedium)
                        Text("版本 1.0", style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)

                        Spacer(Modifier.height(12.dp))
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    try {
                                        context.startActivity(
                                            Intent(Intent.ACTION_VIEW, Uri.parse(settings.githubUrl))
                                        )
                                    } catch (_: Exception) {
                                        Toast.makeText(context, "无法打开链接", Toast.LENGTH_SHORT).show()
                                    }
                                }
                                .padding(vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(Icons.Default.Code, null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(12.dp))
                            Text("GitHub 项目地址", style = MaterialTheme.typography.bodyMedium)
                            Spacer(Modifier.weight(1f))
                            Icon(
                                Icons.AutoMirrored.Filled.OpenInNew, null,
                                modifier = Modifier.size(16.dp),
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }

        item { Spacer(Modifier.height(32.dp)) }
    }
}

/** 将 content:// URI 转换为文件路径 */
private fun uriToPath(uri: Uri): String? {
    val docId = try { DocumentsContract.getTreeDocumentId(uri) } catch (_: Exception) { null } ?: return null
    val parts = docId.split(":")
    return if (parts.size == 2 && parts[0] == "primary") "/sdcard/${parts[1]}/"
    else "/sdcard/"
}

@Composable
fun SettingsSection(
    title: String,
    icon: ImageVector,
    expanded: Boolean,
    onToggle: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable(onClick = onToggle)
                .padding(vertical = 4.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(icon, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Text(title, style = MaterialTheme.typography.titleMedium)
            }
            val arrowRotation by animateFloatAsState(
                targetValue = if (expanded) 180f else 0f,
                animationSpec = tween(300, easing = EaseOutCubic)
            )
            Icon(
                Icons.Default.ExpandMore, null,
                modifier = Modifier.graphicsLayer { rotationZ = arrowRotation },
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        AnimatedVisibility(
            visible = expanded,
            enter = expandVertically(spring(dampingRatio = 0.55f, stiffness = 350f)) + fadeIn(tween(200)),
            exit = shrinkVertically(spring(dampingRatio = 0.7f, stiffness = 250f)) + fadeOut(tween(150))
        ) {
            Column(modifier = Modifier.padding(top = 8.dp)) {
                content()
            }
        }
    }
}
