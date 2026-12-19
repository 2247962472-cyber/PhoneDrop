<div align="center">

<h1>PhoneDrop</h1>

<p>
  <img src="https://img.shields.io/badge/Android-3DDC84?style=for-the-badge&logo=android&logoColor=white" alt="Android"/>
  <img src="https://img.shields.io/badge/Kotlin-7F52FF?style=for-the-badge&logo=kotlin&logoColor=white" alt="Kotlin"/>
  <img src="https://img.shields.io/badge/Windows-0078D6?style=for-the-badge&logo=windows&logoColor=white" alt="Windows"/>
  <img src="https://img.shields.io/badge/.NET%209-512BD4?style=for-the-badge&logo=dotnet&logoColor=white" alt=".NET 9"/>
</p>

<p>局域网跨设备文件与文本互传工具（Windows PC + Android）。扫码配对、零配置自动发现，支持文件/文件夹/相册批量互传、剪贴板文本同步，以及手机端本地文件管理与多文档内置查看。</p>

</div>

## 支持平台

- Android 8.0 及以上（推荐 Android 10+）
- Windows 10 / 11（需 [.NET 9 Desktop Runtime](https://dotnet.microsoft.com/download/dotnet/9.0)）

## 功能 / 开发计划

- [X] 局域网扫码配对与自动重连（静默后台保活，不常驻打扰通知栏）
- [X] 手机 ↔ 电脑双向文件传输
- [X] 相册多选、文件多选、整个文件夹批量上传
- [X] 剪贴板文本互传与智能复制（照片直接复制为图片，文件复制为文件对象）
- [X] 电脑端接收文件支持按日期（每天一个文件夹）自动整理
- [X] 传输列表与文件列表右侧「新送 / 新收」提示（点击查看或重启后自动消失）
- [X] 手机端文件分类筛选、文件名搜索与收藏
- [X] 自定义文件夹管理（支持置顶、重命名、调序）
- [X] 内置多文档查看器（支持 PDF / 图片多标签切换、独立滚动位置与缩放倍率记忆）
- [X] Windows 桌面安装包（桌面/开始菜单快捷方式 + 右键菜单「用 PhoneDrop 发送到手机」+ 卸载支持）
- [ ] Windows 本地签名 / Android Release 签名发布
- [ ] 还有更多 (/・ω・＼)

## 下载

通过本页面 [Releases](https://github.com/2247962472-cyber/PhoneDrop/releases/latest) 下载最新安装包：

- **Windows 端**：下载 `PhoneDrop-Setup.exe` 双击安装即可（支持桌面快捷方式与控制面板卸载）。
- **Android 端**：下载 `PhoneDrop-debug.apk` 安装使用。

## 目录结构

- `PC/`：Windows 端（.NET 9 WPF + 托盘服务 + `PC/Installer/Setup.cs` 安装器）
- `Android/`：Android 端（Kotlin + Gradle）
- `PROTOCOL.md`：PC 与 Android 端通信协议说明

## 本地构建

### Windows 端

```powershell
dotnet run --project PC/PhoneDrop.Tests -c Release
dotnet publish PC/PhoneDrop/PhoneDrop.csproj -c Release -o dist/PC --no-self-contained
```

### Android 端

```powershell
cd Android
gradle testDebugUnitTest assembleDebug
```
