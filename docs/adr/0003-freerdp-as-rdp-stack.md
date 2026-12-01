# 用 FreeRDP 作为 RDP 协议栈

Status: accepted

第一版只支持 Windows RDP，需要 NLA/CredSSP、TLS、以及可嵌入的控制粒度。FreeRDP 是 Apache-2.0 的现代 RDP 实现，能通过 NDK 构建为原生库并由 JNI 封装，许可证也允许个人侧载与将来可能的闭源分发。

## Considered Options

- **aFreeRDP / aRDP**（`iiordanov/remote-desktop-clients`）：是完整的 GPLv3 Android 客户端应用，不是干净的 SDK；GPLv3 会约束最终产物，只可作为触控与渲染实现的参考。
- **rdesktop**：上游已明确不再维护，仅支持过时的 RDP 4/5，不提供现代 NLA。
- **Apache Guacamole**：需要额外部署 `guacd` 网关并提供 Web 客户端，与本项目"直连远程电脑、不加中转"的设定冲突。
- **自研 RDP**：CredSSP、多编解码、虚拟通道的工作量不可接受。

## Consequences

- 需要自行完成 NDK 交叉编译、JNI 桥接与帧缓冲到 `Surface` 的对接，这部分工作量由本项目承担。
- 上游版本固定为 `3.34.0`，避免行为漂移；升级需要重新验证 NLA 与渲染路径。
- 只启用画面、鼠标、键盘和必要基础通道，其余重定向能力全部关闭。
