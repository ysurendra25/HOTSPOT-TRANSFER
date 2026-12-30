package com.twinbridge.yss.service

import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.util.Log

/**
 * Lightweight service for device discovery operations.
 * Used for background WiFi Direct NSD registration and Bluetooth discovery.
 */
class DiscoveryService : Service() {

    companion object {
        const val TAG = "DiscoveryService"
    }

    override fun onCreate() {
        super.onCreate()
        Log.d(TAG, "Discovery service created")
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        Log.d(TAG, "Discovery service started")
        return START_NOT_STICKY
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onDestroy() {
        super.onDestroy()
        Log.d(TAG, "Discovery service destroyed")
    }
}
