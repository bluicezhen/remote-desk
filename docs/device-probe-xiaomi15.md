# 小米 15（Android 17 / HyperOS 4）副屏能力探测记录

探测时间：2026-12-01
连接方式：USB（adb 37.0.1，macOS 26.6.2 arm64）

## 设备信息

| 项 | 值 |
|---|---|
| 型号 | 24129PN74C（内部代号 `dada`，小米 15） |
| Android 版本 | 17 |
| API level | 37 |
| HyperOS | OS4.0.4.0.XOCCNXM / OS4.0 |
| 主屏分辨率 | 1200 × 2670 |
| density | 520 dpi |
| ABI | arm64-v8a |
| build type | user（零售版） |

## 关键结论：系统层能力齐全

`pm list features` 输出中包含：

```
feature:android.software.activities_on_secondary_displays
feature:android.software.freeform_window_management
feature:android.software.picture_in_picture
```

- `android.software.activities_on_secondary_displays`（`PackageManager.FEATURE_ACTIVITIES_ON_SECONDARY_DISPLAYS`）
  → 系统声明支持把 Activity 启动到副屏。这是整个方案最关键的绿灯。
- `android.software.freeform_window_management`
  → 支持自由窗口（桌面模式所需的窗口形态）。

其他佐证：

```
$ adb shell am supports-multiwindow
true

$ adb shell dumpsys window displays
Display: mDisplayId=0 (organized)
  init=1200x2670 520dpi mMinSizeOfResizeableTaskDp=200 ...

$ adb shell settings list global | grep -i desktop
force_desktop_mode_on_external_displays=0
```

`mMinSizeOfResizeableTaskDp=200` 说明 resizeable task 的最小尺寸机制存在；
`force_desktop_mode_on_external_displays` 这个 AOSP 的 `Settings.Global.FORCE_DESKTOP_MODE_ON_EXTERNAL_DISPLAYS`
在设备上存在（当前为 0），说明系统保留了"外接屏强制桌面模式"的代码路径。

## 当前显示器状态

未接外接显示时只有一块屏：

```
$ adb shell dumpsys display | grep -oE "mDisplayId=[0-9]+" | sort -u
mDisplayId=0
```

## 受阻项：无法用 adb 模拟副屏

原本计划用 AOSP 的经典做法造一块假副屏：

```bash
adb shell settings put global overlay_display_devices "1920x1080/240"
```

被 HyperOS 拦截：

```
java.lang.SecurityException: Permission denial, must have one of: [android.permission.WRITE_SECURE_SETTINGS]
```

并且 shell 对三个 settings 命名空间都没有写权限：

- `settings put system` → 缺少 `android.permission.WRITE_SETTINGS`
- `settings put secure` / `settings put global` → 缺少 `android.permission.WRITE_SECURE_SETTINGS`
- `pm grant com.android.shell android.permission.WRITE_SECURE_SETTINGS` → 缺少 `GRANT_RUNTIME_PERMISSIONS`

结论：**HyperOS 收紧了个 adb 的 settings 写入能力**，无法通过 adb 制造虚拟副屏、
也无法通过 adb 把 `force_desktop_mode_on_external_displays` 打开。

这不影响自研 App 用公开 API（`Presentation` / `setLaunchDisplayId`）做事，
只影响"用 adb 快速伪造副屏做验证"这一点。

## 不存在三星 DeX 式桌面模式

扫描到的相关组件：

- `com.miui.mishare.connectivity`（小米妙享，版本 5.5.0，用途是投屏/互传，不是桌面模式）
- `com.qualcomm.wfd.service`（Wi-Fi Display / Miracast 服务）
- `com.miui.screenrecorder`（录屏）

没有发现任何 `*desktop*` / `*pc_mode*` 形态的桌面模式 APK 或 Activity。
与预期一致：小米没有对标 DeX / Pixel 桌面模式的成品。

## 输入子系统线索

`dumpsys input` 中出现：

```
mTapTouchPad: 1
mTouchpadNaturalScroll: 1
mIsTouchPadSharing: 0
TouchpadInfo: ...
mIsUsingMagicPointer: 0
Pointer Speed: 0
```

说明系统输入栈里存在触摸板（touchpad）相关逻辑，主要是给平板/外接触控板场景用的。
对我们的"手机当触控板"方案不构成阻碍 —— 我们的触控板是自己 UI 层采集手势，
不依赖这部分系统实现。

## 下一步：必须接真实外接显示器

`overlay_display_devices` 这条路被 ROM 堵死，所以只剩真机外接验证：

1. USB-C → HDMI 转接 → 显示器 / AR 眼镜；
2. 重复 `adb shell dumpsys display`，看是否出现新的 `mDisplayId`；
3. 若出现独立 Display，跑 `am start --display <id>` 看第三方 App 能否落到副屏；
4. 若只出现镜像（DisplayInfo 参数与主屏一致、无 `FLAG_OWN_DISPLAY_GROUP`），
   则必须转为"远程桌面全屏 + 手机当触控板"的形态。

注意：无线投屏（Miracast / Cast）一定是镜像语义，测不出独立副屏，只能用有线。

---

# 第二阶段：接入 RayNeo 眼镜（2026-12-01 17:49）

连接方式：无线 adb（USB-C 口让给眼镜）
- 手机 IP：`10.144.102.93`
- 配对：`adb pair 10.144.102.93:44371 <code>` → 成功
- 连接：`adb connect 10.144.102.93:33709` → 成功
- 注意：无线调试主端口每次开关会变，配对关系持久

## 眼镜被识别为独立外部 Display

```
DisplayDeviceInfo{"SmartGlasses"
  uniqueId="local:4634323062092133141"
  1920 x 1080, 60Hz / 120Hz 两档
  density 100 (50.8 x 50.8 dpi)
  type EXTERNAL, touch EXTERNAL
  FLAG_ALLOWED_TO_BE_DEFAULT_DISPLAY
  FLAG_PRESENTATION          ← 可作为 Presentation 目标
  FLAG_TRUSTED
  无 FLAG_SECURE
  无 FLAG_OWN_DISPLAY_GROUP
  deviceProductInfo: name=SmartGlasses, manufacturerPnpId=TCL,
                     productId=980, manufactureDate=2025-W40
```

DisplayInfo：

```
displayId 13, displayGroupId 0, layerStack 13
canHostTasks = false        ← 不能承载 Activity/Task
```

显示器枚举：`mDisplayId=0`（内置屏）、`mDisplayId=13`（眼镜）

HWC 层面确认两块物理屏：

```
Display 4630946682710401939 (HWC display 0): port=147 pnpId=QCM displayName=""
Display 4634323062092133141 (HWC display 1): port=21 pnpId=TCL displayName="SmartGlasses"
```

## 当前是镜像模式（关键）

`dumpsys display` 中：

```
mMirrorBuiltInDisplaySetting=true
```

SurfaceFlinger 中 display 13 的 layer stack 全是主屏 layer 的镜像副本：

```
LayerStack=13
  Layer [127 mirrored from 126243,] VRI-#127
  Layer [96 mirrored from 126243,] VRI-StatusBar#96
  Layer [126533 mirrored from 126243,] VRI-com.android.settings/...SubSettings#126533
```

对应 secure settings：

```
mirror_built_in_display=1
cast_mode=0
mirror_switch=0
mirror_hid_device_opened=0
mirrorServiceData=[12, -35, -1, -2]
```

小米镜像服务在跑：

```
ServiceRecord{... com.xiaomi.mirror/.MainService c:com.xiaomi.mirror}  (uid 1000)
```

## 三条 adb 路径全部被堵死

| 尝试 | 结果 |
|---|---|
| `settings put secure mirror_built_in_display 0` | `SecurityException: WRITE_SECURE_SETTINGS` |
| `am start --display 13 -n ...` | `SecurityException: Permission Denial ... launchDisplayId=13`（SafeActivityOptions.checkPermissions） |
| `screencap -d 13` | `Display Id '13' is not valid` |
| `pm grant com.android.shell WRITE_SECURE_SETTINGS` | `GRANT_RUNTIME_PERMISSIONS` 被拒 |

系统是零售版，无 root 可能：

```
ro.build.type = user
ro.debuggable = 0
ro.secure = 1
```

`dumpsys activity activities` 显示所有 Task 都在 `Display #0`，眼镜上没有任务（与 `canHostTasks=false` 一致）。

## 设备上已装的眼镜厂商应用

```
com.rayneo.venus.pub      RayNeo Venus（Flutter）
com.tcl.xrmanager.main    TCL XR Manager（Flutter）
  action: com.tcl.xr.aries.action.LAUNCHER_MAIN
```

均为普通应用，未发现扩展屏 / 桌面模式能力。

## 推论

1. **眼镜是真正的独立 Display（有自己的 layerStack 13、FLAG_PRESENTATION、FLAG_TRUSTED）**，
   这一点对 `Presentation` 方案是必要条件，已满足。
2. **`canHostTasks=false`** 意味着无法把第三方 Activity/Task 启动到眼镜，
   "本地桌面模式（在眼镜上跑 Obsidian 等原生 App）"这条路在当前 ROM 下走不通。
3. **镜像不影响自绘**：即使处于镜像模式，display 13 仍有自己的 layer stack，
   自研 App 若在其上放一个全屏不透明 `Presentation`，理论上可以盖住镜像内容。
   这是当前唯一还没验证、但决定成败的一步 —— 必须用自研 APK 验证。
4. 若 `Presentation` 可用，则"手机触控板 + 眼镜显示远程桌面（RDP/VNC）"方案立即成立，
   因为它只需要在眼镜上渲染**自己**的画面，不需要承载第三方 App。

---

# 第三阶段：自研 APK 实测（2026-12-01 18:06）

工具链：不走 Gradle，手工 `aapt2 + javac + d8 + zipalign + apksigner`。
SDK 通过腾讯镜像安装（`dl.google.com` 在本机被墙）：

```
SDK_TEST_BASE_URL=https://mirrors.cloud.tencent.com/AndroidSDK/
sdkmanager --sdk_root=<workspace>/.android-sdk --install \
  platform-tools build-tools;36.0.0 platforms;android-36
```

源码：[probe/](../probe/)，构建产物 `probe/build/probe.apk`（16KB）。

## 实测结果

| 验证项 | 结果 |
|---|---|
| App 枚举到眼镜 Display | ✅ id=13, 1920x1080, 100dpi, PRESENTATION=true |
| 在眼镜上创建 Presentation | ✅ `presentation.show() succeeded on display 13` |
| 全屏覆盖 | ✅ 窗口 frame=[0,0-1920,1080]，`canOccludePresentation=true` |
| **能否盖住系统镜像** | ✅ **能** —— 用户观察：手机镜像不再可见 |
| 画面朝向 | ⚠️ 初始旋转 90°，设置 `screenOrientation=LANDSCAPE` 后修正 |
| 眼镜输入视口 | ✅ `Viewport EXTERNAL: displayId=13, logicalFrame=[0,0,1920,1080], isActive=[1]` |
| **系统鼠标指针跨屏** | ❌ **不会** —— 指针留在主屏 |

### 鼠标指针的确认结论

用户实测：接鼠标后指针出现在**主屏**，不进眼镜窗口。

系统侧证据：

```
CursorStatesByDisplay:            (空)
MousePointerControllers:          (空)
```

即系统未为 display 13 创建任何指针控制器。**系统指针不会跨 display 路由。**

→ 产品必须自绘软件光标，把主屏上捕获到的鼠标/触控板事件映射为眼镜上的光标位置。

## 结论矩阵（最终）

| 能力 | 结论 |
|---|---|
| 眼镜作为独立 Display 渲染自研界面 | ✅ 可行 |
| 自研全屏 Presentation 覆盖系统镜像 | ✅ 可行，**无需关闭镜像** |
| 手机主屏作为触控板驱动眼镜内容 | ✅ 可行（应用内事件传递） |
| 在眼镜上承载第三方 App | ❌ `canHostTasks=false` |
| 系统鼠标指针进入眼镜 | ❌ 系统不支持跨屏 |
| 软件光标 | ✅ 必须自绘 |

## 由此确定的产品形态

```
手机主屏                      AR 眼镜（display 13）
┌──────────────┐            ┌──────────────────────┐
│ 触控板 + 键盘 │  ────────► │ 全屏 Presentation     │
│ 鼠标事件      │  逻辑事件   │ ├ 自绘内容            │
└──────────────┘            │ └ 软件光标            │
                            └──────────────────────┘
```

- 不依赖系统镜像开关
- 不依赖输入注入权限
- 不需要 root
- 全部走公开 API（DisplayManager + Presentation）

内容可以是自研大屏 UI，也可以是 RDP/VNC 远程桌面画面。

---

# 第四阶段：输入链路实测通过（2026-12-01 18:08）

原型加入软件光标后实测：

| 输入 | 事件来源 | 结果 |
|---|---|---|
| 手指在触控板滑动 | `MotionEvent` ACTION_MOVE | ✅ 眼镜光标跟动 |
| 手指轻点 | ACTION_UP 位移 < 12px | ✅ `PAD tap -> click on glasses` |
| 物理鼠标移动 | `source=0x2002` (SOURCE_MOUSE) ACTION_HOVER_MOVE | ✅ 1619 次事件，光标跟动 |
| 物理鼠标滚轮 | `onGenericMotionEvent` AXIS_VSCROLL | ✅ 事件已接通 |

关键日志：

```
I PROBE : PAD-HOVER action=7 x=587.0029 y=761.61914 source=0x2002
I PROBE : PAD tap -> click on glasses
```

## 技术风险清单（已全部关闭）

1. ~~眼镜会不会只是镜像、拿不到独立 Display~~ → 是独立 Display，id=13
2. ~~App 能不能往眼镜上渲染~~ → Presentation 成功
3. ~~镜像层会不会挡住自绘内容~~ → 全屏不透明窗口可完全覆盖
4. ~~输入能不能驱动眼镜内容~~ → 触控/鼠标/滚轮全部打通
5. ~~系统指针能不能跨屏~~ → 不能，用软件光标替代（已验证可行）

剩余工作只在于内容本身：把远程桌面（RDP/VNC）或自研大屏 UI 渲染进那块 Surface。
