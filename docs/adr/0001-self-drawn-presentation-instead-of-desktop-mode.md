# 用自绘 Presentation 承载眼镜画面，不用 Android 桌面模式

Status: accepted

小米 15 的 HyperOS 会把主屏镜像到外接 AR 眼镜，且眼镜屏 `canHostTasks=false`，无法承载第三方 Activity；同时普通 App 无法用 adb 或运行时接口关闭镜像（`WRITE_SECURE_SETTINGS` 不可得，设备为 `user` 构建、无 root）。实测发现眼镜屏有自己的 layer stack，在其上挂一个全屏不透明的 `Presentation` 可以完全覆盖镜像内容。因此第一版采用"自绘全屏 `Presentation` + 应用内逻辑事件"的路线，放弃"让 Android 把第三方 App 显示到副屏"的桌面模式路线。

## Considered Options

- **强制关闭镜像后启动第三方 Activity**：需要 `WRITE_SECURE_SETTINGS` 与 `canHostTasks=true`，两者在本设备上都拿不到。
- **AccessibilityService 注入手势**：需要用户手动开启无障碍服务，只有手势语义，不是完整指针控制。
- **自绘 Presentation**：只用公开 API，无需任何特权，已验证可覆盖镜像。

## Consequences

- 眼镜上能显示的内容完全由本 App 决定，天然不支持第三方 App —— 这是被接受的产品边界，不是缺陷。
- 远程桌面的像素是我们自己渲染的，因此"画面内容"与"输入语义"都可以完全自控。
- 若未来某个 ROM 版本改为不镜像（独立扩展模式），本方案仍然成立，只是覆盖镜像这一步变得不必要。
