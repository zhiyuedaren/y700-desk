package com.y700.desk;

import android.annotation.SuppressLint;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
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
 * 全屏外屏画面回显（仅启动在平板 display 0）：
 * - 画面默认铺满：ExtPreviewSession 在 SurfaceView 内按外屏物理宽高比等比居中、黑边填充；
 * - 触屏直控外屏：画面区多指触点经 mapToExt 映射注入被监视外屏 displayId；黑边、本机按钮与工具栏不传给外屏；
 * - 全屏下操控权给外屏：工具栏收起时物理返回/方向/OK 均发往外屏（HomeKeyDaemon 依 monitor_full/monitor_toolbar 路由）；
 * - 退出全屏：本机「退出全屏」按钮，或短按房子键回平板桌面（HomeKeyReceiver -> dismissIfOpen）。
 */
public class MonitorActivity extends Activity {
    private static final String TAG = "MonitorActivity";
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
                try { wantSmallOnReturn = false; if (!a.isFinishing()) a.finish(); } catch (Throwable ignored) { }
            }
        });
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
    private boolean toolbarOpen = false;
    private int barFocusIdx = 0;
    private boolean userPaused = false;
    private boolean resumed = false;

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!resumed) return;
            // 拔线检测：外屏已断开则直接退出回桌面并提示
            boolean alive = false;
            try {
                DisplayManager dm = (DisplayManager) getSystemService(DISPLAY_SERVICE);
                alive = dm != null && dm.getDisplay(extId) != null;
            } catch (Throwable ignored) { }
            if (!alive) {
                exitWithToast("外接显示器已断开，已停止抓帧并退出全屏预览");
                return;
            }
            if (ov != null) ov.invalidate();
            h.postDelayed(this, 500);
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
        // 分辨率由守护默认策略计算（不超过 3040×1710 原比例），60fps 拉流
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
        setToolbarOpen(false);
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
                .putBoolean("monitor_toolbar", toolbarOpen)
                .putInt("monitor_ext_id", extId)
                .commit();
    }

    private void clearMonitorState() {
        Store.sp(this).edit()
                .putBoolean("monitor_full", false)
                .putBoolean("monitor_toolbar", false)
                .commit();
    }

    private void setToolbarOpen(boolean open) {
        toolbarOpen = open;
        if (open) barFocusIdx = 0;
        commitMonitorState();
        if (ov != null) ov.invalidate();
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        sActive = this;
        applyMonitorImmersive();
        if (session != null && !userPaused) session.setPaused(false);
        commitMonitorState();
        h.removeCallbacks(tick);
        h.postDelayed(tick, 500);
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

    void shrinkToSmall() {
        wantSmallOnReturn = true;
        finish();
    }

    void exitFullToHome() {
        wantSmallOnReturn = false;
        finish();
    }

    private void exitWithToast(String msg) {
        wantSmallOnReturn = false;
        try {
            Intent it = new Intent(this, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.putExtra("toast_msg", msg);
            it.putExtra("prefer_display", 0);
            android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(0);
            startActivity(it, opts.toBundle());
        } catch (Throwable ignored) { }
        toast(msg);
        finish();
    }

    void runBarAction(int idx) {
        switch (idx) {
            case 0: // 缩为小窗
                shrinkToSmall();
                break;
            case 1: // 外屏返回
                MonitorClient.injectKeyAsync(extId, KeyEvent.KEYCODE_BACK);
                setToolbarOpen(false);
                toast("已向被监视外屏发送返回键");
                break;
            case 2: // 暂停 / 继续画面
                userPaused = !userPaused;
                if (session != null) session.setPaused(userPaused);
                setToolbarOpen(false);
                toast(userPaused ? "已暂停本机拉流（外屏仍在正常播放）" : "已恢复实时画面拉流");
                break;
            case 3: // 退出全屏
                exitFullToHome();
                break;
        }
    }

    private void toast(String s) {
        try { android.widget.Toast.makeText(getApplicationContext(), s, android.widget.Toast.LENGTH_SHORT).show(); }
        catch (Throwable ignored) { }
    }

    @Override
    public void onBackPressed() {
        // 用户拍板：全屏下操控权给外屏，返回不退出监视器；工具栏打开时收起本机工具栏
        if (toolbarOpen) {
            setToolbarOpen(false);
        } else {
            MonitorClient.injectKeyAsync(extId, KeyEvent.KEYCODE_BACK);
        }
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN
                || kc == KeyEvent.KEYCODE_POWER || kc == KeyEvent.KEYCODE_VOLUME_MUTE) {
            return super.dispatchKeyEvent(event);
        }
        try { tracker.noteKey(event); } catch (Throwable ignored) { }

        if (event.getAction() != KeyEvent.ACTION_DOWN) {
            // 已消费按键的 UP 也一并吞掉，避免误触系统
            if (isHandledKey(kc)) return true;
            return super.dispatchKeyEvent(event);
        }

        boolean isRemoteDev = event.getDevice() != null && event.getDevice().isExternal()
                && event.getSource() != InputDevice.SOURCE_GAMEPAD; // 手柄按键也走本类处理

        if (toolbarOpen) {
            if (event.getRepeatCount() > 0) {
                if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_UP
                        || kc == KeyEvent.KEYCODE_DPAD_RIGHT || kc == KeyEvent.KEYCODE_DPAD_DOWN) {
                    moveBarFocus(kc);
                }
                return true;
            }
            switch (kc) {
                case KeyEvent.KEYCODE_DPAD_LEFT:
                case KeyEvent.KEYCODE_DPAD_UP:
                case KeyEvent.KEYCODE_DPAD_RIGHT:
                case KeyEvent.KEYCODE_DPAD_DOWN:
                    moveBarFocus(kc);
                    return true;
                case KeyEvent.KEYCODE_DPAD_CENTER:
                case KeyEvent.KEYCODE_ENTER:
                case KeyEvent.KEYCODE_NUMPAD_ENTER:
                case KeyEvent.KEYCODE_BUTTON_A:
                    runBarAction(barFocusIdx);
                    return true;
                case KeyEvent.KEYCODE_BUTTON_B:
                    if (Store.confirmRight(this)) runBarAction(barFocusIdx);
                    else setToolbarOpen(false);
                    return true;
                case KeyEvent.KEYCODE_MENU:
                case KeyEvent.KEYCODE_BUTTON_START:
                case KeyEvent.KEYCODE_BUTTON_SELECT:
                case KeyEvent.KEYCODE_BACK:
                    setToolbarOpen(false);
                    return true;
                default:
                    if (isRemoteDev || kc == KeyEvent.KEYCODE_BUTTON_SELECT || kc == KeyEvent.KEYCODE_BUTTON_START) return true;
                    return true;
            }
        } else {
            if (kc == KeyEvent.KEYCODE_MENU || kc == KeyEvent.KEYCODE_BUTTON_START
                    || kc == KeyEvent.KEYCODE_BUTTON_SELECT) {
                if (event.getRepeatCount() == 0) setToolbarOpen(true);
                return true;
            }
            Integer mapped = mapExternalKey(kc);
            if (mapped != null) {
                if (event.getRepeatCount() == 0) {
                    MonitorClient.injectKeyAsync(extId, mapped);
                }
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean isHandledKey(int kc) {
        if (toolbarOpen) return true; // 工具栏开启时所有非音量键均本机消费
        return kc == KeyEvent.KEYCODE_MENU || kc == KeyEvent.KEYCODE_BUTTON_START
                || kc == KeyEvent.KEYCODE_BUTTON_SELECT || mapExternalKey(kc) != null;
    }

    private Integer mapExternalKey(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP: return KeyEvent.KEYCODE_DPAD_UP;
            case KeyEvent.KEYCODE_DPAD_DOWN: return KeyEvent.KEYCODE_DPAD_DOWN;
            case KeyEvent.KEYCODE_DPAD_LEFT: return KeyEvent.KEYCODE_DPAD_LEFT;
            case KeyEvent.KEYCODE_DPAD_RIGHT: return KeyEvent.KEYCODE_DPAD_RIGHT;
            case KeyEvent.KEYCODE_DPAD_CENTER: return KeyEvent.KEYCODE_DPAD_CENTER;
            case KeyEvent.KEYCODE_ENTER: return KeyEvent.KEYCODE_ENTER;
            case KeyEvent.KEYCODE_NUMPAD_ENTER: return KeyEvent.KEYCODE_ENTER;
            case KeyEvent.KEYCODE_BACK: return KeyEvent.KEYCODE_BACK;
            case KeyEvent.KEYCODE_BUTTON_A: return KeyEvent.KEYCODE_DPAD_CENTER;
            case KeyEvent.KEYCODE_BUTTON_B: return KeyEvent.KEYCODE_BACK;
            default: return null;
        }
    }

    private void moveBarFocus(int kc) {
        if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_UP) {
            barFocusIdx = Math.max(0, barFocusIdx - 1);
        } else {
            barFocusIdx = Math.min(3, barFocusIdx + 1);
        }
        if (ov != null) ov.invalidate();
    }

    @Override
    public boolean onGenericMotionEvent(MotionEvent event) {
        tracker.noteMotion(event);
        if (event.getSource() == InputDevice.SOURCE_JOYSTICK
                || (event.getSource() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) {
            if (toolbarOpen) {
                float x = event.getAxisValue(MotionEvent.AXIS_X);
                if (Math.abs(x) > 0.6f) {
                    long now = android.os.SystemClock.uptimeMillis();
                    if (now - lastStickMs > 200) {
                        lastStickMs = now;
                        barFocusIdx = Math.max(0, Math.min(3, barFocusIdx + (x > 0 ? 1 : -1)));
                        ov.invalidate();
                    }
                }
                return true;
            }
        }
        return super.onGenericMotionEvent(event);
    }

    private long lastStickMs = 0L;

    // ==================== 自绘浮层（状态胶囊、本机按钮、安全遮罩、工具栏、提示条） ====================

    @SuppressLint("ViewConstructor")
    private final class OverlayView extends View {
        private final RectF statusRect = new RectF();
        private final RectF shrinkRect = new RectF();
        private final RectF exitRect = new RectF();
        private final RectF groupRect = new RectF();
        private final RectF[] barRects = new RectF[4];
        private final String[] barTitles = {"缩为小窗", "外屏返回", "暂停画面", "退出全屏"};

        // 触控手势状态
        private boolean gestureToExt = false;
        private int gestureExtId = -1;
        private int pendingLocal = 0; // 1=缩为小窗 2=退出全屏
        private int pendingBarIdx = -1;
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
            if (w <= 0 || h <= 0) return 1f;
            return Math.min(w / 1520f, h / 952f);
        }

        private void computeRects() {
            float w = getWidth(), h = getHeight();
            float d = scale();
            float k = Math.min(w / extW, h / extH);
            float picH = extH * k;
            float picTop = (h - picH) * 0.5f;

            float top = Math.max(picTop + 14 * d, 14 * d);
            // 右上胶囊
            float grpW = 398 * d, grpH = 50 * d;
            groupRect.set(w - 24 * d - grpW, top, w - 24 * d, top + grpH);
            exitRect.set(groupRect.right - 112 * d, groupRect.top + 5 * d, groupRect.right - 5 * d, groupRect.bottom - 5 * d);
            shrinkRect.set(exitRect.left - 108 * d, exitRect.top, exitRect.left + 1 * d, exitRect.bottom);

            // 左上状态胶囊
            Paint p = Theme.text(14.5f * d, Color.WHITE, true);
            float stW = Math.min(520 * d, p.measureText(statusText()) + 58 * d);
            statusRect.set(24 * d, top, 24 * d + stW, top + 42 * d);

            // 底部居中工具栏（4 钮 × 230d + 间距 16d），位置上移到画面下沿以内避开底部触控说明
            float bw = 230 * d, bh = 96 * d, gap = 16 * d;
            float totW = 4 * bw + 3 * gap;
            float bx = (w - totW) * 0.5f;
            float by = h - (104 * d + 92 * d + 24 * d) - 20 * d;
            // 若工具栏太靠下压到右下胶囊，保证 by 不低于画面中部以下 62%
            by = Math.max(by, h * 0.62f);
            for (int i = 0; i < 4; i++) {
                barRects[i] = new RectF(bx + i * (bw + gap), by, bx + i * (bw + gap) + bw, by + bh);
            }
        }

        private String statusText() {
            if (userPaused || (session != null && session.isPaused())) return "画面已暂停（点此恢复拉流）";
            float f = session != null ? session.fps : 0;
            return String.format(java.util.Locale.US, "外屏实时画面  %d×%d  ·  %.0f fps", extW, extH, f);
        }

        @Override
        protected void onDraw(Canvas c) {
            super.onDraw(c);
            float w = getWidth(), h = getHeight();
            if (w <= 0 || h <= 0) return;
            float d = scale();
            computeRects();

            // 左上状态胶囊
            Paint stBg = Theme.paint(0xB80A1730);
            c.drawRoundRect(statusRect, 21 * d, 21 * d, stBg);
            int dotCol = (userPaused || (session != null && session.isPaused())) ? 0xFFF59E0B : 0xFF10B981;
            c.drawCircle(statusRect.left + 22 * d, statusRect.centerY(), 5 * d, Theme.paint(dotCol));
            c.drawText(statusText(), statusRect.left + 36 * d, statusRect.centerY() + 5.5f * d, Theme.text(14.5f * d, Color.WHITE, true));

            // 右上本机按钮组（玻璃胶囊）
            c.drawRoundRect(groupRect, 25 * d, 25 * d, Theme.paint(0xC80A1730));
            Theme.drawIcon(c, "pip", groupRect.left + 22 * d, groupRect.centerY(), 20 * d, 0xFFB7CBE6);
            c.drawText("本机按钮", groupRect.left + 36 * d, groupRect.centerY() + 5.2f * d, Theme.text(14.5f * d, 0xFFE2ECFC, true));

            boolean sPress = pendingLocal == 1;
            rr(c, shrinkRect.left, shrinkRect.top, shrinkRect.width(), shrinkRect.height(), 20 * d,
                    Theme.paint(sPress ? 0x335EA2FF : 0x14FFFFFF));
            Theme.drawIcon(c, "pip", shrinkRect.left + 22 * d, shrinkRect.centerY(), 20 * d, 0xFFE2ECFC);
            c.drawText("缩为小窗", shrinkRect.left + 36 * d, shrinkRect.centerY() + 5.2f * d, Theme.text(14.5f * d, 0xFFE2ECFC, true));

            rr(c, exitRect.left, exitRect.top, exitRect.width(), exitRect.height(), 20 * d,
                    Theme.paint(pendingLocal == 2 ? 0x665EA2FF : 0xFF2B6BFF));
            Theme.drawIcon(c, "expand", exitRect.left + 19 * d, exitRect.centerY(), 20 * d, Color.WHITE);
            c.drawText("退出全屏", exitRect.left + 32 * d, exitRect.centerY() + 5.2f * d, Theme.text(14.5f * d, Color.WHITE, true));

            // 画面内触控点波纹（增强手指触感反馈，按画布实测位置绘制）——简洁起见用状态提示代替精确触点圈
            // FLAG_SECURE 安全占位层
            if (session != null && session.secure) {
                c.drawColor(0xFA0B1526);
                Paint big = Theme.text(30 * d, Color.WHITE, true);
                big.setTextAlign(Paint.Align.CENTER);
                c.drawText("外屏正在显示受保护内容", w * 0.5f, h * 0.5f - 16 * d, big);
                Paint mid = Theme.text(18 * d, 0xFFA9BBD6, false);
                mid.setTextAlign(Paint.Align.CENTER);
                c.drawText("检测到 FLAG_SECURE（DRM 视频或安全页面），无法直接回显画面", w * 0.5f, h * 0.5f + 32 * d, mid);
                c.drawText("外屏显示器本身观看正常 · 请在外接屏上直接观看", w * 0.5f, h * 0.5f + 66 * d, mid);
                return;
            }

            // 暂停提示（工具栏关闭时）
            if (!toolbarOpen && (userPaused || session.isPaused())) {
                String t = "画面已暂停，外屏仍在正常播放 · 点左上状态胶囊或按 ≡ 恢复";
                float tw = Theme.text(16 * d, Color.WHITE, true).measureText(t) + 56 * d;
                RectF pr = new RectF((w - tw) / 2f, h - 110 * d, (w + tw) / 2f, h - 62 * d);
                c.drawRoundRect(pr, 24 * d, 24 * d, Theme.paint(0xCC0A1730));
                Paint tp = Theme.text(16 * d, Color.WHITE, true);
                tp.setTextAlign(Paint.Align.CENTER);
                c.drawText(t, w * 0.5f, pr.centerY() + 6 * d, tp);
            }

            // 工具栏展开：遮暗一点底层画面，画 4 按钮卡片与键位提示条
            if (toolbarOpen) {
                // 顶部提示胶囊
                String barSub = "当前在本机工具栏上操作 · 点画面空白处或按返回 / ≡ 收起后，方向键与 OK 才作用于外屏";
                float bsw = Theme.text(14.5f * d, 0xFFE2ECFC, false).measureText(barSub) + 44 * d;
                c.drawRoundRect((w - bsw) / 2f, barRects[0].top - 46 * d, (w + bsw) / 2f, barRects[0].top - 10 * d, 18 * d, 18 * d, Theme.paint(0xB80A1730));
                Paint bsp = Theme.text(14.5f * d, 0xFFE2ECFC, false);
                bsp.setTextAlign(Paint.Align.CENTER);
                c.drawText(barSub, w * 0.5f, barRects[0].top - 22 * d, bsp);

                for (int i = 0; i < 4; i++) {
                    RectF r = barRects[i];
                    boolean focus = !tracker.touchMode && barFocusIdx == i;
                    boolean pri = (i == 0 || i == 3);
                    int bgCol = pri ? 0xF22B6BFF : 0xE6122442;
                    if (userPaused && i == 2) bgCol = 0xF20D9488;
                    rr(c, r.left, r.top, r.width(), r.height(), 18 * d, Theme.paint(bgCol));
                    rr(c, r.left, r.top, r.width(), r.height(), 18 * d, Theme.stroke(pri ? 0xAAFFFFFF : 0x33FFFFFF, 1.5f));

                    String icon = i == 0 ? "pip" : i == 1 ? "back" : i == 2 ? (userPaused ? "touch" : "monitor") : "expand";
                    float titleY = r.top + 42 * d;
                    Theme.drawIcon(c, icon, r.left + 30 * d, titleY - 6 * d, 24 * d, Color.WHITE);
                    c.drawText(i == 2 && userPaused ? "继续画面" : barTitles[i], r.left + 46 * d, titleY, Theme.text(21 * d, Color.WHITE, true));

                    String sub = i == 0 ? "保留小窗继续看" : i == 1 ? "外屏模拟返回键" : i == 2 ? (userPaused ? "恢复拉流画面" : "外屏继续正常播放") : "回到平板桌面";
                    c.drawText(sub, r.left + 22 * d, r.bottom - 24 * d, Theme.text(13.5f * d, 0xDDE2ECFC, false));

                    if (focus) {
                        c.drawRoundRect(r.left - 4 * d, r.top - 4 * d, r.right + 4 * d, r.bottom + 4 * d, 22 * d, 22 * d,
                                Theme.stroke(0x885EA2FF, 8 * d));
                        c.drawRoundRect(r.left - 1.5f * d, r.top - 1.5f * d, r.right + 1.5f * d, r.bottom + 1.5f * d, 20 * d, 20 * d,
                                Theme.stroke(0xFF5EA2FF, 3 * d));
                    }
                }

                drawHintBar(c, w, h, d);
            } else {
                // 底部触控说明文字（放在黑边或画面最下沿淡胶囊里）
                String tip = "单指点击 / 长按 / 滑动  直接操控外屏 · 多指支持缩放 ｜ 按 ≡ 或点右上「本机按钮」打开工具栏";
                Paint tp = Theme.text(13.5f * d, 0xD8EAF2FF, false);
                float tw = tp.measureText(tip) + 40 * d;
                RectF tr = new RectF((w - tw) * 0.5f, h - 48 * d, (w + tw) * 0.5f, h - 14 * d);
                c.drawRoundRect(tr, 17 * d, 17 * d, Theme.paint(0x800A1730));
                tp.setTextAlign(Paint.Align.CENTER);
                c.drawText(tip, w * 0.5f, tr.centerY() + 5 * d, tp);
            }
        }

        private void drawHintBar(Canvas c, float w, float h, float d) {
            boolean remote = tracker.activeType == InputTracker.REMOTE;
            float by = h - 76 * d;
            String[][] items;
            if (remote) {
                items = new String[][]{{"dir", "移动"}, {"ok", "执行"}, {"menu", "收起工具栏"}, {"back", "收起"}};
            } else {
                String okB = Store.confirmRight(MonitorActivity.this) ? "B" : "A";
                items = new String[][]{{"dir", "移动"}, {okB, "执行"}, {"S", "收起工具栏"}};
            }
            Paint lp = Theme.text(14 * d, Color.WHITE, true);
            float[] widths = new float[items.length];
            float tot = 0;
            for (int i = 0; i < items.length; i++) {
                widths[i] = 42 * d + lp.measureText(items[i][1]) + 24 * d;
                tot += widths[i] + (i < items.length - 1 ? 22 * d : 0);
            }
            float x = (w - tot) * 0.5f;
            c.drawRoundRect(x - 22 * d, by - 19 * d, x + tot + 22 * d, by + 21 * d, 22 * d, 22 * d, Theme.paint(0xB80A1730));
            Paint line = Theme.stroke(Color.WHITE, 1.8f * d);
            for (int i = 0; i < items.length; i++) {
                String k = items[i][0];
                if ("dir".equals(k)) {
                    c.drawRoundRect(x, by - 11 * d, x + 30 * d, by + 11 * d, 5 * d, 5 * d, Theme.paint(0xFF5EA2FF));
                    float cx = x + 15 * d;
                    c.drawLine(cx, by - 7 * d, cx, by + 7 * d, line);
                    c.drawLine(cx - 7 * d, by, cx + 7 * d, by, line);
                    c.drawPath(chevron(cx, by - 7 * d, 0, 3.5f * d), line);
                    c.drawPath(chevron(cx, by + 7 * d, 180, 3.5f * d), line);
                    c.drawPath(chevron(cx - 7 * d, by, 90, 3.5f * d), line);
                    c.drawPath(chevron(cx + 7 * d, by, -90, 3.5f * d), line);
                } else if ("ok".equals(k)) {
                    c.drawCircle(x + 14 * d, by, 12 * d, Theme.paint(0xFF5EA2FF));
                    Paint cp = Theme.text(10 * d, Color.WHITE, true);
                    cp.setTextAlign(Paint.Align.CENTER);
                    c.drawText("OK", x + 14 * d, by + 3.5f * d, cp);
                } else if ("menu".equals(k)) {
                    c.drawRoundRect(x, by - 11 * d, x + 26 * d, by + 11 * d, 5 * d, 5 * d, Theme.paint(0xFF5EA2FF));
                    c.drawLine(x + 6 * d, by - 5 * d, x + 20 * d, by - 5 * d, line);
                    c.drawLine(x + 6 * d, by, x + 20 * d, by, line);
                    c.drawLine(x + 6 * d, by + 5 * d, x + 20 * d, by + 5 * d, line);
                } else if ("back".equals(k)) {
                    c.drawCircle(x + 13 * d, by, 12 * d, Theme.paint(0xFF5EA2FF));
                    Theme.drawIcon(c, "back", x + 13 * d, by, 17 * d, Color.WHITE);
                } else {
                    c.drawCircle(x + 13 * d, by, 12 * d, Theme.paint(0xFF5EA2FF));
                    Paint cp = Theme.text(12 * d, Color.WHITE, true);
                    cp.setTextAlign(Paint.Align.CENTER);
                    c.drawText(k, x + 13 * d, by + 4.5f * d, cp);
                }
                c.drawText(items[i][1], x + 40 * d, by + 5 * d, lp);
                x += widths[i] + 22 * d;
            }
        }

        private Path chevron(float px, float py, float deg, float r) {
            Path p = new Path();
            p.moveTo(-r * 0.85f, -r * 0.45f);
            p.lineTo(0, r * 0.55f);
            p.lineTo(r * 0.85f, -r * 0.45f);
            Matrix m = new Matrix();
            m.setRotate(deg);
            m.postTranslate(px, py);
            Path out = new Path();
            p.transform(m, out);
            return out;
        }

        private void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
            c.drawRoundRect(x, y, x + w, y + h, r, r, p);
        }

        private boolean forwardTouch(MotionEvent ev, int actionOverride) {
            if (gestureExtId <= 0) return false;
            int n = Math.min(10, ev.getPointerCount());
            if (n <= 0) return false;
            for (int i = 0; i < n; i++) {
                float[] pt = ExtPreviewSession.mapToExt(ev.getX(i), ev.getY(i), getWidth(), getHeight(), extW, extH);
                xs[i] = pt[0];
                ys[i] = pt[1];
                ids[i] = ev.getPointerId(i);
            }
            int masked = actionOverride >= 0 ? actionOverride : ev.getActionMasked();
            int idx = actionOverride >= 0 ? 0 : ev.getActionIndex();
            boolean ok = MonitorClient.injectTouch(gestureExtId, masked, idx, ev.getDownTime(), xs, ys, ids, n);
            if (!ok && MonitorClient.binder() == null) {
                // Binder 尚未就绪：触发拉活守护（下一轮手势或重试即生效）
                MonitorClient.ensureBinder(getApplicationContext(), 150);
            }
            return ok;
        }

        @Override
        public boolean onTouchEvent(MotionEvent e) {
            try { tracker.noteMotion(e); } catch (Throwable ignored) { }
            float x = e.getX(), y = e.getY();
            int masked = e.getActionMasked();

            if (masked == MotionEvent.ACTION_DOWN) {
                computeRects();
                pendingLocal = 0;
                pendingBarIdx = -1;

                // 1. 本机右上胶囊按钮（任何状态下均本机响应，绝不透传外屏）
                if (shrinkRect.contains(x, y)) { pendingLocal = 1; invalidate(); return true; }
                if (exitRect.contains(x, y)) { pendingLocal = 2; invalidate(); return true; }

                // 2. 左上状态胶囊在「暂停」态点按可直接恢复拉流
                if (!toolbarOpen && statusRect.contains(x, y) && (userPaused || session.isPaused())) {
                    userPaused = false;
                    session.setPaused(false);
                    toast("已恢复实时画面拉流");
                    invalidate();
                    return true;
                }

                // 3. 本机工具栏展开时：只操作工具栏，画面触点一律不发给外屏
                if (toolbarOpen) {
                    for (int i = 0; i < 4; i++) {
                        if (barRects[i].contains(x, y)) { pendingBarIdx = i; break; }
                    }
                    invalidate();
                    return true;
                }

                // 4. 正常触屏直控：DOWN 起点必须落在画面内（黑边起点整次手势吞掉防误触）
                gestureExtId = extId;
                gestureToExt = ExtPreviewSession.insidePicture(x, y, getWidth(), getHeight(), extW, extH);
                if (gestureToExt) forwardTouch(e, -1);
                invalidate();
                return true;
            }

            if (pendingLocal != 0) {
                if (masked == MotionEvent.ACTION_UP) {
                    int act = pendingLocal;
                    pendingLocal = 0;
                    invalidate();
                    if (act == 1 && shrinkRect.contains(x, y)) shrinkToSmall();
                    else if (act == 2 && exitRect.contains(x, y)) exitFullToHome();
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    pendingLocal = 0;
                    invalidate();
                }
                return true;
            }

            if (toolbarOpen) {
                if (masked == MotionEvent.ACTION_UP) {
                    int idx = pendingBarIdx;
                    pendingBarIdx = -1;
                    if (idx >= 0 && barRects[idx].contains(x, y)) {
                        runBarAction(idx);
                    } else if (idx < 0) {
                        // 点工具栏外空白处收起本机工具栏
                        setToolbarOpen(false);
                    } else {
                        invalidate();
                    }
                } else if (masked == MotionEvent.ACTION_CANCEL) {
                    pendingBarIdx = -1;
                    invalidate();
                } else if (masked == MotionEvent.ACTION_MOVE) {
                    for (int i = 0; i < 4; i++) {
                        if (barRects[i].contains(x, y) && pendingBarIdx != i) { pendingBarIdx = i; invalidate(); break; }
                    }
                }
                return true;
            }

            // 画面手势转发
            if (masked == MotionEvent.ACTION_UP) {
                if (gestureToExt) forwardTouch(e, -1);
                gestureToExt = false;
                invalidate();
                return true;
            }
            if (masked == MotionEvent.ACTION_CANCEL) {
                if (gestureToExt) {
                    // CANCEL 无 ACTION_POINTER_INDEX 语义，直接发送纯 ACTION_CANCEL
                    forwardTouch(e, MotionEvent.ACTION_CANCEL);
                }
                gestureToExt = false;
                invalidate();
                return true;
            }
            if (gestureToExt) {
                forwardTouch(e, -1);
            }
            return true;
        }
    }
}
