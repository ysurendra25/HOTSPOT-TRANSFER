package com.twinbridge.yss.data.repository

import android.content.Context
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbDeviceConnection
import android.hardware.usb.UsbEndpoint
import android.hardware.usb.UsbInterface
import android.hardware.usb.UsbManager
import android.util.Log
import com.twinbridge.yss.data.model.AdbLogEntry
import com.twinbridge.yss.data.model.AdbPreset
import com.twinbridge.yss.data.model.LogType
import com.twinbridge.yss.data.model.PresetExecution
import com.twinbridge.yss.util.AdbProtocol
import com.twinbridge.yss.util.FastbootResponse
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

class AdbRepository {
    private val TAG = "AdbRepository"

    private val _logs = MutableStateFlow<List<AdbLogEntry>>(emptyList())
    val logs: StateFlow<List<AdbLogEntry>> = _logs.asStateFlow()

    private val _presets = MutableStateFlow(AdbPreset.defaultPresets())
    val presets: StateFlow<List<AdbPreset>> = _presets.asStateFlow()

    private val _executions = MutableStateFlow<Map<String, PresetExecution>>(emptyMap())
    val executions: StateFlow<Map<String, PresetExecution>> = _executions.asStateFlow()

    private val _isDeviceConnected = MutableStateFlow(false)
    val isDeviceConnected: StateFlow<Boolean> = _isDeviceConnected.asStateFlow()

    private val _isRunning = MutableStateFlow(false)
    val isRunning: StateFlow<Boolean> = _isRunning.asStateFlow()

    /** 当前连接是否为 fastboot 模式 (公开只读) */
    val isInFastbootMode: Boolean get() = _isDeviceConnected.value && isFastbootMode

    private var executionJob: Job? = null
    private var context: Context? = null

    // USB 连接状态
    private var usbConnection: UsbDeviceConnection? = null
    private var usbInterface: UsbInterface? = null
    private var readEndpoint: UsbEndpoint? = null
    private var writeEndpoint: UsbEndpoint? = null
    private var isFastbootMode = false

    fun init(context: Context) {
        this.context = context
    }

    // ═══════════════════════════════════════════
    //  USB 连接 (支持 ADB 和 Fastboot 模式)
    // ═══════════════════════════════════════════

    fun connectUsbDevice(): Boolean {
        val ctx = context ?: return false
        val manager = ctx.getSystemService(Context.USB_SERVICE) as UsbManager

        if (manager.deviceList.isEmpty()) {
            addLog(LogType.ERROR, "未检测到任何 USB 设备，请确认 OTG 线已连接")
            return false
        }

        val device = manager.deviceList.values.firstOrNull { isSupportedDevice(it) }
            ?: run {
                val devices = manager.deviceList.values.joinToString { d ->
                    "${d.productName ?: "?"} (VID:0x${d.vendorId.toString(16)} PID:0x${d.productId.toString(16)})"
                }
                addLog(LogType.ERROR, "未找到支持的目标设备。已连接设备: $devices")
                return false
            }

        val mode = detectDeviceMode(device)
        if (mode == DeviceMode.UNKNOWN) {
            addLog(LogType.ERROR, "无法识别设备模式，请确认目标设备处于 fastboot 或 ADB 模式")
            return false
        }

        val intf = device.getInterface(0)
        val conn = manager.openDevice(device) ?: run {
            addLog(LogType.ERROR, "无法打开 USB 设备，请确认已授权")
            return false
        }

        if (!conn.claimInterface(intf, true)) {
            addLog(LogType.ERROR, "无法声明 USB 接口")
            conn.close()
            return false
        }

        var readEp: UsbEndpoint? = null
        var writeEp: UsbEndpoint? = null
        for (i in 0 until intf.endpointCount) {
            val ep = intf.getEndpoint(i)
            when (ep.direction) {
                android.hardware.usb.UsbConstants.USB_DIR_IN -> readEp = ep
                android.hardware.usb.UsbConstants.USB_DIR_OUT -> writeEp = ep
            }
        }

        if (readEp == null || writeEp == null) {
            addLog(LogType.ERROR, "无法找到 USB 端点")
            conn.releaseInterface(intf)
            conn.close()
            return false
        }

        usbConnection = conn
        usbInterface = intf
        readEndpoint = readEp
        writeEndpoint = writeEp
        isFastbootMode = (mode == DeviceMode.FASTBOOT)
        _isDeviceConnected.value = true

        addLog(LogType.INFO, "✓ 设备已连接: ${device.productName ?: "未知"}")
        addLog(LogType.INFO, "  模式: ${if (isFastbootMode) "Fastboot" else "ADB"}")
        addLog(LogType.INFO, "  VID: 0x${device.vendorId.toString(16)}, PID: 0x${device.productId.toString(16)}")

        if (isFastbootMode) {
            addLog(LogType.INFO, "  可使用预设执行 fastboot 命令")
        } else {
            // ADB 模式: 发送握手
            sendAdbHandshake()
        }
        return true
    }

    fun disconnectUsb() {
        try {
            usbConnection?.releaseInterface(usbInterface!!)
            usbConnection?.close()
        } catch (_: Exception) {}
        usbConnection = null
        usbInterface = null
        readEndpoint = null
        writeEndpoint = null
        isFastbootMode = false
        _isDeviceConnected.value = false
        addLog(LogType.INFO, "USB 设备已断开")
    }

    private enum class DeviceMode { ADB, FASTBOOT, UNKNOWN }

    private fun detectDeviceMode(device: UsbDevice): DeviceMode {
        return when {
            // Fastboot 模式的特征 VID/PID
            device.vendorId == 0x18D1 && device.productId == 0x4EE0 -> DeviceMode.FASTBOOT
            device.vendorId == 0x18D1 && device.productId == 0xD00D -> DeviceMode.FASTBOOT
            device.vendorId == 0x18D1 && device.productId == 0x0D02 -> DeviceMode.FASTBOOT
            // 部分厂商 fastboot
            device.vendorId == 0x05C6 && device.productId == 0x9008 -> DeviceMode.FASTBOOT // Qualcomm EDL
            // ADB 模式
            device.vendorId == 0x18D1 && device.productId == 0x4EE7 -> DeviceMode.ADB
            device.vendorId == 0x18D1 && device.productId == 0x4EE2 -> DeviceMode.ADB
            // 高通骁龙的 fastboot 模式往往会用 Google VID
            device.vendorId == 0x18D1 -> DeviceMode.FASTBOOT // 默认当作 fastboot
            // 其他也尝试
            else -> DeviceMode.UNKNOWN
        }
    }

    private fun isSupportedDevice(device: UsbDevice): Boolean {
        // 支持 Google / Qualcomm 设备
        return device.vendorId == 0x18D1 || device.vendorId == 0x05C6 ||
               device.vendorId == 0x2B4C || device.vendorId == 0x2717 // Xiaomi fastboot
    }

    private fun sendAdbHandshake() {
        val conn = usbConnection ?: return
        val writeEp = writeEndpoint ?: return
        val readEp = readEndpoint ?: return
        try {
            val cnxn = AdbProtocol.buildHostConnect("host")
            val sent = conn.bulkTransfer(writeEp, cnxn, cnxn.size, 3000)
            if (sent > 0) {
                val buf = ByteArray(256)
                val received = conn.bulkTransfer(readEp, buf, buf.size, 3000)
                if (received > 0) {
                    addLog(LogType.INFO, "ADB 握手成功 (${received}B)")
                }
            }
        } catch (e: Exception) {
            addLog(LogType.ERROR, "ADB 握手失败: ${e.message}")
        }
    }

    // ═══════════════════════════════════════════
    //  命令执行
    // ═══════════════════════════════════════════

    fun addLog(type: LogType, message: String) {
        _logs.value = _logs.value + AdbLogEntry(type = type, message = message)
        if (type == LogType.ERROR) Log.e(TAG, message)
    }

    fun clearLogs() { _logs.value = emptyList() }

    fun addPreset(preset: AdbPreset) {
        _presets.value = _presets.value + preset
    }

    fun removePreset(id: String) {
        _presets.value = _presets.value.filter { it.id != id && !it.isDefault }
    }

    fun togglePreset(id: String) {
        _presets.value = _presets.value.map {
            if (it.id == id) it.copy(isEnabled = !it.isEnabled) else it
        }
    }

    /**
     * 执行单条 fastboot/adb 命令。
     * 通过 USB 发送到已连接的目标设备。
     */
    suspend fun executeCommand(command: String): CommandResult = withContext(Dispatchers.IO) {
        if (!_isDeviceConnected.value || usbConnection == null) {
            val msg = "设备未连接，请先通过 OTG 连接目标手机并点击「连接」"
            addLog(LogType.ERROR, msg)
            return@withContext CommandResult(false, msg)
        }

        addLog(LogType.COMMAND, "> $command")

        val conn = usbConnection!!
        val writeEp = writeEndpoint!!
        val readEp = readEndpoint!!

        try {
            if (isFastbootMode) {
                executeFastbootCommand(conn, writeEp, readEp, command)
            } else {
                executeAdbCommand(conn, writeEp, readEp, command)
            }
        } catch (e: Exception) {
            val err = "通信异常: ${e.message}"
            addLog(LogType.ERROR, err)
            CommandResult(false, err)
        }
    }

    /** Fastboot 协议: 纯文本命令 + OKAY/FAIL 响应 */
    private fun executeFastbootCommand(
        conn: UsbDeviceConnection,
        writeEp: UsbEndpoint,
        readEp: UsbEndpoint,
        command: String
    ): CommandResult {
        // 去除 "fastboot " 前缀（如果有）
        val cleanCmd = command.trimStart().removePrefix("fastboot ").trim()

        val cmdBytes = AdbProtocol.buildFastbootCommand(cleanCmd)
        val sent = conn.bulkTransfer(writeEp, cmdBytes, cmdBytes.size, 8000)

        if (sent < 0) {
            val err = "USB 发送失败 (code=$sent)"
            addLog(LogType.ERROR, err)
            return CommandResult(false, err)
        }

        // 读取响应
        val buf = ByteArray(1024)
        val received = conn.bulkTransfer(readEp, buf, buf.size, 8000)

        if (received <= 0) {
            val err = "未收到设备响应 (可能是 fastboot 命令已接受)"
            addLog(LogType.OUTPUT, err)
            return CommandResult(true, err)
        }

        return when (val resp = AdbProtocol.parseFastbootResponse(buf, received)) {
            is FastbootResponse.Okay -> {
                val out = resp.message.ifBlank { "OKAY" }
                addLog(LogType.OUTPUT, out)
                CommandResult(true, out)
            }
            is FastbootResponse.Fail -> {
                addLog(LogType.ERROR, "FAIL: ${resp.reason}")
                CommandResult(false, resp.reason)
            }
            is FastbootResponse.Data -> {
                // 需要再读一次获取数据
                val dataBuf = ByteArray(resp.length)
                val dataRead = conn.bulkTransfer(readEp, dataBuf, resp.length, 5000)
                val data = if (dataRead > 0) String(dataBuf, 0, dataRead) else "(空)"
                addLog(LogType.OUTPUT, data)
                CommandResult(true, data)
            }
            is FastbootResponse.Info -> {
                addLog(LogType.OUTPUT, resp.message)
                CommandResult(true, resp.message)
            }
            is FastbootResponse.Error -> {
                addLog(LogType.ERROR, resp.message)
                CommandResult(false, resp.message)
            }
            is FastbootResponse.Unknown -> {
                addLog(LogType.OUTPUT, resp.detail)
                CommandResult(true, resp.detail)
            }
        }
    }

    /** ADB 协议: shell 命令包装 */
    private fun executeAdbCommand(
        conn: UsbDeviceConnection,
        writeEp: UsbEndpoint,
        readEp: UsbEndpoint,
        command: String
    ): CommandResult {
        val cleanCmd = command.trimStart().removePrefix("adb ").trim()
        val msg = AdbProtocol.buildShellCommand(cleanCmd)

        val sent = conn.bulkTransfer(writeEp, msg, msg.size, 5000)
        if (sent < 0) {
            val err = "ADB 发送失败 (code=$sent)"
            addLog(LogType.ERROR, err)
            return CommandResult(false, err)
        }

        // 等待响应
        val buf = ByteArray(4096)
        val received = conn.bulkTransfer(readEp, buf, buf.size, 5000)
        val output = if (received > 0) String(buf, 0, received).trim() else "(无响应)"
        if (output.isNotBlank()) {
            addLog(LogType.OUTPUT, output)
        }
        return CommandResult(true, output)
    }

    // ═══════════════════════════════════════════
    //  预设执行引擎
    // ═══════════════════════════════════════════

    fun runPreset(preset: AdbPreset) {
        if (!preset.isEnabled) {
            addLog(LogType.ERROR, "预设 '${preset.name}' 未启用")
            return
        }
        if (_isRunning.value) {
            addLog(LogType.ERROR, "已有预设正在运行，请先停止")
            return
        }

        _isRunning.value = true
        addLog(LogType.INFO, "━━━ 执行预设: ${preset.name} ━━━")
        addLog(LogType.INFO, "命令数: ${preset.commands.size}, 间隔: ${preset.intervalMs}ms")

        executionJob = CoroutineScope(Dispatchers.IO).launch {
            try {
                var cycle = 0
                val isPeriodic = preset.intervalMs > 0

                do {
                    cycle++
                    if (cycle > 1) addLog(LogType.INFO, "── 第 $cycle 轮 ──")

                    val cycleStart = System.currentTimeMillis()
                    updateExecutionState(preset, true, cycleStart,
                        if (isPeriodic) cycleStart + preset.intervalMs else 0)

                    for ((index, cmd) in preset.commands.withIndex()) {
                        if (!_isRunning.value) {
                            addLog(LogType.INFO, "⏹ 已停止")
                            break
                        }

                        val result = executeCommand(cmd)

                        if (!result.success) {
                            addLog(LogType.ERROR, "✗ 命令 ${index + 1}/${preset.commands.size} 失败")
                            // 如果是 fastboot 模式，继续尝试下一条
                            if (!isFastbootMode) break
                        } else {
                            addLog(LogType.INFO, "✓ 命令 ${index + 1}/${preset.commands.size} 完成")
                        }

                        // 命令之间的延迟
                        if (index < preset.commands.size - 1 && preset.intervalMs > 0) {
                            delay(preset.intervalMs)
                        }
                    }

                    if (isPeriodic && _isRunning.value) {
                        delay(preset.intervalMs)
                    }
                } while (isPeriodic && _isRunning.value)

                addLog(LogType.INFO, "━━━ 完成 ($cycle 轮) ━━━")
            } catch (e: CancellationException) {
                addLog(LogType.INFO, "预设已取消")
            } catch (e: Exception) {
                addLog(LogType.ERROR, "异常: ${e.message}")
            } finally {
                _isRunning.value = false
                updateExecutionState(preset, false, System.currentTimeMillis(), 0)
            }
        }
    }

    fun stopExecution() {
        if (_isRunning.value) {
            _isRunning.value = false
            executionJob?.cancel()
            executionJob = null
            addLog(LogType.INFO, "⏹ 已停止")
        }
    }

    private fun updateExecutionState(preset: AdbPreset, running: Boolean, lastRun: Long, nextRun: Long) {
        _executions.value = _executions.value + (preset.id to PresetExecution(
            preset = preset,
            isRunning = running,
            lastExecutedAt = lastRun,
            nextScheduledAt = nextRun
        ))
    }

    data class CommandResult(val success: Boolean, val output: String)
}
