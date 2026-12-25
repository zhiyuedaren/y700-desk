package com.y700.desk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.os.Handler;
import android.os.Looper;

/** 接收 HomeKeyDaemon 的房子键广播：确保目标屏桌面回到主屏顶层（关抽屉/弹窗、复位滚动与焦点）。 */
public class HomeKeyReceiver extends BroadcastReceiver {
    @Override public void onReceive(final Context context, Intent intent) {
        if (intent == null) return;
        String action = intent.getAction();
        if ("com.y700.desk.action.HOME_RESET".equals(action)) {
            final int displayId = intent.getIntExtra("displayId", 0);
            runOnMain(new Runnable() {
                @Override public void run() {
                    if (displayId == 0) MonitorActivity.dismissIfOpen(); // 仅当回的是平板主屏才关闭全屏监视器；全屏监视下房子键传的是外屏 displayId，全屏保持开启
                    resetOrLaunch(context, displayId, 0);
                }
            });
        } else if ("com.y700.desk.action.HANDOFF_CONTROL".equals(action)) {
            runOnMain(new Runnable() {
                @Override public void run() {
                    ModeController.get(context).toggleControlExt(null); // 统一复用 App 控制权切换业务逻辑
                    // 操控权已切到另一块屏：旧屏上若还开着任务栏，立即关闭（任务栏只在当前操控屏出现）
                    TaskbarActivity.dismissIfOpen();
                }
            });
        } else if ("com.y700.desk.action.MON_FULL_EXIT_SMALL".equals(action)) {
            // 全屏监视下实体长按 ≡：交还控制权给主屏（control_ext=false）、退出全屏并保留全局悬浮小窗
            runOnMain(new Runnable() {
                @Override public void run() {
                    MonitorActivity.exitFullToSmallAndHandControl(context);
                    TaskbarActivity.dismissIfOpen();
                }
            });
        } else if ("com.y700.desk.action.POINTER_STATE".equals(action)) {
            final int disp = intent.getIntExtra("disp", -1);
            final boolean active = intent.getBooleanExtra("active", false);
            final boolean awake = intent.getBooleanExtra("awake", false);
            final int sub = intent.getIntExtra("sub", 0);
            final String msg = intent.getStringExtra("msg");
            PointerUiState.dispId = disp;
            PointerUiState.modeActive = active;
            PointerUiState.awake = awake;
            PointerUiState.sub = sub;
            runOnMain(new Runnable() {
                @Override public void run() {
                    try {
                        InputTracker tr = InputTracker.get(context.getApplicationContext());
                        if (active && awake) {
                            tr.touchMode = false;
                            if (tr.activeType == InputTracker.GAMEPAD) tr.activeType = InputTracker.REMOTE;
                            if (!tr.hasRemote) tr.hasRemote = true;
                        } else if (!awake) {
                            tr.noteTouch();
                        }
                        for (MainActivity act : DeskBus.allActivities()) {
                            DeskView v = act.view;
                            if (v != null) v.onPointerStateChanged(disp, active, awake, sub, msg);
                        }
                    } catch (Throwable ignored) { }
                }
            });
        }
    }

    private void resetOrLaunch(Context context, int displayId, final int attempt) {
        MainActivity target = DeskBus.activityOn(displayId);
        if (target != null) {
            target.bringHomeOnThisDisplay();
        } else if (attempt < 3) {
            // 刚由守护 am start 拉起，实例尚未注册进 DeskBus：稍后重试，若已在前台无需再强拉
            new Handler(Looper.getMainLooper()).postDelayed(new Runnable() {
                @Override public void run() { resetOrLaunch(context, displayId, attempt + 1); }
            }, 350L);
        } else {
            ModeController.get(context).launchHomeOnDisplay(displayId);
        }
    }

    private static void runOnMain(Runnable r) {
        new Handler(Looper.getMainLooper()).post(r);
    }
}
