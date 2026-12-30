package com.twinbridge.yss.ui.transfer

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.InsertDriveFile
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.twinbridge.yss.data.model.TransferItem
import com.twinbridge.yss.data.repository.TransferRepository
import com.twinbridge.yss.ui.components.SmoothCard
import com.twinbridge.yss.ui.components.StatusIndicator
import com.twinbridge.yss.ui.theme.*

@Composable
fun TransferScreen(repository: TransferRepository) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val connection by repository.connectionState.collectAsState()
    val history by repository.transferHistory.collectAsState()
    val discovered by repository.discoveredDevices.collectAsState()

    var isSender by remember { mutableStateOf(true) }
    var textToSend by remember { mutableStateOf("") }
    var showTextInput by remember { mutableStateOf(false) }
    var isServerRunning by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri -> uri?.let { repository.sendFile(context, it) } }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.all { it }) {
            if (isSender) {
                repository.startDiscovery()
            }
        } else {
            Toast.makeText(context, "需要权限才能使用此功能", Toast.LENGTH_SHORT).show()
        }
    }

    // 接收方: 切换服务器状态
    fun toggleServer() {
        if (isServerRunning) {
            repository.disconnect()
            isServerRunning = false
            Toast.makeText(context, "已停止接收", Toast.LENGTH_SHORT).show()
        } else {
            repository.startWifiServer()
            isServerRunning = true
            Toast.makeText(context, "正在等待发送方连接...", Toast.LENGTH_SHORT).show()
        }
    }

    Scaffold(
        floatingActionButton = {
            if (isSender && connection.isConnected) {
                AnimatedVisibility(visible = true, enter = scaleIn()) {
                    Column(horizontalAlignment = Alignment.End) {
                        ExtendedFloatingActionButton(
                            onClick = { showTextInput = !showTextInput },
                            icon = { Icon(Icons.Default.TextFields, null) },
                            text = { Text("文本") },
                            containerColor = MaterialTheme.colorScheme.secondaryContainer
                        )
                        Spacer(Modifier.height(8.dp))
                        ExtendedFloatingActionButton(
                            onClick = { filePicker.launch(arrayOf("*/*")) },
                            icon = { Icon(Icons.Default.FolderOpen, null) },
                            text = { Text("文件") },
                            containerColor = MaterialTheme.colorScheme.primaryContainer
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(innerPadding).padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(vertical = 16.dp)
        ) {
            // Header
            item {
                AnimatedVisibility(visible = true, enter = fadeInDown()) {
                    Column {
                        Text(if (isSender) "发送文件" else "接收文件",
                            style = MaterialTheme.typography.headlineMedium,
                            color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.height(8.dp))
                        StatusIndicator(
                            isConnected = connection.isConnected,
                            label = if (connection.isConnected) "已连接: ${connection.deviceName}" else "未连接"
                        )
                    }
                }
            }

            // ── 角色切换卡片 ──
            item {
                AnimatedVisibility(visible = true, enter = fadeInUp(delay = 40)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        RoleCard(
                            icon = Icons.AutoMirrored.Filled.Send,
                            title = "发送",
                            subtitle = "搜索设备并发文件",
                            selected = isSender,
                            onClick = {
                                if (!isSender) { repository.disconnect(); isServerRunning = false }
                                isSender = true
                            },
                            modifier = Modifier.weight(1f)
                        )
                        RoleCard(
                            icon = Icons.Default.Download,
                            title = "接收",
                            subtitle = "等待发送方连接",
                            selected = !isSender,
                            onClick = {
                                if (isSender) repository.disconnect()
                                isSender = false
                            },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }


            // Main action card
            item {
                AnimatedVisibility(visible = true, enter = fadeInUp(delay = 100)) {
                    SmoothCard(elevated = true) {
                        Column {
                            Text(
                                when {
                                    isSender && connection.isDiscovering -> "正在搜索设备..."
                                    isSender -> "搜索附近的接收方"
                                    isServerRunning -> "等待发送方连接..."
                                    else -> "准备接收"
                                },
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(Modifier.height(12.dp))
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                if (isSender) {
                                    Button(
                                        onClick = {
                                            if (connection.isDiscovering) repository.stopDiscovery()
                                            else permLauncher.launch(arrayOf(
                                                Manifest.permission.ACCESS_FINE_LOCATION,
                                                Manifest.permission.ACCESS_WIFI_STATE))
                                        },
                                        modifier = Modifier.weight(1f)
                                    ) {
                                        Icon(if (connection.isDiscovering) Icons.Default.Stop else Icons.Default.Search, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(4.dp))
                                        Text(if (connection.isDiscovering) "停止搜索" else "搜索设备")
                                    }
                                } else {
                                    AnimatedContent(targetState = isServerRunning) { running ->
                                        if (running) {
                                            Button(
                                                onClick = { toggleServer() },
                                                modifier = Modifier.weight(1f),
                                                colors = ButtonDefaults.buttonColors(
                                                    containerColor = MaterialTheme.colorScheme.tertiaryContainer,
                                                    contentColor = MaterialTheme.colorScheme.onTertiaryContainer
                                                )
                                            ) {
                                                Icon(Icons.Default.Stop, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("停止接收")
                                            }
                                        } else {
                                            Button(
                                                onClick = {
                                                    permLauncher.launch(arrayOf(
                                                        Manifest.permission.ACCESS_FINE_LOCATION,
                                                        Manifest.permission.ACCESS_WIFI_STATE))
                                                    toggleServer()
                                                },
                                                modifier = Modifier.weight(1f)
                                            ) {
                                                Icon(Icons.Default.Wifi, null, Modifier.size(18.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text("开始接收")
                                            }
                                        }
                                    }
                                }
                                AnimatedVisibility(visible = connection.isConnected) {
                                    OutlinedButton(onClick = {
                                        repository.disconnect()
                                        isServerRunning = false
                                    }) { Text("断开") }
                                }
                            }
                            // 状态提示
                            AnimatedVisibility(visible = connection.isDiscovering || isServerRunning) {
                                Column {
                                    Spacer(Modifier.height(8.dp))
                                    if (connection.isDiscovering) {
                                        LinearProgressIndicator(Modifier.fillMaxWidth())
                                        Text("正在搜索局域网内的 TwinBridge 设备...",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.padding(top = 4.dp))
                                    }
                                    if (isServerRunning && !connection.isConnected) {
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            CircularProgressIndicator(Modifier.size(14.dp), strokeWidth = 2.dp)
                                            Spacer(Modifier.width(8.dp))
                                            Text("接收中 — 等待发送方连接...",
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Discovered devices
            if (discovered.isNotEmpty()) {
                item {
                    Text("发现的设备 (${discovered.size})", style = MaterialTheme.typography.titleMedium)
                }
                itemsIndexed(discovered, key = { _, d -> d.address }) { index, device ->
                    AnimatedVisibility(visible = true, enter = fadeInUp(delay = staggerDelay(index, 50))) {
                        SmoothCard(onClick = {
                            repository.connectToWifiServer(device.address, device.port)
                        }) {
                            Row(Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text(device.name, style = MaterialTheme.typography.bodyLarge)
                                    Text("${device.address}:${device.port}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Icon(Icons.Default.Wifi, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Icon(Icons.Default.ChevronRight, null,
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }
            }

            // Text input
            if (showTextInput && isSender && connection.isConnected) {
                item {
                    SmoothCard {
                        OutlinedTextField(value = textToSend, onValueChange = { textToSend = it },
                            label = { Text("输入文本") }, modifier = Modifier.fillMaxWidth(), maxLines = 3)
                        Spacer(Modifier.height(8.dp))
                        Button(onClick = {
                            if (textToSend.isNotBlank()) {
                                repository.sendText(textToSend.trim())
                                textToSend = ""; showTextInput = false
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Icon(Icons.AutoMirrored.Filled.Send, null, Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp)); Text("发送")
                        }
                    }
                }
            }

            // History
            if (history.isNotEmpty()) {
                item {
                    Text("传输记录", style = MaterialTheme.typography.titleMedium)
                    Text("Flick: 横向甩动任意一条记录，就把它甩给对方（收到的文件回发、文本重发）",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                itemsIndexed(history, key = { _, it -> it.id }) { index, item ->
                    val isText = item.type == com.twinbridge.yss.data.model.TransferType.TEXT
                    val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                    val textContent = item.name.removePrefix("文本: ").removePrefix("文本: ")

                    // Flick (feature ported from TwinDesk 3.6.x): throw this record across to the peer.
                    var flickX by remember(item.id) { mutableFloatStateOf(0f) }
                    val doFlick: () -> Unit = {
                        if (!connection.isConnected) {
                            Toast.makeText(context, "未连接，无法 Flick 发送", Toast.LENGTH_SHORT).show()
                        } else if (isText) {
                            repository.sendText(textContent)
                            Toast.makeText(context, "Flick: 已甩给对方: $textContent", Toast.LENGTH_SHORT).show()
                        } else if (!item.isSender) {
                            val f = java.io.File("/sdcard/TwinBridge/receive/", item.name)
                            if (f.exists()) {
                                repository.sendFile(context, android.net.Uri.fromFile(f))
                                Toast.makeText(context, "Flick: 已甩给对方: ${item.name}", Toast.LENGTH_SHORT).show()
                            } else {
                                Toast.makeText(context, "文件不在接收目录: ${item.name}", Toast.LENGTH_SHORT).show()
                            }
                        } else {
                            Toast.makeText(context, "这条已经发过了，不用再甩", Toast.LENGTH_SHORT).show()
                        }
                    }
                    Box(
                        Modifier
                            .graphicsLayer { translationX = flickX }
                            .pointerInput(item.id) {
                                val threshold = 110.dp.toPx()
                                detectHorizontalDragGestures(
                                    onDragEnd = {
                                        if (kotlin.math.abs(flickX) > threshold) doFlick()
                                        flickX = 0f
                                    },
                                    onDragCancel = { flickX = 0f }
                                ) { change, dragAmount ->
                                    change.consume()
                                    flickX = (flickX + dragAmount).coerceIn(-360f, 360f)
                                }
                            }
                    ) {
                    AnimatedVisibility(visible = true, enter = fadeInUp(delay = staggerDelay(index, 40))) {
                        SmoothCard(onClick = if (isText) {
                            {
                                clipboard.setPrimaryClip(ClipData.newPlainText("received", textContent))
                                Toast.makeText(context, "已复制: $textContent", Toast.LENGTH_SHORT).show()
                            }
                        } else null) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Icon(if (isText) Icons.Default.TextFields else Icons.AutoMirrored.Filled.InsertDriveFile,
                                            null, Modifier.size(16.dp),
                                            tint = if (item.isSender) MaterialTheme.colorScheme.primary
                                            else MaterialTheme.colorScheme.tertiary)
                                        Spacer(Modifier.width(6.dp))
                                        Text(item.name, style = MaterialTheme.typography.bodyMedium)
                                    }
                                    Text(if (item.isSender) "已发送" else "已接收",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    if (isText) {
                                        Text(textContent, style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    if (isText) {
                                        IconButton(onClick = {
                                            clipboard.setPrimaryClip(ClipData.newPlainText("received", textContent))
                                            Toast.makeText(context, "已复制: $textContent", Toast.LENGTH_SHORT).show()
                                        }) {
                                            Icon(Icons.Default.ContentCopy, "复制", Modifier.size(18.dp),
                                                tint = MaterialTheme.colorScheme.primary)
                                        }
                                    }
                                    when {
                                        item.progress in 0.01f..0.99f -> LinearProgressIndicator(
                                            progress = { item.progress }, modifier = Modifier.width(60.dp))
                                        item.progress >= 1f -> Icon(Icons.Default.CheckCircle, null, tint = SuccessGreen)
                                    }
                                }
                            }
                        }
                    }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

// ── 角色切换卡片组件 ──
@Composable
fun RoleCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val animScale by animateFloatAsState(if (selected) 1.03f else 0.97f, SpringSnappy)
    val borderColor by animateColorAsState(
        if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.4f),
        tween(300)
    )
    val bgAlpha by animateFloatAsState(if (selected) 0.15f else 0f, tween(300))

    Card(
        modifier = modifier
            .scale(animScale)
            .clip(RoundedCornerShape(16.dp))
            .clickable(onClick = onClick),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(
            containerColor = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.3f)
            else MaterialTheme.colorScheme.surfaceContainerHigh
        ),
        border = androidx.compose.foundation.BorderStroke(
            if (selected) 2.dp else 1.dp, borderColor
        )
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                icon, title,
                modifier = Modifier.size(32.dp),
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(8.dp))
            Text(title, style = MaterialTheme.typography.titleSmall,
                color = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface)
            Text(subtitle, style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center)
        }
    }
}
