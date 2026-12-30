package com.twinbridge.yss.data.repository

import android.content.Context
import android.net.Uri
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.provider.OpenableColumns
import android.util.Log
import com.twinbridge.yss.data.model.*
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.io.*
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket

class TransferRepository {
    private val TAG = "TransferRepo"

    private val _connectionState = MutableStateFlow(ConnectionState())
    val connectionState: StateFlow<ConnectionState> = _connectionState.asStateFlow()

    private val _transferHistory = MutableStateFlow<List<TransferItem>>(emptyList())
    val transferHistory: StateFlow<List<TransferItem>> = _transferHistory.asStateFlow()

    private val _discoveredDevices = MutableStateFlow<List<DeviceInfo>>(emptyList())
    val discoveredDevices: StateFlow<List<DeviceInfo>> = _discoveredDevices.asStateFlow()

    private var serverSocket: ServerSocket? = null
    private var clientSocket: Socket? = null
    private var serverJob: Job? = null
    private var nsdManager: NsdManager? = null
    private var context: Context? = null
    private var receiveDir: String = ""  // set in init()
    private val scope = CoroutineScope(Dispatchers.IO + SupervisorJob())

    private val SERVICE_TYPE = "_twinbridge._tcp."
    private val SERVICE_NAME = "TwinBridge-Transfer"

    fun init(context: Context) {
        this.context = context
        this.nsdManager = context.getSystemService(Context.NSD_SERVICE) as NsdManager
        receiveDir = "/sdcard/TwinBridge/receive/"
        ensureDirs()
    }

    fun setReceiveDir(dir: String) { receiveDir = dir; ensureDirs() }

    private fun ensureDirs() {
        try {
            File("/sdcard/TwinBridge/send/").mkdirs()
            File("/sdcard/TwinBridge/receive/").mkdirs()
            File(receiveDir).mkdirs()
            File("/sdcard/TwinBridge/receive/").mkdirs()
        } catch (_: Exception) {}
    }

    // ═══════════════════════════════════════
    //  NSD
    // ═══════════════════════════════════════

    private var discoveryListener: NsdManager.DiscoveryListener? = null

    fun startDiscovery() {
        _discoveredDevices.value = emptyList()
        _connectionState.value = _connectionState.value.copy(isDiscovering = true)
        val m = nsdManager ?: return
        try {
            discoveryListener = object : NsdManager.DiscoveryListener {
                override fun onDiscoveryStarted(t: String?) {}
                override fun onServiceFound(s: NsdServiceInfo?) { s?.let { m.resolveService(it, resolveCb) } }
                override fun onServiceLost(s: NsdServiceInfo?) {
                    _discoveredDevices.value = _discoveredDevices.value.filter { it.address != s?.host?.hostAddress }
                }
                override fun onDiscoveryStopped(t: String?) { _connectionState.value = _connectionState.value.copy(isDiscovering = false) }
                override fun onStartDiscoveryFailed(t: String?, e: Int) { _connectionState.value = _connectionState.value.copy(isDiscovering = false) }
                override fun onStopDiscoveryFailed(t: String?, e: Int) {}
            }
            m.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, discoveryListener!!)
        } catch (e: Exception) {
            _connectionState.value = _connectionState.value.copy(isDiscovering = false)
        }
    }

    fun stopDiscovery() {
        try { nsdManager?.stopServiceDiscovery(discoveryListener) } catch (_: Exception) {}
        _connectionState.value = _connectionState.value.copy(isDiscovering = false)
    }

    private val resolveCb = object : NsdManager.ResolveListener {
        override fun onResolveFailed(s: NsdServiceInfo?, e: Int) {}
        override fun onServiceResolved(s: NsdServiceInfo?) {
            s?.let {
                val d = DeviceInfo(name = it.serviceName, address = it.host?.hostAddress ?: return,
                    transportType = TransportType.WIFI, port = it.port)
                if (_discoveredDevices.value.none { x -> x.address == d.address })
                    _discoveredDevices.value = _discoveredDevices.value + d
            }
        }
    }

    // ═══════════════════════════════════════
    //  连接
    // ═══════════════════════════════════════

    fun updateConnection(s: ConnectionState) { _connectionState.value = s }

    fun disconnect() {
        serverJob?.cancel()
        try { serverSocket?.close() } catch (_: Exception) {}
        try { clientSocket?.close() } catch (_: Exception) {}
        serverSocket = null; clientSocket = null
        try { nsdManager?.unregisterService(regCb) } catch (_: Exception) {}
        _connectionState.value = ConnectionState()
    }

    private val regCb = object : NsdManager.RegistrationListener {
        override fun onServiceRegistered(i: NsdServiceInfo?) {}
        override fun onRegistrationFailed(i: NsdServiceInfo?, e: Int) {}
        override fun onServiceUnregistered(i: NsdServiceInfo?) {}
        override fun onUnregistrationFailed(i: NsdServiceInfo?, e: Int) {}
    }

    fun startWifiServer(port: Int = 9527): Int {
        disconnect()
        _connectionState.value = _connectionState.value.copy(transportType = TransportType.WIFI, isDiscoverable = true)
        val si = NsdServiceInfo().apply { serviceName = SERVICE_NAME; serviceType = SERVICE_TYPE; this.port = port }
        nsdManager?.registerService(si, NsdManager.PROTOCOL_DNS_SD, regCb)
        serverJob = scope.launch {
            try {
                serverSocket = ServerSocket(port)
                while (isActive) {
                    val s = serverSocket?.accept() ?: break
                    clientSocket = s
                    _connectionState.value = _connectionState.value.copy(isConnected = true, deviceName = s.inetAddress.hostAddress ?: "?")
                    handleIncoming(s)
                }
            } catch (_: Exception) {}
        }
        return port
    }

    fun connectToWifiServer(addr: String, port: Int) {
        scope.launch {
            try {
                stopDiscovery()
                val s = Socket().apply { connect(InetSocketAddress(addr, port), 5000) }
                clientSocket = s
                _connectionState.value = _connectionState.value.copy(isConnected = true, deviceName = addr)
            } catch (e: Exception) { Log.e(TAG, "connect: ${e.message}") }
        }
    }

    // ═══════════════════════════════════════
    //  协议: type(5B) + payload
    //  TEXT:  "TEXT:" + 4B_len(BE) + utf8_bytes
    //  FILE:  "FILE:" + 4B_nameLen(BE) + name_bytes + 8B_size(BE) + raw_bytes
    // ═══════════════════════════════════════

    fun sendText(text: String) {
        val s = clientSocket ?: return
        scope.launch {
            try {
                val dout = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                val bytes = text.toByteArray(Charsets.UTF_8)
                dout.writeBytes("TEXT:")
                dout.writeInt(bytes.size)
                dout.write(bytes)
                dout.flush()
                addHistory(TransferItem(id = ts(), name = "文本: ${text.take(30)}", type = TransferType.TEXT, isSender = true, progress = 1f))
            } catch (e: Exception) { Log.e(TAG, "sendText: ${e.message}") }
        }
    }

    fun sendFile(ctx: Context, uri: Uri) {
        val s = clientSocket ?: return
        scope.launch {
            try {
                val name = getFileName(ctx, uri) ?: "unknown"
                val size = getFileSize(ctx, uri)
                val item = TransferItem(id = ts(), name = name, size = size, type = TransferType.FILE, isSender = true)
                addHistory(item)

                val dout = DataOutputStream(BufferedOutputStream(s.getOutputStream()))
                val nameBytes = name.toByteArray(Charsets.UTF_8)
                dout.writeBytes("FILE:")
                dout.writeInt(nameBytes.size)
                dout.write(nameBytes)
                dout.writeLong(size)

                val input = ctx.contentResolver.openInputStream(uri) ?: return@launch
                val buf = ByteArray(65536)
                var sent = 0L
                var n: Int
                while (input.read(buf).also { n = it } != -1) {
                    dout.write(buf, 0, n)
                    sent += n
                    if (size > 0) updateProgress(item.id, sent.toFloat() / size)
                }
                dout.flush()
                input.close()
                updateProgress(item.id, 1f)
                Log.d(TAG, "Sent: $name ($sent B)")
            } catch (e: Exception) { Log.e(TAG, "sendFile: ${e.message}") }
        }
    }

    private suspend fun handleIncoming(socket: Socket) = withContext(Dispatchers.IO) {
        try {
            val din = DataInputStream(BufferedInputStream(socket.getInputStream()))
            val header = ByteArray(5)
            while (isActive && socket.isConnected) {
                val read = din.read(header)
                if (read < 5) break
                val type = String(header, 0, 5, Charsets.UTF_8)
                when (type) {
                    "TEXT:" -> {
                        val len = din.readInt()
                        val textBytes = ByteArray(len)
                        din.readFully(textBytes)
                        val text = String(textBytes, Charsets.UTF_8)
                        addHistory(TransferItem(id = ts(), name = "文本: ${text.take(30)}",
                            type = TransferType.TEXT, isSender = false, progress = 1f))
                    }
                    "FILE:" -> {
                        val nameLen = din.readInt()
                        val nameBytes = ByteArray(nameLen)
                        din.readFully(nameBytes)
                        val name = String(nameBytes, Charsets.UTF_8)
                        val size = din.readLong()
                        receiveFileData(din, name, size)
                    }
                    else -> { Log.w(TAG, "Unknown type: $type"); break }
                }
            }
        } catch (e: EOFException) { Log.d(TAG, "Connection closed") }
        catch (e: Exception) { Log.e(TAG, "Recv: ${e.message}") }
    }

    private fun receiveFileData(din: DataInputStream, name: String, size: Long) {
        val item = TransferItem(id = ts(), name = name, size = size, type = TransferType.FILE, isSender = false)
        addHistory(item)
        try {
            File(receiveDir).mkdirs()
            val file = File(receiveDir, name)
            val out = FileOutputStream(file)
            val buf = ByteArray(65536)
            var remain = if (size > 0) size else Long.MAX_VALUE
            var total = 0L
            while (remain > 0) {
                val toRead = minOf(buf.size.toLong(), remain).toInt()
                val n = din.read(buf, 0, toRead)
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
                remain -= n
                if (size > 0) updateProgress(item.id, total.toFloat() / size)
            }
            out.close()
            updateProgress(item.id, 1f)
            Log.d(TAG, "Received: ${file.absolutePath} ($total B)")
        } catch (e: Exception) {
            Log.e(TAG, "RecvFile: ${e.message}")
        }
    }

    // ═══════════════════════════════════════
    //  工具
    // ═══════════════════════════════════════

    private fun ts() = System.currentTimeMillis().toString()

    private fun addHistory(item: TransferItem) {
        _transferHistory.value = listOf(item) + _transferHistory.value
    }

    private fun updateProgress(id: String, p: Float) {
        _transferHistory.value = _transferHistory.value.map {
            if (it.id == id) it.copy(progress = p.coerceIn(0f, 1f)) else it
        }
    }

    private fun getFileName(ctx: Context, uri: Uri): String? {
        var n: String? = null
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (c.moveToFirst() && i >= 0) n = c.getString(i)
        }
        return n ?: uri.lastPathSegment
    }

    private fun getFileSize(ctx: Context, uri: Uri): Long {
        // 方法1: 从 ContentResolver 获取
        var s = -1L
        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
            val i = c.getColumnIndex(OpenableColumns.SIZE)
            if (c.moveToFirst() && i >= 0) s = c.getLong(i)
        }
        // 方法2: 从文件描述符获取
        if (s <= 0) {
            try {
                val fd = ctx.contentResolver.openFileDescriptor(uri, "r")
                s = fd?.statSize ?: -1L
                fd?.close()
            } catch (_: Exception) {}
        }
        // 方法3: 打开流读取全部数据来获取大小 (最后手段)
        if (s <= 0) {
            try {
                val input = ctx.contentResolver.openInputStream(uri)
                val buf = ByteArray(4096)
                var total = 0L
                var n: Int
                while (input?.read(buf).also { n = it ?: -1 } != -1) {
                    total += n
                }
                input?.close()
                s = total
            } catch (_: Exception) {}
        }
        return if (s > 0) s else 0L
    }

    fun destroy() { disconnect(); scope.cancel() }
}
