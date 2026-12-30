package com.twinbridge.yss.ui.adb

import android.hardware.usb.UsbManager
import android.content.Context
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.scale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.twinbridge.yss.data.model.AdbLogEntry
import com.twinbridge.yss.data.model.AdbPreset
import com.twinbridge.yss.data.model.LogType
import com.twinbridge.yss.data.repository.AdbRepository
import com.twinbridge.yss.ui.components.SmoothCard
import com.twinbridge.yss.ui.components.StatusIndicator
import com.twinbridge.yss.ui.theme.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

@Composable
fun AdbScreen(repository: AdbRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val logs by repository.logs.collectAsState()
    val presets by repository.presets.collectAsState()
    val executions by repository.executions.collectAsState()
    val isRunning by repository.isRunning.collectAsState()

    var showPresetEditor by remember { mutableStateOf(false) }
    var showLogs by remember { mutableStateOf(false) }
    var customCommand by remember { mutableStateOf("") }

    val isDeviceConnected by repository.isDeviceConnected.collectAsState()

    Scaffold(
        floatingActionButton = {
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Stop button (visible when running)
                AnimatedVisibility(
                    visible = isRunning,
                    enter = scaleIn() + fadeIn(),
                    exit = scaleOut() + fadeOut()
                ) {
                    FloatingActionButton(
                        onClick = { repository.stopExecution() },
                        containerColor = MaterialTheme.colorScheme.errorContainer
                    ) {
                        Icon(Icons.Default.Stop, contentDescription = "Stop", tint = MaterialTheme.colorScheme.error)
                    }
                }
                // Log toggle
                AnimatedVisibility(
                    visible = !isRunning,
                    enter = scaleIn(delay = 100) + fadeIn(animationSpec = tween(300)),
                    exit = scaleOut() + fadeOut()
                ) {
                    FloatingActionButton(
                        onClick = { showLogs = !showLogs },
                        containerColor = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        AnimatedContent(targetState = showLogs) { open ->
                            Icon(
                                if (open) Icons.Default.VisibilityOff else Icons.Default.Terminal,
                                contentDescription = "Logs"
                            )
                        }
                    }
                }
                // Add preset
                AnimatedVisibility(
                    visible = !isRunning,
                    enter = scaleIn(delay = 200) + fadeIn(animationSpec = tween(300)),
                    exit = scaleOut() + fadeOut()
                ) {
                    FloatingActionButton(
                        onClick = { showPresetEditor = true },
                        containerColor = MaterialTheme.colorScheme.primaryContainer
                    ) {
                        Icon(Icons.Default.Add, contentDescription = "Add Preset")
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            // Header — 淡入下移
            item {
                AnimatedVisibility(
                    visible = true,
                    enter = fadeInDown()
                ) {
                    Column {
                        Text(
                            text = "ADB 调试",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.height(8.dp))
                        StatusIndicator(
                            isConnected = isDeviceConnected,
                            label = if (isDeviceConnected) "目标设备已连接" else "未检测到目标设备 — 请通过 OTG 线连接"
                        )
                    }
                }
            }

            // USB Connection control
            item {
                SmoothCard(elevated = true) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text("USB 设备", style = MaterialTheme.typography.titleMedium)
                            Text(
                                if (isDeviceConnected) "已连接 — 可执行命令" else "未连接",
                                style = MaterialTheme.typography.bodySmall,
                                color = if (isDeviceConnected) SuccessGreen else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        if (isDeviceConnected) {
                            OutlinedButton(onClick = { repository.disconnectUsb() }) {
                                Text("断开")
                            }
                        } else {
                            Button(onClick = { repository.connectUsbDevice() }) {
                                Icon(Icons.Default.Usb, null, Modifier.size(18.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("连接")
                            }
                        }
                    }
                }
            }

            // Custom command input
            item {
                AnimatedVisibility(visible = true, enter = fadeInUp(delay = 80)) {
                    SmoothCard {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = customCommand,
                                onValueChange = { customCommand = it },
                                label = { Text("输入 fastboot / adb 命令") },
                                placeholder = { Text("例如: fastboot getvar all") },
                                modifier = Modifier.weight(1f),
                                singleLine = true,
                                enabled = !isRunning
                            )
                            Spacer(Modifier.width(8.dp))
                            FilledIconButton(
                                onClick = {
                                    if (customCommand.isNotBlank()) {
                                        scope.launch {
                                            repository.executeCommand(customCommand.trim())
                                            customCommand = ""
                                        }
                                    }
                                },
                                enabled = customCommand.isNotBlank() && !isRunning
                            ) {
                                Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "发送")
                            }
                        }
                    }
                }
            }

            // Running indicator — 平滑展开
            item {
                AnimatedVisibility(
                    visible = isRunning,
                    enter = expandVertically(spring(dampingRatio = 0.6f)) + fadeIn(),
                    exit = shrinkVertically(spring(dampingRatio = 0.8f)) + fadeOut()
                ) {
                    SmoothCard(elevated = true) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(24.dp),
                                strokeWidth = 2.dp
                            )
                            Spacer(Modifier.width(12.dp))
                            Text("预设执行中...", style = MaterialTheme.typography.titleMedium)
                        }
                    }
                }
            }

            // Section title
            item {
                AnimatedVisibility(visible = true, enter = fadeIn(animationSpec = tween(delayMillis = 100))) {
                    Text(
                        "预设列表",
                        style = MaterialTheme.typography.titleLarge,
                        modifier = Modifier.padding(top = 8.dp, bottom = 4.dp)
                    )
                }
            }

            // Preset cards — 交错滑入
            itemsIndexed(
                items = presets,
                key = { _, p -> p.id }
            ) { index, preset ->
                val exec = executions[preset.id]
                val thisRunning = isRunning && exec?.isRunning == true
                AnimatedVisibility(
                    visible = true,
                    enter = fadeInUp(delay = staggerDelay(index, baseDelay = 60))
                ) {
                    PresetCard(
                        preset = preset,
                        execution = exec,
                        isRunning = isRunning,
                        onToggle = { repository.togglePreset(preset.id) },
                        onRun = {
                            if (thisRunning) {
                                repository.stopExecution()
                            } else {
                                repository.runPreset(preset)
                            }
                        },
                        onDelete = { repository.removePreset(preset.id) },
                        onEdit = { showPresetEditor = true }
                    )
                }
            }

            // Logs section — 展开/折叠
            item {
                AnimatedVisibility(
                    visible = showLogs,
                    enter = expandVertically(spring(0.5f, 400f)) + fadeIn(tween(250)),
                    exit = shrinkVertically(spring(0.7f, 300f)) + fadeOut(tween(200))
                ) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text("日志", style = MaterialTheme.typography.titleLarge)
                            IconButton(onClick = { repository.clearLogs() }) {
                                Icon(Icons.Default.Delete, contentDescription = "Clear logs")
                            }
                        }
                    }
                }
            }

            if (showLogs) {
                itemsIndexed(
                    items = logs.takeLast(100).reversed(),
                    key = { _, l -> l.timestamp.toString() + l.message.hashCode() }
                ) { index, log ->
                    val alpha by animateFloatAsState(
                        targetValue = 1f,
                        animationSpec = tween(200, delayMillis = index * 15)
                    )
                    Box(modifier = Modifier.alpha(alpha)) {
                        LogItem(log)
                    }
                }
            }

            item { Spacer(Modifier.height(80.dp)) }
        }
    }

    // Preset editor dialog
    if (showPresetEditor) {
        PresetEditorDialog(
            onDismiss = { showPresetEditor = false },
            onSave = { name, commands, intervalMs ->
                repository.addPreset(
                    AdbPreset(name = name, commands = commands, intervalMs = intervalMs)
                )
                showPresetEditor = false
            }
        )
    }
}

@Composable
fun PresetCard(
    preset: AdbPreset,
    execution: com.twinbridge.yss.data.model.PresetExecution?,
    isRunning: Boolean,
    onToggle: () -> Unit,
    onRun: () -> Unit,
    onDelete: () -> Unit,
    onEdit: () -> Unit
) {
    SmoothCard(elevated = true) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (preset.isDefault) {
                        Icon(
                            Icons.Default.Star,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(Modifier.width(4.dp))
                    }
                    Text(
                        text = preset.name,
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                Spacer(Modifier.height(4.dp))
                preset.commands.forEach { cmd ->
                    Text(
                        text = cmd.take(50),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1
                    )
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (preset.intervalMs > 0) {
                        Text(
                            text = "命令间隔: ${preset.intervalMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.tertiary
                        )
                    }
                }
                // 执行进度条
                AnimatedVisibility(
                    visible = execution?.isRunning == true,
                    enter = expandHorizontally(spring()) + fadeIn(),
                    exit = shrinkHorizontally(spring()) + fadeOut()
                ) {
                    LinearProgressIndicator(
                        modifier = Modifier
                            .fillMaxWidth(0.5f)
                            .padding(top = 4.dp),
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Switch(
                    checked = preset.isEnabled,
                    onCheckedChange = { onToggle() }
                )
                if (isRunning && execution?.isRunning == true) {
                    IconButton(onClick = onRun) {
                        Icon(
                            Icons.Default.Stop,
                            contentDescription = "Stop",
                            tint = MaterialTheme.colorScheme.error
                        )
                    }
                } else {
                    IconButton(
                        onClick = onRun,
                        enabled = !isRunning && preset.isEnabled
                    ) {
                        Icon(Icons.Default.PlayArrow, contentDescription = "Run")
                    }
                }
                if (!preset.isDefault) {
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Default.Close, contentDescription = "Delete")
                    }
                }
            }
        }
    }
}

@Composable
fun LogItem(log: AdbLogEntry) {
    val color = when (log.type) {
        LogType.ERROR -> ErrorLight
        LogType.COMMAND -> MaterialTheme.colorScheme.primary
        else -> MaterialTheme.colorScheme.onSurface
    }
    Surface(
        color = if (log.type == LogType.ERROR)
            ErrorDark.copy(alpha = 0.1f)
        else MaterialTheme.colorScheme.surface,
        shape = MaterialTheme.shapes.small
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(
                text = "[${log.type.name}] ${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.getDefault()).format(java.util.Date(log.timestamp))}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = log.message,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = color,
                fontSize = 11.sp,
                maxLines = 10
            )
        }
    }
}
