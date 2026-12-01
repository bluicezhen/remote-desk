# FreeRDP 集成与许可证记录

关联决策：[ADR-0003](./adr/0003-freerdp-as-rdp-stack.md)

## 版本

| 项 | 值 |
|---|---|
| 上游仓库 | `https://github.com/FreeRDP/FreeRDP` |
| 固定点 | tag `3.34.0`（不追踪 master） |
| 许可证 | Apache-2.0 |

升级流程：改 tag → 重新构建 → 重跑 NLA/TLS 与画面渲染验证 → 更新本文件。

## 目标平台

| 项 | 值 |
|---|---|
| ABI | 仅 `arm64-v8a` |
| 最低 API | 待定（不低于 26） |
| NDK | 29.x 或 30.x（腾讯镜像可用） |
| 构建 | Gradle + CMake + NDK，关闭未使用的插件与通道 |

## 启用范围

保留：

- 图形更新（remdesk 之外的 base 图像通道）；
- 输入（pointer / keyboard）；
- NLA / CredSSP、TLS。

关闭：

- 音频（`audin` / `rdpsnd`）；
- 摄像头（`rdpecam`）；
- 打印机（`rdpdr` 的打印部分）；
- 磁盘/文件重定向（`drive`）；
- 智能卡（`smartcard`）；
- 串口；
- 剪贴板（`cliprdr`）；
- 多显示器（`disp`）；
- RemoteApp（`rail`）。

编译期通过 CMake 选项裁剪，运行期不注册对应插件。

## 许可证义务

- 保留 FreeRDP 的 `LICENSE`（Apache-2.0）与 `NOTICE`（如上游提供）；
- 对修改过的上游文件作出说明（Apache-2.0 §4(b)）；
- 随 APK 附第三方许可证清单；
- **不引入 GPLv3 代码**（如 aFreeRDP 的 Android 客户端实现），仅可作为阅读参考；
- 若使用 OpenSSL、zlib、FFmpeg 等传递依赖，需逐项记录其许可证。

## 与探针工程的关系

[probe/](../probe/) 只用于验证 Display / Presentation / 输入链路，手工 `aapt2` 构建，与 FreeRDP 无关。
正式 App 使用标准 Gradle + CMake 工程，二者不共享代码。

## 待补

- 具体的 CMake 选项清单与产物体积；
- NDK 版本锁定值；
- 第三方许可证清单文件位置。

---

## 原生构建记录（2026-12-01）

### 环境

| 项 | 值 |
|---|---|
| FreeRDP | `3.34.0`（浅克隆 tag） |
| NDK | `27.1.12297006` |
| CMake | `3.22.1`（来自 Android SDK，非 Homebrew） |
| 生成器 | Unix Makefiles（本机无 Ninja） |
| ABI | `arm64-v8a` |
| `ANDROID_PLATFORM` | `android-26` |

本机 `dl.google.com` 不通，SDK/NDK/CMake 全部经腾讯镜像安装：

```
SDK_TEST_BASE_URL=https://mirrors.cloud.tencent.com/AndroidSDK/
```

本机无 `pkg-config`，用一个最小 shim（`.tools/pkg-config`）满足 `find_package(PkgConfig)`；
所有真实依赖由 superbuild 通过 `CMAKE_PREFIX_PATH` 提供，OpenSSL 走 CMake 自带 `FindOpenSSL`。

### 编译选项（最小集）

```
-DWITH_OPENSSL=ON -DWITH_CJSON=OFF -DWITH_OPENH264=OFF -DWITH_OPUS=OFF
-DWITH_PNG=OFF -DWITH_WEBP=OFF -DWITH_JPEG=OFF -DWITH_FFMPEG=OFF
```

关闭 FFmpeg 意味着暂时没有 H.264 解码，`freerdp_has_h264()` 返回 false，服务端会退回位图路径。
后续若弱网体验不足再打开 FFmpeg 并重新验证。

### 产物

输出到 `third_party/FreeRDP/client/Android/Studio/freeRDPCore/src/main/jniLibs/arm64-v8a/`：

| 文件 | 大小 |
|---|---|
| `libfreerdp-android.so`（JNI 模块） | 470K |
| `libfreerdp3.so` | 13M |
| `libfreerdp-client3.so` | 3.7M |
| `libwinpr3.so` | 4.8M |
| `libcrypto.so` / `libssl.so` | 6.3M / 1.2M |
| `liburiparser.so` | 580K |
| `legacy.so`（OpenSSL legacy provider） | 161K |

架构校验：`ELF 64-bit LSB shared object, ARM aarch64` ✅

### JNI 能力（来自 `LibFreeRDP.java`）

渲染与输入原语齐全：

```
freerdp_update_graphics(inst, Bitmap, x, y, w, h, stride)   帧缓冲 → Bitmap
freerdp_send_cursor_event(x, y, flags)                      鼠标
freerdp_send_key_event / send_unicodekey_event              键盘
freerdp_send_monitor_layout(width, height)                  分辨率
freerdp_get_last_error_string(inst)                         错误分类
```

原生回调：`OnConnectionSuccess / OnConnectionFailure / OnDisconnected / OnReconnecting /
OnSettingsChanged / OnGraphicsUpdate / OnGraphicsResize / OnPointerSet / OnPointerSetNull`。

## 许可证风险（重要）

`client/Android/Studio/freeRDPCore/.../services/LibFreeRDP.java` 的头部声明是
**Mozilla Public License 2.0**，不是 Apache-2.0。

该文件还与 FreeRDP 自带的 Android 应用强耦合：

| 依赖类 | 引用次数 |
|---|---|
| `GlobalApp` | 21 |
| `SessionState` | 21 |
| `BookmarkBase` | 9 |
| `ApplicationSettingsActivity` | 5 |
| `androidx.collection.LongSparseArray` | 2 |

两条路：

1. **直接复用** `LibFreeRDP.java` 及其依赖的应用类 —— 快，但要拉入大半个 FreeRDP Android 客户端，
   并承担 MPL-2.0 的文件级义务（保留声明、公开被修改文件的源码）。
2. **自写薄的 JNI 包装类**，放在同一个包名下（`com.freerdp.freerdpcore.services.LibFreeRDP`），
   只声明需要的 native 方法与回调 —— 无 MPL 代码，但必须严格对齐原生侧的 JNI 契约。

> 尚未决定，等待确认。

## 待补

- CMake 选项清单的最终形态与产物体积控制；
- 第三方许可证清单文件位置；
- FFmpeg 是否纳入。

---

## 真机联调记录（2026-12-01 20:20）

### 结果：RDP 协议栈在小米 15 上跑通

```
preflight OK 192.168.50.194:3389
onPreConnect
onSettingsChanged 1920x1080 bpp=32
onConnectionSuccess
framebuffer allocated 1920x1080
graphics: 102 updates, fb=1920x1080
```

NLA/TLS 握手成功、1920×1080 帧缓冲建立、持续收到图形更新。
（无 H.264，走 `/gdi:sw` 软件路径。）

### 联调中踩到的四个坑

这四个都源于"自写薄包装"必须自己满足的隐式契约，上游 `LibFreeRDP.java` 里有对应代码但不读源码看不出来。

#### 坑 1：`UnsatisfiedLinkError: libfreerdp-android.so not found`

CMake superbuild 把 `libfreerdp-android.so` 输出到构建目录，而其余依赖被安装到
`freeRDPCore/src/main/jniLibs/arm64-v8a/`。打包脚本只取了 jniLibs，漏掉了 JNI 模块本身。

修复：构建后把 `libfreerdp-android.so` 复制进 jniLibs。

#### 坑 2：无眼镜时点击连接 → NullPointerException

加入无头调试分支时，`presentation` 可能为 null，但 `setOnDismissListener` 在 null 判断之前调用。

修复：先判空再使用。

> 这条正好命中验收标准"眼镜断开时不崩溃"。真实使用中眼镜没插好就会触发。

#### 坑 3：SIGSEGV in `winpr_jni_attach_thread`

```
#00 libwinpr3.so (winpr_jni_attach_thread+36)
#01 libwinpr3.so (convert+72)
#02 libwinpr3.so (ConvertUtf8NToWChar+88)
#03 libfreerdp3.so (init_app_details+112)
#05 libfreerdp3.so (freerdp_getApplicationDetailsVendor+40)
```

`libwinpr3.so` 的 `JNI_OnLoad` 才设置 `jniVm`，而 JNI_OnLoad 只在该库被
`System.loadLibrary` **显式加载**时触发；作为 `DT_NEEDED` 依赖被链接器带进来时不会执行。
Release 构建下 `WINPR_ASSERT(jniVm)` 被编译掉，于是空指针解引用。

修复：在包装类的 static 块里按依赖顺序显式加载：

```java
System.loadLibrary("winpr3");
System.loadLibrary("freerdp3");
System.loadLibrary("freerdp-client3");
System.loadLibrary("freerdp-android");
```

#### 坑 4：`Missing hostname, can not connect to nullptr target`

FreeRDP 命令行解析会**跳过 `argv[0]`**（约定为程序名）。参数数组缺少这个占位，
导致第一个真实参数 `/v:...` 被当成程序名丢弃。

修复：

```java
String[] args = {
    "RemoteDesk",          // argv[0]，必须是程序名占位
    "/v:" + host,
    "/port:" + port,       // 端口是独立参数，不要写成 /v:host:port
    ...
};
```

### 另一个产品级发现：VPN 可达性无法用 adb 验证

企业 VPN 常按**应用**分流（WireGuard per-app）。此时：

```
ip route get 192.168.50.194 uid 10410   → dev tun0        （App 的 UID，路由存在）
ip route get 192.168.50.194 uid 2000    → via rmnet_data2 （adb shell，走 4G）
freerdp_tcp_connect                     → No route to host（App 实际拿不到路由）
```

`adb shell ping` 的结果对 App 的真实可达性**没有参考价值**。
App 必须自己做连通性判断，并给出准确归因。

对应实现：连接前先做 4 秒 TCP 预检，区分
DNS 失败 / 路由不可达 / 端口拒绝 / 超时，再进入 RDP 握手。

---

## 方向键失效：扩展键标志（2026-12-01）

### 现象

字母、F1–F12、Ctrl+C 全部正常，唯独方向键、Home/End/PageUp/PageDown、Insert/Delete 无反应。

### 排查过程

一度怀疑键盘 Mac 模式、焦点被抢、事件未送达。逐层加日志后确认：

```
21:35:34  state -> CONNECTED
21:35:42  KEY keycode=19 (KEYCODE_DPAD_UP) vk=38 down=true
```

**事件送达、VK 码正确、也发给了 FreeRDP**，问题在最后一步。

### 根因

WinPR 的 VK→扫描码查找分两张表：

```c
DWORD codeIndex = vkcode & 0xFF;
if (vkcode & KBDEXT)                                   // 0x100
    return get_scancodes(codeIndex, map->kbdext, ...);  // 扩展键表
return get_scancodes(codeIndex, map->normal, ...);      // 普通键表
```

`VK_UP`(0x26) 只存在于 **kbdext** 表；普通表里下标 `0x48` 是 `VK_NUMPAD8`。
传裸 `VK_UP` 会查普通表 → 查不到 → 返回 0 → 发出的扫描码为 0 → 远程端无反应。

上游 `KeyboardMapper` 的写法印证了这个约定：

```java
final static int VK_EXT_KEY = 0x00000100;
keymapAndroid[KeyEvent.KEYCODE_DPAD_UP]     = VK_UP | VK_EXT_KEY;
keymapAndroid[KeyEvent.KEYCODE_MOVE_HOME]   = VK_HOME | VK_EXT_KEY;
keymapAndroid[KeyEvent.KEYCODE_PAGE_UP]     = VK_PRIOR | VK_EXT_KEY;
keymapAndroid[KeyEvent.KEYCODE_FORWARD_DEL] = VK_DELETE | VK_EXT_KEY;
```

### 修复

`KeyMap` 中为以下键加 `| 0x100`：

- 方向键 ↑ ↓ ← →
- Home、End、PageUp、PageDown
- Insert、Delete
- 小键盘 Enter

### 教训

**字母键能用不代表键盘链路正确。** 普通表里的键（字母、数字、F 区、标点）天然可用，
扩展键（方向、导航、编辑键）必须额外标记。只测字母会漏掉整类缺陷。
