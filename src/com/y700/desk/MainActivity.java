package com.y700.desk;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.Configuration;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.Window;
import android.view.WindowManager;

/** 单 Activity 双形态：displayId==0 画平板桌面；非 0 画外接屏扩展桌面。 */
public class MainActivity extends Activity {
    private static final String TAG = "Y700Desk";
    private static AppRepo sRepo;

    DeskView view;
    private android.widget.FrameLayout rootLayout;
    private SmallMonitorView smallMon;
    private ModeController mc;
    private InputTracker tracker;
    private AppRepo repo;
    private int displayId = 0;
    private final Handler h = new Handler(Looper.getMainLooper());

    // 长按识别（OK 长按出图标菜单；≡ 长按切操控屏）
    private int trackingKey = -1;
    private boolean longFired = false;
    private final Runnable longRunnable = new Runnable() {
        @Override public void run() {
            if (trackingKey < 0) return;
            longFired = true;
            if (trackingKey == KeyEvent.KEYCODE_MENU) {
                dispatchToControlledTarget("handoff");
            } else {
                dispatchToControlledTarget("long_ok");
            }
        }
    };

    // 摇杆连发节流
    private String lastStickDir = null;
    private long lastStickMs = 0;
    private android.content.BroadcastReceiver dbgReceiver;
    private final BroadcastReceiver pkgReceiver = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            if (repo != null) repo.loadAsync();
        }
    };

    static synchronized AppRepo sharedRepo(Context c) {
        if (sRepo == null) sRepo = new AppRepo(c.getApplicationContext());
        return sRepo;
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        mc = ModeController.get(this);
        tracker = InputTracker.get(this);
        tracker.start(new Runnable() { @Override public void run() { if (view != null) view.postInvalidate(); } });
        repo = sharedRepo(this);

        displayId = currentDisplayId();
        view = new DeskView(this, displayId != Display.DEFAULT_DISPLAY);
        rootLayout = new android.widget.FrameLayout(this);
        rootLayout.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        rootLayout.addView(view, new android.widget.FrameLayout.LayoutParams(
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT,
                android.widget.FrameLayout.LayoutParams.MATCH_PARENT));
        setContentView(rootLayout);
        applyImmersive();

        mc.addListener(view);
        repo.addListener(view);
        repo.loadAsync();

        IntentFilter pf = new IntentFilter();
        pf.addAction(Intent.ACTION_PACKAGE_ADDED);
        pf.addAction(Intent.ACTION_PACKAGE_REMOVED);
        pf.addAction(Intent.ACTION_PACKAGE_CHANGED);
        pf.addDataScheme("package");
        try { registerReceiver(pkgReceiver, pf); } catch (Throwable ignored) { }

        try {
            dbgReceiver = new android.content.BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) {
                    final String rcmd = intent.getStringExtra("root");
                    if (rcmd != null) {
                        new Thread(new Runnable() {
                            @Override public void run() {
                                RootExec.Result r = RootExec.run(rcmd, 7000);
                                Log.i("Y700RootTest", "ok=" + r.ok + " out=" + r.out);
                            }
                        }).start();
                    }
                }
            };
            IntentFilter df = new IntentFilter("com.y700.desk.DEBUG");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(dbgReceiver, df, 2); // RECEIVER_EXPORTED
            else registerReceiver(dbgReceiver, df);
        } catch (Throwable t) { Log.w(TAG, "dbg receiver reg fail " + t); }

        Log.i(TAG, "MainActivity onCreate displayId=" + displayId + " isExternal=" + (displayId != 0) + " state=" + mc.state());
        HomeKeyMonitor.ensureStartedAsync(this);
    }

    /** 供无障碍强绑定房子键调用：把本屏桌面任务提到前台并复位到主屏顶层（不触发 freeform、不走 SECONDARY_HOME 解析）。 */
    void bringHomeOnThisDisplay() {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                try {
                    applyImmersive();
                    if (view != null) view.resetToHome();
                    android.app.ActivityManager am = (android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE);
                    if (am != null) {
                        int tid = getTaskId();
                        for (android.app.ActivityManager.AppTask t : am.getAppTasks()) {
                            if (t.getTaskInfo() != null && t.getTaskInfo().id == tid) { t.moveToFront(); break; }
                        }
                    }
                } catch (Throwable ignored) { }
            }
        });
    }

    private int currentDisplayId() {
        try {
            if (Build.VERSION.SDK_INT >= 30 && getDisplay() != null) return getDisplay().getDisplayId();
        } catch (Throwable ignored) { }
        try { return getWindowManager().getDefaultDisplay().getDisplayId(); } catch (Throwable t) { return 0; }
    }

    void applyImmersive() {
        try {
            Window w = getWindow();
            boolean ext = (currentDisplayId() != Display.DEFAULT_DISPLAY);
            if (Build.VERSION.SDK_INT >= 30) {
                // 主屏只收顶部状态栏（不动用户手势导航与底部区域）；
                // 外接屏桌面必须同时申请隐藏 navigationBars：联想在 zui_taskbar_immersive_switch=1 下
                // 只有当前外屏前台焦点窗口主动请求隐藏导航栏时才会收起 ZUI 的 Taskbar_dp 白条。
                w.getDecorView().setSystemUiVisibility(0);
                w.setStatusBarColor(0x00000000);
                w.setDecorFitsSystemWindows(false);
                android.view.WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    ic.setSystemBarsBehavior(android.view.WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    ic.hide(ext
                            ? (android.view.WindowInsets.Type.statusBars() | android.view.WindowInsets.Type.navigationBars())
                            : android.view.WindowInsets.Type.statusBars());
                }
            } else {
                w.getDecorView().setSystemUiVisibility(
                        ext ? (View_S_STABLE | View_S_LAYOUT_FULL | View_S_LAYOUT_HIDE_NAV
                                | View_S_FULLSCREEN | View_S_HIDE_NAV | View_S_IMMERSIVE)
                            : (View_S_STABLE | View_S_LAYOUT_FULL | View_S_LAYOUT_HIDE_NAV | View_S_FULLSCREEN | View_S_IMMERSIVE));
            }
        } catch (Throwable ignored) { }
    }

    private volatile boolean resumedForFs = false;
    private final Runnable extFsCheckRunnable = new Runnable() {
        @Override public void run() { mc.ensureExtDesktopFullscreenAsync(); }
    };
    boolean isTaskVisibleForFsCheck() { return resumedForFs && hasWindowFocus() && !isFinishing(); }
    private void scheduleExtFsCheck() {
        if (displayId == Display.DEFAULT_DISPLAY) return;
        h.removeCallbacks(extFsCheckRunnable);
        h.postDelayed(extFsCheckRunnable, 900);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // 外屏窗口重新拿到焦点（如从其他 App 切回桌面）时重新请求隐藏导航栏，确保 ZUI Taskbar_dp 不残留
        if (hasFocus) { applyImmersive(); scheduleExtFsCheck(); }
    }

    // 常量避免不同编译器内联兼容问题（值与 Android View 常量一致）
    private static final int View_S_STABLE = 0x100;
    private static final int View_S_LAYOUT_FULL = 0x400;
    private static final int View_S_LAYOUT_HIDE_NAV = 0x200;
    private static final int View_S_FULLSCREEN = 0x4;
    private static final int View_S_HIDE_NAV = 0x2;
    private static final int View_S_IMMERSIVE = 0x800;

    @Override protected void onResume() {
        super.onResume();
        displayId = currentDisplayId();
        DeskBus.register(displayId, this);
        view.setExternalMode(displayId != Display.DEFAULT_DISPLAY);
        applyImmersive();
        view.onModeChanged();
        h.removeCallbacks(clockTick);
        h.post(clockTick);
        Log.i(TAG, "onResume displayId=" + displayId);
        resumedForFs = true;
        scheduleExtFsCheck();
        if (displayId == Display.DEFAULT_DISPLAY) {
            if (smallMon != null) smallMon.setHostPaused(false);
            if (MonitorActivity.consumeWantSmall()) {
                h.postDelayed(new Runnable() { @Override public void run() { openSmallMonitor(); } }, 180);
            }
        }
        handleIntentExtras(getIntent());
    }

    private final Runnable clockTick = new Runnable() {
        @Override public void run() {
            if (view != null) view.invalidate();
            h.postDelayed(this, 15000);
        }
    };

    @Override protected void onPause() {
        if (smallMon != null) smallMon.setHostPaused(true);
        super.onPause();
        resumedForFs = false;
        h.removeCallbacks(extFsCheckRunnable);
        h.removeCallbacks(clockTick);
    }

    @Override protected void onDestroy() {
        if (smallMon != null) closeSmallMonitor();
        h.removeCallbacks(clockTick);
        h.removeCallbacks(longRunnable);
        DeskBus.unregister(displayId, this);
        try { unregisterReceiver(pkgReceiver); } catch (Throwable ignored) { }
        if (dbgReceiver != null) { try { unregisterReceiver(dbgReceiver); } catch (Throwable ignored) { } dbgReceiver = null; }
        if (view != null) {
            mc.removeListener(view);
            repo.removeListener(view);
            view.cleanup();
        }
        super.onDestroy();
    }

    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        applyImmersive();
        if (view != null) view.resetToHome();
        handleIntentExtras(intent);
    }

    private void handleIntentExtras(Intent it) {
        if (it == null) return;
        final String msg = it.getStringExtra("toast_msg");
        if (msg != null && !msg.isEmpty()) {
            it.removeExtra("toast_msg");
            if (view != null) view.toast(msg);
        }
        if (it.getBooleanExtra("open_small", false)) {
            it.removeExtra("open_small");
            if (displayId == Display.DEFAULT_DISPLAY) {
                h.postDelayed(new Runnable() { @Override public void run() { openSmallMonitor(); } }, 180);
            }
        }
    }

    // ==================== 外屏画面回显（小窗 / 全屏） ====================

    void noteTouch(android.view.MotionEvent ev) {
        try { tracker.noteMotion(ev); } catch (Throwable ignored) { }
    }

    boolean isSmallMonitorOpen() { return smallMon != null && !smallMon.isClosed(); }

    void toggleSmallMonitor() {
        if (isSmallMonitorOpen()) closeSmallMonitor();
        else openSmallMonitor();
    }

    void openSmallMonitor() {
        if (displayId != Display.DEFAULT_DISPLAY) {
            view.toast("小窗回显请在平板主屏使用");
            return;
        }
        final int extId = mc.extDisplayId();
        if (extId < 0) {
            view.toast("请先连接外接显示器");
            return;
        }
        if (isSmallMonitorOpen()) return;
        closeSmallMonitor();

        int rw = rootLayout != null ? rootLayout.getWidth() : 0;
        int rh = rootLayout != null ? rootLayout.getHeight() : 0;
        if (rw <= 0 || rh <= 0) {
            android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
            rw = dm.widthPixels;
            rh = dm.heightPixels;
        }
        boolean portrait = rh > rw;
        float designW = portrait ? 1080f : 1520f;
        float sc = rw / designW;
        float wDesign = portrait ? 760f : 556f;
        float hDesign = 46f + (wDesign - 16f) * 9f / 16f + 40f;
        int wPx = Math.round(wDesign * sc);
        int hPx = Math.round(hDesign * sc);

        int[] cap = calcSmallCapSize(extId);
        SmallMonitorView v = new SmallMonitorView(this, extId, cap[0], cap[1], portrait);
        android.widget.FrameLayout.LayoutParams lp = new android.widget.FrameLayout.LayoutParams(wPx, hPx);
        float defCx = portrait ? 0.5f : 0.7842f;
        float defCy = portrait ? 0.36f : 0.455f;
        float cxFrac = Store.sp(this).getFloat("sm_cx_frac", -1f);
        float cyFrac = Store.sp(this).getFloat("sm_cy_frac", -1f);
        if (cxFrac < 0f || cyFrac < 0f || cxFrac > 1.2f || cyFrac > 1.2f) { cxFrac = defCx; cyFrac = defCy; }
        int minL = Math.round(16 * sc), maxL = Math.max(minL, rw - wPx - Math.round(16 * sc));
        int minT = Math.round(64 * sc), maxT = Math.max(minT, rh - hPx - Math.round(150 * sc));
        lp.leftMargin = Math.max(minL, Math.min(maxL, Math.round(rw * cxFrac - wPx / 2f)));
        lp.topMargin = Math.max(minT, Math.min(maxT, Math.round(rh * cyFrac - hPx / 2f)));
        smallMon = v;
        rootLayout.addView(v, lp);
        v.applyPauseState();
        view.invalidate();
    }

    void closeSmallMonitor() {
        SmallMonitorView v = smallMon;
        smallMon = null;
        if (v != null) {
            v.releaseMonitor();
            if (rootLayout != null) rootLayout.removeView(v);
        }
        if (view != null) view.invalidate();
    }

    void openMonitorFull() {
        if (displayId != Display.DEFAULT_DISPLAY) {
            view.toast("全屏触屏回显请在平板主屏打开");
            return;
        }
        int extId = mc.extDisplayId();
        if (extId < 0) {
            view.toast("请先连接外接显示器");
            return;
        }
        // 同一时刻只保留一路抓帧会话：先释放小窗拉流
        closeSmallMonitor();
        try {
            Intent it = new Intent(this, MonitorActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.putExtra("ext_id", extId);
            android.app.ActivityOptions opts = android.app.ActivityOptions.makeBasic();
            opts.setLaunchDisplayId(Display.DEFAULT_DISPLAY);
            startActivity(it, opts.toBundle());
        } catch (Throwable t) {
            view.toast("无法打开全屏预览：" + t.getMessage());
        }
    }

    private int[] calcSmallCapSize(int extId) {
        try {
            android.hardware.display.DisplayManager dms =
                    (android.hardware.display.DisplayManager) getSystemService(DISPLAY_SERVICE);
            android.view.Display d = dms != null ? dms.getDisplay(extId) : null;
            if (d != null && d.getMode() != null) {
                int sw = d.getMode().getPhysicalWidth(), sh = d.getMode().getPhysicalHeight();
                if (sw > 0 && sh > 0) {
                    double k = Math.min(1.0, Math.min(1280.0 / sw, 720.0 / sh));
                    return new int[]{Math.max(64, ((int) Math.round(sw * k)) & ~1),
                                     Math.max(64, ((int) Math.round(sh * k)) & ~1)};
                }
            }
        } catch (Throwable ignored) { }
        return new int[]{1280, 720};
    }

    @Override public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        int old = displayId;
        displayId = currentDisplayId();
        if (old != displayId) {
            DeskBus.unregister(old, this);
            DeskBus.register(displayId, this);
        }
        view.setExternalMode(displayId != Display.DEFAULT_DISPLAY);
        applyImmersive();
        view.onModeChanged();
        view.resetToHome();
        view.requestLayout();
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        mc.notifyAllMain();
        if (requestCode == 1001 && view != null) {
            view.toast(mc.isDefaultHome() ? "已将 Y700 Desk 设为默认桌面" : "默认桌面未更改");
        }
    }

    @Override public void onBackPressed() {
        // 桌面按返回键绝不退出桌面本身
        dispatchToControlledTarget("back");
    }

    static MainActivity resolveTargetInstance(Context appCtx) {
        ModeController mc = ModeController.get(appCtx);
        int extId = mc.extDisplayId();
        // 以「外屏桌面实例实际在线」为准，不强制要求 output_state==ST_EXTEND
        //（SECONDARY_HOME 被系统直接拉起时 output_state 可能仍为 ST_DAILY，外屏桌面同样应可接管）。
        if (extId > 0 && Store.controlExt(appCtx)) {
            MainActivity sub = DeskBus.activityOn(extId);
            if (sub != null && !sub.isFinishing()) return sub;
        }
        MainActivity main = DeskBus.mainActivity();
        return main;
    }

    void dispatchToControlledTarget(String action) {
        if (view == null) return;
        if ("handoff".equals(action)) {
            mc.toggleControlExt(new ModeController.ToastSink() {
                @Override public void toast(final String s) { view.toast(s); }
            });
            return;
        }
        MainActivity target = resolveTargetInstance(this);
        if (target == null || target == this) {
            view.handleAction(action);
        } else {
            target.runOnUiThread(new Runnable() {
                @Override public void run() {
                    if (target.view != null) target.view.handleAction(action);
                }
            });
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        // 不拦截音量/电源等系统键
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN
                || kc == KeyEvent.KEYCODE_POWER || kc == KeyEvent.KEYCODE_HOME) {
            return super.dispatchKeyEvent(event);
        }
        tracker.noteKey(event);

        if (kc == KeyEvent.KEYCODE_BUTTON_SELECT) {
            if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                dispatchToControlledTarget("handoff");
            }
            return true;
        }

        boolean isConfirmKey = isConfirmKeyCode(kc);
        if (kc == KeyEvent.KEYCODE_MENU || isConfirmKey) {
            int actionType = event.getAction();
            if (actionType == KeyEvent.ACTION_DOWN) {
                if (event.getRepeatCount() == 0) {
                    h.removeCallbacks(longRunnable);
                    trackingKey = kc;
                    longFired = false;
                    h.postDelayed(longRunnable, 520);
                }
                return true;
            } else if (actionType == KeyEvent.ACTION_UP) {
                h.removeCallbacks(longRunnable);
                trackingKey = -1;
                if (longFired) {
                    longFired = false;
                    return true; // 长按后松开不再触发单击
                }
                if (kc == KeyEvent.KEYCODE_MENU) dispatchToControlledTarget("menu");
                else dispatchToControlledTarget("ok");
                return true;
            } else {
                return true;
            }
        }

        String act = mapKeyToAction(kc);
        if (act != null) {
            if (event.getAction() == KeyEvent.ACTION_DOWN) {
                dispatchToControlledTarget(act);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    private boolean isConfirmKeyCode(int kc) {
        boolean swap = Store.confirmRight(this);
        if (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER || kc == KeyEvent.KEYCODE_NUMPAD_ENTER) return true;
        if (!swap) return kc == KeyEvent.KEYCODE_BUTTON_A;
        return kc == KeyEvent.KEYCODE_BUTTON_B; // 交换后 B 当确认
    }

    private String mapKeyToAction(int kc) {
        switch (kc) {
            case KeyEvent.KEYCODE_DPAD_UP: return "up";
            case KeyEvent.KEYCODE_DPAD_DOWN: return "down";
            case KeyEvent.KEYCODE_DPAD_LEFT: return "left";
            case KeyEvent.KEYCODE_DPAD_RIGHT: return "right";
            case KeyEvent.KEYCODE_BACK: return "back";
            case KeyEvent.KEYCODE_BUTTON_Y: return "y";
            case KeyEvent.KEYCODE_BUTTON_X: return "x";
            case KeyEvent.KEYCODE_BUTTON_L1: case KeyEvent.KEYCODE_BUTTON_L2: return "l1";
            case KeyEvent.KEYCODE_BUTTON_R1: case KeyEvent.KEYCODE_BUTTON_R2: return "r1";
            case KeyEvent.KEYCODE_BUTTON_START: return "menu";
            default:
                boolean swap = Store.confirmRight(this);
                if (swap && kc == KeyEvent.KEYCODE_BUTTON_A) return "back"; // 交换后 A 当返回
                if (!swap && kc == KeyEvent.KEYCODE_BUTTON_B) return "back";
                return null;
        }
    }

    @Override public boolean dispatchTouchEvent(MotionEvent ev) {
        // 全局兜底：无论触摸落在桌面哪个区域或弹窗上，一旦手指触屏立即切触屏模式并收起情境提示条
        tracker.noteMotion(ev);
        return super.dispatchTouchEvent(ev);
    }

    @Override public boolean onGenericMotionEvent(MotionEvent event) {
        tracker.noteMotion(event);
        int src = event.getSource();
        if ((src & InputDevice.SOURCE_JOYSTICK) != 0 || (src & InputDevice.SOURCE_GAMEPAD) != 0 || (src & InputDevice.SOURCE_DPAD) != 0) {
            float ax = event.getAxisValue(MotionEvent.AXIS_X);
            float ay = event.getAxisValue(MotionEvent.AXIS_Y);
            float hx = event.getAxisValue(MotionEvent.AXIS_HAT_X);
            float hy = event.getAxisValue(MotionEvent.AXIS_HAT_Y);
            if (Math.abs(hx) > 0.4f || Math.abs(hy) > 0.4f) { ax = hx; ay = hy; }
            String dir = null;
            if (Math.abs(ax) > Math.abs(ay)) {
                if (ax < -0.55f) dir = "left"; else if (ax > 0.55f) dir = "right";
            } else {
                if (ay < -0.55f) dir = "up"; else if (ay > 0.55f) dir = "down";
            }
            if (dir != null) {
                long now = android.os.SystemClock.uptimeMillis();
                if (!dir.equals(lastStickDir) || now - lastStickMs >= 175) {
                    lastStickDir = dir;
                    lastStickMs = now;
                    dispatchToControlledTarget(dir);
                }
                return true;
            } else {
                lastStickDir = null;
            }
            return true;
        }
        return super.onGenericMotionEvent(event);
    }
}
