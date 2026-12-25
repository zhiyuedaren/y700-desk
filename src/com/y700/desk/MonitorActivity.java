package com.y700.desk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Point;
import android.graphics.RectF;
import android.hardware.display.DisplayManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.SurfaceView;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;
import android.widget.FrameLayout;

/**
 * 全屏外屏画面回显（仅平板 display 0）——「全屏即只有一面扩展屏，主屏当前不存在」：
 * - 全屏只画右上角一个「退出全屏」按钮；无本地工具栏、无状态胶囊、无底部提示条；
 * - 全部触屏（除退出按钮）与全部遥控/手柄按键（方向/OK/返回/短按≡等）均发往被监视外屏 extId；
 * - 实体小米遥控器长按 ≡（由 HomeKeyDaemon grab 独占计时）→ 广播 MON_FULL_EXIT_SMALL：
 *   交还 control_ext=false 给主屏、退出全屏并保留全局悬浮小窗继续观看；短按 ≡ 发往外屏；
 *   短按小房子键（HomeKeyDaemon 定向到 monitorExtId）回外屏自己的主屏，平板全屏预览不退出；
 * - 分辨率遵守老实验上限 min(外屏源物理分辨率, 3040×1710 原比例)（session 传 capW/capH=0 走守护 defaultCapSize），目标 60fps。
 */
public class MonitorActivity extends Activity {
    private static volatile MonitorActivity sActive;
    private static volatile boolean wantSmallOnReturn = false;

    static boolean consumeWantSmall() {
        boolean v = wantSmallOnReturn;
        wantSmallOnReturn = false;
        return v;
    }

    static void dismissIfOpen() {
        final MonitorActivity a = sActive;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                try { wantSmallOnReturn = false; a.clearMonitorState(); if (!a.isFinishing()) a.finish(); }
                catch (Throwable ignored) { }
            }
        });
    }

    /** 长按 ≡：交还控制权给主屏（control_ext=false）+ 退出全屏 + 留下全局悬浮小窗。 */
    static void exitFullToSmallAndHandControl(final Context ctx) {
        Store.sp(ctx).edit().putBoolean("control_ext", false).commit();
        ModeController.get(ctx).notifyAllMain();

        MonitorActivity a = sActive;
        int extId = a != null ? a.extId : Store.sp(ctx).getInt("monitor_ext_id", -1);
        if (a != null) {
            a.runOnUiThread(new Runnable() {
                @Override public void run() {
                    try {
                        wantSmallOnReturn = false;
                        a.clearMonitorState();
                        if (!a.isFinishing()) a.finish();
                    } catch (Throwable ignored) { }
                }
            });
        }

        // 确保平板主屏桌面在前台（交还控制权给主屏），随后挂上全局悬浮小窗
        MainActivity m0 = DeskBus.activityOn(Display.DEFAULT_DISPLAY);
        if (m0 != null) {
            try { m0.bringHomeOnThisDisplay(); } catch (Throwable ignored) { }
        } else {
            try {
                Intent it = new Intent(ctx, MainActivity.class);
                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
                opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
                ctx.startActivity(it, opts.toBundle());
            } catch (Throwable ignored) { }
        }
        if (extId > 0) {
            final Context app = ctx.getApplicationContext();
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() { SmallMonitorView.openOverlay(app, extId); }
            }, 260L);
        }
    }

    private FrameLayout root;
    private SurfaceView sv;
    private OverlayView ov;
    private ExtPreviewSession session;
    private ModeController mc;
    private InputTracker tracker;
    private final Handler h = new Handler(Looper.getMainLooper());

    private int extId = -1;
    private int extW = 1920, extH = 1080;
    private boolean resumed = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            boolean alive = false;
            try {
                DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
                alive = dm != null && dm.getDisplay(extId) != null;
            } catch (Throwable ignored) { }
            if (!alive) {
                exitWithToast("外接显示器已断开，已退出全屏预览");
                return;
            }
            h.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        sActive = this;
        mc = ModeController.get(this);
        tracker = InputTracker.get(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        getWindow().setBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.BLACK));
        applyMonitorImmersive();

        extId = getIntent().getIntExtra("ext_id", mc.extDisplayId());
        if (extId <= 0) extId = mc.extDisplayId();
        DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
        Display d = dm != null ? dm.getDisplay(extId) : null;
        if (d == null) {
            toast("外接显示器未连接");
            finish();
            return;
        }
        refreshExtSize(d);

        root = new FrameLayout(this);
        root.setBackgroundColor(Color.BLACK);
        sv = new SurfaceView(this);
        root.addView(sv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        ov = new OverlayView(this);
        root.addView(ov, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(root);

        session = new ExtPreviewSession(this, sv);
        session.setListener(new ExtPreviewSession.Listener() {
            @Override public void onSecureChanged(boolean secure) { ov.invalidate(); }
        });
        // capW/capH=0 -> 守护 defaultCapSize：min(源物理分辨率, 3040×1710 原比例)；60fps 节流拉流
        session.setSource(extId, 0, 0, 60);
        commitMonitorState();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        int newExt = intent.getIntExtra("ext_id", extId);
        if (newExt != extId && newExt > 0) {
            DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
            Display d = dm != null ? dm.getDisplay(newExt) : null;
            if (d != null) {
                extId = newExt;
                refreshExtSize(d);
                if (session != null) session.setSource(extId, 0, 0, 60);
            }
        }
        commitMonitorState();
        if (ov != null) ov.invalidate();
    }

    private void refreshExtSize(Display d) {
        try {
            if (d.getMode() != null && d.getMode().getPhysicalWidth() > 0) {
                extW = d.getMode().getPhysicalWidth();
                extH = d.getMode().getPhysicalHeight();
                return;
            }
            Point sz = new Point();
            d.getRealSize(sz);
            if (sz.x > 0 && sz.y > 0) { extW = sz.x; extH = sz.y; }
        } catch (Throwable ignored) { }
    }

    private void applyMonitorImmersive() {
        try {
            WindowInsetsController c = getWindow().getInsetsController();
            if (c != null) {
                c.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                c.hide(WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars());
            }
        } catch (Throwable ignored) { }
    }

    private void commitMonitorState() {
        Store.sp(this).edit()
                .putBoolean("monitor_full", true)
                .putBoolean("monitor_toolbar", false)
                .putInt("monitor_ext_id", extId)
                .putBoolean("control_ext", true) // 全屏只有一面扩展屏：操控归属同步到外屏，桌面焦点框/提示与按键路由一致
                .commit();
        if (mc != null) mc.notifyAllMain();
    }

    private void clearMonitorState() {
        Store.sp(this).edit()
                .putBoolean("monitor_full", false)
                .putBoolean("monitor_toolbar", false)
                .putBoolean("control_ext", false) // 退出全屏统一交还控制权给平板主屏
                .commit();
        if (mc != null) mc.notifyAllMain();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        sActive = this;
        applyMonitorImmersive();
        if (session != null) session.setPaused(false);
        SmallMonitorView.closeActive(); // 全屏时确保悬浮小窗不叠在上方
        commitMonitorState();
        h.removeCallbacks(tick);
        h.postDelayed(tick, 1000);
        if (ov != null) ov.invalidate();
    }

    @Override
    protected void onPause() {
        resumed = false;
        h.removeCallbacks(tick);
        clearMonitorState();
        if (session != null) session.setPaused(true);
        super.onPause();
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyMonitorImmersive();
    }

    @Override
    protected void onDestroy() {
        resumed = false;
        h.removeCallbacks(tick);
        clearMonitorState();
        if (session != null) session.release();
        if (sActive == this) sActive = null;
        super.onDestroy();
    }

    void exitFullToHome() {
        wantSmallOnReturn = false;
        Store.sp(this).edit().putBoolean("control_ext", false).commit();
        mc.notifyAllMain();
        clearMonitorState();
        finish();
    }

    private void exitWithToast(String msg) {
        wantSmallOnReturn = false;
        Store.sp(this).edit().putBoolean("control_ext", false).commit();
        clearMonitorState();
        toast(msg);
        try {
            Intent it = new Intent(this, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            startActivity(it, opts.toBundle());
        } catch (Throwable ignored) { }
        finish();
    }

    private void toast(String s) {
        try { android.widget.Toast.makeText(getApplicationContext(), s, android.widget.Toast.LENGTH_SHORT).show(); }
        catch (Throwable ignored) { }
    }

    @Override
    public void onBackPressed() {
        // 全屏相当于主屏不存在：返回也发给外屏
        MonitorClient.injectKeyAsync(extId, KeyEvent.KEYCODE_BACK);
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN
                || kc == KeyEvent.KEYCODE_POWER || kc == KeyEvent.KEYCODE_VOLUME_MUTE
                || kc == KeyEvent.KEYCODE_HOME) {
            return super.dispatchKeyEvent(event);
        }
        try { tracker.noteKey(event); } catch (Throwable ignored) { }

        // 物理小米遥控器已由 HomeKeyDaemon grab 分流（方向/OK/返回/短按≡直达外屏，长按≡发广播退小窗）；
        // 这里处理未经过守护 grab 的输入：手柄（未 grab）或注入到 display 0 的按键，原样全部转投外屏。
        int forwardKc = mapGamepadOrKey(kc);
        if (forwardKc > 0) {
            MonitorClient.injectKeyActionAsync(extId, forwardKc, event.getAction(), event.getDownTime(), event.getRepeatCount());
            return true;
        }
        return true;
    }

    private int mapGamepadOrKey(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_DPAD_LEFT:
            case KeyEvent.KEYCODE_DPAD_RIGHT:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_MENU:
            case KeyEvent.KEYCODE_SPACE:
                return kc;
            default:
                // 手柄按键（BUTTON_A/B/START/SELECT 等）原样转发，外屏 App 按原生键码接收
                if (kc >= KeyEvent.KEYCODE_BUTTON_1 && kc <= KeyEvent.KEYCODE_BUTTON_THUMBR) return kc;
                return kc >= 8 && kc <= 255 ? kc : -1;
        }
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        try { tracker.noteMotion(event); } catch (Throwable ignored) { }
        return super.onGenericMotionEvent(event);
    }

    // ==================== 自绘浮层：仅右上「退出全屏」+ 安全遮罩 ====================

    @SuppressLint("ViewConstructor")
    private final class OverlayView extends View {
        private final RectF exitRect = new RectF();
        private boolean exitPressed = false;
        private boolean gestureToExt = false;
        private final float[] xs = new float[10];
        private final float[] ys = new float[10];
        private final int[] ids = new int[10];

        OverlayView(Context c) {
            super(c);
            setFocusable(false);
            setFocusableInTouchMode(false);
        }

        private float scale() {
            float w = getWidth(), h = getHeight();
            return (w > 0 && h > 0) ? Math.min(w / 1520f, h / 952f) : 1f;
        }

        private void computeRects() {
            float w = getWidth(), h = getHeight();
            float d = scale();
            float k = Math.min(w / extW, h / extH);
            float picTop = (h - extH * k) * 0.5f;
            float bw = 168 * d, bh = 50 * d;
            float top = Math.max(picTop + 12 * d, 14 * d);
            exitRect.set(w - 24 * d - bw, top, w - 24 * d, top + bh);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = scale();
            computeRects();

            // FLAG_SECURE 安全占位层（退出全屏按钮仍画在遮罩之上，随时可退出）
            if (session != null && session.secure) {
                c.drawColor(0xFA0B1526);
                Paint big = Theme.text(30 * d, Color.WHITE, true);
                big.setTextAlign(Paint.Align.CENTER);
                c.drawText("外屏正在显示受保护内容", w * 0.5f, h * 0.5f - 16 * d, big);
                Paint mid = Theme.text(18 * d, 0xFFA9BBD6, false);
                mid.setTextAlign(Paint.Align.CENTER);
                c.drawText("检测到 FLAG_SECURE（DRM 视频或安全页面），无法直接回显画面 · 外屏本身观看正常", w * 0.5f, h * 0.5f + 32 * d, mid);
            }

            c.drawRoundRect(exitRect, 25 * d, 25 * d,
                    Theme.paint(exitPressed ? 0xFF1D56E6 : 0xE62B6BFF));
            c.drawRoundRect(exitRect, 25 * d, 25 * d, Theme.stroke(0x66FFFFFF, 1.5f * d));
            Theme.drawIcon(c, "expand", exitRect.left + 24 * d, exitRect.centerY(), 20 * d, Color.WHITE);
            c.drawText("退出全屏", exitRect.left + 40 * d, exitRect.centerY() + 5.5f * d, Theme.text(15.5f * d, Color.WHITE, true));
        }

        private boolean hitExit(float x, float y) {
            float pad = 8 * scale();
            return x >= exitRect.left - pad && x <= exitRect.right + pad
                    && y >= exitRect.top - pad && y <= exitRect.bottom + pad;
        }

        private void forwardTouch(MotionEvent ev, int actionOverride) {
            int n = Math.min(10, ev.getPointerCount());
            if (n <= 0 || extId <= 0) return;
            for (int i = 0; i < n; i++) {
                float[] pt = ExtPreviewSession.mapToExt(ev.getX(i), ev.getY(i), getWidth(), getHeight(), extW, extH);
                xs[i] = pt[0]; ys[i] = pt[1]; ids[i] = ev.getPointerId(i);
            }
            int masked = actionOverride >= 0 ? actionOverride : ev.getActionMasked();
            int idx = actionOverride >= 0 ? 0 : ev.getActionIndex();
            boolean ok = MonitorClient.injectTouch(extId, masked, idx, ev.getDownTime(), xs, ys, ids, n);
            if (!ok && MonitorClient.binder() == null) {
                MonitorClient.ensureBinder(getApplicationContext(), 150);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            try { tracker.noteMotion(e); } catch (Throwable ignored) { }
            float x = e.getX(), y = e.getY();
            int masked = e.getActionMasked();

            if (masked == MotionEvent.ACTION_DOWN) {
                computeRects();
                if (hitExit(x, y)) {
                    exitPressed = true;
                    gestureToExt = false;
                    invalidate();
                    return true;
                }
                gestureToExt = true;
                forwardTouch(e, -1);
                return true;
            }

            if (exitPressed) {
                if (masked == MotionEvent.ACTION_UP) {
                    boolean inside = hitExit(x, y);
                    exitPressed = false;
                    invalidate();
                    if (inside) exitFullToHome();
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    exitPressed = false;
                    invalidate();
                } else {
                    exitPressed = hitExit(x, y);
                    invalidate();
                }
                return true;
            }

            if (gestureToExt) {
                if (masked == MotionEvent.ACTION_UP) {
                    forwardTouch(e, -1);
                    gestureToExt = false;
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    forwardTouch(e, MotionEvent.ACTION_CANCEL);
                    gestureToExt = false;
                } else {
                    forwardTouch(e, -1);
                }
            }
            return true;
        }
    }
}
