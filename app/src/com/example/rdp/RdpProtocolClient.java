package com.example.rdp;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.freerdp.freerdpcore.services.LibFreeRDP;

/**
 * RDP 协议实现（FreeRDP）。
 *
 * 只负责 FreeRDP 相关的事：参数拼装、native 回调、指针/键盘/Unicode 发送。
 * 状态机、重连、位图生命周期由 RemoteSession 负责。
 */
final class RdpProtocolClient implements ProtocolClient, LibFreeRDP.Listener {

    private static final String TAG = "RDP";

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());

    private volatile long instance;
    private volatile boolean connected;
    private volatile boolean releasing;

    private FrameTarget target;
    private Listener listener;
    private String host;
    private int port;

    RdpProtocolClient(Context context) {
        this.appContext = context.getApplicationContext();
    }

    @Override
    public void start(ConnectionConfig config, FrameTarget target, Listener listener) {
        this.target = target;
        this.listener = listener;
        this.host = config.host;
        this.port = config.port;

        LibFreeRDP.setListener(this);

        long inst = LibFreeRDP.freerdp_new(appContext);
        if (inst == 0) {
            listener.onFailure("无法初始化 FreeRDP");
            return;
        }
        instance = inst;

        // args[0] 必须是程序名占位：FreeRDP 的命令行解析会跳过它。
        String[] args = {
                "RemoteDesk",
                "/v:" + config.host,
                "/port:" + config.port,
                "/u:" + config.user,
                "/p:" + config.password,
                "/size:1920x1080",
                "/bpp:32",
                // 文字面板依赖 Unicode 输入通道
                "/kbd:unicode:on",
                "/gdi:sw",
                "/network:auto",
                "/cert:ignore",
                "/log-level:INFO",
        };

        if (!LibFreeRDP.freerdp_parse_arguments(inst, args)) {
            String reason = "参数解析失败: " + safeLastError();
            listener.onFailure(reason);
            return;
        }

        final long connectInst = inst;
        new Thread(() -> {
            String preflightError = preflight(config.host, config.port);
            if (preflightError != null) {
                listener.onFailure(preflightError);
                return;
            }
            if (!LibFreeRDP.freerdp_connect(connectInst)) {
                String err = safeLastError();
                Log.e(TAG, "connect failed: " + err);
                listener.onFailure(classify(err));
            }
        }, "rdp-connect").start();
    }

    @Override
    public void stop() {
        releasing = true;
        final long inst = instance;
        instance = 0;
        connected = false;

        if (inst != 0) {
            // 必须先等 freerdp_disconnect 返回，再 freerdp_free，否则 FreeRDP 工作线程
            // 仍在访问 inst，会 use-after-free 导致原生崩溃。
            Thread t = new Thread(() -> {
                try {
                    LibFreeRDP.freerdp_disconnect(inst);
                } catch (Throwable e) {
                    Log.w(TAG, "disconnect error", e);
                }
            }, "rdp-disconnect");
            t.start();
            try {
                t.join(8000);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
            try {
                LibFreeRDP.freerdp_free(inst);
            } catch (Throwable e) {
                Log.w(TAG, "free error", e);
            }
        }
        LibFreeRDP.setListener(null);
        releasing = false;
    }

    @Override
    public boolean isConnected() {
        return connected && instance != 0;
    }

    // ------------------------------------------------------------- 输入

    @Override
    public void pointer(int x, int y) {
        cursorX = x;
        cursorY = y;
        long inst = instance;
        if (inst == 0 || !connected) return;
        LibFreeRDP.freerdp_send_cursor_event(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE);
    }

    @Override
    public void buttons(int buttonFlag, boolean down) {
        long inst = instance;
        if (inst == 0 || !connected) return;
        int flags = buttonFlag | (down ? LibFreeRDP.PTRFLAGS_DOWN : 0);
        LibFreeRDP.freerdp_send_cursor_event(inst, cursorX, cursorY, flags);
    }

    private int cursorX;
    private int cursorY;

    @Override
    public void wheel(int notches, boolean horizontal) {
        long inst = instance;
        if (inst == 0 || !connected) return;
        int base = horizontal ? LibFreeRDP.PTRFLAGS_HWHEEL : LibFreeRDP.PTRFLAGS_WHEEL;
        int amount = notches * LibFreeRDP.WHEEL_DELTA;
        int flags = base;
        if (amount < 0) {
            flags |= LibFreeRDP.PTRFLAGS_WHEEL_NEGATIVE;
            amount = -amount;
        }
        flags |= (amount & 0x1FF);
        LibFreeRDP.freerdp_send_cursor_event(inst, cursorX, cursorY, flags);
    }

    @Override
    public void key(int androidKeyCode, boolean down) {
        long inst = instance;
        if (inst == 0 || !connected) return;
        int vk = KeyMap.toVirtualKey(androidKeyCode);
        if (vk == 0) {
            Log.d(TAG, "unmapped keycode " + androidKeyCode);
            return;
        }
        LibFreeRDP.freerdp_send_key_event(inst, vk, down);
    }

    @Override
    public void virtualKey(int vk, boolean down) {
        long inst = instance;
        if (inst == 0 || !connected) return;
        LibFreeRDP.freerdp_send_key_event(inst, vk, down);
    }

    @Override
    public boolean text(String text) {
        long inst = instance;
        if (inst == 0 || !connected) return false;
        if (text == null || text.isEmpty()) return true;

        boolean unicodeOk;
        try {
            unicodeOk = LibFreeRDP.freerdp_is_unicode_input_supported(inst);
        } catch (Throwable t) {
            unicodeOk = false;
        }
        if (!unicodeOk) {
            Log.w(TAG, "unicode input not supported by session");
            return false;
        }

        int i = 0;
        int sent = 0;
        while (i < text.length()) {
            int cp = text.codePointAt(i);
            i += Character.charCount(cp);

            // 换行统一发回车键：多数 Windows 应用不接受裸 U+000A
            if (cp == '\n') {
                virtualKey(0x0D, true);
                virtualKey(0x0D, false);
                sent++;
                continue;
            }
            if (cp == '\r') continue;

            if (!LibFreeRDP.freerdp_send_unicodekey_event(inst, cp, true)
                    || !LibFreeRDP.freerdp_send_unicodekey_event(inst, cp, false)) {
                Log.e(TAG, "sendUnicodeText failed at offset " + i + " (sent " + sent + ")");
                return false;
            }
            sent++;

            if ((sent & 0x3F) == 0) {
                try {
                    Thread.sleep(4);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        Log.i(TAG, "text: " + sent + " code points");
        return true;
    }

    // --------------------------------------------------- LibFreeRDP 回调

    @Override
    public void onPreConnect(long inst) {
        Log.i(TAG, "onPreConnect");
    }

    @Override
    public void onConnectionSuccess(long inst) {
        Log.i(TAG, "onConnectionSuccess");
        connected = true;
        main.post(() -> {
            LibFreeRDP.freerdp_set_foreground(inst, true);
            if (listener != null) listener.onConnected();
        });
    }

    @Override
    public void onConnectionFailure(long inst) {
        String err = safeLastError();
        Log.e(TAG, "onConnectionFailure: " + err + " connected=" + connected);
        connected = false;
        if (listener != null) listener.onFailure(classify(err));
    }

    @Override
    public void onDisconnecting(long inst) {
        Log.i(TAG, "onDisconnecting");
    }

    @Override
    public void onDisconnected(long inst) {
        Log.i(TAG, "onDisconnected");
        connected = false;
        if (listener != null) listener.onClosed("连接已断开");
    }

    @Override
    public void onReconnecting(long inst) {
        Log.i(TAG, "onReconnecting");
    }

    @Override
    public void onSettingsChanged(long inst, int width, int height, int bpp) {
        Log.i(TAG, "onSettingsChanged " + width + "x" + height + " bpp=" + bpp);
        if (listener != null) listener.onFramebufferSize(width, height);
    }

    @Override
    public void onGraphicsUpdate(long inst, int x, int y, int width, int height) {
        if (releasing || target == null) return;
        synchronized (target.lock()) {
            Bitmap bmp = target.bitmapFor(0, 0);
            if (bmp == null || bmp.isRecycled()) return;
            LibFreeRDP.freerdp_update_graphics(inst, bmp, x, y, width, height);
        }
        if (listener != null) listener.onFrameUpdated(x, y, width, height);
    }

    @Override
    public void onGraphicsResize(long inst, int width, int height, int bpp) {
        Log.i(TAG, "onGraphicsResize " + width + "x" + height);
        if (listener != null) listener.onFramebufferSize(width, height);
    }

    @Override
    public void onPointerSet(long inst, int[] pixels, int width, int height, int hotX, int hotY) {
    }

    @Override
    public void onPointerSetNull(long inst) {
    }

    @Override
    public void onPointerSetDefault(long inst) {
    }

    // -------------------------------------------------------------- 工具

    private String safeLastError() {
        long inst = instance;
        if (inst == 0) return "unknown";
        try {
            String s = LibFreeRDP.freerdp_get_last_error_string(inst);
            return s == null ? "unknown" : s;
        } catch (Throwable t) {
            return "unknown";
        }
    }

    private String classify(String raw) {
        String s = raw == null ? "" : raw.toLowerCase();
        if (s.contains("transport layer") || s.contains("transport")) {
            return "连接过程中网络中断（传输层失败）。\n\n"
                    + "常见原因：VPN 在握手期间断开、链路不稳定、或目标主机中途拒绝。\n"
                    + "请确认网络稳定后重试。\n\n" + raw;
        }
        if (s.contains("timeout") || s.contains("timed out")) {
            return "连接超时，目标无响应。\n\n" + raw;
        }
        if (s.contains("name or service") || s.contains("unable to connect")) {
            return "无法连接到远程电脑，请检查 VPN 与地址。\n\n" + raw;
        }
        if (s.contains("logon failure") || s.contains("authentication")) {
            return "用户名或密码错误，或账号没有远程桌面权限。\n\n" + raw;
        }
        if (s.contains("certificate") || s.contains("tls") || s.contains("nla")
                || s.contains("credssp")) {
            return "安全握手失败（NLA/TLS），可能是证书或安全策略问题。\n\n" + raw;
        }
        return raw;
    }

    /** TCP 预检：把网络层问题和协议层问题分开，给出可行动的提示。 */
    private String preflight(String host, int port) {
        java.net.Socket socket = new java.net.Socket();
        try {
            socket.connect(new java.net.InetSocketAddress(host, port), 4000);
            Log.i(TAG, "preflight OK " + host + ":" + port);
            return null;
        } catch (java.net.UnknownHostException e) {
            return "无法解析主机名：" + host;
        } catch (java.net.NoRouteToHostException e) {
            return "网络不可达。App 的流量没有走 VPN —— 请确认本应用已被加入 VPN 的分流名单。";
        } catch (java.net.SocketTimeoutException e) {
            return "连接 " + host + ":" + port + " 超时，目标可能被防火墙丢弃。";
        } catch (java.net.ConnectException e) {
            return "目标拒绝连接（" + host + ":" + port + "），远程桌面可能未启用或端口不对。";
        } catch (Exception e) {
            return "网络预检失败：" + e;
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }
}
