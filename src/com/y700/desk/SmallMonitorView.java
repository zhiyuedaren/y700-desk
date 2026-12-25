package com.y700.desk;

import android.annotation.SuppressLint;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.view.Display;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.widget.FrameLayout;

/**
 * 主屏右上角叠层小窗（只看预览，不注入触摸）：
 * - SurfaceView 走默认 z-order（位于窗口下方开洞），卡片头部/底部说明栏在 SurfaceView 矩形之外绘制；
 * - 头部空白处可拖动并记忆位置；右上「全屏」「暂停」「关闭」；双击视频区进入全屏触屏。
 */
@SuppressLint("ViewConstructor")
public class SmallMonitorView extends FrameLayout {
    private final MainActivity host;
    private final int extId;
    private final float sc;        // 设计像素 → 物理像素缩放（与 DeskView 一致）
    private final float designW;
    private final SurfaceView sv;
    private final ExtPreviewSession session;
    private final int capW, capH;
    private boolean closed;

    private float downX, downY, startLX, startLY;
    private boolean dragging, moved;
    private long lastVideoTapMs = 0L;
    private final int[] dragMargins = new int[2];
    private boolean hostPaused = false;
    private boolean userPaused = false;

    public SmallMonitorView(MainActivity host, int extId, int capW, int capH, boolean portrait) {
        super(host);
        this.host = host;
        this.extId = extId;
        this.designW = portrait ? 760f : 556f;
        this.capW = capW;
        this.capH = capH;
        // 先按 view 宽度近似 scale，onSizeChanged 里用真实宽度精确校准
        this.sc = 1f;

        sv = new SurfaceView(host);
        addView(sv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setBackgroundColor(Color.TRANSPARENT);
        setWillNotDraw(false);

        session = new ExtPreviewSession(host, sv);
        session.setSource(extId, capW, capH, 30);

        postDelayed(secTick, 1000);
    }

    private final Runnable secTick = new Runnable() {
        @Override public void run() {
            if (closed || !isAttachedToWindow()) return;
            invalidate();
            // 拔线兜底：外屏 display 已不存在时自动收起小窗
            try {
                DisplayManager dm = (DisplayManager) getContext().getSystemService(Context.DISPLAY_SERVICE);
                if (dm != null && dm.getDisplay(extId) == null) {
                    host.closeSmallMonitor();
                    host.view.toast("外接显示器已断开，已退出小窗预览");
                    return;
                }
            } catch (Throwable ignored) { }
            postDelayed(secTick, 1000);
        }
    };

    public void setHostPaused(boolean p) {
        hostPaused = p;
        applyPauseState();
    }

    public boolean isClosed() { return closed; }

    public void releaseMonitor() {
        if (closed) return;
        closed = true;
        removeCallbacks(secTick);
        session.release();
        removeView(sv);
    }

    public void applyPauseState() {
        session.setPaused(hostPaused || userPaused);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0) layoutChildSv(w, h);
    }

    private void layoutChildSv(int w, int h) {
        float s = w / designW;
        int side = Math.round(8 * s);
        int top = Math.round(46 * s);
        int bottom = Math.round(h - 40 * s);
        sv.layout(side, top, w - side, bottom);
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        // 不使用 FrameLayout 默认 margins 二次排布，直接按精确视频矩形摆 SurfaceView（避免多余黑边/偏移）
        layoutChildSv(r - l, b - t);
    }

    private RectF closeRect(float w, float s) { return new RectF(w - 46 * s, 3 * s, w - 6 * s, 43 * s); }
    private RectF pauseRect(float w, float s) { return new RectF(w - 90 * s, 3 * s, w - 50 * s, 43 * s); }
    private RectF fullRect(float w, float s) { return new RectF(w - 184 * s, 7 * s, w - 96 * s, 39 * s); }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float s = w / designW;
        boolean dark = Store.dark(host);
        Theme th = new Theme(dark);

        // 外框卡片（留 4px 给阴影/描边内边距，避免描边裁切）
        float m = 4 * s;
        float r = 22 * s;
        Paint shadow = Theme.paint(0x280B1931);
        c.drawRoundRect(m, m + 4 * s, w - m, h - m + 2 * s, r, r, shadow);
        rr(c, m, m, w - 2 * m, h - 2 * m, r, Theme.paint(th.glassStrong));
        rr(c, m, m, w - 2 * m, h - 2 * m, r, Theme.stroke(th.glassBorder, 1.5f));

        // 顶部蓝色 2px 装饰线（对齐设计稿）
        Paint topLine = Theme.paint(th.blue);
        c.drawRect(m + r, m, w - m - r, m + 2 * s, topLine);

        // 拖动把手（4 点）
        Paint grip = Theme.paint(th.textFaint);
        for (int gx = 0; gx < 2; gx++) {
            for (int gy = 0; gy < 2; gy++) {
                c.drawCircle((22 + gx * 5) * s, (20 + gy * 5) * s, 1.4f * s, grip);
            }
        }

        // 绿点 + 标题
        c.drawCircle(44 * s, 23 * s, 4 * s, Theme.paint(0xFF10B981));
        c.drawText("外接屏 · 实时预览", 56 * s, 29 * s, Theme.text(15.5f * s, th.textMain, true));

        // 右上 fps（在「全屏」按钮左侧）——空间有限，仅在宽度充足处画到左标题旁：
        // 设计稿 fps 与全屏按钮空间紧，改为画在头部中间偏右、全屏按钮左边会被遮挡则省略
        String fpsTxt = String.format(java.util.Locale.US, "%d fps", Math.round(session.fps));
        float fpsW = Theme.text(12.5f * s, th.textSub, false).measureText(fpsTxt);
        float fullLeft = w - 184 * s;
        float fpsRight = fullLeft - 10 * s;
        if (fpsRight - fpsW > 230 * s) {
            c.drawText(fpsTxt, fpsRight - fpsW, 28.5f * s, Theme.text(12.5f * s, th.textSub, false));
        }

        // 暂停按钮（圆底）
        RectF pr = pauseRect(w, s);
        c.drawCircle(pr.centerX(), pr.centerY(), 16 * s, Theme.paint(userPaused ? th.blue : 0x00000000));
        c.drawCircle(pr.centerX(), pr.centerY(), 16 * s, Theme.stroke(th.glassBorder, 1.5f));
        if (!userPaused) {
            Paint p2 = Theme.paint(th.textSub);
            p2.setStyle(Paint.Style.FILL);
            c.drawRect(pr.centerX() - 4.5f * s, pr.centerY() - 5 * s, pr.centerX() - 1.8f * s, pr.centerY() + 5 * s, p2);
            c.drawRect(pr.centerX() + 1.8f * s, pr.centerY() - 5 * s, pr.centerX() + 4.5f * s, pr.centerY() + 5 * s, p2);
        } else {
            android.graphics.Path tp = new android.graphics.Path();
            tp.moveTo(pr.centerX() - 3.5f * s, pr.centerY() - 5.5f * s);
            tp.lineTo(pr.centerX() + 5 * s, pr.centerY());
            tp.lineTo(pr.centerX() - 3.5f * s, pr.centerY() + 5.5f * s);
            tp.close();
            c.drawPath(tp, Theme.paint(Color.WHITE));
        }

        // 全屏主按钮（蓝底白字）
        RectF fr = fullRect(w, s);
        rr(c, fr.left, fr.top, fr.width(), fr.height(), fr.height() / 2f, Theme.paint(th.blue));
        Theme.drawIcon(c, "expand", fr.left + 18 * s, fr.centerY(), 15 * s, Color.WHITE);
        c.drawText("全屏", fr.left + 31 * s, fr.centerY() + 5.5f * s, Theme.text(14f * s, Color.WHITE, true));

        // 关闭按钮
        RectF cr = closeRect(w, s);
        c.drawCircle(cr.centerX(), cr.centerY(), 16 * s, Theme.paint(0x14FFFFFF));
        Theme.drawIcon(c, "close", cr.centerX(), cr.centerY(), 15 * s, th.textSub);

        // 底部说明栏：蓝圆 i + 提示 + 右侧分辨率
        float by = h - 24 * s;
        c.drawCircle(26 * s, by - 4 * s, 8.5f * s, Theme.paint(th.blue));
        c.drawText("i", 24.2f * s, by, Theme.text(11f * s, Color.WHITE, true));
        c.drawText("小窗仅预览 · 双击画面或点「全屏」进入触屏操控", 40 * s, by,
                Theme.text(12f * s, th.textSub, false));
        String sizeTxt = capW + "×" + capH;
        float sw = Theme.text(12f * s, th.textFaint, false).measureText(sizeTxt);
        c.drawText(sizeTxt, w - 20 * s - sw, by, Theme.text(12f * s, th.textFaint, false));
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (session.secure) {
            float s = getWidth() / designW;
            RectF vr = new RectF(8 * s, 46 * s, getWidth() - 8 * s, getHeight() - 40 * s);
            canvas.drawRoundRect(vr, 12 * s, 12 * s, Theme.paint(0xFA101B31));
            Paint tp = Theme.text(17 * s, Color.WHITE, true);
            tp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("外屏正在显示受保护内容", vr.centerX(), vr.centerY() - 8 * s, tp);
            Paint sp = Theme.text(12 * s, 0xFFA9BBD6, false);
            sp.setTextAlign(Paint.Align.CENTER);
            canvas.drawText("DRM 视频或安全页面暂不可回显（外屏本身观看正常）", vr.centerX(), vr.centerY() + 24 * s, sp);
        }
    }

    private static void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(x, y, x + w, y + h, r, r, p);
    }

    @Override
    public boolean onTouchEvent(MotionEvent e) {
        // 全部触点在本小窗 View 内消费（不注入外屏）
        host.noteTouch(e);
        float x = e.getX(), y = e.getY();
        int w = getWidth(), h = getHeight();
        float s = w / designW;

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downX = x; downY = y; moved = false;
                dragMargins[0] = ((LayoutParams) getLayoutParams()).leftMargin;
                dragMargins[1] = ((LayoutParams) getLayoutParams()).topMargin;
                return true;

            case MotionEvent.ACTION_MOVE: {
                float dx = x - downX, dy = y - downY;
                if (Math.hypot(dx, dy) > 12 * s) {
                    moved = true;
                    if (downY < 46 * s) dragging = true;
                }
                if (dragging) {
                    LayoutParams lp = (LayoutParams) getLayoutParams();
                    int nl = dragMargins[0] + Math.round(dx);
                    int nt = dragMargins[1] + Math.round(dy);
                    nl = Math.max(Math.round(16 * s), Math.min(Math.max(Math.round(16 * s), getParentW() - w - Math.round(16 * s)), nl));
                    nt = Math.max(Math.round(64 * s), Math.min(Math.max(Math.round(64 * s), getParentH() - h - Math.round(150 * s)), nt));
                    lp.leftMargin = nl;
                    lp.topMargin = nt;
                    setLayoutParams(lp);
                    savePos(nl + w / 2f, nt + h / 2f);
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                if (!moved) {
                    if (closeRect(w, s).contains(x, y)) {
                        host.closeSmallMonitor();
                    } else if (pauseRect(w, s).contains(x, y)) {
                        userPaused = !userPaused;
                        applyPauseState();
                    } else if (fullRect(w, s).contains(x, y)) {
                        host.openMonitorFull();
                    } else if (y >= 46 * s && y <= h - 40 * s) {
                        long now = System.currentTimeMillis();
                        if (now - lastVideoTapMs < 340) {
                            lastVideoTapMs = 0;
                            host.openMonitorFull();
                        } else {
                            lastVideoTapMs = now;
                        }
                    }
                }
                dragging = false;
                return true;

            case MotionEvent.ACTION_CANCEL:
                dragging = false;
                return true;
        }
        return super.onTouchEvent(e);
    }

    private int getParentW() {
        return getParent() instanceof android.view.View ? ((android.view.View) getParent()).getWidth() : getResources().getDisplayMetrics().widthPixels;
    }

    private int getParentH() {
        return getParent() instanceof android.view.View ? ((android.view.View) getParent()).getHeight() : getResources().getDisplayMetrics().heightPixels;
    }

    private void savePos(float cxPx, float cyPx) {
        Store.sp(host).edit()
                .putFloat("sm_cx_frac", cxPx / Math.max(1, getParentW()))
                .putFloat("sm_cy_frac", cyPx / Math.max(1, getParentH()))
                .apply();
    }
}
