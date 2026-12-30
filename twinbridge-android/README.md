# TwinBridge — 双机互联工具

[![Android](https://img.shields.io/badge/Android-7.0%2B-green)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2-blue)](https://kotlinlang.org)
[![Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-purple)](https://developer.android.com/compose)

一款运行在 Android 手机上的双机互联工具。通过 OTG 数据线或局域网，让一台手机对另一台手机进行 **Fastboot 调试** 和 **文件/文本传输**。

---

## ✨ 功能

### 🔧 Fastboot 调试
通过 USB OTG 线缆连接目标手机，直接发送 Fastboot 命令：
- 自动识别 USB 设备（支持 Google、Xiaomi、Qualcomm 等厂商的 Fastboot 模式）
- **预设系统**：内置「设置 GPU + SELinux → 继续启动」预设，可自定义添加预设
- **间隔执行**：支持命令间延迟和循环执行
- **实时日志**：终端风格的命令输出日志，支持查看历史
- **手动命令输入**：可随时输入任意 Fastboot / ADB 命令

### 📡 WiFi 文件传输
两台手机连上同一 WiFi，无需数据线即可互传：
- **NSD 自动发现**：自动搜索局域网内的 TwinBridge 设备，点击即连
- **发送 / 接收模式**：卡片式角色切换，接收方启动服务器，发送方一键搜索连接
- **文件传输**：调用系统文件选择器，支持任意格式，大文件进度条实时显示
- **文本传输**：输入文字一键发送，接收方支持点击复制到剪贴板
- **传输记录**：完整的收发历史，含进度状态

### 🎨 Material You 设计
- **动态主题**：支持跟随系统、浅色、深色三种模式
- **6 种主题颜色**：蓝 / 绿 / 紫 / 橙 / 粉 / 青，一键切换
- **非线性动画**：弹簧动画、交错列表、弹性缩放，全局丝滑流畅

---

## 📸 截图

> 待补充

---

## 📦 下载

前往 [Releases](https://github.com/your-repo/twinbridge/releases) 下载最新 APK。

---

## 🔨 构建

```bash
# 克隆仓库
git clone https://github.com/your-repo/twinbridge.git

# 用 Android Studio 打开，或命令行构建
./gradlew assembleDebug
```

**环境要求：**
- Android Studio / AGP 9.2+
- JDK 21
- Kotlin 2.2

---

## 📖 使用指南

### Fastboot 调试

1. 将目标手机**重启到 Fastboot 模式**（关机后按住 音量下 + 电源键）
2. 用 **OTG 数据线** 连接两台手机
3. 打开 TwinBridge → **ADB 调试** 页面
4. 点击 **「连接」** 按钮，日志显示设备信息和模式
5. 点击预设旁的 ▶ 执行，或在命令输入框手动输入命令
6. 点击终端图标查看实时日志

### WiFi 文件传输

**接收方：**
1. 打开 TwinBridge → **文件传输** 页面
2. 点击 **「接收」** 卡片（高亮）
3. 点击 **「开始接收」**，等待发送方连接

**发送方：**
1. 打开 **文件传输** 页面，点击 **「发送」** 卡片
2. 点击 **「搜索设备」**，列表中出现接收方后点击连接
3. 点击右下角 FAB → 选择「文本」或「文件」
4. 文件保存路径：`/sdcard/TwinBridge/receive/`

---

## 🏗 技术栈

| 层 | 技术 |
|---|---|
| UI | Jetpack Compose + Material 3 |
| 导航 | Compose Navigation + 自定义弹性动画 |
| 状态 | ViewModel + StateFlow |
| 持久化 | Jetpack DataStore |
| 网络发现 | Android NSD (Network Service Discovery) |
| 数据传输 | TCP Socket + 二进制流协议 |
| USB 通信 | Android USB Host API + Fastboot 协议 |
| 最低 API | Android 7.0 (API 24) |
| 目标 API | Android 16 (API 36) |

---

## 📁 项目结构

```
com.twinbridge.yss/
├── MainActivity.kt              # 入口，权限请求
├── TwinBridgeApp.kt             # 应用级 Composable
├── navigation/
│   └── AppNavigation.kt         # 底部导航 + 页面过渡动画
├── ui/
│   ├── theme/                   # Material 3 主题系统
│   ├── components/              # 共享组件 (动画卡片、状态指示器等)
│   ├── adb/                     # Fastboot 调试界面
│   ├── transfer/                # WiFi 文件传输界面
│   └── settings/                # 设置界面
├── data/
│   ├── model/                   # 数据模型
│   ├── repository/              # 业务逻辑仓库
│   └── preferences/             # DataStore 偏好存储
├── service/                     # 前台 Service
└── util/
    ├── AdbProtocol.kt           # ADB / Fastboot 协议实现
    └── UsbHostHelper.kt         # USB 设备检测
```

---

## 📄 许可

MIT License

---

## 🙏 致谢

- [Jetpack Compose](https://developer.android.com/compose)
- [Material Design 3](https://m3.material.io/)
