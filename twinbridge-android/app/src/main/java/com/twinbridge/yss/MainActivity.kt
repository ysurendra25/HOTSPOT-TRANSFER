package com.twinbridge.yss

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.provider.Settings
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import java.io.File

class MainActivity : ComponentActivity() {

    // 普通存储权限 (Android 10 及以下)
    private val storagePermLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { perms ->
        if (perms.values.all { it }) {
            ensureDefaultDirectories()
        } else {
            Toast.makeText(this, "需要存储权限才能保存文件", Toast.LENGTH_LONG).show()
        }
    }

    // 所有文件访问权限 (Android 11+)
    private val manageStorageLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && Environment.isExternalStorageManager()) {
            ensureDefaultDirectories()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        requestStoragePermission()
        enableEdgeToEdge()
        setContent {
            TwinBridgeApp(context = applicationContext)
        }
    }

    private fun requestStoragePermission() {
        when {
            // Android 11+ → 需要 MANAGE_EXTERNAL_STORAGE
            Build.VERSION.SDK_INT >= Build.VERSION_CODES.R -> {
                if (Environment.isExternalStorageManager()) {
                    ensureDefaultDirectories()
                } else {
                    Toast.makeText(this, "请授予「所有文件访问」权限以保存传输文件", Toast.LENGTH_LONG).show()
                    val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                        data = Uri.parse("package:$packageName")
                    }
                    manageStorageLauncher.launch(intent)
                }
            }
            // Android 10 及以下 → READ/WRITE_EXTERNAL_STORAGE
            else -> {
                val readGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.READ_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                val writeGranted = ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) == PackageManager.PERMISSION_GRANTED
                if (readGranted && writeGranted) {
                    ensureDefaultDirectories()
                } else {
                    storagePermLauncher.launch(arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    ))
                }
            }
        }
    }

    /** 创建默认收发目录到 /sdcard/TwinBridge/ */
    private fun ensureDefaultDirectories() {
        try {
            val sendDir = File(Environment.getExternalStorageDirectory(), "TwinBridge/send")
            val receiveDir = File(Environment.getExternalStorageDirectory(), "TwinBridge/receive")
            sendDir.mkdirs()
            receiveDir.mkdirs()
            Toast.makeText(
                this,
                "文件目录已就绪\n发送: ${sendDir.path}\n接收: ${receiveDir.path}",
                Toast.LENGTH_LONG
            ).show()
        } catch (e: Exception) {
            Toast.makeText(this, "目录创建失败: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }
}
