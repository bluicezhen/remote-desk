package com.example.probe;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/**
 * 探针主界面（运行在主屏）：
 * - 枚举所有 Display 并打印
 * - 在第一个 presentation-capable 的副屏上挂 ProbePresentation
 * - 主屏提供一块触控板，用于验证"手机当触控板"的输入链路
 */
public class MainActivity extends Activity implements DisplayManager.DisplayListener {

    private static final String TAG = "PROBE";

    /** 触控板位移到眼镜光标的放大倍数 */
    private static final float SENSITIVITY = 1.6f;

    private DisplayManager displayManager;
    private ProbePresentation presentation;
    private TextView statusView;
    private TextView touchView;
    private int targetDisplayId = Display.INVALID_DISPLAY;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        displayManager = (DisplayManager) getSystemService(Context.DISPLAY_SERVICE);

        buildUi();
        dumpDisplays();

        displayManager.registerDisplayListener(this, null);
        attachPresentation();
    }

    private void buildUi() {
        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.rgb(16, 16, 20));

        LinearLayout column = new LinearLayout(this);
        column.setOrientation(LinearLayout.VERTICAL);

        statusView = new TextView(this);
        statusView.setTextColor(Color.WHITE);
        statusView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 13);
        statusView.setPadding(24, 40, 24, 16);
        statusView.setText("initializing...");

        touchView = new TextView(this);
        touchView.setTextColor(Color.rgb(120, 220, 255));
        touchView.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 16);
        touchView.setPadding(24, 8, 24, 8);
        touchView.setText("touchpad: no events yet");

        TouchPadView pad = new TouchPadView(this);
        LinearLayout.LayoutParams padParams = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        padParams.setMargins(24, 8, 24, 24);

        Button retry = new Button(this);
        retry.setText("RE-DETECT DISPLAYS");
        retry.setOnClickListener(v -> {
            dumpDisplays();
            attachPresentation();
        });

        column.addView(statusView);
        column.addView(touchView);
        column.addView(pad, padParams);
        column.addView(retry, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        root.addView(column, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);
    }

    /** 打印所有 Display 的关键属性 */
    private void dumpDisplays() {
        Display[] all = displayManager.getDisplays();
        StringBuilder sb = new StringBuilder();
        sb.append("displays=").append(all.length).append("\n");

        for (Display d : all) {
            android.util.DisplayMetrics m = new android.util.DisplayMetrics();
            d.getMetrics(m);
            boolean canPresent = (d.getFlags() & Display.FLAG_PRESENTATION) != 0;
            boolean secure = (d.getFlags() & Display.FLAG_SECURE) != 0;

            sb.append("#").append(d.getDisplayId())
              .append(" \"").append(d.getName()).append("\"")
              .append(" ").append(m.widthPixels).append("x").append(m.heightPixels)
              .append(" ").append(m.densityDpi).append("dpi")
              .append(" PRESENTATION=").append(canPresent)
              .append(" SECURE=").append(secure)
              .append(" flags=0x").append(Integer.toHexString(d.getFlags()))
              .append("\n");

            Log.i(TAG, "display id=" + d.getDisplayId()
                    + " name=" + d.getName()
                    + " size=" + m.widthPixels + "x" + m.heightPixels
                    + " density=" + m.densityDpi
                    + " flags=0x" + Integer.toHexString(d.getFlags())
                    + " presentation=" + canPresent
                    + " state=" + d.getState());
        }

        statusView.setText(sb.toString());
        Log.i(TAG, sb.toString().replace('\n', ' '));
    }

    /** 找一个可作为 Presentation 目标的副屏并挂上去 */
    private void attachPresentation() {
        dismissPresentation();

        Display target = null;
        for (Display d : displayManager.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                target = d;
                break;
            }
        }
        if (target == null) {
            // 退路：任何非默认屏
            for (Display d : displayManager.getDisplays()) {
                if (d.getDisplayId() != Display.DEFAULT_DISPLAY) {
                    target = d;
                    break;
                }
            }
        }

        if (target == null) {
            targetDisplayId = Display.INVALID_DISPLAY;
            statusView.append("\n\nNO secondary display found");
            Log.w(TAG, "no secondary display found");
            return;
        }

        targetDisplayId = target.getDisplayId();
        try {
            presentation = new ProbePresentation(this, target);
            presentation.setOnDismissListener(d -> Log.w(TAG, "presentation dismissed"));
            presentation.show();
            statusView.append("\n\npresentation attached -> display " + targetDisplayId);
            Log.i(TAG, "presentation.show() succeeded on display " + targetDisplayId);
        } catch (Throwable t) {
            statusView.append("\n\npresentation FAILED: " + t);
            Log.e(TAG, "presentation.show() failed on display " + targetDisplayId, t);
            presentation = null;
        }
    }

    private void dismissPresentation() {
        if (presentation != null) {
            try {
                presentation.dismiss();
            } catch (Throwable t) {
                Log.w(TAG, "dismiss failed", t);
            }
            presentation = null;
        }
    }

    // ---------- DisplayListener ----------

    @Override
    public void onDisplayAdded(int displayId) {
        Log.i(TAG, "onDisplayAdded " + displayId);
        dumpDisplays();
        attachPresentation();
    }

    @Override
    public void onDisplayRemoved(int displayId) {
        Log.i(TAG, "onDisplayRemoved " + displayId);
        if (displayId == targetDisplayId) {
            dismissPresentation();
        }
        dumpDisplays();
    }

    @Override
    public void onDisplayChanged(int displayId) {
        Log.i(TAG, "onDisplayChanged " + displayId);
    }

    @Override
    protected void onDestroy() {
        dismissPresentation();
        displayManager.unregisterDisplayListener(this);
        super.onDestroy();
    }

    // ---------- 触控板 ----------

    private class TouchPadView extends View {

        private final Paint bgPaint = new Paint();
        private final Paint dotPaint = new Paint();
        private final Paint borderPaint = new Paint();

        private float lastX = -1, lastY = -1;
        private float accumX = 0, accumY = 0;
        private float prevHoverX = -1, prevHoverY = -1;

        private void forwardMotion(float dx, float dy) {
            if (presentation != null) {
                presentation.moveCursor(dx * SENSITIVITY, dy * SENSITIVITY);
            }
        }

        TouchPadView(Context context) {
            super(context);
            bgPaint.setColor(Color.rgb(30, 32, 38));
            dotPaint.setColor(Color.rgb(0, 255, 130));
            dotPaint.setAntiAlias(true);
            borderPaint.setColor(Color.rgb(70, 74, 84));
            borderPaint.setStyle(Paint.Style.STROKE);
            borderPaint.setStrokeWidth(4f);
            setWillNotDraw(false);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);
            canvas.drawRect(2, 2, getWidth() - 2, getHeight() - 2, borderPaint);
            if (lastX >= 0) {
                canvas.drawCircle(lastX, lastY, 36f, dotPaint);
            }
        }

        @Override
        public boolean onHoverEvent(MotionEvent event) {
            Log.i(TAG, "PAD-HOVER action=" + event.getActionMasked()
                    + " x=" + event.getX() + " y=" + event.getY()
                    + " source=0x" + Integer.toHexString(event.getSource()));
            touchView.setText("mouse hover " + (int) event.getX() + "," + (int) event.getY());
            if (event.getActionMasked() == MotionEvent.ACTION_HOVER_MOVE) {
                if (prevHoverX >= 0) {
                    forwardMotion(event.getX() - prevHoverX, event.getY() - prevHoverY);
                }
                prevHoverX = event.getX();
                prevHoverY = event.getY();
            } else if (event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT) {
                prevHoverX = -1;
                prevHoverY = -1;
            }
            lastX = event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? -1 : event.getX();
            lastY = event.getActionMasked() == MotionEvent.ACTION_HOVER_EXIT ? -1 : event.getY();
            invalidate();
            return true;
        }

        @Override
        public boolean onGenericMotionEvent(MotionEvent event) {
            if (event.isFromSource(android.view.InputDevice.SOURCE_MOUSE)) {
                Log.i(TAG, "PAD-SCROLL action=" + event.getActionMasked()
                        + " vscroll=" + event.getAxisValue(MotionEvent.AXIS_VSCROLL)
                        + " hscroll=" + event.getAxisValue(MotionEvent.AXIS_HSCROLL));
                touchView.setText("mouse scroll v=" + event.getAxisValue(MotionEvent.AXIS_VSCROLL));
                return true;
            }
            return super.onGenericMotionEvent(event);
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastX = event.getX();
                    lastY = event.getY();
                    touchView.setText("DOWN at " + (int) lastX + "," + (int) lastY
                            + "  accum=" + (int) accumX + "," + (int) accumY);
                    break;
                case MotionEvent.ACTION_MOVE:
                    float dx = 0, dy = 0;
                    if (lastX >= 0) {
                        dx = event.getX() - lastX;
                        dy = event.getY() - lastY;
                        accumX += dx;
                        accumY += dy;
                    }
                    lastX = event.getX();
                    lastY = event.getY();
                    touchView.setText("MOVE d=" + (int) dx + "," + (int) dy
                            + "  accum=" + (int) accumX + "," + (int) accumY);
                    forwardMotion(dx, dy);
                    break;
                case MotionEvent.ACTION_UP:
                    if (Math.abs(accumX) < 12 && Math.abs(accumY) < 12) {
                        if (presentation != null) {
                            presentation.clickCursor();
                            Log.i(TAG, "PAD tap -> click on glasses");
                        }
                    }
                    lastX = -1;
                    lastY = -1;
                    break;
                case MotionEvent.ACTION_CANCEL:
                    lastX = -1;
                    lastY = -1;
                    break;
            }
            invalidate();
            return true;
        }
    }
}
