# macOS 屏幕共享（VNC）设计与边界

状态：设计已确认，实现中
确认日期：2026-12-03

## 定位

在现有 Windows RDP 之外，增加一条连接到 macOS 的路径。
对用户来说，产品体验不变：手机当触控板和键盘，外接屏显示远程桌面。

变化的只有协议层：

```text
RemoteConnection
├── RdpConnection  → FreeRDP 3.34.0（Apache-2.0）
└── VncConnection  → LibVNCClient 0.9.15（GPLv2-or-later）
```

## Mac 端前提

由用户在 Mac 上手动完成，App 不自动配置：

1. 系统设置 → 通用 → 共享 → 打开「屏幕共享」；
2. 指定允许访问的用户；
3. 如使用 VNC 查看者密码，设置并记录；
4. 确认防火墙允许 VPN 网段访问 5900；
5. Mac 保持开机且不休眠。

## 连接配置

连接目标新增「协议类型」：

| 字段 | RDP | VNC |
|---|---|---|
| 协议 | RDP | VNC |
| 默认端口 | 3389 | 5900 |
| 用户名 | 必填 | 可空 |
| 密码 | 必填 | 按服务端要求 |

旧配置没有协议字段时按 RDP 处理，升级不失效。

## 首版支持范围

### 认证

- None；
- VNC Authentication（DES challenge-response）。

不支持：Apple ARD、VeNCrypt/TLS、SASL、MSLogon、Kerberos、Apple ID、MFA。
遇到不支持的认证方式时给出明确错误，不绕过系统权限、不抓取系统凭据。

### 编码

依赖 LibVNCClient 默认协商，可使用：Raw、CopyRect、Hextile、Zlib、Tight、ZRLE 等。
不专门优化厂商私有编码，不做 ContinuousUpdates。

### 画面

- 使用服务端实际 framebuffer 尺寸，**不请求改变远端分辨率**；
- Retina Mac 返回的 2× 像素 framebuffer 直接接收，再等比缩放到外接屏；
- 统一转换为 `ARGB_8888` 位图，复用现有双图层渲染与自绘光标；
- 不做 Mac 多显示器、不做双目 3D。

### 输入

与 RDP 共用同一套输入层：

虚拟触控板（相对移动、左键、双指右键、双指滚动、长按拖动）、物理鼠标（指针捕获、
三键、双轴滚轮）、实体键盘、临时输入面板。

输入坐标统一为远程 framebuffer 坐标，由协议层各自转换。

### 会话

沿用统一状态机：`IDLE / CONNECTING / CONNECTED / RECONNECTING / CLOSING`。

断线时保留最后一帧，自动重连最多 3 次（退避 2/4/8 秒），重连期间不发送输入，
重连成功后不重放任何按键、点击或文字，失败后结束会话并清除密码。

## 明确不做

- 剪贴板同步、文件传输、音频、摄像头、打印；
- Apple Remote Desktop 专有功能；
- 多用户切换、登录窗口前控制；
- Mac 睡眠/唤醒控制；
- VNC over TLS / SSH 隧道 / WebSocket；
- NAT 穿透、公网中继；
- 自动配置 Mac 屏幕录制或辅助功能权限。

网络边界仍由系统 VPN 承担。

## 首个里程碑验收

1. 通过 VPN 连接 `Mac:5900`；
2. 完成认证；
3. Mac 画面出现在外接屏；
4. 触控板移动光标；
5. 左/右键与滚轮生效；
6. 物理鼠标可用；
7. 实体键盘可用；
8. 断开不崩溃；
9. 关闭连接后密码清除。

性能不做硬性要求：VNC 弱网下可能比 RDP 慢，先保证可用，再根据实测决定是否优化编码。

## 许可证

LibVNCClient 为 GPLv2-or-later，项目整体因此改为 GPLv2-or-later，
详见 [ADR-0006](adr/0006-gpl-due-to-libvncclient.md)。
