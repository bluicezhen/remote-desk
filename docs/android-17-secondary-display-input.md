# Android 17：副屏应用与主屏触控板可行性

## 结论

可以实现“副屏显示应用 + 主屏显示触控板 UI”的产品形态；但普通第三方应用不能把主屏触摸直接伪装成另一个显示器上、另一个应用的系统触摸/鼠标输入，也不能公开 API 强制把物理鼠标指针移动到副屏。若应用本身控制副屏内容，可在应用内部完成坐标映射和交互；若要求控制任意第三方应用，需要系统/特权集成、设备厂商支持，或有限的 AccessibilityService 方案。

## 相关官方资料

- 多显示器设计与 Activity 启动：<https://developer.android.com/develop/ui/views/layout/multi-window/multi-display>
- Presentation API：<https://developer.android.com/reference/android/app/Presentation>
- ActivityOptions.setLaunchDisplayId：<https://developer.android.com/reference/android/app/ActivityOptions#setLaunchDisplayId(int)>
- DisplayManager：<https://developer.android.com/reference/android/hardware/display/DisplayManager>
- AccessibilityService.dispatchGesture：<https://developer.android.com/reference/android/accessibilityservice/AccessibilityService#dispatchGesture(android.accessibilityservice.GestureDescription,android.accessibilityservice.AccessibilityService.GestureResultCallback,android.os.Handler)>
- Android 多显示器输入架构（AOSP）：<https://source.android.com/docs/core/display/multi_display/input-routing>

## 推荐架构

1. 用 DisplayManager 枚举可用副屏，监听 DisplayListener；对外接物理显示器使用 Presentation 或将 Activity 以目标 display ID 启动。
2. 副屏 Activity 绘制目标应用/自有内容，并记录副屏 logical width、height、density、rotation 与 insets。
3. 主屏 Activity 绘制触控板；将触摸增量、拖动、点击、滚轮转换为副屏坐标或应用命令。
4. 如果副屏内容是自有应用，直接调用共享控制器或在副屏 View/Compose 层消费事件，不走系统输入注入。
5. 鼠标若只是操作自有副屏界面，可在副屏界面中绘制软件光标并处理鼠标事件；这不等同于系统鼠标指针。

## 边界

- `Presentation`/多显示器 Activity 负责“在哪个显示器渲染”，不授予跨应用输入注入权限。
- `AccessibilityService.dispatchGesture` 需要用户显式启用无障碍服务，适合辅助功能语义操作；它不是可靠的通用跨显示器鼠标驱动，目标显示器/窗口支持需按 Android 版本和设备验证。API 30+ 的 `GestureDescription.Builder.setDisplayId()` 可指定手势显示器，但仍然只是无障碍手势语义，不是相对鼠标/悬停输入。服务需声明 `android.permission.BIND_ACCESSIBILITY_SERVICE`、提供 accessibility-service 元数据，并启用 `android:canPerformGestures="true"`；用户还必须在系统设置中手动启用服务。
- `InputManager.injectInputEvent` 等输入注入能力属于隐藏/受保护接口；AOSP 中 `INJECT_EVENTS` 是 `signature|privileged` 权限，普通应用不能依靠反射绕过权限。系统签名应用、root、定制 ROM 或厂商服务可采用更深的输入路由方案。
- `Instrumentation.sendPointerSync()` 是测试/Instrumentation 能力，不应作为正式应用的输入注入方案。
- `DisplayManager.createVirtualDisplay()` 创建的是由 Surface 支持的虚拟显示，不会把物理副屏变成普通应用可任意注入输入的目标；MediaProjection 虚拟显示也主要用于投影/捕获。
- 物理鼠标指针由系统输入/窗口管理器管理。普通应用通常只能接收自己窗口获得焦点时的鼠标事件，不能公开地把指针“搬到”指定副屏。
