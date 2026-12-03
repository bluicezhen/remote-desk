package com.example.rdp;

import android.graphics.Bitmap;
import android.util.Log;

/**
 * LibVNCClient 的 JNI 入口。
 *
 * 只支持单连接：RFB 循环跑在 native 线程，Java 侧轮询状态与脏标记。
 * 之所以不做反向 JNI 回调，是为了避免跨线程 JNIEnv 管理带来的复杂度与崩溃风险。
 */
final class VncClient {

    private static final String TAG = "RDP";

    /** 与 native 侧 VNC_STATE_* 对应。 */
    static final int STATE_IDLE = 0;
    static final int STATE_CONNECTING = 1;
    static final int STATE_CONNECTED = 2;
    static final int STATE_FAILED = 3;
    static final int STATE_CLOSED = 4;

    /** 原生库是否可用；缺失时 RDP 仍应可用，只在选择 VNC 时提示。 */
    private static final boolean AVAILABLE;

    static {
        boolean ok;
        try {
            System.loadLibrary("vnc-android");
            ok = true;
        } catch (Throwable t) {
            Log.e(TAG, "libvnc-android 加载失败", t);
            ok = false;
        }
        AVAILABLE = ok;
    }

    static boolean isAvailable() {
        return AVAILABLE;
    }

    private VncClient() {
    }

    static native long nativeCreate();

    static native boolean nativeConnect(long handle, String host, int port, String password);

    static native int nativeGetState(long handle);

    static native String nativeGetError(long handle);

    static native int nativeGetWidth(long handle);

    static native int nativeGetHeight(long handle);

    static native boolean nativeIsDirty(long handle);

    static native boolean nativeCopyFrame(long handle, Bitmap bitmap);

    static native boolean nativePointer(long handle, int x, int y, int buttonMask);

    static native boolean nativeKey(long handle, int keysym, boolean down);

    static native void nativeDisconnect(long handle);

    static native void nativeDestroy(long handle);
}
