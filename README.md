# RemoteDesk

把小米手机 + AR 眼镜（或任意 HDMI 显示器）变成临时的远程办公终端：
手机主屏当触控板和键盘，外接屏显示远程 Windows 桌面，网络走手机已有的 VPN。

## 为什么是这样一套方案

小米的 HyperOS 没有三星 DeX / Pixel 那样的桌面模式，外接显示器只能镜像手机画面。
实测后确认了几个硬约束，方案是围绕它们设计的：

| 约束 | 实测结论 |
|---|---|
| 外接屏是独立 Display 吗 | 是，`FLAG_PRESENTATION` + 独立 `displayId` |
| 能把第三方 App 启动到外接屏吗 | **不能**，`canHostTasks=false` |
| 能关掉系统镜像吗 | **不能**，`WRITE_SECURE_SETTINGS` 拿不到，设备是 user 构建无 root |
| 系统鼠标指针会跨屏吗 | **不会**，指针只存在于主屏 |

由此得出的唯一可行路线：**在外接屏上放一个全屏不透明的自绘 `Presentation` 覆盖镜像，
画面内容由 App 自己渲染**。远程桌面的像素本来就是自己画的，所以这条路天然成立。

详见 [docs/adr/](docs/adr/)。

## 功能

- Windows RDP（FreeRDP 3.34.0），NLA / CredSSP + TLS
- macOS 屏幕共享（LibVNCClient 0.9.15），VNC/RFB 协议
- 虚拟触控板：相对移动、左键、右键、双指滚动、长按拖动
- 物理鼠标：指针捕获（无边界卡死）、三键、双轴滚轮
- 实体键盘：字母、数字、F1–F12、方向/导航键、组合键
- 自绘软件光标（系统指针不跨屏）
- 断线自动重连（最多 3 次，退避 2/4/8 秒，不重放输入）
- 临时输入面板：无实体键盘时用 Android IME 输入，提交后经 Unicode 通道送入远程窗口
- 配置持久化（主机 / 端口 / 用户名 / 灵敏度），**密码不落盘**

## 构建

依赖已就绪于 `.android-sdk/`（NDK 27.1 + CMake 3.22.1 + build-tools 36）。

```bash
# 1. 构建 FreeRDP 原生库（仅首次或升级 FreeRDP 时需要）
bash scripts/build-freerdp.sh

# 2. 构建 VNC 原生库（LibVNCClient + JNI 桥接）
bash scripts/build-libvnc.sh

# 3. 构建 APK
bash app/build.sh
# 产物: app/build/rdp.apk
```

原生库输出到
`third_party/FreeRDP/client/Android/Studio/freeRDPCore/src/main/jniLibs/arm64-v8a/`。

## 安装与使用

```bash
adb install -r dist/RemoteDesk-v1.0.apk
```

1. 手机连接外接屏（USB-C DP 眼镜，或 USB-C→HDMI 显示器）
2. 手机连接 VPN，并确认 **本 App 在 VPN 的分流名单里**（企业 VPN 常按应用白名单分流）
3. 打开 RemoteDesk，填主机、端口、用户名、密码
4. 点「连接远程桌面」

连接后鼠标被远程桌面接管（系统指针隐藏）。用触屏仍可操作手机界面。

## 已知限制

| 限制 | 说明 |
|---|---|
| 无 H.264 | 构建时关闭了 FFmpeg，走 `/gdi:sw` 软件路径。弱网下画面更新较慢 |
| 单连接目标 | 第一版只维护一个远程电脑配置 |
| 中文依赖系统 IME | 文字经 Android 输入法生成后按 Unicode 发送；拼音组合态不发往远程 |
| 不支持远程光标同步 | 只向远程当前焦点窗口送文本，不读取远程光标位置 |
| 无剪贴板 | 有意关闭，避免敏感数据跨设备流动 |
| VNC 认证有限 | 仅支持 None 与 VNC Authentication；Apple ARD / VeNCrypt 等暂不支持 |
| VNC 弱网较慢 | 未做 Tight/JPEG 特调与 ContinuousUpdates |
| arm64-v8a only | 仅适配当前设备 |

## 排错

日志标签：`adb logcat -s RDP:*`

| 现象 | 排查方向 |
|---|---|
| 「未检测到外接屏幕」 | 检查 HDMI/DP 连接，`dumpsys display` 确认出现第二个 `mDisplayId` |
| 「网络不可达」 | App 没走 VPN。`adb shell ping` 的结果**不能**作参考（shell 不在 VPN 分流名单里） |
| 「目标拒绝连接」 | Windows 未启用远程桌面，或端口不对 |
| 键盘部分键无效 | 扩展键（方向键等）需要 `VK_EXT_KEY` 标志，见 `KeyMap.java` |

## 许可证

本项目源码采用 **GPLv2-or-later**（见 [LICENSE](LICENSE)）。

之所以不是 MIT：macOS 屏幕共享依赖 LibVNCClient，该库只有 GPLv2-or-later 一种授权，
上游明确说明链接即构成衍生作品。决策记录见
[ADR-0006](docs/adr/0006-gpl-due-to-libvncclient.md)。

构建时拉取的第三方依赖（FreeRDP / OpenSSL / uriparser 等）及其许可证义务，
见 [THIRD-PARTY-NOTICES.md](THIRD-PARTY-NOTICES.md)。

本仓库**不提供 release 产物**，仅提供源码与构建脚本。

## macOS 屏幕共享

Mac 端需手动开启「系统设置 → 通用 → 共享 → 屏幕共享」，并允许 VPN 网段访问 5900 端口。

App 内选择协议 VNC，填写 Mac 的 VPN 内网地址即可。详细边界见
[docs/mac-vnc.md](docs/mac-vnc.md)。

## 文档

- [产品边界与验收标准](docs/product-scope-v1.md)
- [FreeRDP 集成与联调记录](docs/freerdp-integration.md)
- [设备探测记录](docs/device-probe-xiaomi15.md)
- [架构决策记录](docs/adr/)
- [术语表](GLOSSARY.md)
