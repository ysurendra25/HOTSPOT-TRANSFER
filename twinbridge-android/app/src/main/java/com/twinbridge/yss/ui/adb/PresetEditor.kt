package com.twinbridge.yss.ui.adb

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog

@Composable
fun PresetEditorDialog(
    onDismiss: () -> Unit,
    onSave: (name: String, commands: List<String>, intervalMs: Long) -> Unit,
    initialName: String = "",
    initialCommands: List<String> = listOf(""),
    initialInterval: Long = 0
) {
    var name by remember { mutableStateOf(initialName) }
    var commands by remember { mutableStateOf(initialCommands) }
    var interval by remember { mutableStateOf(initialInterval.toString()) }
    var nameError by remember { mutableStateOf(false) }

    Dialog(onDismissRequest = onDismiss) {
        Card(
            modifier = Modifier.fillMaxWidth(),
            shape = MaterialTheme.shapes.extraLarge
        ) {
            Column(modifier = Modifier.padding(24.dp)) {
                Text("预设编辑", style = MaterialTheme.typography.headlineSmall)
                Spacer(Modifier.height(16.dp))

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it; nameError = it.isBlank() },
                    label = { Text("预设名称") },
                    isError = nameError,
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )
                Spacer(Modifier.height(12.dp))

                Text("命令列表", style = MaterialTheme.typography.labelLarge)
                Spacer(Modifier.height(4.dp))

                commands.forEachIndexed { index, cmd ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OutlinedTextField(
                            value = cmd,
                            onValueChange = { new ->
                                commands = commands.toMutableList().apply { set(index, new) }
                            },
                            label = { Text("命令 ${index + 1}") },
                            modifier = Modifier.weight(1f),
                            singleLine = true
                        )
                        if (commands.size > 1) {
                            IconButton(onClick = {
                                commands = commands.toMutableList().apply { removeAt(index) }
                            }) {
                                Icon(Icons.Default.Close, contentDescription = "Remove")
                            }
                        }
                    }
                    Spacer(Modifier.height(4.dp))
                }

                TextButton(onClick = { commands = commands + "" }) {
                    Icon(Icons.Default.Add, contentDescription = null)
                    Text("添加命令")
                }

                Spacer(Modifier.height(12.dp))
                OutlinedTextField(
                    value = interval,
                    onValueChange = { interval = it },
                    label = { Text("间隔时间 (ms, 0=手动触发)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth(),
                    singleLine = true
                )

                Spacer(Modifier.height(20.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(Modifier.width(8.dp))
                    Button(
                        onClick = {
                            if (name.isNotBlank()) {
                                onSave(
                                    name,
                                    commands.filter { it.isNotBlank() },
                                    interval.toLongOrNull() ?: 0
                                )
                                onDismiss()
                            } else {
                                nameError = true
                            }
                        }
                    ) { Text("保存") }
                }
            }
        }
    }
}
