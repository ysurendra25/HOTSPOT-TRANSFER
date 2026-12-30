package com.twinbridge.yss.data.model

data class DeviceInfo(
    val name: String,
    val address: String,
    val transportType: TransportType,
    val port: Int = 9527,
    val isConnected: Boolean = false
)

enum class TransportType { WIRED, WIFI, BLUETOOTH }

data class TransferItem(
    val id: String,
    val name: String,
    val size: Long = 0,
    val type: TransferType = TransferType.FILE,
    val progress: Float = 0f,
    val isSender: Boolean = true
)

enum class TransferType { FILE, TEXT }

data class ConnectionState(
    val isConnected: Boolean = false,
    val deviceName: String = "",
    val transportType: TransportType = TransportType.WIFI,
    val isDiscoverable: Boolean = false,
    val isDiscovering: Boolean = false,
    val discoveredDevices: List<DeviceInfo> = emptyList()
)
