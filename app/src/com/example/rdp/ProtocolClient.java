package com.example.rdp;

/**
 * 协议客户端：隔离 RDP 与 VNC 的差异。
 *
 * 状态机、重连、位图生命周期、UI 回调都不在这里，它们属于 RemoteSession。
 * 实现方只负责：建立/断开协议连接、协议输入事件、把自己收到的帧写进位图。
 */
interface ProtocolClient {

    interface Listener {
        /** 协议报告远端画面尺寸，可能是连接后才知道的真实分辨率。 */
        void onFramebufferSize(int width, int height);

        /** 有新的画面内容写入位图。 */
        void onFrameUpdated(int x, int y, int width, int height);

        /** 会话已建立。 */
        void onConnected();

        /** 连接失败或会话中断，reason 面向用户。 */
        void onFailure(String reason);

        /** 对端主动结束会话。 */
        void onClosed(String reason);
    }

    void start(ConnectionConfig config, FrameTarget target, Listener listener);

    void stop();

    boolean isConnected();

    void pointer(int x, int y);

    void buttons(int buttonFlag, boolean down);

    void wheel(int notches, boolean horizontal);

    void key(int androidKeyCode, boolean down);

    /** 提交一段文本（RDP 走 Unicode 通道；VNC 逐字符发送 keysym）。 */
    boolean text(String text);

    /** 发送 Windows 虚拟键码，仅 RDP 有意义。 */
    void virtualKey(int vk, boolean down);
}
