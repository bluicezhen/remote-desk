# 桌面位图与软件光标分成两个 View 渲染

Status: accepted

最初把远程桌面位图和软件光标画在同一个 View 里。实测蓝牙鼠标明显卡顿：Presentation 窗口是硬件加速的，native 写入过的 `Bitmap` 会使其 GL 纹理失效，因此**任何一次重绘都会把整张 1920×1080 位图（约 8MB）重新上传 GPU**。指针每移动一次就触发一次全量上传，卡顿不可避免。现在拆成两层：`DesktopView` 只画位图、按 RDP 脏矩形重绘；`CursorView` 只画光标、按光标前后两个小矩形重绘。指针移动完全不触碰桌面位图。

## Consequences

- 光标层必须是独立 View，不能与位图共用一个 `onDraw`，否则优化失效。
- 桌面层的 `srcRect` 必须根据当前 `Canvas` 裁剪区反推，否则只需重绘一小块时会把整图重绘；漏掉这一步曾导致整屏黑屏（空 `srcRect`）。
- 1:1 缩放下关闭 `setFilterBitmap`，省一次重采样。
