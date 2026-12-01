package com.freerdp.freerdpcore.services;

import android.content.Context;
import android.graphics.Bitmap;

/**
 * 自写的精简 JNI 包装层。
 *
 * 约束（由 native 侧硬编码决定，不可更改）：
 *  - 包名与类名必须是 com.freerdp.freerdpcore.services.LibFreeRDP
 *    （见 android_freerdp_jni.h 的 JAVA_LIBFREERDP_CLASS）
 *  - 必须保留 public 无参构造函数：native 在 JNI_OnLoad 时会 NewObject 一个实例，
 *    随后以【静态方法】的形式回调 OnXxx
 *  - native 方法签名必须与 android_freerdp.c 中的 JNI 定义逐一对应
 *
 * 本类故意不包含 FreeRDP 上游的 MPL-2.0 实现代码，只保留契约本身。
 */
public final class LibFreeRDP {

    static {
        // 必须逐个显式加载，不能依赖动态链接器自动解析依赖。
        //
        // 原因：libwinpr3.so 的 winpr_jni_attach_thread() 依赖它自己 JNI_OnLoad 里设置的 jniVm，
        // 而 JNI_OnLoad 只在本库被 System.loadLibrary 显式加载时才触发；
        // 作为别人的 DT_NEEDED 依赖被链接器带进来时不会执行。
        // 漏掉这一步会导致 freerdp_settings_new → freerdp_getApplicationDetailsVendor
        // → winpr_jni_attach_thread 处空指针崩溃（Release 构建下 WINPR_ASSERT 被编译掉）。
        System.loadLibrary("winpr3");
        System.loadLibrary("freerdp3");
        System.loadLibrary("freerdp-client3");
        System.loadLibrary("freerdp-android");
    }

    /** native 侧需要它来 NewObject，勿删。 */
    public LibFreeRDP() {
    }

    // ---------------------------------------------------------------- native

    public static native long freerdp_new(Context context);

    public static native void freerdp_free(long inst);

    public static native void freerdp_set_foreground(long inst, boolean foreground);

    public static native String freerdp_get_last_error_string(long inst);

    public static native boolean freerdp_parse_arguments(long inst, String[] arguments);

    public static native boolean freerdp_connect(long inst);

    public static native boolean freerdp_disconnect(long inst);

    public static native boolean freerdp_update_graphics(long inst, Bitmap bitmap,
                                                         int x, int y, int width, int height);

    public static native boolean freerdp_send_cursor_event(long inst, int x, int y, int flags);

    public static native boolean freerdp_send_key_event(long inst, int keycode, boolean down);

    public static native boolean freerdp_send_unicodekey_event(long inst, int keycode, boolean down);

    public static native boolean freerdp_is_unicode_input_supported(long inst);

    public static native boolean freerdp_send_monitor_layout(long inst, int width, int height);

    public static native String freerdp_get_jni_version();

    public static native boolean freerdp_has_h264();

    public static native boolean freerdp_has_camera_redirection();

    public static native String freerdp_get_version();

    public static native String freerdp_get_build_revision();

    public static native String freerdp_get_build_config();

    // ------------------------------------------------------------ callbacks
    // 以下方法由 native 线程调用，绝不能在调用线程直接操作 UI。

    public interface Listener {
        void onPreConnect(long inst);

        void onConnectionSuccess(long inst);

        void onConnectionFailure(long inst);

        void onDisconnecting(long inst);

        void onDisconnected(long inst);

        void onReconnecting(long inst);

        void onSettingsChanged(long inst, int width, int height, int bpp);

        void onGraphicsUpdate(long inst, int x, int y, int width, int height);

        void onGraphicsResize(long inst, int width, int height, int bpp);

        void onPointerSet(long inst, int[] pixels, int width, int height, int hotX, int hotY);

        void onPointerSetNull(long inst);

        void onPointerSetDefault(long inst);
    }

    private static volatile Listener sListener;

    public static void setListener(Listener listener) {
        sListener = listener;
    }

    public static void OnPreConnect(long inst) {
        Listener l = sListener;
        if (l != null) l.onPreConnect(inst);
    }

    public static void OnConnectionSuccess(long inst) {
        Listener l = sListener;
        if (l != null) l.onConnectionSuccess(inst);
    }

    public static void OnConnectionFailure(long inst) {
        Listener l = sListener;
        if (l != null) l.onConnectionFailure(inst);
    }

    public static void OnDisconnecting(long inst) {
        Listener l = sListener;
        if (l != null) l.onDisconnecting(inst);
    }

    public static void OnDisconnected(long inst) {
        Listener l = sListener;
        if (l != null) l.onDisconnected(inst);
    }

    public static void OnReconnecting(long inst) {
        Listener l = sListener;
        if (l != null) l.onReconnecting(inst);
    }

    public static void OnSettingsChanged(long inst, int width, int height, int bpp) {
        Listener l = sListener;
        if (l != null) l.onSettingsChanged(inst, width, height, bpp);
    }

    public static void OnGraphicsUpdate(long inst, int x, int y, int width, int height) {
        Listener l = sListener;
        if (l != null) l.onGraphicsUpdate(inst, x, y, width, height);
    }

    public static void OnGraphicsResize(long inst, int width, int height, int bpp) {
        Listener l = sListener;
        if (l != null) l.onGraphicsResize(inst, width, height, bpp);
    }

    public static void OnPointerSet(long inst, int[] pixels, int width, int height,
                                    int hotX, int hotY) {
        Listener l = sListener;
        if (l != null) l.onPointerSet(inst, pixels, width, height, hotX, hotY);
    }

    public static void OnPointerSetNull(long inst) {
        Listener l = sListener;
        if (l != null) l.onPointerSetNull(inst);
    }

    public static void OnPointerSetDefault(long inst) {
        Listener l = sListener;
        if (l != null) l.onPointerSetDefault(inst);
    }

    /** native 会询问是否启用实验特性；本项目一律拒绝。 */
    public static boolean OnExperimentalFeature(long inst, int feature) {
        return false;
    }

    // 以下通道在本项目中全部关闭，保留空实现以避免 native 侧报 "failed to get method id"。

    public static void OnRemoteClipboardChanged(long inst, String data) {
    }

    public static void OnRemoteClipboardImageChanged(long inst, byte[] data) {
    }

    public static void OnRailWindowUpdate(long inst, long windowId, int width, int height, int[] data) {
    }

    public static void OnRailWindowMove(long inst, long windowId, int x, int y, int w, int h) {
    }

    public static void OnRailWindowHide(long inst, long windowId) {
    }

    public static void OnRailWindowDestroy(long inst, long windowId) {
    }

    public static void OnRailSessionEnd(long inst) {
    }

    public static void OnRailMonitoredDesktop(long inst, long[] windowIds, long activeWindowId) {
    }

    // -------------------------------------------------------- pointer flags

    public static final int PTRFLAGS_LBUTTON = 0x1000;
    public static final int PTRFLAGS_RBUTTON = 0x2000;
    public static final int PTRFLAGS_MBUTTON = 0x4000;
    public static final int PTRFLAGS_DOWN = 0x8000;
    public static final int PTRFLAGS_MOVE = 0x0800;
    public static final int PTRFLAGS_WHEEL = 0x0200;
    public static final int PTRFLAGS_WHEEL_NEGATIVE = 0x0100;
    public static final int PTRFLAGS_HWHEEL = 0x0400;
    public static final int WHEEL_DELTA = 0x0078;
}
