package com.y700.desk;

import android.annotation.SuppressLint;
import android.app.ActivityOptions;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.Toast;

/**
 * 全局悬浮小窗（只看预览、不注入外屏）：
 * - 宿主为 TYPE_ACCESSIBILITY_OVERLAY（系统无障碍层，悬浮于所有 App 之上，不依赖被 ZUI 拦截的 SYSTEM_ALERT_WINDOW）；
 * - FLAG_NOT_FOCUSABLE：永不抢底层 App 的遥控/键盘/输入法焦点；
 * - 右下角手柄无极连续缩放（拖动时纯几何跟手缩放保持源宽高比，松手后抓帧分辨率一次性对齐新视频区像素且不超过源物理分辨率）；
 * - 头部空白拖动移位并记忆位置与宽度；右上角只保留「全屏」「关闭」（不暂停，持续拉流），双击视频区进全屏。
 */
@SuppressLint("ViewConstructor")
public class SmallMonitorView extends FrameLayout {
    private static volatile SmallMonitorView sActive;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    static boolean isAnyOpen() { return sActive != null && !sActive.closed; }

    static void closeActive() {
        final SmallMonitorView v = sActive;
        if (v == null) return;
        MAIN.post(new Runnable() {
            @Override public void run() { v.closeSelf(); }
        });
    }

    /** 在平板主屏上打开全局悬浮小窗（已在打开则直接置顶/复用，不重复建窗）。 */
    static void openOverlay(final Context ctx, final int extId) {
        if (extId <= 0) { toast(ctx, "请先连接外接显示器"); return; }
        if (isAnyOpen()) {
            MAIN.post(new Runnable() { @Override public void run() {
                SmallMonitorView cur = sActive;
                if (cur != null && !cur.closed) { cur.bringToFront(); cur.invalidate(); }
            }});
            return;
        }
        DeskA11yService.ensureOverlayService(ctx, new DeskA11yService.OverlayReadyCallback() {
            @Override public void onReady(boolean ok) {
                if (!ok) { toast(ctx, "悬浮小窗需要无障碍服务支持（自动开启失败，请在系统无障碍设置中开启桌面无障碍）"); return; }
                doAddOverlay(ctx.getApplicationContext(), extId);
            }
        });
    }

    private static void doAddOverlay(final Context appCtx, final int extId) {
        if (isAnyOpen()) return;
        DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
        Display ext = dm != null ? dm.getDisplay(extId) : null;
        Display d0 = dm != null ? dm.getDisplay(Display.DEFAULT_DISPLAY) : null;
        if (ext == null || d0 == null) { toast(appCtx, "外接显示器未连接"); return; }

        int srcW = 1920, srcH = 1080;
        try {
            if (ext.getMode() != null && ext.getMode().getPhysicalWidth() > 0) {
                srcW = ext.getMode().getPhysicalWidth();
                srcH = ext.getMode().getPhysicalHeight();
            } else {
                Point p = new Point(); ext.getRealSize(p);
                if (p.x > 0 && p.y > 0) { srcW = p.x; srcH = p.y; }
            }
        } catch (Throwable ignored) { }
        Point dp = new Point();
        try { d0.getRealSize(dp); } catch (Throwable t) { dp.set(3040, 1904); }
        int screenW = dp.x, screenH = dp.y;
        if (screenW <= 0 || screenH <= 0) { screenW = 3040; screenH = 1904; }

        float chromeBaseS = screenW / 1520f;
        int defW = Math.round(556 * chromeBaseS);
        int minW = Math.round(270 * chromeBaseS);
        int maxW = Math.min(Math.round(screenW * 0.88f), Math.round((screenH * 0.88f - 86 * chromeBaseS) * (srcW / (float) srcH)) + Math.round(16 * chromeBaseS));
        maxW = Math.max(minW, maxW);
        int initW = Store.sp(appCtx).getInt("sm_w_px", -1);
        if (initW < minW || initW > maxW) initW = defW;
        initW = Math.max(minW, Math.min(maxW, initW));

        WindowManager wm = DeskA11yService.overlayWindowManager();
        if (wm == null) { toast(appCtx, "无障碍窗口管理器未就绪，请稍后重试"); return; }

        SmallMonitorView v = new SmallMonitorView(appCtx, extId, screenW, screenH, srcW, srcH, chromeBaseS, minW, maxW);
        int hInit = v.heightForWidth(initW);
        WindowManager.LayoutParams lp = new WindowManager.LayoutParams();
        lp.type = WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY;
        lp.format = PixelFormat.TRANSLUCENT;
        lp.gravity = Gravity.TOP | Gravity.START;
        lp.flags = WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE
                | WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL
                | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                | WindowManager.LayoutParams.FLAG_HARDWARE_ACCELERATED;
        lp.windowAnimations = 0;
        lp.setTitle("Y700SmallMonitor");
        lp.width = initW;
        lp.height = hInit;

        boolean portrait = screenH > screenW;
        float cxFrac = Store.sp(appCtx).getFloat("sm_cx_frac", portrait ? 0.5f : 0.7842f);
        float cyFrac = Store.sp(appCtx).getFloat("sm_cy_frac", portrait ? 0.36f : 0.455f);
        if (cxFrac <= 0f || cxFrac >= 1.2f) cxFrac = portrait ? 0.5f : 0.7842f;
        if (cyFrac <= 0f || cyFrac >= 1.2f) cyFrac = portrait ? 0.36f : 0.455f;
        lp.x = clamp(Math.round(screenW * cxFrac - initW / 2f), 8, Math.max(8, screenW - initW - 8));
        lp.y = clamp(Math.round(screenH * cyFrac - hInit / 2f), 8, Math.max(8, screenH - hInit - 8));

        try {
            wm.addView(v, lp);
            v.wm = wm;
            v.wmLp = lp;
            sActive = v;
            int[] cap = v.computeCapForVideoWidth(initW - Math.round(16 * v.chromeScale(initW)));
            v.capW = cap[0]; v.capH = cap[1];
            v.session.setSource(extId, cap[0], cap[1], 30);
            Toast.makeText(appCtx, "小窗已全局悬浮（可拖到任意 App 上方，右下角拖动缩放）", Toast.LENGTH_SHORT).show();
        } catch (Throwable t) {
            android.util.Log.w("SmallMonitor", "addView overlay err " + t);
            try { toast(appCtx, "悬浮小窗创建失败：" + t.getClass().getSimpleName()); } catch (Throwable ignored) { }
            v.session.release();
        }
    }

    private static void toast(Context c, String s) {
        try { Toast.makeText(c.getApplicationContext(), s, Toast.LENGTH_SHORT).show(); } catch (Throwable ignored) { }
    }

    private static int clamp(int v, int lo, int hi) { return Math.max(lo, Math.min(hi, v)); }

    private final Context appCtx;
    private final int extId;
    private final int screenW, screenH;
    private volatile int srcW, srcH;
    private final float chromeBaseS;
    private final int minW, maxW;
    private final SurfaceView sv;
    private final ExtPreviewSession session;
    private volatile int capW, capH;
    private boolean closed;
    private boolean muted, weMuted;
    private WindowManager wm;
    private WindowManager.LayoutParams wmLp;

    private float downRawX, downRawY, downX, downY;
    private int startX, startY, startW;
    private int mode = 0; // 1=移动中 2=缩放手柄中 3=按下待判点击
    private boolean moved = false;
    private boolean resizing = false;
    private long lastVideoTapMs = 0L;

    private final Runnable capSyncRunnable = new Runnable() {
        @Override public void run() {
            if (closed) return;
            float s = chromeScale(getWidth());
            int vw = Math.max(64, Math.round(getWidth() - 16 * s));
            int[] cap = computeCapForVideoWidth(vw);
            if (cap[0] != capW || cap[1] != capH) {
                capW = cap[0]; capH = cap[1];
                session.setSource(extId, capW, capH, 30);
                invalidate();
            }
        }
    };

    private final Runnable secTick = new Runnable() {
        @Override public void run() {
            if (closed) return;
            // 每秒自检：外屏拔线自动收起；外屏分辨率模式变化时刷新源比例与高度
            try {
                DisplayManager dm = (DisplayManager) appCtx.getSystemService(Context.DISPLAY_SERVICE);
                Display d = dm != null ? dm.getDisplay(extId) : null;
                if (d == null) {
                    closeSelf();
                    toast(appCtx, "外接显示器已断开，已退出小窗预览");
                    return;
                }
                if (d.getMode() != null && d.getMode().getPhysicalWidth() > 0) {
                    int nw = d.getMode().getPhysicalWidth(), nh = d.getMode().getPhysicalHeight();
                    if (nw != srcW || nh != srcH) {
                        srcW = nw; srcH = nh;
                        applyNewWidth(getWidth(), true);
                        removeCallbacks(capSyncRunnable);
                        MAIN.postDelayed(capSyncRunnable, 150);
                    }
                }
            } catch (Throwable ignored) { }
            invalidate();
            MAIN.postDelayed(this, 1000);
        }
    };

    private SmallMonitorView(Context ctx, int extId, int screenW, int screenH, int srcW, int srcH,
                             float chromeBaseS, int minW, int maxW) {
        super(ctx);
        this.appCtx = ctx.getApplicationContext();
        this.extId = extId;
        this.screenW = screenW;
        this.screenH = screenH;
        this.srcW = srcW;
        this.srcH = srcH;
        this.chromeBaseS = chromeBaseS;
        this.minW = minW;
        this.maxW = maxW;

        sv = new SurfaceView(ctx);
        addView(sv, new FrameLayout.LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT));
        setBackgroundColor(Color.TRANSPARENT);
        setWillNotDraw(false);
        setFocusable(false);
        setFocusableInTouchMode(false);

        session = new ExtPreviewSession(appCtx, sv);
        muted = Store.sp(appCtx).getBoolean("sm_muted", false);
        if (muted) {
            weMuted = !isMusicMuted();
            setMusicMute(appCtx, true);
        }
        MAIN.postDelayed(secTick, 1000);
    }

    private void closeSelf() {
        if (closed) return;
        closed = true;
        // 小窗关闭或进入全屏时，若静音是由本小窗开启的，自动归还媒体声音，避免用户后续看其他 App 无声
        if (weMuted) {
            weMuted = false;
            setMusicMute(appCtx, false);
            Store.sp(appCtx).edit().putBoolean("sm_muted", false).apply();
            muted = false;
        }
        removeCallbacks(secTick);
        removeCallbacks(capSyncRunnable);
        if (sActive == this) sActive = null;
        session.release();
        try { removeView(sv); } catch (Throwable ignored) { }
        if (wm != null) {
            try { wm.removeViewImmediate(this); } catch (Throwable t) { try { wm.removeView(this); } catch (Throwable ignored) { } }
        }
        MainActivity m0 = DeskBus.activityOn(Display.DEFAULT_DISPLAY);
        if (m0 != null && m0.view != null) m0.view.invalidate();
    }

    public boolean isClosed() { return closed; }

    private float chromeScale(int w) {
        float ref = 500f * chromeBaseS;
        if (w >= ref) return chromeBaseS;
        return chromeBaseS * Math.max(0.45f, w / ref);
    }

    private int heightForWidth(int w) {
        float s = chromeScale(w);
        float videoW = Math.max(32f, w - 16 * s);
        return Math.round(46 * s + videoW * srcH / (float) srcW + 40 * s);
    }

    private int widthForHeight(int h) {
        float s = chromeScale(getWidth());
        // 反推时以 chromeBaseS 近似解一次再迭代修正，精度足够
        float ratio = srcH / (float) srcW;
        int w = Math.round((h - 86 * s) / ratio) + Math.round(16 * s);
        for (int i = 0; i < 3; i++) {
            float ss = chromeScale(w);
            w = Math.round((h - 86 * ss) / ratio + 16 * ss);
        }
        return w;
    }

    private void applyNewWidth(int targetW, boolean immediate) {
        int nw = clamp(targetW, minW, maxW);
        // 不超出屏幕右/下边界（也随高度联动）
        int maxByRight = screenW - 8 - wmLp.x;
        int maxByBottomW = widthForHeight(Math.max(120, screenH - 8 - wmLp.y));
        nw = Math.min(nw, Math.min(maxByRight, maxByBottomW));
        nw = clamp(nw, minW, maxW);
        int nh = heightForWidth(nw);
        if (nw != getWidth() || nh != getHeight() || immediate) {
            wmLp.width = nw;
            wmLp.height = nh;
            try { wm.updateViewLayout(this, wmLp); } catch (Throwable ignored) { }
            invalidate();
        }
    }

    /** 小窗抓帧分辨率规则：对齐视频区物理像素，最低 1280 宽（源更小则用源宽），最高不超过外屏源物理宽度。 */
    private int[] computeCapForVideoWidth(int videoPxW) {
        int targetW;
        if (srcW >= 1280) targetW = clamp(videoPxW, 1280, srcW);
        else targetW = srcW;
        targetW = Math.max(64, targetW) & ~1;
        int targetH = Math.max(64, Math.round(targetW * (srcH / (float) srcW))) & ~1;
        return new int[]{targetW, targetH};
    }

    private void saveGeometry() {
        int w = getWidth(), h = getHeight();
        Store.sp(appCtx).edit()
                .putInt("sm_w_px", w)
                .putFloat("sm_cx_frac", (wmLp.x + w / 2f) / Math.max(1f, screenW))
                .putFloat("sm_cy_frac", (wmLp.y + h / 2f) / Math.max(1f, screenH))
                .apply();
    }

    private RectF videoRect(float w, float h) {
        float s = chromeScale(Math.round(w));
        return new RectF(8 * s, 46 * s, w - 8 * s, h - 40 * s);
    }

    private RectF closeRect(float w, float s) { return new RectF(w - 46 * s, 3 * s, w - 6 * s, 43 * s); }
    private RectF fullRect(float w, float s) { return new RectF(w - 188 * s, 7 * s, w - 100 * s, 39 * s); }
    private RectF muteRect(float w, float s) { return new RectF(w - 94 * s, 3 * s, w - 50 * s, 43 * s); }

    private boolean isMusicMuted() {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            return am != null && am.isStreamMute(AudioManager.STREAM_MUSIC);
        } catch (Throwable t) { return false; }
    }

    /** 静音/恢复 STREAM_MUSIC：优先 AudioManager 静音方向（保留原音量档位），失效时 root 注入 164 静音键兜底。 */
    private static void setMusicMute(final Context appCtx, final boolean want) {
        try {
            AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
            if (am != null && am.isStreamMute(AudioManager.STREAM_MUSIC) == want) return;
            if (am != null) {
                // AudioManager.ADJUST_MUTE = -100，ADJUST_TOGGLE_MUTE = -101（取消静音只在已静音时调用）
                am.adjustStreamVolume(AudioManager.STREAM_MUSIC, want ? -100 : -101, 0);
            }
        } catch (Throwable ignored) { }
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(160L); } catch (InterruptedException ignored) { }
                try {
                    AudioManager am = (AudioManager) appCtx.getSystemService(Context.AUDIO_SERVICE);
                    boolean cur = am != null && am.isStreamMute(AudioManager.STREAM_MUSIC);
                    if (cur != want) RootExec.run("input keyevent 164", 2500);
                } catch (Throwable ignored) { }
            }
        }, "sm-mute").start();
    }

    private void toggleMute() {
        boolean target = !muted;
        if (target) weMuted = !isMusicMuted();
        else weMuted = false;
        muted = target;
        Store.sp(appCtx).edit().putBoolean("sm_muted", target).apply();
        setMusicMute(appCtx, target);
        toast(appCtx, target ? "预览已静音 · 点喇叭恢复（关闭小窗自动恢复）" : "预览已取消静音");
        invalidate();
    }
    private boolean inResizeZone(float x, float y, float w, float h, float s) {
        return x >= w - 58 * s && y >= h - 58 * s;
    }

    @Override
    protected void onLayout(boolean changed, int l, int t, int r, int b) {
        int w = r - l, h = b - t;
        if (w <= 0 || h <= 0) return;
        RectF vr = videoRect(w, h);
        sv.layout(Math.round(vr.left), Math.round(vr.top), Math.round(vr.right), Math.round(vr.bottom));
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        if (w > 0 && h > 0) {
            RectF vr = videoRect(w, h);
            sv.layout(Math.round(vr.left), Math.round(vr.top), Math.round(vr.right), Math.round(vr.bottom));
        }
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        float w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        float s = chromeScale(Math.round(w));
        boolean dark = Store.dark(appCtx);
        Theme th = new Theme(dark);

        float m = 4 * s, r = 22 * s;
        c.drawRoundRect(m, m + 4 * s, w - m, h - m + 2 * s, r, r, Theme.paint(0x330B1931));
        rr(c, m, m, w - 2 * m, h - 2 * m, r, Theme.paint(th.glassStrong));
        rr(c, m, m, w - 2 * m, h - 2 * m, r, Theme.stroke(resizing ? th.blue : th.glassBorder, resizing ? 2.5f : 1.5f));
        c.drawRect(m + r, m, w - m - r, m + 2 * s, Theme.paint(th.blue));

        // 拖动把手（4 点）
        Paint grip = Theme.paint(th.textFaint);
        for (int gx = 0; gx < 2; gx++) {
            for (int gy = 0; gy < 2; gy++) c.drawCircle((22 + gx * 5) * s, (20 + gy * 5) * s, 1.4f * s, grip);
        }

        // 绿点 + 标题
        c.drawCircle(44 * s, 23 * s, 4 * s, Theme.paint(0xFF10B981));
        float titleEnd;
        if (w < 360 * s) {
            c.drawText("外接屏", 54 * s, 28.5f * s, Theme.text(14.5f * s, th.textMain, true));
            titleEnd = 54 * s + Theme.text(14.5f * s, th.textMain, true).measureText("外接屏");
        } else {
            c.drawText("外接屏 · 实时预览", 56 * s, 28.5f * s, Theme.text(15.5f * s, th.textMain, true));
            titleEnd = 56 * s + Theme.text(15.5f * s, th.textMain, true).measureText("外接屏 · 实时预览");
        }

        // fps（空间足够时显示在全屏按钮左侧）
        String fpsTxt = String.format(java.util.Locale.US, "%d fps", Math.round(session.fps));
        float fpsW = Theme.text(12.5f * s, th.textSub, false).measureText(fpsTxt);
        float fpsRight = w - 198 * s;
        if (fpsRight - fpsW > titleEnd + 10 * s) {
            c.drawText(fpsTxt, fpsRight - fpsW, 28.5f * s, Theme.text(12.5f * s, th.textSub, false));
        }

        // 静音按钮（全屏左侧）：只控制媒体流声音，不暂停拉流
        RectF mr = muteRect(w, s);
        c.drawCircle(mr.centerX(), mr.centerY(), 16 * s, Theme.paint(muted ? 0x33F59E0B : 0x14FFFFFF));
        Theme.drawIcon(c, muted ? "mute" : "sound", mr.centerX(), mr.centerY(), 17 * s, muted ? 0xFFF59E0B : th.textSub);

        // 全屏主按钮
        RectF fr = fullRect(w, s);
        rr(c, fr.left, fr.top, fr.width(), fr.height(), fr.height() / 2f, Theme.paint(th.blue));
        Theme.drawIcon(c, "expand", fr.left + 18 * s, fr.centerY(), 15 * s, Color.WHITE);
        c.drawText("全屏", fr.left + 31 * s, fr.centerY() + 5.5f * s, Theme.text(14f * s, Color.WHITE, true));

        // 关闭按钮
        RectF cr = closeRect(w, s);
        c.drawCircle(cr.centerX(), cr.centerY(), 16 * s, Theme.paint(0x14FFFFFF));
        Theme.drawIcon(c, "close", cr.centerX(), cr.centerY(), 15 * s, th.textSub);

        // 底部说明栏（右侧预留分辨率与缩放角标）
        float by = h - 24 * s;
        c.drawCircle(26 * s, by - 4 * s, 8.5f * s, Theme.paint(th.blue));
        c.drawText("i", 24.2f * s, by, Theme.text(11f * s, Color.WHITE, true));
        String tip = w < 420 * s ? "双击画面进全屏" : "小窗仅预览 · 右下角拖动缩放 · 双击画面进全屏";
        Paint tipP = Theme.text(12f * s, th.textSub, false);
        String sizeTxt = capW + "×" + capH;
        Paint sizeP = Theme.text(12f * s, th.textFaint, false);
        float sizeW = sizeP.measureText(sizeTxt);
        float tipMaxW = (w - 56 * s - sizeW - 12 * s) - 40 * s;
        if (tipP.measureText(tip) > tipMaxW) tip = "右下角拖动可缩放";
        c.drawText(tip, 40 * s, by, tipP);
        c.drawText(sizeTxt, w - 44 * s - sizeW, by, sizeP);

        // 右下角无极缩放角标（三道斜线）
        Paint rs = Theme.stroke(resizing ? th.blue : th.textSub, 1.8f * s);
        for (int i = 0; i < 3; i++) {
            float off = i * 5.5f * s;
            c.drawLine(w - 10 * s - off, h - 9 * s, w - 9 * s, h - 10 * s - off, rs);
        }
    }

    @Override
    protected void dispatchDraw(Canvas canvas) {
        super.dispatchDraw(canvas);
        if (session.secure) {
            float w = getWidth(), h = getHeight();
            float s = chromeScale(Math.round(w));
            RectF vr = videoRect(w, h);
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
        float x = e.getX(), y = e.getY();
        float w = getWidth(), h = getHeight();
        float s = chromeScale(Math.round(w));

        switch (e.getActionMasked()) {
            case MotionEvent.ACTION_DOWN:
                downRawX = e.getRawX(); downRawY = e.getRawY();
                downX = x; downY = y;
                moved = false;
                resizing = false;
                if (wmLp != null) {
                    startX = wmLp.x; startY = wmLp.y; startW = w > 0 ? Math.round(w) : wmLp.width;
                    if (inResizeZone(x, y, w, h, s)) { mode = 2; resizing = true; invalidate(); }
                    else mode = 3;
                }
                return true;

            case MotionEvent.ACTION_MOVE: {
                if (wmLp == null) return true;
                float dx = e.getRawX() - downRawX, dy = e.getRawY() - downRawY;
                if (mode == 2) {
                    double aspect = srcW / (double) Math.max(1, srcH);
                    float dw = Math.abs(dx) >= Math.abs(dy) * aspect ? dx : (float) (dy * aspect);
                    applyNewWidth(Math.round(startW + dw), false);
                    moved = true;
                    return true;
                }
                if (!moved && Math.hypot(dx, dy) > 10 * chromeBaseS) {
                    moved = true;
                    if (mode == 3 && downY < 46 * s) mode = 1;
                }
                if (mode == 1) {
                    int maxX = Math.max(8, screenW - getWidth() - 8);
                    int maxY = Math.max(8, screenH - getHeight() - 8);
                    wmLp.x = clamp(startX + Math.round(dx), 8, maxX);
                    wmLp.y = clamp(startY + Math.round(dy), 8, maxY);
                    try { wm.updateViewLayout(this, wmLp); } catch (Throwable ignored) { }
                }
                return true;
            }

            case MotionEvent.ACTION_UP:
                if (mode == 2) {
                    resizing = false;
                    mode = 0;
                    invalidate();
                    saveGeometry();
                    removeCallbacks(capSyncRunnable);
                    MAIN.postDelayed(capSyncRunnable, 120);
                    return true;
                }
                if (mode == 1) {
                    mode = 0;
                    saveGeometry();
                    return true;
                }
                mode = 0;
                if (!moved) {
                    if (closeRect(w, s).contains(x, y)) {
                        closeSelf();
                    } else if (muteRect(w, s).contains(x, y)) {
                        toggleMute();
                    } else if (fullRect(w, s).contains(x, y)) {
                        openFullFromOverlay();
                    } else if (y >= 46 * s && y <= h - 40 * s) {
                        long now = System.currentTimeMillis();
                        if (now - lastVideoTapMs < 340) {
                            lastVideoTapMs = 0;
                            openFullFromOverlay();
                        } else {
                            lastVideoTapMs = now;
                        }
                    }
                }
                return true;

            case MotionEvent.ACTION_CANCEL:
                if (mode == 2) {
                    resizing = false;
                    saveGeometry();
                    removeCallbacks(capSyncRunnable);
                    MAIN.postDelayed(capSyncRunnable, 120);
                }
                mode = 0;
                invalidate();
                return true;
        }
        return super.onTouchEvent(e);
    }

    private void openFullFromOverlay() {
        closeSelf();
        try {
            Intent it = new Intent(appCtx, MonitorActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.putExtra("ext_id", extId);
            ActivityOptions opts = ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            appCtx.startActivity(it, opts.toBundle());
        } catch (Throwable t) {
            toast(appCtx, "无法打开全屏预览：" + t.getMessage());
        }
    }
}
