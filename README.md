<p align="center">
  <img src="https://picgo.2006111.xyz/%E5%9B%BE%E5%83%8F%E5%8F%98%E6%B8%85%E6%99%B0%20(1).webp" width="100" height="100" alt="素履 Logo" />
</p>

<h1 align="center">Pilot</h1>

<p align="center">
  汇聚多个JAV聚合观影,跨站检索与内容管理,打造更加的观看和收藏体验
</p>
<p align="center">
  <a href="./LICENSE">
      <img src="https://img.shields.io/github/v/release/kid-depress/Mooic?include_prereleases" alt="License" /></a>
  <img src="https://img.shields.io/badge/License-MIT-red.svg" alt="Platform" />
  <img src="https://img.shields.io/github/downloads/kid-depress/Mooic/total" />
</p>
## 说明

# Pilot

## 应用内代理

在「设置 → 应用内代理」粘贴 HTTPS 订阅链接，点击「导入订阅」。选择节点，测试连接后点击「启用代理」。以后可以直接切换节点，也可以留空链接点击「更新订阅」。删除订阅会同时停用代理。

- 默认关闭。启用后，列表、搜索、详情、封面、头像及播放器的 HTTPS 请求使用同一节点。节点不可用时请求失败，不自动切换到直连。WebDAV 和外部浏览器继续使用系统网络。
- 支持通用 Base64、逐行 URI 及 sing-box JSON 订阅中的 AnyTLS 和 Hysteria2 节点。仅接受开启证书校验的节点。Hysteria2 支持无混淆和 Salamander。未支持的协议、信息条目及重复节点会被跳过。
- 订阅通过 HTTPS 直接获取，限 1 MiB，最多导入 256 个节点。订阅链接和节点配置使用 Android Keystore 中的密钥加密保存。请勿将个人订阅写进版本库或安装包。
- 「测试连接」使用独立的临时代理访问 `https://www.gstatic.com/generate_204`，不会切换正在使用的节点。耗时包含握手和请求时间。

## WebDAV 同步

在「设置 → WebDAV 同步」填写 HTTPS 目录和账号，点击「立即同步」。应用默认开启「同步应用内代理订阅链接」。没有保存 WebDAV 密码时，仅同步收藏。

- 订阅链接会使用 WebDAV 密码加密，单独保存到 `pilot/proxy-subscription.json`。首次同步会备份本机已有链接。各设备需使用相同的目录和密码，包括应用专用密码。密码不匹配时，应用会保留原文件并提示错误，收藏仍可同步。
- 在新设备上同步后，打开「设置 → 应用内代理」，留空链接并点击「更新订阅」获取节点。节点配置、选中节点和代理开关由各设备单独管理。
- 导入、替换或删除订阅会触发自动同步。多台设备修改链接时，以最后修改的时间为准。删除订阅会清除本机节点并停用本机代理，其他设备只移除链接。关闭订阅同步会保留云端已有备份。

## 构建与测试

需要 JDK 17、Android SDK 36、NDK 28.2.13676358 和 Go 1.26 或更高版本。Gradle 优先使用 `-PgoExecutable=完整路径`，然后检查项目的 `.gradle/go/bin` 和系统 PATH。

```powershell
.\gradlew.bat :app:assemblePreview :app:testDebugUnitTest :app:lintDebug
node --test app/src/test/js/*.test.cjs
go -C proxycore test ./...
.\gradlew.bat :app:connectedDebugAndroidTest
```

预览版位于 `app/build/outputs/apk/preview/app-preview.apk`。它使用独立包名 `org.javpilot.mobile.preview` 和本机调试签名，可与正式版并存，应用数据互相独立。默认的 debug 和 release 构建仍使用原包名。

最后一条需要连接 Android 设备或模拟器。设备测试以示例节点检查加密存储、进程启动和切换，无需个人订阅。

Gradle 从 [proxycore](proxycore/) 构建四种 Android ABI 的独立代理进程。进程通过标准输入接收配置，仅在本机随机端口接受带临时认证的 HTTPS CONNECT 请求。Android 应用退出后管道关闭，代理随之停止。

代理进程使用 [sing-anytls](https://github.com/anytls/sing-anytls)、[sing](https://github.com/SagerNet/sing) 和 [Hysteria](https://github.com/apernet/hysteria)。前两项采用 GPL-3.0-or-later。打包时将依赖许可信息放入 APK 的 `assets/licenses/` 目录。对外分发前请一并核对许可及对应源码的提供方式。
