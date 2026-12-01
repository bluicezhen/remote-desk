package com.example.rdp;

import android.app.Presentation;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.ColorDrawable;
import android.os.Bundle;
import android.util.Log;
import android.view.Display;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * 呈现在 AR 眼镜 / 外接显示器上的远程桌面画面。
 *
 * 已实测约束（见 docs/device-probe-xiaomi15.md）：
 *  1. 系统处于镜像模式时，全屏不透明的 Presentation 可以完全覆盖镜像内容
 *  2. 系统鼠标指针不会跨屏，因此光标必须自绘
 *
 * 性能结构（关键）：
 * 桌面位图与光标是**两个独立的 View**。
 * 原因：Presentation 窗口是硬件加速的，native 写过的 Bitmap 会使其 GL 纹理失效，
 * 任何一次重绘都会把整张位图（1920x1080 ≈ 8MB）重新上传 GPU。
 * 若把光标画在同一个 View 里，鼠标每移动一次就触发一次全图上传，必然卡顿。
 * 拆开之后，指针移动只重绘光标图层的一小块。
 */
public class DesktopPresentation extends Presentation {

    private static final String TAG = "RDP";

    private final RemoteSession session;
    private DesktopView desktopView;
    private CursorView cursorView;

    public DesktopPresentation(Context outerContext, Display display, RemoteSession session) {
        super(outerContext, display);
        this.session = session;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        // 兜底：若键盘焦点落在外接屏这个窗口上，也要能把按键转发回远程会话
        FrameLayout root = new FrameLayout(getContext()) {
            @Override
            public boolean dispatchKeyEvent(android.view.KeyEvent event) {
                if (session.acceptsInput()) {
                    int action = event.getAction();
                    if (action == android.view.KeyEvent.ACTION_DOWN
                            || action == android.view.KeyEvent.ACTION_UP) {
                        session.sendKey(event.getKeyCode(),
                                action == android.view.KeyEvent.ACTION_DOWN);
                        return true;
                    }
                }
                return super.dispatchKeyEvent(event);
            }
        };
        root.setBackgroundColor(Color.BLACK);
        root.setFocusableInTouchMode(true);

        desktopView = new DesktopView(getContext(), session);
        root.addView(desktopView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        cursorView = new CursorView(getContext(), session, desktopView);
        root.addView(cursorView, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        setContentView(root);

        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.BLACK));
            w.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
            w.setFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);

            // 外接屏通常为横屏；不显式指定可能被旋转
            WindowManager.LayoutParams attrs = w.getAttributes();
            attrs.screenOrientation = ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE;
            w.setAttributes(attrs);
        }

        Log.i(TAG, "DesktopPresentation created on display " + getDisplay().getDisplayId());
    }

    @Override
    protected void onStop() {
        super.onStop();
        Log.w(TAG, "DesktopPresentation onStop");
    }

    /** 远程帧脏区域更新，只触碰桌面图层。 */
    public void refreshRect(int rx, int ry, int rw, int rh) {
        if (desktopView != null) desktopView.invalidateRemoteRect(rx, ry, rw, rh);
    }

    /** 整屏刷新。 */
    public void refresh() {
        if (desktopView != null) desktopView.invalidate();
    }

    /** 光标移动，只触碰光标图层。 */
    public void refreshCursor() {
        if (cursorView != null) cursorView.onCursorMoved();
    }

    /** 点击反馈。 */
    public void pulseCursor() {
        if (cursorView != null) cursorView.pulse();
    }

    public float[] remoteToCanvas(float rx, float ry) {
        return desktopView == null ? new float[]{rx, ry} : desktopView.remoteToCanvas(rx, ry);
    }

    // ------------------------------------------------------- 桌面图层

    private static class DesktopView extends View {

        private final RemoteSession session;
        private final Paint bitmapPaint = new Paint();
        private final Paint bgPaint = new Paint();
        private final Rect srcRect = new Rect();
        private final Rect dstClip = new Rect();
        private final RectF dstRect = new RectF();
        private final Rect clipRect = new Rect();

        DesktopView(Context ctx, RemoteSession session) {
            super(ctx);
            this.session = session;
            bgPaint.setColor(Color.BLACK);
            bitmapPaint.setDither(false);
        }

        void invalidateRemoteRect(int rx, int ry, int rw, int rh) {
            Bitmap bmp = session.getFramebuffer();
            if (bmp == null || bmp.isRecycled()) return;
            computeDstRect();
            if (dstRect.width() <= 0 || dstRect.height() <= 0) return;

            float sx = dstRect.width() / bmp.getWidth();
            float sy = dstRect.height() / bmp.getHeight();
            int l = (int) Math.floor(dstRect.left + rx * sx) - 1;
            int t = (int) Math.floor(dstRect.top + ry * sy) - 1;
            int r = (int) Math.ceil(dstRect.left + (rx + rw) * sx) + 1;
            int b = (int) Math.ceil(dstRect.top + (ry + rh) * sy) + 1;
            invalidate(l, t, r, b);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            canvas.drawRect(0, 0, getWidth(), getHeight(), bgPaint);

            Bitmap bmp = session.getFramebuffer();
            if (bmp == null || bmp.isRecycled()) return;

            computeDstRect();
            if (dstRect.width() <= 0 || dstRect.height() <= 0) return;

            // 按裁剪区反推源矩形，只绘制需要重绘的那一块
            canvas.getClipBounds(clipRect);
            float sxToSrc = bmp.getWidth() / dstRect.width();
            float syToSrc = bmp.getHeight() / dstRect.height();

            int sl = Math.max(0, (int) Math.floor((clipRect.left - dstRect.left) * sxToSrc));
            int st = Math.max(0, (int) Math.floor((clipRect.top - dstRect.top) * syToSrc));
            int sr = Math.min(bmp.getWidth(),
                    (int) Math.ceil((clipRect.right - dstRect.left) * sxToSrc));
            int sb = Math.min(bmp.getHeight(),
                    (int) Math.ceil((clipRect.bottom - dstRect.top) * syToSrc));

            if (sr <= sl || sb <= st) return;

            srcRect.set(sl, st, sr, sb);
            dstClip.set((int) (dstRect.left + sl / sxToSrc),
                    (int) (dstRect.top + st / syToSrc),
                    (int) (dstRect.left + sr / sxToSrc),
                    (int) (dstRect.top + sb / syToSrc));

            synchronized (session.frameLock()) {
                canvas.drawBitmap(bmp, srcRect, dstClip, bitmapPaint);
            }
        }

        private void computeDstRect() {
            Bitmap bmp = session.getFramebuffer();
            if (bmp == null) return;
            float vw = getWidth();
            float vh = getHeight();
            float bw = bmp.getWidth();
            float bh = bmp.getHeight();
            if (bw <= 0 || bh <= 0 || vw <= 0 || vh <= 0) return;
            float scale = Math.min(vw / bw, vh / bh);
            float w = bw * scale;
            float h = bh * scale;
            dstRect.set((vw - w) / 2f, (vh - h) / 2f, (vw + w) / 2f, (vh + h) / 2f);
            bitmapPaint.setFilterBitmap(Math.abs(scale - 1f) > 0.01f);
        }

        float[] remoteToCanvas(float rx, float ry) {
            Bitmap bmp = session.getFramebuffer();
            computeDstRect();
            if (bmp == null || dstRect.width() <= 0) return new float[]{rx, ry};
            float sx = dstRect.width() / bmp.getWidth();
            float sy = dstRect.height() / bmp.getHeight();
            return new float[]{dstRect.left + rx * sx, dstRect.top + ry * sy};
        }
    }

    // ------------------------------------------------------- 光标图层

    private static class CursorView extends View {

        private final RemoteSession session;
        private final DesktopView desktopView;
        private final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint pulsePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path = new Path();

        private long pulseAt = 0;
        private float lastCx = -1;
        private float lastCy = -1;

        CursorView(Context ctx, RemoteSession session, DesktopView desktopView) {
            super(ctx);
            this.session = session;
            this.desktopView = desktopView;

            fill.setColor(Color.WHITE);
            fill.setStyle(Paint.Style.FILL);
            stroke.setColor(Color.BLACK);
            stroke.setStyle(Paint.Style.STROKE);
            stroke.setStrokeWidth(3f);
            pulsePaint.setColor(Color.rgb(0, 255, 130));
            pulsePaint.setStyle(Paint.Style.STROKE);
            pulsePaint.setStrokeWidth(3f);
        }

        void pulse() {
            pulseAt = System.currentTimeMillis();
            invalidate();
        }

        void onCursorMoved() {
            if (!session.isConnected()) return;
            float[] p = desktopView.remoteToCanvas(session.getCursorX(), session.getCursorY());
            float s = cursorSize();
            if (lastCx >= 0) {
                invalidate((int) (lastCx - s), (int) (lastCy - s),
                        (int) (lastCx + s * 1.6f), (int) (lastCy + s * 1.6f));
            }
            invalidate((int) (p[0] - s), (int) (p[1] - s),
                    (int) (p[0] + s * 1.6f), (int) (p[1] + s * 1.6f));
        }

        private float cursorSize() {
            return Math.max(18f, getHeight() / 34f);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            if (!session.isConnected()) return;

            float[] p = desktopView.remoteToCanvas(session.getCursorX(), session.getCursorY());
            float x = p[0];
            float y = p[1];
            float s = cursorSize();
            lastCx = x;
            lastCy = y;

            path.reset();
            path.moveTo(x, y);
            path.lineTo(x, y + s);
            path.lineTo(x + s * 0.26f, y + s * 0.74f);
            path.lineTo(x + s * 0.42f, y + s * 1.08f);
            path.lineTo(x + s * 0.58f, y + s);
            path.lineTo(x + s * 0.42f, y + s * 0.66f);
            path.lineTo(x + s * 0.70f, y + s * 0.66f);
            path.close();

            canvas.drawPath(path, fill);
            canvas.drawPath(path, stroke);

            long dt = System.currentTimeMillis() - pulseAt;
            if (dt < 350) {
                pulsePaint.setAlpha((int) (255 * (1 - dt / 350f)));
                canvas.drawCircle(x, y, s * (0.6f + dt / 350f * 1.2f), pulsePaint);
                postInvalidateOnAnimation();
            }
        }
    }
}
