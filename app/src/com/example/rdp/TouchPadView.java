package com.example.rdp;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.View;

import com.freerdp.freerdpcore.services.LibFreeRDP;

/**
 * 触控板：把手指的相对位移与手势，以及物理鼠标事件，转换成远程指针输入。
 *
 * 两套输入路径：
 *  1. 触屏：相对移动 / 轻点左键 / 双指右键 / 双指滚动 / 长按拖动
 *  2. 物理鼠标：指针捕获（Pointer Capture）下的相对位移与按键
 *
 * 物理鼠标必须捕获：不捕获时用的是系统指针绝对位置，一旦系统指针顶到主屏边缘，
 * hover 事件就停止投递，虚拟光标也随之卡死。
 */
public class TouchPadView extends View {

    private static final String TAG = "RDP";
    private static final long LONG_PRESS_MS = 400;

    public interface Host {
        RemoteSession session();

        /** 指针移动后通知界面刷新自绘光标。 */
        void onCursorMoved();

        /** 点击反馈。 */
        void onCursorPulse();
    }

    private final Host host;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Paint borderPaint = new Paint();

    private float sensitivity = 1.8f;
    private float pointerX = 960f;
    private float pointerY = 540f;

    // 触屏状态
    private float lastX = -1, lastY = -1;
    private float travel = 0;
    private boolean twoFinger = false;
    private float twoFingerBaseY = 0;
    private float scrollAccum = 0;

    // 长按拖动状态
    private boolean longPressFired = false;
    /** 双指点击已发出右键，需抑制随后剩余手指抬起触发的左键。 */
    private boolean suppressNextLeftClick = false;
    private boolean dragging = false;
    private Runnable longPressTask;

    private void initLongPressTask() {
        longPressTask = () -> {
        if (lastX >= 0 && !twoFinger) {
            longPressFired = true;
            dragging = true;
            RemoteSession s = host.session();
            if (s != null && s.acceptsInput()) {
                s.button(LibFreeRDP.PTRFLAGS_LBUTTON, true);
                host.onCursorPulse();
                Log.i(TAG, "long press -> drag start");
            }
        }
        };
    }

    // 物理鼠标状态
    private int lastButtonState = 0;
    private float prevHoverX = -1, prevHoverY = -1;

    public TouchPadView(Context c, Host host) {
        super(c);
        this.host = host;
        initLongPressTask();
        setBackgroundColor(0xFF1E2026);
        setFocusable(true);
        setFocusableInTouchMode(true);

        borderPaint.setColor(0xFF464A54);
        borderPaint.setStyle(Paint.Style.STROKE);
        borderPaint.setStrokeWidth(4f);

        setOnCapturedPointerListener((view, event) -> handleCapturedPointer(event));
    }

    public void setSensitivity(float s) {
        sensitivity = s;
    }

    public void resetPointer(int remoteWidth, int remoteHeight) {
        pointerX = remoteWidth / 2f;
        pointerY = remoteHeight / 2f;
        RemoteSession s = host.session();
        if (s != null) {
            s.setCursor((int) pointerX, (int) pointerY);
            s.movePointer((int) pointerX, (int) pointerY);
        }
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        canvas.drawRect(2, 2, getWidth() - 2, getHeight() - 2, borderPaint);
    }

    // -------------------------------------------------- 实体键盘（焦点层）

    /**
     * 连接期间在触控板上消费实体按键。
     *
     * 为什么不能只在 Activity.dispatchKeyEvent 里转发：
     * padView 持有焦点时，方向键会被 ViewGroup 的焦点搜索逻辑吃掉
     * （用来在 EditText / Button 之间移动焦点），根本到不了 Activity。
     * 在焦点 View 上接住并转发，才能让方向键真正送到远程桌面。
     */
    @Override
    public boolean onKeyDown(int keyCode, KeyEvent event) {
        return forwardKey(keyCode, true);
    }

    @Override
    public boolean onKeyUp(int keyCode, KeyEvent event) {
        return forwardKey(keyCode, false);
    }

    private boolean forwardKey(int keyCode, boolean down) {
        RemoteSession s = host.session();
        if (s == null || !s.acceptsInput()) return false;
        s.sendKey(keyCode, down);
        return true;
    }

    // ------------------------------------------------------ 物理鼠标

    private boolean handleCapturedPointer(MotionEvent event) {
        syncButtons(event.getButtonState());
        switch (event.getAction()) {
            case MotionEvent.ACTION_MOVE:
                // 捕获模式下 getX/getY 是相对位移
                moveRemote(event.getX(), event.getY());
                return true;
            case MotionEvent.ACTION_SCROLL: {
                float v = event.getAxisValue(MotionEvent.AXIS_VSCROLL);
                float h = event.getAxisValue(MotionEvent.AXIS_HSCROLL);
                RemoteSession s = host.session();
                if (s == null) return true;
                if (v != 0) {
                    s.wheel(v > 0 ? 1 : -1);
                    return true;
                }
                if (h != 0) {
                    s.hwheel(h > 0 ? 1 : -1);
                    return true;
                }
                return true;
            }
            case MotionEvent.ACTION_DOWN:
            case MotionEvent.ACTION_UP:
            case MotionEvent.ACTION_BUTTON_PRESS:
            case MotionEvent.ACTION_BUTTON_RELEASE:
                host.onCursorPulse();
                return true;
            default:
                return false;
        }
    }

    /**
     * 用 buttonState 的差异驱动按键。
     * 捕获模式下按键通过 ACTION_BUTTON_PRESS/RELEASE 投递，
     * 且不同设备上报的 action 组合不一致，比对状态最稳。
     */
    private void syncButtons(int state) {
        RemoteSession s = host.session();
        if (s == null || state == lastButtonState) return;
        int changed = state ^ lastButtonState;

        if ((changed & MotionEvent.BUTTON_PRIMARY) != 0) {
            s.button(LibFreeRDP.PTRFLAGS_LBUTTON,
                    (state & MotionEvent.BUTTON_PRIMARY) != 0);
        }
        if ((changed & MotionEvent.BUTTON_SECONDARY) != 0) {
            s.button(LibFreeRDP.PTRFLAGS_RBUTTON,
                    (state & MotionEvent.BUTTON_SECONDARY) != 0);
        }
        if ((changed & MotionEvent.BUTTON_TERTIARY) != 0) {
            s.button(LibFreeRDP.PTRFLAGS_MBUTTON,
                    (state & MotionEvent.BUTTON_TERTIARY) != 0);
        }
        lastButtonState = state;
    }

    /** 未捕获时的鼠标悬停（兜底路径）。 */
    @Override
    public boolean onHoverEvent(MotionEvent e) {
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_HOVER_ENTER:
            case MotionEvent.ACTION_HOVER_MOVE:
                if (prevHoverX >= 0) {
                    moveRemote(e.getX() - prevHoverX, e.getY() - prevHoverY);
                }
                prevHoverX = e.getX();
                prevHoverY = e.getY();
                return true;
            case MotionEvent.ACTION_HOVER_EXIT:
                prevHoverX = -1;
                prevHoverY = -1;
                return true;
            default:
                return super.onHoverEvent(e);
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent e) {
        if (e.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
            float v = e.getAxisValue(MotionEvent.AXIS_VSCROLL);
            RemoteSession s = host.session();
            if (v != 0 && s != null) {
                s.wheel(v > 0 ? 1 : -1);
                return true;
            }
        }
        return super.onGenericMotionEvent(e);
    }

    // ---------------------------------------------------------- 触屏

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        int count = e.getPointerCount();
        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                lastX = e.getX();
                lastY = e.getY();
                travel = 0;
                twoFinger = false;
                longPressFired = false;
                dragging = false;
                handler.postDelayed(longPressTask, LONG_PRESS_MS);
                return true;

            case MotionEvent.ACTION_POINTER_DOWN:
                handler.removeCallbacks(longPressTask);
                if (count >= 2) {
                    twoFinger = true;
                    twoFingerBaseY = e.getY();
                }
                return true;

            case MotionEvent.ACTION_MOVE:
                if (twoFinger && count >= 2) {
                    float dy = e.getY() - twoFingerBaseY;
                    twoFingerBaseY = e.getY();
                    scrollAccum += dy;
                    RemoteSession s = host.session();
                    if (Math.abs(scrollAccum) > 40 && s != null) {
                        s.wheel(scrollAccum < 0 ? 1 : -1);
                        scrollAccum = 0;
                    }
                    return true;
                }
                if (lastX >= 0) {
                    float dx = e.getX() - lastX;
                    float dy = e.getY() - lastY;
                    travel += Math.abs(dx) + Math.abs(dy);
                    if (travel > 12 && !dragging) {
                        handler.removeCallbacks(longPressTask);
                    }
                    moveRemote(dx, dy);
                }
                lastX = e.getX();
                lastY = e.getY();
                return true;

            case MotionEvent.ACTION_UP:
                handler.removeCallbacks(longPressTask);
                if (dragging) {
                    RemoteSession s = host.session();
                    if (s != null) s.button(LibFreeRDP.PTRFLAGS_LBUTTON, false);
                    dragging = false;
                } else if (!twoFinger && travel < 16) {
                    if (suppressNextLeftClick) {
                        // 双指点击已经发过右键，这里再发左键会把刚弹出的右键菜单关掉
                        suppressNextLeftClick = false;
                    } else {
                        clickButton(LibFreeRDP.PTRFLAGS_LBUTTON);
                    }
                }
                lastX = -1;
                lastY = -1;
                twoFinger = false;
                longPressFired = false;
                return true;

            case MotionEvent.ACTION_POINTER_UP:
                handler.removeCallbacks(longPressTask);
                if (twoFinger && count == 2 && travel < 16) {
                    clickButton(LibFreeRDP.PTRFLAGS_RBUTTON);
                    suppressNextLeftClick = true;
                }
                twoFinger = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                handler.removeCallbacks(longPressTask);
                if (dragging) {
                    RemoteSession s = host.session();
                    if (s != null) s.button(LibFreeRDP.PTRFLAGS_LBUTTON, false);
                    dragging = false;
                }
                lastX = -1;
                lastY = -1;
                twoFinger = false;
                return true;

            default:
                return super.onTouchEvent(e);
        }
    }

    private void clickButton(int flag) {
        RemoteSession s = host.session();
        if (s == null || !s.acceptsInput()) return;
        s.button(flag, true);
        s.button(flag, false);
        host.onCursorPulse();
    }

    // ---------------------------------------------------------- 指针

    private void moveRemote(float dx, float dy) {
        RemoteSession s = host.session();
        if (s == null || !s.acceptsInput()) return;

        int w = s.getFramebufferWidth();
        int h = s.getFramebufferHeight();
        if (w <= 0 || h <= 0) return;

        pointerX = clamp(pointerX + dx * sensitivity, 0, w - 1);
        pointerY = clamp(pointerY + dy * sensitivity, 0, h - 1);
        s.movePointer((int) pointerX, (int) pointerY);
        host.onCursorMoved();
    }

    /** 供外部（如 onConnected）同步指针初始位置。 */
    public void syncPointerFromSession() {
        RemoteSession s = host.session();
        if (s == null) return;
        pointerX = s.getCursorX();
        pointerY = s.getCursorY();
    }

    private float clamp(float v, float lo, float hi) {
        return v < lo ? lo : (v > hi ? hi : v);
    }
}
