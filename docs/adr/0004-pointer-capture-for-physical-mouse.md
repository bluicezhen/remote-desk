# 物理鼠标用 Pointer Capture，不用绝对坐标 hover

Status: accepted

物理鼠标最初走的是 `onHoverEvent`，用系统指针的绝对位置换算成相对位移。实测发现鼠标移到手机主屏边缘后就无法继续移动——系统指针到达屏幕边界后不再投递 hover 事件，而远程光标离远程桌面边缘还很远，用户必须大幅晃动鼠标才能"解锁"。改用 `requestPointerCapture()`：捕获后系统指针被隐藏，鼠标变成无限行程的相对位移源，边缘卡死问题消失。

## Consequences

- 连接期间物理鼠标被完全接管：系统指针隐藏、鼠标点击不再作用于手机 UI。这是期望行为，触屏仍可正常操作手机界面。
- 断开连接时必须 `releasePointerCapture()`，否则系统指针不会恢复。
- 捕获模式下事件模型与普通模式不同：按键通过 `ACTION_BUTTON_PRESS`（11）和 `ACTION_BUTTON_RELEASE`（12）投递，按键信息在 `getActionButton()` 与 `getButtonState()` 上。此前把 `ACTION_DOWN` 一律当左键，导致右键失效。
- 按键状态改由 `buttonState` 的差异驱动，不再依赖具体 action 值——不同鼠标/ROM 上报的 action 组合不一致。
