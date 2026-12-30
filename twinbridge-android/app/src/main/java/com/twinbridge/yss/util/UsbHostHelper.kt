package com.twinbridge.yss.util

import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.content.Context

object UsbHostHelper {

    fun findAdbDevice(manager: UsbManager): UsbDevice? {
        return manager.deviceList.values.find { device ->
            (device.vendorId == 0x18D1 && device.productId == 0x4EE7) || // ADB
            (device.vendorId == 0x18D1) // Google accessory
        }
    }

    fun isDeviceConnected(manager: UsbManager): Boolean {
        return findAdbDevice(manager) != null
    }

    fun getDeviceInfo(device: UsbDevice): Map<String, String> {
        return mapOf(
            "name" to (device.productName ?: "Unknown"),
            "vendorId" to "0x${device.vendorId.toString(16).uppercase()}",
            "productId" to "0x${device.productId.toString(16).uppercase()}",
            "serial" to (device.serialNumber ?: "N/A"),
        )
    }
}
