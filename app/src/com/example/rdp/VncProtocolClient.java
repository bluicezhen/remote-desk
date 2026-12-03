package com.example.rdp;

import android.graphics.Bitmap;
import android.util.Log;

/**
 * VNC 协议实现（LibVNCClient，macOS 屏幕共享）。
 *
 * RFB 循环在 native 线程；这里用一个轮询线程把状态、脏帧同步到 Java 侧。
 * 轮询而非反向 JNI 回调，是为了避免跨线程 JNIEnv 管理导致的崩溃。
 */
final class VncProtocolClient implements ProtocolClient {

    private static final String TAG = "RDP";
    private static final long POLL_INTERVAL_MS = 16;

    private long handle;
    private FrameTarget target;
    private Listener listener;

    private volatile boolean running;
    private volatile boolean connected;
    private Thread poller;

    private Bitmap framebuffer;
    private int fbWidth;
    private int fbHeight;

    private int cursorX;
    private int cursorY;
    private int buttonMask;

    @Override
    public void start(ConnectionConfig config, FrameTarget target, Listener listener) {
        this.target = target;
        this.listener = listener;
        this.buttonMask = 0;
        this.connected = false;

        if (!VncClient.isAvailable()) {
            listener.onFailure("VNC 原生库未随本 APK 安装");
            return;
        }

        handle = VncClient.nativeCreate();
        if (handle == 0) {
            listener.onFailure("无法初始化 VNC 客户端");
            return;
        }

        // VNC 经典认证只用密码，用户名字段在 VNC 模式下忽略
        if (!VncClient.nativeConnect(handle, config.host, config.port, config.password)) {
            listener.onFailure("无法启动 VNC 连接");
            return;
        }

        running = true;
        poller = new Thread(this::pollLoop, "vnc-poll");
        poller.start();
    }

    private void pollLoop() {
        boolean announced = false;
        while (running) {
            int state = VncClient.nativeGetState(handle);
            switch (state) {
                case VncClient.STATE_CONNECTING:
                    sleep();
                    continue;

                case VncClient.STATE_CONNECTED: {
                    if (!announced) {
                        int w = VncClient.nativeGetWidth(handle);
                        int h = VncClient.nativeGetHeight(handle);
                        if (w <= 0 || h <= 0) {
                            sleep();
                            continue;
                        }
                        fbWidth = w;
                        fbHeight = h;
                        if (listener != null) listener.onFramebufferSize(w, h);
                        framebuffer = target.bitmapFor(w, h);
                        connected = true;
                        announced = true;
                        Log.i(TAG, "vnc connected " + w + "x" + h);
                        if (listener != null) listener.onConnected();
                    }
                    copyIfDirty();
                    sleep();
                    break;
                }

                case VncClient.STATE_FAILED: {
                    String err = VncClient.nativeGetError(handle);
                    connected = false;
                    running = false;
                    if (listener != null) {
                        listener.onFailure(err == null || err.isEmpty()
                                ? "VNC 连接失败" : err);
                    }
                    break;
                }

                case VncClient.STATE_CLOSED: {
                    connected = false;
                    running = false;
                    if (listener != null) listener.onClosed("VNC 会话已断开");
                    break;
                }

                default:
                    sleep();
                    break;
            }
        }
    }

    private void copyIfDirty() {
        if (framebuffer == null || framebuffer.isRecycled()) return;
        if (!VncClient.nativeIsDirty(handle)) return;
        synchronized (target.lock()) {
            VncClient.nativeCopyFrame(handle, framebuffer);
        }
        if (listener != null) listener.onFrameUpdated(0, 0, fbWidth, fbHeight);
    }

    private void sleep() {
        try {
            Thread.sleep(POLL_INTERVAL_MS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public void stop() {
        running = false;
        connected = false;
        if (poller != null) {
            try {
                poller.join(3000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            poller = null;
        }
        if (handle != 0) {
            // nativeDisconnect 内部会 join RFB 线程并清理，密码在 native 侧清零
            VncClient.nativeDisconnect(handle);
            VncClient.nativeDestroy(handle);
            handle = 0;
        }
        framebuffer = null;
    }

    @Override
    public boolean isConnected() {
        return connected;
    }

    // ------------------------------------------------------------ 输入

    @Override
    public void pointer(int x, int y) {
        cursorX = x;
        cursorY = y;
        if (handle == 0 || !connected) return;
        VncClient.nativePointer(handle, x, y, buttonMask);
    }

    @Override
    public void buttons(int buttonFlag, boolean down) {
        int bit = toVncButton(buttonFlag);
        if (bit == 0) return;
        if (down) {
            buttonMask |= bit;
        } else {
            buttonMask &= ~bit;
        }
        if (handle == 0 || !connected) return;
        VncClient.nativePointer(handle, cursorX, cursorY, buttonMask);
    }

    /** RFB 按钮位：1=左、2=中、4=右。 */
    private int toVncButton(int rdpFlag) {
        switch (rdpFlag) {
            case com.freerdp.freerdpcore.services.LibFreeRDP.PTRFLAGS_LBUTTON:
                return 1;
            case com.freerdp.freerdpcore.services.LibFreeRDP.PTRFLAGS_MBUTTON:
                return 2;
            case com.freerdp.freerdpcore.services.LibFreeRDP.PTRFLAGS_RBUTTON:
                return 4;
            default:
                return 0;
        }
    }

    /** RFB 用按钮 4/5 表示滚轮上下。 */
    @Override
    public void wheel(int notches, boolean horizontal) {
        if (handle == 0 || !connected || notches == 0) return;
        int button = horizontal ? (notches > 0 ? 7 : 6) : (notches > 0 ? 4 : 5);
        for (int i = 0; i < Math.abs(notches); i++) {
            VncClient.nativePointer(handle, cursorX, cursorY, buttonMask | button);
            VncClient.nativePointer(handle, cursorX, cursorY, buttonMask);
        }
    }

    @Override
    public void key(int androidKeyCode, boolean down) {
        if (handle == 0 || !connected) return;
        int keysym = VncKeyMap.toKeysym(androidKeyCode);
        if (keysym == 0) {
            Log.d(TAG, "vnc unmapped keycode " + androidKeyCode);
            return;
        }
        VncClient.nativeKey(handle, keysym, down);
    }

    /** RDP 专用：VNC 侧把快捷键的 VK 转成 keysym 后按下并抬起。 */
    @Override
    public void virtualKey(int vk, boolean down) {
        if (handle == 0 || !connected) return;
        int keysym = VncKeyMap.vkToKeysym(vk);
        if (keysym == 0) {
            Log.d(TAG, "vnc unmapped vk 0x" + Integer.toHexString(vk));
            return;
        }
        VncClient.nativeKey(handle, keysym, down);
    }

    /**
     * 文本输入：RFB 没有 Unicode 通道，只能逐字符发送 keysym。
     * ASCII 的 keysym 等于其码值，因此英文数字可直接工作；
     * 中文等非 ASCII 字符无法通过 keysym 表达，返回 false 让上层保留缓冲并提示。
     */
    @Override
    public boolean text(String text) {
        if (handle == 0 || !connected) return false;
        if (text == null || text.isEmpty()) return true;

        for (int i = 0; i < text.length(); ) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            if (cp == '\n') {
                VncClient.nativeKey(handle, VncKeyMap.XK_Return, true);
                VncClient.nativeKey(handle, VncKeyMap.XK_Return, false);
                continue;
            }
            if (cp == '\r') continue;

            if (cp < 0x20 || cp > 0x7E) {
                Log.w(TAG, "vnc text: unsupported codepoint U+"
                        + Integer.toHexString(cp));
                return false;
            }
            VncClient.nativeKey(handle, cp, true);
            VncClient.nativeKey(handle, cp, false);
        }
        return true;
    }
}
