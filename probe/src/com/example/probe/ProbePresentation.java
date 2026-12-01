package com.example.probe;

import android.app.Presentation;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.TextView;

/**
 * 在副屏（AR 眼镜）上显示全屏界面，并绘制一个"软件光标"。
 *
 * 必须自绘光标的原因：系统鼠标指针只存在于主屏，不会跨屏路由
 * （dumpsys input 中 MousePointerControllers / CursorStatesByDisplay 都没有 display 13）。
 */
public class ProbePresentation extends Presentation {

    private static final String TAG = "PROBE";

    private TextView bigText;
    private TextView infoText;
    private CursorView cursor;
    private int heightPx = 1080;

    public ProbePresentation(Context outerContext, Display display) {
        super(outerContext, display);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final Context ctx = getContext();
        final Display display = getDisplay();

        android.util.DisplayMetrics dm = new android.util.DisplayMetrics();
        if (display != null) {
            display.getMetrics(dm);
            heightPx = dm.heightPixels;
        }

        FrameLayout root = new FrameLayout(ctx);
        root.setBackgroundColor(Color.BLACK);

        bigText = new TextView(ctx);
        bigText.setTextColor(Color.rgb(0, 255, 120));
        bigText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, heightPx / 8f);
        bigText.setGravity(Gravity.CENTER);
        bigText.setText("PROBE OK");
        root.addView(bigText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        infoText = new TextView(ctx);
        infoText.setTextColor(Color.WHITE);
        infoText.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, heightPx / 36f);
        infoText.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.BOTTOM);
        infoText.setPadding(0, 0, 0, (int) (heightPx * 0.06f));
        infoText.setText(describeDisplay(dm));
        root.addView(infoText, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        // 软件光标放在最上层
        cursor = new CursorView(ctx, heightPx);
        root.addView(cursor, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                            | WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS);

            // 眼镜是横屏设备，Presentation 默认跟随宿主 Activity 朝向，
            // 不显式指定会被旋转 90°。
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
            w.setAttributes(attrs);
        }

        Log.i(TAG, "Presentation.onCreate display=" + (display == null ? -1 : display.getDisplayId())
                + " metrics=" + dm.widthPixels + "x" + dm.heightPixels + " dpi=" + dm.densityDpi);
    }

    private String describeDisplay(android.util.DisplayMetrics dm) {
        Display d = getDisplay();
        if (d == null) {
            return "display=null";
        }
        return "displayId=" + d.getDisplayId()
                + "   " + dm.widthPixels + "x" + dm.heightPixels
                + "   " + dm.densityDpi + "dpi"
                + "   " + d.getRefreshRate() + "Hz";
    }

    /** 触控板位移 → 移动眼镜上的软件光标 */
    public void moveCursor(float dx, float dy) {
        if (cursor != null) {
            cursor.moveBy(dx, dy);
        }
    }

    /** 触控板点击 → 光标处闪烁 */
    public void clickCursor() {
        if (cursor != null) {
            cursor.pulse();
        }
    }

    // ---------------- 软件光标 ----------------

    private static class CursorView extends View {

        private final Paint arrowPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint outlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final android.graphics.Path path = new android.graphics.Path();

        private final float scale;
        private float x;
        private float y;
        private long pulseAt = 0;

        CursorView(Context ctx, int heightPx) {
            super(ctx);
            scale = heightPx / 40f;
            arrowPaint.setColor(Color.WHITE);
            arrowPaint.setStyle(Paint.Style.FILL);
            outlinePaint.setColor(Color.BLACK);
            outlinePaint.setStyle(Paint.Style.STROKE);
            outlinePaint.setStrokeWidth(Math.max(2f, scale / 10f));
            pulsePaint.setColor(Color.rgb(0, 255, 130));
            pulsePaint.setStyle(Paint.Style.STROKE);
            pulsePaint.setStrokeWidth(Math.max(2f, scale / 8f));
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (x == 0 && y == 0) {
                x = w / 2f;
                y = h / 2f;
            }
        }

        void moveBy(float dx, float dy) {
            x = Math.max(0, Math.min(getWidth(), x + dx));
            y = Math.max(0, Math.min(getHeight(), y + dy));
            invalidate();
        }

        void pulse() {
            pulseAt = System.currentTimeMillis();
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);

            float s = scale;
            path.reset();
            path.moveTo(x, y);
            path.lineTo(x, y + s);
            path.lineTo(x + s * 0.26f, y + s * 0.74f);
            path.lineTo(x + s * 0.42f, y + s * 1.08f);
            path.lineTo(x + s * 0.58f, y + s * 1.00f);
            path.lineTo(x + s * 0.42f, y + s * 0.66f);
            path.lineTo(x + s * 0.70f, y + s * 0.66f);
            path.close();
            canvas.drawPath(path, arrowPaint);
            canvas.drawPath(path, outlinePaint);

            long dt = System.currentTimeMillis() - pulseAt;
            if (dt < 400) {
                float r = s * (0.5f + dt / 400f * 1.5f);
                pulsePaint.setAlpha((int) (255 * (1 - dt / 400f)));
                canvas.drawCircle(x, y, r, pulsePaint);
                postInvalidateOnAnimation();
            }
        }
    }
}
