package com.example.rdp;

import android.content.Context;
import android.graphics.Bitmap;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;

/**
 * 一次远程会话。
 *
 * 本类只负责协议无关的部分：状态机、断线重连、位图生命周期、UI 回调、输入坐标。
 * 具体协议（RDP / VNC）由 {@link ProtocolClient} 实现，通过 {@link ConnectionConfig}
 * 的协议类型选择。
 *
 * 状态迁移：
 *   IDLE → CONNECTING → CONNECTED → RECONNECTING → CONNECTED
 *                      ↘ CLOSING → IDLE
 */
public class RemoteSession implements FrameTarget, ProtocolClient.Listener {

    private static final String TAG = "RDP";
    private static final long CONNECT_TIMEOUT_MS = 20000;
    private static final int MAX_RECONNECT_ATTEMPTS = 3;
    private static final long[] RECONNECT_DELAYS_MS = {2000, 4000, 8000};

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

    private final Context appContext;
    private final Handler main = new Handler(Looper.getMainLooper());
    private Callback callback;

    private ConnectionConfig config;
    private ProtocolClient client;

    private volatile State state = State.IDLE;
    private volatile boolean userInitiatedClose;

    private final Object frameLock = new Object();
    private Bitmap framebuffer;
    private Bitmap pendingFramebuffer;
    private int fbWidth;
    private int fbHeight;

    private volatile int cursorX;
    private volatile int cursorY;

    private int reconnectAttempt;

    private final Runnable timeoutTask = () -> {
        if (state == State.CONNECTING || state == State.RECONNECTING) {
            onAttemptFailed("连接超时（20 秒无响应）\n\n"
                    + "目标地址可能不可达。请确认：\n"
                    + "· VPN 是否已真正建立\n"
                    + "· 该网段是否在 VPN 分流范围内\n"
                    + "· 远程电脑/ Mac 是否已开机并开启相应服务");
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

    public void connect(ConnectionConfig cfg) {
        if (state != State.IDLE) {
            Log.w(TAG, "connect ignored, state=" + state);
            return;
        }
        this.config = cfg;
        this.userInitiatedClose = false;
        this.reconnectAttempt = 0;
        if (fbWidth <= 0 || fbHeight <= 0) {
            fbWidth = 1920;
            fbHeight = 1080;
        }

        setState(State.CONNECTING);
        openClient();
    }

    /** 按协议创建客户端并发起连接；重连时复用同一份配置。 */
    private void openClient() {
        client = config.protocol == ConnectionConfig.Protocol.VNC
                ? new VncProtocolClient()
                : new RdpProtocolClient(appContext);

        main.removeCallbacks(timeoutTask);
        main.postDelayed(timeoutTask, CONNECT_TIMEOUT_MS);

        client.start(config, this, this);
    }

    // --------------------------------------------------------------- 断开

    public void disconnect() {
        userInitiatedClose = true;
        main.removeCallbacks(timeoutTask);
        setState(State.CLOSING);
        teardown();
        setState(State.IDLE);
        if (callback != null) callback.onSessionEnded("已断开");
    }

    private void teardown() {
        ProtocolClient c = client;
        client = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Throwable t) {
                Log.w(TAG, "client stop error", t);
            }
        }
        synchronized (frameLock) {
            Bitmap a = framebuffer;
            Bitmap b = pendingFramebuffer;
            framebuffer = null;
            pendingFramebuffer = null;
            if (a != null && !a.isRecycled()) a.recycle();
            if (b != null && !b.isRecycled()) b.recycle();
        }
        config = null;   // 密码随配置一起释放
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
            if (userInitiatedClose || state != State.RECONNECTING) return;
            // 只关闭协议客户端，保留画面；期间不会重放任何输入事件
            ProtocolClient old = client;
            client = null;
            if (old != null) {
                try {
                    old.stop();
                } catch (Throwable t) {
                    Log.w(TAG, "old client stop error", t);
                }
            }
            openClient();
        }, delay);
    }

    // --------------------------------------------------------------- 输入

    public void movePointer(int x, int y) {
        cursorX = x;
        cursorY = y;
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.pointer(x, y);
    }

    public void button(int buttonFlag, boolean down) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.buttons(buttonFlag, down);
    }

    public void wheel(int notches) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.wheel(notches, false);
    }

    public void hwheel(int notches) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.wheel(notches, true);
    }

    public void sendKey(int androidKeyCode, boolean down) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.key(androidKeyCode, down);
    }

    public void sendVirtualKey(int vk, boolean down) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return;
        c.virtualKey(vk, down);
    }

    /** 发送一组按键和弦，例如 Ctrl+C 传 {VK_CONTROL, VK_C}。 */
    public void sendChord(int... vkCodes) {
        if (vkCodes == null || vkCodes.length == 0) return;
        if (!acceptsInput()) return;
        for (int vk : vkCodes) sendVirtualKey(vk, true);
        for (int i = vkCodes.length - 1; i >= 0; i--) sendVirtualKey(vkCodes[i], false);
    }

    public boolean sendUnicodeText(String text) {
        ProtocolClient c = client;
        if (c == null || state != State.CONNECTED) return false;
        return c.text(text);
    }

    // ------------------------------------------------- FrameTarget 实现

    @Override
    public Bitmap bitmapFor(int width, int height) {
        if (width <= 0 || height <= 0) return framebuffer;
        synchronized (frameLock) {
            Bitmap old = framebuffer;
            if (old != null && !old.isRecycled()
                    && old.getWidth() == width && old.getHeight() == height) {
                pendingFramebuffer = null;
                return old;
            }
            Bitmap fresh = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
            if (old == null || old.isRecycled()) {
                framebuffer = fresh;
                pendingFramebuffer = null;
                fbWidth = width;
                fbHeight = height;
                return fresh;
            }
            // 已有画面在显示：保留旧画面，等新帧到达再切换，避免黑屏
            if (pendingFramebuffer != null && !pendingFramebuffer.isRecycled()) {
                pendingFramebuffer.recycle();
            }
            pendingFramebuffer = fresh;
            fbWidth = width;
            fbHeight = height;
            Log.i(TAG, "framebuffer pending " + width + "x" + height);
            return fresh;
        }
    }

    @Override
    public Object lock() {
        return frameLock;
    }

    // -------------------------------------------- ProtocolClient.Listener

    @Override
    public void onFramebufferSize(int width, int height) {
        fbWidth = width;
        fbHeight = height;
        bitmapFor(width, height);
        main.post(() -> {
            if (callback != null) callback.onFrameDirty(0, 0, width, height);
        });
    }

    @Override
    public void onFrameUpdated(int x, int y, int width, int height) {
        boolean swapped;
        synchronized (frameLock) {
            swapped = pendingFramebuffer == null;
        }
        if (swapped) {
            main.post(() -> {
                if (callback != null) callback.onFrameDirty(x, y, width, height);
            });
            return;
        }
        // 新尺寸首帧到达：切换位图并整屏刷新
        synchronized (frameLock) {
            Bitmap old = framebuffer;
            framebuffer = pendingFramebuffer;
            pendingFramebuffer = null;
            if (old != null && !old.isRecycled()) old.recycle();
        }
        Log.i(TAG, "framebuffer swapped");
        main.post(() -> {
            if (callback != null) callback.onFrameDirty(0, 0, fbWidth, fbHeight);
        });
    }

    @Override
    public void onConnected() {
        main.removeCallbacks(timeoutTask);
        reconnectAttempt = 0;
        main.post(() -> {
            setState(State.CONNECTED);
            if (callback != null) callback.onConnected(fbWidth, fbHeight);
        });
    }

    @Override
    public void onFailure(String reason) {
        Log.e(TAG, "failure: " + reason + " state=" + state);
        onAttemptFailed(reason);
    }

    @Override
    public void onClosed(String reason) {
        Log.i(TAG, "closed: " + reason + " state=" + state);
        if (state == State.CLOSING || userInitiatedClose) return;
        if (state == State.CONNECTED) {
            scheduleReconnect(reason);
        } else {
            onAttemptFailed(reason);
        }
    }

    /**
     * 一次连接尝试失败。
     * 首次连接直接结束；重连阶段只关闭协议客户端，保留最后一帧，进入下一轮。
     */
    private void onAttemptFailed(String reason) {
        main.removeCallbacks(timeoutTask);
        if (state == State.RECONNECTING) {
            Log.w(TAG, "reconnect attempt failed: " + reason);
            scheduleReconnect(reason);
            return;
        }
        final String msg = reason;
        new Thread(() -> {
            teardown();
            setState(State.IDLE);
            main.post(() -> {
                if (callback != null) callback.onSessionEnded(msg);
            });
        }, "rdp-fail").start();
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

    private void postStatus(String s) {
        main.post(() -> {
            if (callback != null) callback.onStatus(s);
        });
    }
}
