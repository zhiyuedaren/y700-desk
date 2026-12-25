package com.y700.desk;

import android.app.Activity;
import android.app.ActivityManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Display;
import android.view.KeyEvent;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.view.WindowManager;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 任务栏浮层 Activity：由 HomeKeyDaemon 在「当前操控权所在屏」通过
 * `am start --display <target> --windowingMode 1 -n com.y700.desk/.TaskbarActivity` 拉起。
 *
 * 设计要点：
 * - 半透明全屏窗口（Theme.Y700Taskbar），盖在当前桌面或任意第三方 App 之上；关闭 finish() 即回到原 App。
 * - manifest 设 resizeableActivity=false：外屏 PC 扩展模式默认把可缩放 App 塞进 freeform，不可缩放 App 豁免直接全屏，
 *   这样任务栏不会带 52px 标题栏。
 * - 自己的 taskAffinity + singleTask：再次长按房子键 → onNewIntent → 关闭（开/关切换）；切操控权（HANDOFF）由
 *   HomeKeyReceiver 调 dismissIfOpen() 关闭旧屏任务栏。
 * - 遥控器按键由 HomeKeyDaemon 定向注入到操控屏，本 Activity 拿到焦点窗口直接收键；触摸作为辅助手段。
 */
public class TaskbarActivity extends Activity implements TaskbarView.Host {
    private static final String TAG = "Y700Taskbar";
    private static volatile TaskbarActivity sActive;

    private TaskbarView view;
    private int displayId = 0;
    private boolean resumed = false;
    private long lastPauseMs = -1;
    private final Handler h = new Handler(Looper.getMainLooper());

    /** 操控权切换后由广播接收器调用：关闭仍在旧屏上的任务栏。 */
    public static void dismissIfOpen() {
        final TaskbarActivity a = sActive;
        if (a == null) return;
        a.runOnUiThread(new Runnable() {
            @Override public void run() {
                try { if (!a.isFinishing()) a.finish(); } catch (Throwable ignored) { }
            }
        });
    }

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        displayId = currentDisplayId();
        sActive = this;
        try {
            Window w = getWindow();
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.addFlags(WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
            if (Build.VERSION.SDK_INT >= 28) {
                WindowManager.LayoutParams lp = w.getAttributes();
                lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
                w.setAttributes(lp);
            }
        } catch (Throwable ignored) { }
        view = new TaskbarView(this, this, displayId);
        setContentView(view);
        applyImmersive();
        Log.i(TAG, "onCreate displayId=" + displayId + " external=" + (displayId != 0));
    }

    private int currentDisplayId() {
        try {
            if (Build.VERSION.SDK_INT >= 30 && getDisplay() != null) return getDisplay().getDisplayId();
        } catch (Throwable ignored) { }
        try { return getWindowManager().getDefaultDisplay().getDisplayId(); } catch (Throwable t) { return 0; }
    }

    private void applyImmersive() {
        try {
            Window w = getWindow();
            boolean ext = displayId != Display.DEFAULT_DISPLAY;
            if (Build.VERSION.SDK_INT >= 30) {
                w.getDecorView().setSystemUiVisibility(0);
                w.setStatusBarColor(0x00000000);
                w.setNavigationBarColor(0x00000000);
                w.setDecorFitsSystemWindows(false);
                WindowInsetsController ic = w.getInsetsController();
                if (ic != null) {
                    ic.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
                    ic.hide(ext
                            ? (WindowInsets.Type.statusBars() | WindowInsets.Type.navigationBars())
                            : WindowInsets.Type.statusBars());
                }
            }
        } catch (Throwable ignored) { }
    }

    @Override protected void onResume() {
        super.onResume();
        resumed = true;
        displayId = currentDisplayId();
        applyImmersive();
        if (view != null) view.start();
        Log.i(TAG, "onResume displayId=" + displayId);
    }

    @Override protected void onPause() {
        super.onPause();
        resumed = false;
        lastPauseMs = android.os.SystemClock.uptimeMillis();
        if (view != null) view.stop();
        Log.i(TAG, "onPause displayId=" + displayId);
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) applyImmersive();
    }

    @Override protected void onDestroy() {
        if (view != null) view.stop();
        if (sActive == this) sActive = null;
        super.onDestroy();
    }

    @Override public void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        // 再次长按房子键：任务栏已在前台 → 关闭（开/关切换）。
        // am start 命中已存在的 singleTask 时会先 onPause 再 onNewIntent 再 onResume，
        // 所以「刚刚还可见」既可能体现为 resumed&&hasWindowFocus，也可能体现为离 onPause 很近。
        long sincePause = lastPauseMs < 0 ? Long.MAX_VALUE
                : android.os.SystemClock.uptimeMillis() - lastPauseMs;
        boolean wasVisible = (resumed && hasWindowFocus()) || sincePause < 500;
        Log.i(TAG, "onNewIntent wasVisible=" + wasVisible + " resumed=" + resumed
                + " focus=" + hasWindowFocus() + " sincePause=" + sincePause);
        if (wasVisible && !isFinishing()) {
            finish();
        } else if (view != null) {
            view.refreshSoon();
        }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int kc = event.getKeyCode();
        int act = event.getAction();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_POWER) {
            return super.dispatchKeyEvent(event);
        }
        String cmd = null;
        if (kc == KeyEvent.KEYCODE_DPAD_UP) cmd = "up";
        else if (kc == KeyEvent.KEYCODE_DPAD_DOWN) cmd = "down";
        else if (kc == KeyEvent.KEYCODE_DPAD_LEFT) cmd = "left";
        else if (kc == KeyEvent.KEYCODE_DPAD_RIGHT) cmd = "right";
        else if (kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                || kc == KeyEvent.KEYCODE_NUMPAD_ENTER || kc == KeyEvent.KEYCODE_BUTTON_A) cmd = "ok";
        else if (kc == KeyEvent.KEYCODE_BACK) cmd = "back";
        else if (kc == KeyEvent.KEYCODE_MENU || kc == KeyEvent.KEYCODE_BUTTON_START) cmd = "menu";
        else if (kc == KeyEvent.KEYCODE_BUTTON_B) cmd = "back";
        if (cmd != null) {
            if (act == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                if (view != null) view.handle(cmd);
            }
            return true;
        }
        return super.dispatchKeyEvent(event);
    }

    @Override public void onBackPressed() {
        if (view != null) view.handle("back");
    }

    // ==================== TaskbarView.Host ====================

    @Override public void closeTaskbar() {
        finish();
    }

    @Override public int extDisplayId() {
        return ModeController.get(this).extDisplayId();
    }

    /** 打开并置前：先关任务栏，再把目标任务提到其所在屏前台（不可用时用 am start 兜底）。 */
    @Override public void openTask(final TaskbarData.TaskItem t) {
        finish();
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                try { Thread.sleep(120); } catch (InterruptedException ignored) { }
                boolean ok = false;
                try {
                    ActivityManager am = (ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
                    if (am != null) {
                        am.moveTaskToFront(t.taskId, 0);
                        ok = true;
                    }
                } catch (Throwable e) {
                    Log.w(TAG, "moveTaskToFront err id=" + t.taskId, e);
                }
                Log.i(TAG, "openTask id=" + t.taskId + " pkg=" + t.pkg + " byMove=" + ok);
                if (!ok) {
                    RootExec.Result r = RootExec.run("am start --display " + t.displayId
                            + " --windowingMode 1 -f 0x10020000 -n " + t.comp(), 9000);
                    Log.i(TAG, "openTask fallback ok=" + r.ok + " out=" + r.out);
                }
            }
        }, "tb-open").start();
    }

    /** 投放到另一屏：目标屏重新拉起该应用 → 确认新任务建立后移除源屏旧任务（避免双开）。 */
    @Override public void moveTaskToDisplay(final TaskbarData.TaskItem t, final int target) {
        finish();
        final Context app = getApplicationContext();
        final String startPkg = t.basePkg != null ? t.basePkg : t.pkg;
        final String startCls = (t.baseCls != null && t.baseCls.length() > 0) ? t.baseCls : t.cls;
        new Thread(new Runnable() {
            @Override public void run() {
                boolean started;
                if (target == 0) {
                    RootExec.Result r = RootExec.run("am start --display 0 --windowingMode 1 -f 0x10020000 -n "
                            + startPkg + "/" + startCls, 9000);
                    started = r.ok && r.out != null && !r.out.contains("Error");
                    Log.i(TAG, "move->0 pkg=" + startPkg + " started=" + started + " out=" + r.out);
                } else {
                    started = ExtAppLauncher.launchBlocking(app, startPkg, startCls, target);
                    Log.i(TAG, "move->ext pkg=" + startPkg + " started=" + started + " ext=" + target);
                }
                if (!started) return;
                try { Thread.sleep(700); } catch (InterruptedException ignored) { }
                List<TaskbarData.TaskItem> now = TaskbarData.listTasksQuick(app);
                boolean oldStillHere = false, newOnTarget = false;
                for (TaskbarData.TaskItem it : now) {
                    if (it.taskId == t.taskId) oldStillHere = true;
                    if (it.pkg.equals(t.pkg) && it.displayId == target && it.taskId != t.taskId) newOnTarget = true;
                }
                Log.i(TAG, "move verify pkg=" + t.pkg + " target=" + target
                        + " oldStill=" + oldStillHere + " newOnTarget=" + newOnTarget);
                if (oldStillHere && newOnTarget) {
                    TaskbarOps.removeTasks(app, Collections.singletonList(t.taskId));
                }
            }
        }, "tb-move").start();
    }

    /** 关闭单个任务：root removeTask；失败兜底 force-stop。 */
    @Override public void closeTask(final TaskbarData.TaskItem t) {
        final Context app = getApplicationContext();
        new Thread(new Runnable() {
            @Override public void run() {
                int removed = TaskbarOps.removeTasks(app, Collections.singletonList(t.taskId));
                if (removed == 0) {
                    RootExec.Result r = RootExec.run("am force-stop " + t.pkg, 6000);
                    Log.i(TAG, "closeTask force-stop " + t.pkg + " ok=" + r.ok);
                    removed = 1;
                }
                final int done = removed;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed() || view == null) return;
                        view.toast("已关闭 " + t.label);
                        view.refreshSoon();
                    }
                });
            }
        }, "tb-close").start();
    }

    /** 清理全部：除本桌面外一次移除所有任务（调用方已二次确认）。 */
    @Override public void closeAllTasks(final List<TaskbarData.TaskItem> tasks) {
        final Context app = getApplicationContext();
        final List<Integer> ids = new ArrayList<>();
        final List<String> pkgs = new ArrayList<>();
        for (TaskbarData.TaskItem t : tasks) {
            ids.add(t.taskId);
            if (t.pkg != null && !pkgs.contains(t.pkg)) pkgs.add(t.pkg);
        }
        new Thread(new Runnable() {
            @Override public void run() {
                int removed = TaskbarOps.removeTasks(app, ids);
                Log.i(TAG, "closeAll ids=" + ids + " removed=" + removed);
                if (removed == 0) {
                    for (String p : pkgs) RootExec.run("am force-stop " + p, 6000);
                    removed = ids.size();
                }
                final int done = removed;
                h.post(new Runnable() {
                    @Override public void run() {
                        if (isFinishing() || isDestroyed() || view == null) return;
                        view.toast("已关闭 " + done + " 个任务");
                        view.refreshSoon();
                    }
                });
            }
        }, "tb-closeall").start();
    }
}