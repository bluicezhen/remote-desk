# 第一版产品边界与验收标准

状态：已确认
确认日期：2026-12-01
设备基线：小米 15（24129PN74C / `dada`），Android 17 / API 37，HyperOS OS4.0.4.0.XOCCNXM；AR 眼镜（TCL EDID，`SmartGlasses`，1920×1080）

## 一句话定义

第一版是一个**个人侧载的远程桌面终端**：手机主屏当触控板和键盘，AR 眼镜显示远程 Windows 桌面，网络走手机已有的系统 VPN。

它不是 Android 桌面模式，也不是让第三方 App 跑到眼镜上的方案。

## 已验证的硬件前提

以下能力都在真机上验证通过，是本方案成立的基础（详见 [device-probe-xiaomi15.md](./device-probe-xiaomi15.md)）：

| 前提 | 状态 |
|---|---|
| 眼镜被识别为独立外部 Display（`displayId=13`，`FLAG_PRESENTATION`） | ✅ |
| App 可在眼镜上创建全屏 `Presentation` | ✅ |
| 全屏不透明窗口可覆盖 ROM 的系统镜像 | ✅ |
| 触控板/物理鼠标可驱动眼镜上的自绘内容 | ✅ |
| 眼镜有独立输入视口（`Viewport EXTERNAL: isActive=1`） | ✅ |
| 系统鼠标指针跨屏 | ❌ 不支持，用软件光标替代 |
| 在眼镜上承载第三方 Activity | ❌ `canHostTasks=false`，不做 |

## 做

### 连接

- Windows RDP，基于 FreeRDP；
- NLA / CredSSP + TLS；
- 用户名 + 密码 + 可选域名；
- 单个连接目标，地址/端口/用户名可在配置页维护；
- 密码仅在本次连接期间驻留内存，断开即清除；
- 未知或自签名 TLS 证书需用户显式确认；
- 连接失败时给出分类错误与下一步建议，底层错误码进本地调试日志。

### 网络

- 复用手机系统已有的 VPN；
- VPN 中断与普通网络中断统一视为“网络断开”，App 不感知企业 VPN 内部状态；
- 不内置 VPN、不做 NAT 穿透、不做公网中继。

### 显示

- `DisplayManager` 枚举外部屏，`Presentation` 在眼镜上承载远程画面；
- 默认 1920×1080，目标 60fps 但不承诺；
- 可降级到 1600×900 / 1280×720；
- 默认“适配屏幕”模式，另提供“原比例平移”；
- 眼镜未连接时禁止建立会话，不把远程画面回落到主屏。

### 输入

- 手指相对移动、单指左键、双指右键、长按拖动、双指滚动；
- 物理鼠标移动、左右键、滚轮；
- 蓝牙/USB 实体键盘；
- 软件光标由 App 绘制，默认居中，随相对移动更新，限制在可视区内；
- 灵敏度可调，可重置光标位置。

### 生命周期

连接顺序固定为：检测眼镜 → 主机可达性 → 建立 RDP → 创建 Presentation → 画面渲染 → 激活触控板。任一步失败都不进入“已连接”。

眼镜断开：立即停发输入 → 提示 → 最多保留 10 秒等待同一块屏恢复 → 超时断开 RDP。

网络断开：停发输入 → 保留最后一帧并显示断网态 → 最多自动重连 3 次（退避间隔）→ 失败后回到连接失败态。**重连期间绝不重放点击、按键或快捷键。**

## 不做

### 明确排除的产品方向

- 不使用 Android 桌面模式，也不实现 DeX 式桌面；
- 不在眼镜上运行第三方 Android App；
- 不控制系统鼠标指针跨屏；
- 不支持 macOS / VNC；
- 不支持其他远程协议。

### 明确关闭的 RDP 能力

音频、摄像头、打印机、磁盘与文件重定向、智能卡、串口、剪贴板重定向、多显示器、RemoteApp。

### 明确排除的体验

多主机管理、MFA、Windows Hello、企业证书登录、截图、录屏、云端同步、文件传输。

### 明确排除的工程范围

Google Play 上架、多用户分发、非 `arm64-v8a` 架构、模拟器优先兼容。

## 工程约束

- 交付物：个人侧载 APK；
- 构建：Android Gradle + CMake + NDK；
- FreeRDP 固定版本 `3.34.0`，不追 master；
- 探针工程 [probe/](../probe/) 保留为独立硬件验证工具，不演化为产品代码；
- 正式 App 重新建立会话、渲染、输入三个模块；
- 若 FreeRDP 集成受阻，允许做实验性内部版本验证体验，但 GPLv3 代码不进入最终架构；
- 保留 Apache-2.0 及第三方许可证记录。

## 验收标准

第一版完成需同时满足：

1. 手机已连系统 VPN，眼镜已接入且被识别为 Presentation Display；
2. App 打开后展示连接配置，可按配置发起连接；
3. 输入密码后成功建立 NLA/TLS RDP；
4. Windows 桌面出现在眼镜上，主屏显示触控板；
5. 手指在触控板上移动，远程鼠标随之移动；
6. 左键、右键、拖动、滚轮均生效；
7. 实体键盘可输入文字与快捷键；
8. 调整灵敏度后指针速度改变；
9. 软件光标与远程鼠标位置保持一致；
10. 拔出眼镜时给出明确提示，不崩溃、不把画面回落到主屏；
11. 网络断开时不重复发送任何输入事件；
12. 点击断开后 RDP 会话与 Presentation 均干净释放；
13. App 重启后密码不会自动回填；
14. 未产生截图、录屏、剪贴板或文件内容。

---

## 验收进度（2026-12-01 实测）

测试环境：小米 15（Android 17 / HyperOS 4）+ USB-C→HDMI 转接 + 2K 显示器（`XSN-27Q`, 2560×1440, displayId 26）+ 蓝牙键鼠 + 无线 adb（端口固定 5555）。
远程端：Windows 192.168.50.194，经 per-app WireGuard。

| # | 验收项 | 状态 | 备注 |
|---|---|---|---|
| 1 | 眼镜/外接屏识别为 Presentation Display | ✅ | `FLAG_PRESENTATION`，独立 `displayId` |
| 2 | 连接配置界面 | ✅ | 主机/端口/用户名/密码 + 灵敏度滑块 |
| 3 | NLA/TLS RDP 建连 | ✅ | 1920×1080 bpp=32 |
| 4 | 桌面显示在副屏、触控板在主屏 | ✅ | 覆盖系统镜像 |
| 5 | 触控板移动远程鼠标 | ✅ | 虚拟触控板流畅 |
| 6 | 左键 | ✅ | flags `0x9000` / `0x1000` |
| 7 | 右键 | ✅ | flags `0xa000` / `0x2000` |
| 8 | 滚轮 | ✅ | 竖向 + 横向 |
| 9 | 实体键盘输入 | ✅ | 含 F1–F12、Ctrl+C 等组合键 |
| 10 | 灵敏度可调 | ✅ | 0.5x–4.0x |
| 11 | 软件光标与远程指针同步 | ✅ | 自绘，独立图层 |
| 12 | 物理鼠标 | ✅ | 指针捕获，无边缘卡死 |
| 13 | 不闪退 | ✅ | 修复 3 处竞态后未复现 |
| 14 | 无画面闪屏 | ✅ | 修复 `srcRect` 后未复现 |

其余验收项（2026-12-01 21:40 全部通过）：

| # | 验收项 | 状态 |
|---|---|---|
| 15 | 副屏断开提示与清理 | ✅ |
| 16 | 双指点击 → 右键 | ✅ |
| 17 | 双指滚动 → 滚轮 | ✅ |
| 18 | 长按拖动 | ✅ |
| 19 | 网络中断自动重连（不重放输入） | ✅ |
| 20 | 断开后密码清空、配置保留 | ✅ |
| 21 | 方向键 / Home / End / PageUp / PageDown / Insert / Delete | ✅ |

> 第 21 项在最终验证前长期失败，根因是 WinPR 的扩展键标志，
> 详见 [freerdp-integration.md](./freerdp-integration.md) 的「方向键失效」一节。

**第一版验收完成。**

## 实测中发现并修复的缺陷

| # | 缺陷 | 根因 | 归属 |
|---|---|---|---|
| 1 | 启动即崩溃 | `libfreerdp-android.so` 未打进 APK | 构建 |
| 2 | 无眼镜时点连接崩溃 | `presentation` 为 null 时调 `setOnDismissListener` | 代码 |
| 3 | 建连即 SIGSEGV | `libwinpr3.so` 的 `JNI_OnLoad` 未执行，`jniVm` 为空 | 链接契约 |
| 4 | `Missing hostname` | `argv[0]` 必须是程序名占位 | 命令行契约 |
| 5 | 整屏黑屏只有光标 | `srcRect` 未赋值，`drawBitmap` 收到空源矩形 | 代码 |
| 6 | 键盘输入进密码框 | 连接后焦点仍在 `EditText`，条件判断使其永不转发 | 代码 |
| 7 | 鼠标边缘卡死 | 绝对坐标 hover 受主屏边界限制 | 设计 |
| 8 | 鼠标明显卡顿 | 硬件加速下每帧重传整张位图纹理 | 设计 |
| 9 | 右键失效 | 捕获模式按键走 `ACTION_BUTTON_PRESS/RELEASE`，且需读 `buttonState` | 代码 |
| 10 | 随机闪退 | `freerdp_free` 早于 `freerdp_disconnect` 完成 | 并发 |

前 4 项全部源于「自写薄包装」需要自行满足的隐式契约，详见 [freerdp-integration.md](./freerdp-integration.md)。
第 7、8 项已固化为 ADR：[0004](./adr/0004-pointer-capture-for-physical-mouse.md)、[0005](./adr/0005-separate-cursor-layer.md)。

---

## 加固轮（2026-12-01 21:00 起）

产品方向确认：**只做扎实当前版本，不做本地桌面模式**（用户的 Windows 支持远程唤醒，
除非家里断网/断电）。

### 代码结构重构

原 `MainActivity` 单文件 709 行，职责混杂。拆分为：

| 文件 | 职责 | 行数 |
|---|---|---|
| `RemoteSession.java` | 会话状态机、重连、帧缓冲、native 回调调度 | 532 |
| `TouchPadView.java` | 触屏手势 + 物理鼠标捕获 + 长按拖动 | 321 |
| `MainActivity.java` | UI 装配、状态展示、生命周期 | ~470 |
| `DesktopPresentation.java` | 双图层渲染（桌面 / 光标） | 290 |
| `KeyMap.java` | Android keycode → Windows VK | 86 |
| `AppConfig.java` | 非敏感配置持久化 | 60 |

### 新增能力

1. **会话状态机**：`IDLE / CONNECTING / CONNECTED / RECONNECTING / CLOSING`。
   非 `CONNECTED` 状态一律拒绝输入发送，避免重连期间重放点击或按键。
   重复点连接不会再建出两个会话。
2. **断线自动重连**：最多 3 次，退避 2s / 4s / 8s。用户主动断开不触发重连。
   重连失败后回到 IDLE 并给出明确原因。
3. **长按拖动**：按住 400ms 后进入拖拽，移动期间保持左键按下，抬起时释放。
   移动超过 12px 会取消长按计时，避免正常滑动误触发。
4. **配置持久化**：主机、端口、用户名、灵敏度存入 SharedPreferences。
   **密码永不落盘**。
5. **凭据生命周期**：密码只在会话期间驻留 `RemoteSession` 内存，`teardown()` 时置空。
6. **指针捕获的统一释放**：用户断开、会话结束、外接屏拔出、Activity 销毁四条路径
   都会释放捕获，避免系统指针一直隐藏。

### 调试开关收敛

`allowheadless`（无外接屏时允许连接，仅用于验证协议栈）被 `DEBUG_ALLOW_HEADLESS`
常量约束，且只在 intent 显式传入时生效。

### 待验证（需要设备重新可用）

- 断线重连的实际表现（需拔网或关 VPN）
- 长按拖动
- 双指点击（右键）/ 双指滚动（滚轮）
- 外接屏拔出时的提示与清理
- 断开后密码清空、系统指针恢复

---

## 追加功能：临时输入面板（2026-12-03）

无实体键盘时的文字输入手段。完整设计见 [temporary-input-panel.md](./temporary-input-panel.md)。

### 实现结构

| 模块 | 职责 |
|---|---|
| `InputPanelView` | 三页面板（文字/快捷键/符号）、缓冲框、密码模式 |
| `ModifierState` | Ctrl/Alt/Shift 的锁定与按住状态 |
| `RemoteShortcut` | 预定义快捷键与 VK 常量 |
| `RemoteSession` | Unicode 文本发送、按键和弦、Unicode 支持探测 |

### 验收结果

| # | 验收项 | 状态 |
|---|---|---|
| 1 | 连接后配置区隐藏、触控板占满 | ✅ |
| 2 | 点「键盘」弹出面板，触控板缩至上方约 40% | ✅ |
| 3 | 面板打开自动聚焦输入框并弹出输入法 | ✅ |
| 4 | 输入 ASCII 文本 → 发送 → 远程收到 | ✅ |
| 5 | 输入中文 → 发送 → 远程收到 | ✅ |
| 6 | 「发送并回车」= 文本 + 远程 Enter | ✅ |
| 7 | 符号页点击插入缓冲框 | ✅ |
| 8 | Ctrl 点击锁定 → 点 A → 远程全选且 Ctrl 自动解锁 | ✅ |
| 9 | 密码模式隐藏字符、发送后清空 | ✅ |
| 10 | 面板收起清空修饰键状态 | ✅ |

### 实现中修掉的两个缺陷

| 缺陷 | 根因 |
|---|---|
| 快捷键按钮全部不可见 | 横向滚动区内使用 width=0 + weight=1，父容器 wrap_content 把宽度压成 0 |
| 修饰键按住不动无法进入临时模式 | 长按判定挂在 `ACTION_MOVE` 上，手指不动就没有事件；改为定时器 |

### 关键技术点

1. **必须传 `/kbd:unicode:on`**：`freerdp_is_unicode_input_supported()` 检查的就是这个设置，不加则 Unicode 发送静默失败。
2. **按码点遍历而非 `char`**：中文和 Emoji 是代理对，按 char 拆分会发出半个字符。
3. **修饰键原子和弦**：按下与抬起在快捷键执行时一次完成，不在远程端留下可能卡住的修饰键。
4. **换行单独走 Enter 键**：多数 Windows 应用不接受裸 `U+000A`。

---

## 追加能力：macOS 屏幕共享（VNC，2026-12-03）

在 RDP 之外增加 VNC/RFB 连接路径。设计与边界见 [mac-vnc.md](./mac-vnc.md)。

### 架构调整

`RemoteSession` 改为协议无关：状态机、重连、位图生命周期、输入坐标全部收敛在此，
协议差异由 `ProtocolClient` 隔离。

```text
RemoteSession（状态机 / 重连 / 位图 / 光标）
├── RdpProtocolClient   FreeRDP 3.34.0
└── VncProtocolClient   LibVNCClient 0.9.15
```

### 新增文件

| 文件 | 职责 |
|---|---|
| `ConnectionConfig` | 协议类型 + 连接参数 |
| `ProtocolClient` | 协议客户端接口 |
| `FrameTarget` | 协议写帧的目标缓冲抽象 |
| `RdpProtocolClient` | FreeRDP 实现（从原 RemoteSession 抽取） |
| `VncProtocolClient` | LibVNCClient 实现 + 轮询同步 |
| `VncClient` | JNI 声明与原生库加载兜底 |
| `VncKeyMap` | Android keycode → X11 KeySym，以及 VK → KeySym |
| `native/vnc_jni.c` | LibVNCClient 的 JNI 桥接，RFB 循环在 native 线程 |
| `scripts/build-libvnc.sh` | LibVNC 0.9.15 交叉编译 + JNI 链接 |

### 关键实现决定

1. **RFB 循环放 native 线程**：Java 侧轮询状态与脏标记，避免跨线程反向 JNI 回调。
2. **像素格式协商为 R/G/B 位于低 24 位**：小端存储后内存序与 `ARGB_8888` 一致，
   拷贝时一次循环完成 `dst = src | 0xFF000000`，同时补齐 alpha。
3. **VNC 文本输入受限**：RFB 无 Unicode 通道，只有 ASCII 可直接用 keysym 发送；
   中文等非 ASCII 字符会明确失败并保留缓冲，不静默丢弃。
4. **RDP 行为保持不变**：原逻辑整体搬入 `RdpProtocolClient`，仅接口适配。

### 待验证

VNC 侧需要一台开启屏幕共享且可通过 VPN 访问的 Mac 才能完成实机验收。
