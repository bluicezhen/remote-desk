# 因为 LibVNCClient 是 GPL，项目整体改为 GPLv2-or-later

Status: accepted

项目原本采用 MIT。加入 macOS 屏幕共享（VNC）支持时，需要链接一个 RFB 协议栈。
LibVNCClient 是唯一成熟的 C 库实现，但它是 **GPLv2-or-later**，且上游在 README 的
法律问答中明确表示：仅通过链接使用该库，程序即构成衍生作品，没有 LGPL 版本，也没有链接例外。
因此项目整体许可证改为 GPLv2-or-later。

## Considered Options

- **保持 MIT，自己实现 RFB 客户端**：需要自行处理 DES 认证、Tight/ZRLE 编码、
  cursor 伪编码、NewFBSize 等；工作量与本项目主体相当，且安全性难以保证。
- **保持 MIT，把 VNC 拆成独立 GPL helper 进程**：跨进程传递 framebuffer 与输入事件，
  延迟与复杂度上升；且"拆进程即规避 GPL"在法律上并不成立。
- **保持 MIT，改用 Guacamole 网关**：需要额外部署 `guacd` 服务端，与"直连家里/公司电脑"的
  产品设定冲突。
- **改为 GPLv2-or-later**：直接用 LibVNCClient，实现量最小。

## Consequences

- 项目是个人自用、公开源码、不分发二进制，GPL 的实际负担很小；
- 一旦分发 APK，必须同时提供完整对应源码与 GPL 许可证文本；
- FreeRDP 仍是 Apache-2.0，其声明义务独立保留，两者可共存；
- 若将来需要闭源分发，必须换掉 LibVNCClient，而不是加一个例外条款。
