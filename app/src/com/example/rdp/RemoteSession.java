package com.example.rdp;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

import com.freerdp.freerdpcore.services.LibFreeRDP;

/**
 * 一次 RDP 远程会话。
 *
 * 职责：参数拼装、连接、状态机、断线重连、帧缓冲管理、native 回调切主线程。
 *
 * 状态迁移：
 *   IDLE → CONNECTING → CONNECTED → RECONNECTING → CONNECTED
 *                      ↘ CLOSING → IDLE
 * 只有 CONNECTED 状态下才接受输入发送。
 */
public class RemoteSession implements LibFreeRDP.Listener {

    private static final String TAG = "RDP";

    public enum State {
        IDLE,
        CONNECTING,
        CONNECTED,
        RECONNECTING,
        CLOSING
    }

    public interface Callback {
        void onStateChanged(State state);

        void onStatus(String text);

        void onConnected(int width, int height);

        /** 会话彻底结束（用户主动断开，或重连耗尽）。 */
        void onSessionEnded(String reason);

        void onFrameDirty(int x, int y, int width, int height);
    }

    private static final long CONNECT_TIMEOUT_MS = 20000;
    private static final int MAX_RECONNECT_ATTEMPTS = 3;
    private static final long[] RECONNECT_DELAYS_MS = {2000, 4000, 8000};

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Callback callback;

    // 连接参数：仅本次会话期间驻留内存，teardown 时清除密码
    private String host;
    private int port;
    private String user;
    private String password;

    private volatile long instance;
    private volatile State state = State.IDLE;
    private volatile boolean userInitiatedClose;

    private final Object frameLock = new Object();
    private Bitmap framebuffer;
    private Bitmap pendingFramebuffer;
    private int fbWidth;
    private int fbHeight;
    private volatile boolean releasing;

    private volatile int cursorX;
    private volatile int cursorY;

    private int reconnectAttempt;

    private final Runnable timeoutTask = () -> {
        if (state == State.CONNECTING || state == State.RECONNECTING) {
            onAttemptFailed("连接超时（20 秒无响应）\n\n"
                    + "目标地址可能不可达。请确认：\n"
                    + "· VPN 是否已真正建立\n"
                    + "· 该网段是否在 VPN 分流范围内\n"
                    + "· 远程电脑是否已开机并开启远程桌面");
        }
    };

    public RemoteSession(Context context) {
        this.appContext = context.getApplicationContext();
    }

    public void setCallback(Callback cb) {
        this.callback = cb;
    }

    // ----------------------------------------------------------- 查询接口

    public State getState() {
        return state;
    }

    public boolean isConnected() {
        return state == State.CONNECTED && framebuffer != null;
    }

    public boolean acceptsInput() {
        return state == State.CONNECTED;
    }

    public Bitmap getFramebuffer() {
        return framebuffer;
    }

    public Object frameLock() {
        return frameLock;
    }

    public int getFramebufferWidth() {
        return fbWidth;
    }

    public int getFramebufferHeight() {
        return fbHeight;
    }

    public int getCursorX() {
        return cursorX;
    }

    public int getCursorY() {
        return cursorY;
    }

    public void setCursor(int x, int y) {
        cursorX = x;
        cursorY = y;
    }

    // --------------------------------------------------------------- 连接

    public void connect(String host, int port, String user, String password,
                        int width, int height) {
        if (state != State.IDLE) {
            Log.w(TAG, "connect ignored, state=" + state);
            return;
        }
        this.host = host;
        this.port = port;
        this.user = user;
        this.password = password;
        this.userInitiatedClose = false;
        this.reconnectAttempt = 0;
        fbWidth = width;
        fbHeight = height;

        LibFreeRDP.setListener(this);
        setState(State.CONNECTING);
        openInstance();
    }

    private void openInstance() {
        long inst = LibFreeRDP.freerdp_new(appContext);
        if (inst == 0) {
            failWith("无法初始化 FreeRDP");
            return;
        }
        instance = inst;

        // args[0] 必须是程序名占位：FreeRDP 的命令行解析会跳过它。
        String[] args = {
                "RemoteDesk",
                "/v:" + host,
                "/port:" + port,
                "/u:" + user,
                "/p:" + password,
                "/size:" + fbWidth + "x" + fbHeight,
                "/bpp:32",
                // 文字面板依赖 Unicode 输入通道
                "/kbd:unicode:on",
                "/gdi:sw",
                "/network:auto",
                "/cert:ignore",
                "/log-level:INFO",
        };

        if (!LibFreeRDP.freerdp_parse_arguments(inst, args)) {
            failWith("参数解析失败: " + safeLastError());
            return;
        }

        main.removeCallbacks(timeoutTask);
        main.postDelayed(timeoutTask, CONNECT_TIMEOUT_MS);

        final long connectInst = inst;
        new Thread(() -> {
            String preflightError = preflight(host, port);
            if (preflightError != null) {
                onAttemptFailed(preflightError);
                return;
            }
            if (!LibFreeRDP.freerdp_connect(connectInst)) {
                String err = safeLastError();
                Log.e(TAG, "connect failed: " + err);
                onAttemptFailed(classify(err));
            }
        }, "rdp-connect").start();
    }

    // --------------------------------------------------------------- 断开

    /** 用户主动断开：不再重连。 */
    public void disconnect() {
        userInitiatedClose = true;
        main.removeCallbacks(timeoutTask);
        setState(State.CLOSING);
        teardown();
        setState(State.IDLE);
        if (callback != null) {
            callback.onSessionEnded("已断开");
        }
    }

    /**
     * 释放 native 实例与位图。
     *
     * 必须等 freerdp_disconnect 返回后才能 freerdp_free，否则 FreeRDP 的工作线程
     * 仍在访问 inst，会 use-after-free 导致原生崩溃。
     */
    private void teardown() {
        releasing = true;
        final long inst = instance;
        instance = 0;

        if (inst != 0) {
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

        synchronized (frameLock) {
            Bitmap bmp = framebuffer;
            Bitmap pending = pendingFramebuffer;
            framebuffer = null;
            pendingFramebuffer = null;
            if (bmp != null && !bmp.isRecycled()) bmp.recycle();
            if (pending != null && !pending.isRecycled()) pending.recycle();
        }

        LibFreeRDP.setListener(null);
        password = null;
        releasing = false;
    }

    // ------------------------------------------------------------- 重连

    private void scheduleReconnect(String reason) {
        if (userInitiatedClose) {
            setState(State.IDLE);
            if (callback != null) callback.onSessionEnded(reason);
            return;
        }
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            teardown();
            setState(State.IDLE);
            if (callback != null) {
                callback.onSessionEnded("连接已中断，重连 " + MAX_RECONNECT_ATTEMPTS
                        + " 次失败。\n" + reason);
            }
            return;
        }
        long delay = RECONNECT_DELAYS_MS[Math.min(reconnectAttempt,
                RECONNECT_DELAYS_MS.length - 1)];
        reconnectAttempt++;
        setState(State.RECONNECTING);
        postStatus("网络中断，第 " + reconnectAttempt + " 次重连（"
                + (delay / 1000) + " 秒后）…");

        main.postDelayed(() -> {
            if (userInitiatedClose) return;
            // 清理旧实例再建新的；期间不会重放任何输入事件
            final long old = instance;
            instance = 0;
            if (old != 0) {
                try {
                    LibFreeRDP.freerdp_free(old);
                } catch (Throwable ignored) {
                }
            }
            openInstance();
        }, delay);
    }

    // --------------------------------------------------------------- 输入

    public void movePointer(int x, int y) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return;
        cursorX = x;
        cursorY = y;
        LibFreeRDP.freerdp_send_cursor_event(inst, x, y, LibFreeRDP.PTRFLAGS_MOVE);
    }

    public void button(int buttonFlag, boolean down) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return;
        int flags = buttonFlag | (down ? LibFreeRDP.PTRFLAGS_DOWN : 0);
        LibFreeRDP.freerdp_send_cursor_event(inst, cursorX, cursorY, flags);
    }

    public void wheel(int notches) {
        sendWheel(notches, LibFreeRDP.PTRFLAGS_WHEEL);
    }

    public void hwheel(int notches) {
        sendWheel(notches, LibFreeRDP.PTRFLAGS_HWHEEL);
    }

    private void sendWheel(int notches, int baseFlag) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return;
        int amount = notches * LibFreeRDP.WHEEL_DELTA;
        int flags = baseFlag;
        if (amount < 0) {
            flags |= LibFreeRDP.PTRFLAGS_WHEEL_NEGATIVE;
            amount = -amount;
        }
        flags |= (amount & 0x1FF);
        LibFreeRDP.freerdp_send_cursor_event(inst, cursorX, cursorY, flags);
    }

    /** 直接发送 Windows 虚拟键码（供快捷键与修饰键使用）。 */
    public void sendVirtualKey(int vk, boolean down) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return;
        LibFreeRDP.freerdp_send_key_event(inst, vk, down);
    }

    /**
     * 发送一组按键和弦，例如 Ctrl+C 传 {VK_CONTROL, VK_C}。
     * 按下顺序为正序，抬起为逆序，符合真实键盘行为。
     */
    public void sendChord(int... vkCodes) {
        if (vkCodes == null || vkCodes.length == 0) return;
        if (!acceptsInput()) return;
        for (int vk : vkCodes) sendVirtualKey(vk, true);
        for (int i = vkCodes.length - 1; i >= 0; i--) sendVirtualKey(vkCodes[i], false);
    }

    /** 远程端是否支持 Unicode 文本输入。 */
    public boolean isUnicodeInputSupported() {
        long inst = instance;
        if (inst == 0) return false;
        try {
            return LibFreeRDP.freerdp_is_unicode_input_supported(inst);
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 把一段文本作为 Unicode 逐个码点发送到远程当前焦点窗口。
     *
     * 按码点而非 char 遍历：中文、Emoji 都可能是代理对，
     * 按 char 拆开会送出半个字符。
     *
     * @return 全部发送成功返回 true；任一步失败立即返回 false，调用方应保留缓冲内容。
     */
    public boolean sendUnicodeText(String text) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return false;
        if (text == null || text.isEmpty()) return true;
        if (!isUnicodeInputSupported()) {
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
                sendVirtualKey(0x0D, true);
                sendVirtualKey(0x0D, false);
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

            // 少量让出，避免一次性灌满事件队列导致界面卡顿
            if ((sent & 0x3F) == 0) {
                try {
                    Thread.sleep(4);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
        }
        Log.i(TAG, "sendUnicodeText: " + sent + " code points");
        return true;
    }

    public void sendKey(int androidKeyCode, boolean down) {
        long inst = instance;
        if (inst == 0 || state != State.CONNECTED) return;
        int vk = KeyMap.toVirtualKey(androidKeyCode);
        if (vk == 0) {
            Log.d(TAG, "unmapped keycode " + androidKeyCode);
            return;
        }
        LibFreeRDP.freerdp_send_key_event(inst, vk, down);
    }

    // ------------------------------------------------------- native 回调

    @Override
    public void onPreConnect(long inst) {
        Log.i(TAG, "onPreConnect");
        postStatus("正在建立会话…");
    }

    @Override
    public void onConnectionSuccess(long inst) {
        Log.i(TAG, "onConnectionSuccess");
        main.removeCallbacks(timeoutTask);
        reconnectAttempt = 0;
        main.post(() -> {
            LibFreeRDP.freerdp_set_foreground(inst, true);
            setState(State.CONNECTED);
            if (callback != null) callback.onConnected(fbWidth, fbHeight);
        });
    }

    /**
     * 连接失败 / 会话中断。
     *
     * 关键：FreeRDP 在 status != CHANNEL_RC_OK 时统一回调 OnConnectionFailure，
     * 这不区分"发起连接失败"和"已建立的会话中途断掉"。
     * 早期实现一律当连接失败处理，导致 VPN 一断就直接 teardown，
     * 位图被回收、Presentation 关闭，表现为画面瞬间黑掉。
     */
    @Override
    public void onConnectionFailure(long inst) {
        String err = safeLastError();
        Log.e(TAG, "onConnectionFailure: " + err + " state=" + state);
        if (state == State.CONNECTED) {
            // 会话中途断开 → 进入重连，保留最后一帧画面
            closeInstanceQuietly();
            scheduleReconnect(classify(err));
            return;
        }
        onAttemptFailed(classify(err));
    }

    @Override
    public void onDisconnecting(long inst) {
        Log.i(TAG, "onDisconnecting");
        postStatus("正在断开…");
    }

    @Override
    public void onDisconnected(long inst) {
        Log.i(TAG, "onDisconnected");
        if (state == State.CLOSING || userInitiatedClose) {
            return;
        }
        scheduleReconnect("网络连接已断开");
    }

    @Override
    public void onReconnecting(long inst) {
        Log.i(TAG, "onReconnecting");
        postStatus("网络抖动，正在尝试恢复…");
    }

    @Override
    public void onSettingsChanged(long inst, int width, int height, int bpp) {
        Log.i(TAG, "onSettingsChanged " + width + "x" + height + " bpp=" + bpp);
        fbWidth = width;
        fbHeight = height;
        main.post(this::ensureFramebuffer);
    }

    @Override
    public void onGraphicsUpdate(long inst, int x, int y, int width, int height) {
        if (releasing) return;
        boolean swapped = false;
        synchronized (frameLock) {
            Bitmap target = pendingFramebuffer != null ? pendingFramebuffer : framebuffer;
            if (target == null || target.isRecycled()) return;
            LibFreeRDP.freerdp_update_graphics(inst, target, x, y, width, height);
            if (target == pendingFramebuffer) {
                Bitmap old = framebuffer;
                framebuffer = target;
                pendingFramebuffer = null;
                if (old != null && !old.isRecycled()) old.recycle();
                swapped = true;
            }
        }
        if (swapped) {
            final int w = fbWidth, h = fbHeight;
            main.post(() -> {
                if (callback != null) callback.onFrameDirty(0, 0, w, h);
            });
            Log.i(TAG, "framebuffer swapped to new session frame");
        }
        final int dx = x, dy = y, dw = width, dh = height;
        main.post(() -> {
            if (callback != null) callback.onFrameDirty(dx, dy, dw, dh);
        });
    }

    @Override
    public void onGraphicsResize(long inst, int width, int height, int bpp) {
        Log.i(TAG, "onGraphicsResize " + width + "x" + height);
        fbWidth = width;
        fbHeight = height;
        main.post(this::ensureFramebuffer);
    }

    /**
     * 分配帧缓冲。
     *
     * 重连期间如果新会话上报的尺寸不同，不能立刻替换并回收旧位图——
     * 那样画面会变成黑色。这里先放进 pendingFramebuffer，
     * 等新画面真正到达第一帧时再切换。
     */
    private void ensureFramebuffer() {
        if (fbWidth <= 0 || fbHeight <= 0) return;
        synchronized (frameLock) {
            Bitmap old = framebuffer;
            if (old != null && !old.isRecycled()
                    && old.getWidth() == fbWidth && old.getHeight() == fbHeight) {
                pendingFramebuffer = null;
                return;
            }
            Bitmap fresh = Bitmap.createBitmap(fbWidth, fbHeight, Bitmap.Config.ARGB_8888);
            if (old == null || old.isRecycled()) {
                framebuffer = fresh;
                pendingFramebuffer = null;
            } else {
                // 已有画面在显示：保留旧画面，等新帧到达再切换
                if (pendingFramebuffer != null && !pendingFramebuffer.isRecycled()) {
                    pendingFramebuffer.recycle();
                }
                pendingFramebuffer = fresh;
                Log.i(TAG, "framebuffer pending " + fbWidth + "x" + fbHeight
                        + "（保留旧画面直到新帧到达）");
                return;
            }
        }
        Log.i(TAG, "framebuffer allocated " + fbWidth + "x" + fbHeight);
        if (callback != null) callback.onFrameDirty(0, 0, fbWidth, fbHeight);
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

    // ------------------------------------------------------------ 内部

    private void setState(State s) {
        if (state == s) return;
        state = s;
        Log.i(TAG, "state -> " + s);
        main.post(() -> {
            if (callback != null) callback.onStateChanged(s);
        });
    }

    /**
     * 一次连接尝试失败。
     *
     * 区分两种语义：
     *  - 首次连接（CONNECTING）：直接结束，重试没有意义
     *  - 断线重连（RECONNECTING）：只释放本次的 native 实例，保留最后一帧画面，
     *    然后进入下一轮重连；只有重试次数耗尽才真正结束会话。
     */
    private void onAttemptFailed(String reason) {
        main.removeCallbacks(timeoutTask);
        if (state == State.RECONNECTING) {
            Log.w(TAG, "reconnect attempt failed: " + reason);
            closeInstanceQuietly();
            scheduleReconnect(reason);
            return;
        }
        failWith(reason);
    }

    /** 只释放 native 实例，保留帧缓冲（画面仍停留在最后一帧）。 */
    private void closeInstanceQuietly() {
        final long inst = instance;
        instance = 0;
        if (inst != 0) {
            try {
                LibFreeRDP.freerdp_free(inst);
            } catch (Throwable t) {
                Log.w(TAG, "free error", t);
            }
        }
    }

    private void failWith(String reason) {
        main.removeCallbacks(timeoutTask);
        final String msg = reason;
        new Thread(() -> {
            teardown();
            setState(State.IDLE);
            main.post(() -> {
                if (callback != null) callback.onSessionEnded(msg);
            });
        }, "rdp-fail").start();
    }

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

    private void postStatus(String s) {
        main.post(() -> {
            if (callback != null) callback.onStatus(s);
        });
    }
}
