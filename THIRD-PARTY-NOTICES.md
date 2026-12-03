# 第三方依赖与许可证声明

本仓库的源码本身不含任何第三方代码。构建时通过
`scripts/build-freerdp.sh` 与 `scripts/build-libvnc.sh`
按固定版本拉取并编译以下上游项目，产物以动态库形式打入 APK。

> **许可证变更说明**：本项目自 VNC 支持起，整体许可证由 MIT 改为
> **GPLv2-or-later**。原因是 LibVNCClient 采用 GPLv2-or-later，
> 上游明确说明链接该库的程序构成衍生作品。详见
> [ADR-0006](docs/adr/0006-gpl-due-to-libvncclient.md)。

## 构建时依赖

| 项目 | 版本 | 许可证 | 用途 | 是否入库 |
|---|---|---|---|---|
| [FreeRDP](https://github.com/FreeRDP/FreeRDP) | 3.34.0 | Apache-2.0 | RDP 协议栈 | 否，构建时拉取 |
| WinPR | 3.34.0（FreeRDP 仓库内） | Apache-2.0 | RDP 的可移植层 | 否，构建时拉取 |
| [OpenSSL](https://github.com/openssl/openssl) | 4.0.1 | Apache-2.0 | TLS / CredSSP 加密 | 否，superbuild 构建 |
| [uriparser](https://github.com/uriparser/uriparser) | 1.0.2 | BSD-3-Clause | URI 解析 | 否，superbuild 构建 |
| [LibVNCServer / LibVNCClient](https://github.com/LibVNC/libvncserver) | 0.9.15 | **GPLv2-or-later** | VNC/RFB 协议栈（macOS 屏幕共享） | 否，构建时拉取 |
| zlib | NDK 自带 | zlib License | VNC 的 Zlib/Tight/ZRLE 编码 | 否，系统库 |

## 已显式关闭、不参与构建的上游组件

构建时通过 CMake 选项关闭，**不产生任何代码**：

FFmpeg、libpng、libwebp、libjpeg-turbo、Opus、OpenH264、cJSON。

对应开关见 `scripts/build-freerdp.sh` 中的 `-DWITH_*` 参数。

## 特意未使用的上游代码

LibVNC 只有 GPLv2-or-later 一种授权，没有 LGPL 版本，也没有链接例外；
本项目因此整体改为 GPLv2-or-later，而不是尝试隔离或绕过。

FreeRDP 的 Android 客户端实现（`client/Android/Studio/freeRDPCore/.../services/LibFreeRDP.java`
等）采用 **MPL-2.0**，且与本项目所需的精简接口耦合过重。
本项目的 `app/src/com/freerdp/freerdpcore/services/LibFreeRDP.java` 是依据原生侧
JNI 契约重新实现的薄包装，**不包含 MPL-2.0 代码**。

## 若你分发由本仓库构建的 APK

APK 中会包含上表所列动态库，因此分发时需一并附上：

- Apache-2.0 许可证全文（FreeRDP / WinPR / OpenSSL）
- BSD-3-Clause 许可证全文（uriparser）
- 各项目的版权声明

各项目许可证原文位于构建目录（`third_party/FreeRDP/LICENSE`、
`third_party/FreeRDP/client/Android/Studio/freeRDPCore/src/main/jniLibs/arm64-v8a/include/openssl/LICENSE.txt`
等）。本仓库**不提供 release 产物**，因此不承担二进制分发义务。
