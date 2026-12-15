# PhoneDrop

PhoneDrop 是一款局域网跨设备文件与文本互传工具（Windows PC 端 + Android 手机端），支持扫码配对、双向文件/文件夹/相册批量传输、剪贴板文本互传，以及手机端本地文件分类管理与内置多文档标签查看。

## 主要功能

- **零配置局域网互传**：PC 端与 Android 端扫码配对后自动发现连接，支持文件、文件夹、相册多选与文本互传。
- **传输提示**：传输列表与文件列表右侧实时显示 `新送` / `新收` 提示，点击查看后自动消失，重开应用自动清空。
- **手机端文件管理**：按类型分类、搜索、收藏、自定义文件夹（支持置顶、重命名、调序）。
- **内置多文档查看器**：支持 PDF 与图片在应用内多开标签页切换、双指缩放与页码记忆。
- **Windows 安装包**：提供带桌面/开始菜单快捷方式及卸载支持的 `PhoneDrop-Setup.exe`。

## 目录结构

- `PC/`：Windows 端（.NET 9 WinForms / WPF 托盘与传输服务 + `PC/Installer/Setup.cs` 安装器）
- `Android/`：Android 端（Kotlin + Gradle）
- `PROTOCOL.md`：PC 与 Android 端通信协议说明

## 安装与构建

请前往本仓库的 **Releases** 页面下载最新安装包：
- Windows 端：`PhoneDrop-Setup.exe`
- Android 端：`PhoneDrop-debug.apk`
