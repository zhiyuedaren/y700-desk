package com.y700.desk;

import android.app.Activity;
import android.app.ActivityOptions;
import android.app.role.RoleManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.media.AudioManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.Surface;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 三态状态机（0 日用 / 1 镜像 / 2 扩展）、热插拔监听、默认桌面与显示参数直控。 */
final class ModeController {
    static final int ST_DAILY = 0, ST_MIRROR = 1, ST_EXTEND = 2;
    private static ModeController sInst;

    interface Listener { void onModeChanged(); }

    final Context app;
    final Handler main = new Handler(Looper.getMainLooper());
    final ExecutorService io = Executors.newSingleThreadExecutor();
    private final List<Listener> listeners = new ArrayList<>();
    private final DisplayManager dm;
    private int cachedExtId = -1;
    private Runnable pendingHotplug;

    interface ToastSink { void toast(String s); }

    private ModeController(Context c) {
        app = c.getApplicationContext();
        dm = (DisplayManager) app.getSystemService(Context.DISPLAY_SERVICE);
        try { dm.registerDisplayListener(new DisplayManager.DisplayListener() {
            @Override public void onDisplayAdded(int displayId) { scheduleHotplug(); }
            @Override public void onDisplayRemoved(int displayId) { scheduleHotplug(); }
            @Override public void onDisplayChanged(int displayId) { scheduleHotplug(); }
        }, main); } catch (Throwable ignored) { }
        cachedExtId = findExtDisplayId();
    }

    static synchronized ModeController get(Context c) {
        if (sInst == null) sInst = new ModeController(c);
        return sInst;
    }

    void addListener(Listener l) { synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); } }
    void removeListener(Listener l) { synchronized (listeners) { listeners.remove(l); } }

    void notifyAllMain() {
        main.post(new Runnable() {
            @Override public void run() {
                List<Listener> copy;
                synchronized (listeners) { copy = new ArrayList<>(listeners); }
                for (Listener l : copy) { try { l.onModeChanged(); } catch (Throwable ignored) {} }
            }
        });
    }

    private void scheduleHotplug() {
        if (pendingHotplug != null) main.removeCallbacks(pendingHotplug);
        pendingHotplug = new Runnable() {
            @Override public void run() {
                int old = cachedExtId;
                int now = findExtDisplayId();
                cachedExtId = now;
                boolean lost = (old > 0 && now < 0);
                if (lost || (now < 0 && Store.outputState(app) != ST_DAILY)) {
                    if (Store.outputState(app) != ST_DAILY) {
                        Store.sp(app).edit().putInt("output_state", ST_DAILY).apply();
                        if (Store.outputState(app) != ST_MIRROR && app.getSharedPreferences("y700desk", 0).getBoolean("mirror_touched", false)) {
                            restoreMirrorInBackground();
                        }
                    }
                    Store.sp(app).edit().putBoolean("control_ext", false).apply();
                }
                if (now > 0 && old < 0 && Store.autoExtOnPlug(app) && Store.outputState(app) == ST_DAILY) {
                    setOutputState(ST_EXTEND, null, null);
                }
                notifyAllMain();
            }
        };
        main.postDelayed(pendingHotplug, 650);
    }

    int findExtDisplayId() {
        try {
            Display[] ds = dm.getDisplays();
            for (Display d : ds) {
                if (d == null || d.getDisplayId() == Display.DEFAULT_DISPLAY) continue;
                if (d.getState() == Display.STATE_OFF) continue;
                String uid = uniqueIdOf(d);
                if (uid != null && uid.startsWith("virtual")) continue;
                if (d.getName() != null && d.getName().toLowerCase(Locale.US).contains("virtual")) continue;
                return d.getDisplayId();
            }
        } catch (Throwable ignored) { }
        return -1;
    }

    int state() {
        int s = Store.outputState(app);
        if (s != ST_DAILY && findExtDisplayId() < 0) return ST_DAILY;
        return s;
    }

    int extDisplayId() {
        int id = findExtDisplayId();
        cachedExtId = id;
        return id;
    }

    Display extDisplay() {
        int id = extDisplayId();
        if (id < 0) return null;
        try { return dm.getDisplay(id); } catch (Throwable ignored) { return null; }
    }

    String extSummary() {
        Display d = extDisplay();
        if (d == null) return "未连接外接显示器";
        try {
            Display.Mode m = d.getMode();
            return m.getPhysicalWidth() + "×" + m.getPhysicalHeight() + "  " + Math.round(m.getRefreshRate()) + "Hz";
        } catch (Throwable t) { return "已连接"; }
    }

    boolean isDefaultHome() {
        try {
            RoleManager rm = (RoleManager) app.getSystemService(Context.ROLE_SERVICE);
            return rm != null && rm.isRoleHeld(RoleManager.ROLE_HOME);
        } catch (Throwable t) { return false; }
    }

    void requestDefaultHome(Activity act) {
        try {
            RoleManager rm = (RoleManager) app.getSystemService(Context.ROLE_SERVICE);
            Intent it = rm.createRequestRoleIntent(RoleManager.ROLE_HOME);
            act.startActivityForResult(it, 1001);
        } catch (Throwable t) {
            // 退化：root 静默设置
            io.execute(new Runnable() {
                @Override public void run() {
                    RootExec.Result r = RootExec.run("cmd role clear-role-holders --user 0 android.app.role.HOME; cmd role add-role-holder --user 0 android.app.role.HOME " + app.getPackageName(), 5000);
                    if (r.ok) {
                        try {
                            Intent home = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            app.startActivity(home);
                        } catch (Throwable ignored) { }
                    }
                    notifyAllMain();
                }
            });
        }
    }

    void restoreLenovoHome(final ToastSink sink) {
        restoreLenovoHome(DeskBus.mainActivity(), sink);
    }

    void restoreLenovoHome(final Activity hostAct, final ToastSink sink) {
        Store.sp(app).edit().putInt("output_state", ST_DAILY).putBoolean("control_ext", false).apply();
        // 先试 root 静默恢复；若 App 未获 root（ZygiskSU 隐藏 su）则自动退到系统官方桌面选择弹窗，保证 100% 可恢复
        RootExec.Result probe = RootExec.run("echo ok", 1500);
        if (!probe.ok) {
            boolean pkgDisabled = false;
            try {
                pkgDisabled = !app.getPackageManager().getApplicationInfo("com.zui.launcher", 0).enabled;
            } catch (Throwable ignore) {}
            if (pkgDisabled) {
                if (sink != null) sink.toast("联想桌面已被整包禁用且本 App 无 root 解禁：请在电脑执行恢复脚本，或先给本 App 授予 root");
                return;
            }
            main.post(new Runnable() {
                @Override public void run() {
                    try {
                        RoleManager rm = (RoleManager) app.getSystemService(Context.ROLE_SERVICE);
                        if (rm != null && hostAct != null) {
                            hostAct.startActivityForResult(rm.createRequestRoleIntent(RoleManager.ROLE_HOME), 1001);
                            if (sink != null) sink.toast("请在弹窗中选择「ZUI / 联想桌面」即可恢复");
                        } else {
                            Intent it = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            app.startActivity(it);
                        }
                    } catch (Throwable t) {
                        try {
                            Intent it = new Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                            app.startActivity(it);
                            if (sink != null) sink.toast("已打开默认应用设置，请将「桌面」改回联想桌面");
                        } catch (Throwable t2) {
                            if (sink != null) sink.toast("恢复失败：请去系统设置-默认应用手动改回");
                        }
                    }
                }
            });
            return;
        }
        io.execute(new Runnable() {
            @Override public void run() {
                SharedPreferences sp = Store.sp(app);
                String origPc = sp.getString("orig_dp_pc", "1");
                String origLast = sp.getString("orig_dp_last", "1");
                StringBuilder cmd = new StringBuilder();
                // 必须先整包 pm enable com.zui.launcher：用户为彻底去掉 Taskbar_dp 曾整包 disable-user 联想桌面；
                // 注意 pm enable 后系统会把 HOME role 自动还给联想桌面，随后再显式指定 role holder 顺序才稳
                cmd.append("pm enable com.zui.launcher; ");
                cmd.append("pm enable com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher; ");
                cmd.append("pm enable com.zui.desktoplauncher/.secondarydisplay.SecondaryDisplayLauncher; ");
                cmd.append("pm enable com.zui.desktoplauncher/.workmode.WorkLauncher; ");
                cmd.append("cmd role clear-role-holders --user 0 android.app.role.HOME; ");
                cmd.append("cmd role add-role-holder --user 0 android.app.role.HOME com.zui.launcher; ");
                if (sp.getBoolean("mirror_touched", false)) {
                    cmd.append("settings put system zui_dp_display_pc_mode ").append(origPc).append("; ");
                    cmd.append("settings put system projection_mode_last_value ").append(origLast).append("; ");
                }
                cmd.append("am start --display 0 -n com.zui.launcher/.drawer.NormalLauncher -a android.intent.action.MAIN -c android.intent.category.HOME");
                RootExec.Result r = RootExec.run(cmd.toString(), 12000);
                sp.edit().putBoolean("mirror_touched", false).putInt("output_state", ST_DAILY).putBoolean("control_ext", false).apply();
                notifyAllMain();
                if (sink != null) main.post(new Runnable() { @Override public void run() { sink.toast(r.ok ? "已恢复联想默认桌面" : "恢复命令执行异常：" + r.out); } });
            }
        });
    }

    void setOutputState(final int target, Activity fromActivity, final ToastSink sink) {
        if (target != ST_DAILY && extDisplayId() < 0) {
            if (sink != null) sink.toast("当前未连接外接显示器，保持在日用模式");
            notifyAllMain();
            return;
        }
        final Activity ctxAct = fromActivity != null ? fromActivity : DeskBus.mainActivity();
        final int prevState = Store.outputState(app);
        Store.sp(app).edit().putInt("output_state", target).apply();
        if (target != ST_EXTEND) {
            Store.sp(app).edit().putBoolean("control_ext", false).apply();
        } else {
            Store.sp(app).edit().putBoolean("control_ext", true).apply();
        }
        notifyAllMain();

        io.execute(new Runnable() {
            @Override public void run() {
                SharedPreferences sp = Store.sp(app);
                if (target == ST_DAILY || target == ST_EXTEND) {
                    // 若之前由我们开启过系统镜像，先恢复系统原镜像键，避免和我们的桌面冲突
                    if (sp.getBoolean("mirror_touched", false)) {
                        restoreMirrorSync();
                    }
                }
                if (target == ST_DAILY) {
                    main.post(new Runnable() { @Override public void run() { DeskBus.finishSecondary(); } });
                } else if (target == ST_MIRROR) {
                    main.post(new Runnable() { @Override public void run() { DeskBus.finishSecondary(); } });
                    backupMirrorIfNeeded(sp);
                    // zui_dp_display_pc_mode: 1=扩展, 0=镜像（切前备份，切回日用/扩展时恢复）
                    RootExec.run("settings put system zui_dp_display_pc_mode 0; settings put system projection_mode_last_value 0", 5000);
                    main.post(new Runnable() { @Override public void run() { if (sink != null) sink.toast("已切换到系统镜像模式"); } });
                } else if (target == ST_EXTEND) {
                    launchSecondaryDesk(ctxAct);
                }
                notifyAllMain();
            }
        });
    }

    private void backupMirrorIfNeeded(SharedPreferences sp) {
        if (sp.getBoolean("mirror_touched", false)) return;
        RootExec.Result pc = RootExec.run("settings get system zui_dp_display_pc_mode", 3000);
        RootExec.Result last = RootExec.run("settings get system projection_mode_last_value", 3000);
        sp.edit()
            .putString("orig_dp_pc", pc.ok && !pc.out.isEmpty() && !pc.out.contains("null") ? pc.out.trim() : "1")
            .putString("orig_dp_last", last.ok && !last.out.isEmpty() && !last.out.contains("null") ? last.out.trim() : "1")
            .putBoolean("mirror_touched", true)
            .apply();
    }

    private void restoreMirrorInBackground() {
        io.execute(new Runnable() { @Override public void run() { restoreMirrorSync(); } });
    }

    private void restoreMirrorSync() {
        SharedPreferences sp = Store.sp(app);
        if (!sp.getBoolean("mirror_touched", false)) return;
        String pc = sp.getString("orig_dp_pc", "1");
        String last = sp.getString("orig_dp_last", "1");
        RootExec.run("settings put system zui_dp_display_pc_mode " + pc + "; settings put system projection_mode_last_value " + last, 5000);
        sp.edit().putBoolean("mirror_touched", false).apply();
    }

    void launchSecondaryDesk(final Activity fromActivity) {
        final int extId = extDisplayId();
        if (extId < 0) return;
        // 严禁 Java setLaunchBounds：非空 launchBounds 会被 ActivityOptions 推导成 WINDOWING_MODE_FREEFORM，
        // 再叠 MULTIPLE_TASK 新建 freeform 小窗，产生 52px captionBar 把扩展桌面整体下移且吃不满全屏。
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.Result probe = RootExec.run("echo ok", 1500);
                if (probe.ok) {
                    RootExec.run("/system/bin/am start --display " + extId + " --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity", 8000);
                } else {
                    main.post(new Runnable() {
                        @Override public void run() { javaLaunchSecondaryNoBounds(extId, fromActivity); }
                    });
                }
            }
        });
        main.postDelayed(new Runnable() {
            @Override public void run() { ensureExtDesktopFullscreenAsync(); }
        }, 1300);
    }

    /** 目标屏实例不在线时由强绑定房子键调用：显式组件 + windowingMode 1 在该屏拉起全屏桌面（绝不弹 Resolver）。 */
    void launchHomeOnDisplay(final int displayId) {
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.Result probe = RootExec.run("echo ok", 1500);
                if (probe.ok) {
                    RootExec.run("/system/bin/am start --display " + displayId + " --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity -a android.intent.action.MAIN", 8000);
                } else {
                    main.post(new Runnable() {
                        @Override public void run() {
                            try {
                                MainActivity base = DeskBus.mainActivity();
                                if (base == null) return;
                                Intent it = new Intent(base, MainActivity.class);
                                it.setAction(Intent.ACTION_MAIN);
                                it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                ActivityOptions opt = ActivityOptions.makeBasic().setLaunchDisplayId(displayId);
                                base.startActivity(it, opt.toBundle());
                            } catch (Throwable ignored) { }
                        }
                    });
                }
            }
        });
    }

    private void javaLaunchSecondaryNoBounds(int extId, Activity fromActivity) {
        try {
            Activity base = fromActivity != null ? fromActivity : DeskBus.mainActivity();
            if (base == null || base.isFinishing()) return;
            Intent it = new Intent(base, MainActivity.class);
            it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityOptions opt = ActivityOptions.makeBasic().setLaunchDisplayId(extId);
            base.startActivity(it, opt.toBundle());
        } catch (Throwable ignored) { }
    }

    private volatile long lastExtFsFixMs = 0;

    private boolean isWindowFillsScreen(Activity act) {
        try {
            Rect cur = act.getWindowManager().getCurrentWindowMetrics().getBounds();
            Rect max = act.getWindowManager().getMaximumWindowMetrics().getBounds();
            return cur.width() > 0 && cur.equals(max);
        } catch (Throwable t) {
            return true;
        }
    }

    /** 仅在外屏桌面回到前台时调用：公开 WindowMetrics API 对比当前与最大窗口区域；非全屏时延迟 900ms 二次确认才修复，不误伤过渡态。 */
    void ensureExtDesktopFullscreenAsync() {
        final int extId = extDisplayId();
        if (extId <= 0) return;
        final MainActivity sub = DeskBus.activityOn(extId);
        if (sub == null || sub.isFinishing() || !sub.isTaskVisibleForFsCheck()) return;
        if (isWindowFillsScreen(sub)) return;
        main.postDelayed(new Runnable() {
            @Override public void run() {
                MainActivity s2 = DeskBus.activityOn(extId);
                if (s2 == null || s2.isFinishing() || !s2.isTaskVisibleForFsCheck()) return;
                if (isWindowFillsScreen(s2)) return;
                long now = android.os.SystemClock.uptimeMillis();
                if (now - lastExtFsFixMs < 8000) return;
                lastExtFsFixMs = now;
                performExtFullscreenFix(extId);
            }
        }, 900);
    }

    private void performExtFullscreenFix(final int extId) {
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.Result probe = RootExec.run("echo ok", 1500);
                if (!probe.ok) {
                    main.post(new Runnable() { @Override public void run() {
                        javaLaunchSecondaryNoBounds(extId, DeskBus.mainActivity());
                        main.postDelayed(new Runnable() { @Override public void run() {
                            MainActivity s3 = DeskBus.activityOn(extId);
                            if (s3 != null && s3.isTaskVisibleForFsCheck() && !isWindowFillsScreen(s3)) {
                                android.widget.Toast.makeText(app, "外屏桌面未铺满全屏，给本 App 授 root 可自动纠正窗口模式", android.widget.Toast.LENGTH_LONG).show();
                            }
                        } }, 2000);
                    } });
                    return;
                }
                android.util.Log.w("Y700Desk", "ext desk not fullscreen, rebuilding with --windowingMode 1 on display " + extId);
                String cmd = "am force-stop com.y700.desk; sleep 0.6; "
                        + "am start --display 0 --windowingMode 1 -n com.y700.desk/.MainActivity -a android.intent.action.MAIN -c android.intent.category.HOME >/dev/null; "
                        + "sleep 0.5; "
                        + "am start --display " + extId + " --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity >/dev/null";
                RootExec.run(cmd, 12000);
            }
        });
    }

    private void resizeOwnTasksOnExt(int extId) {
        RootExec.Result dump = RootExec.run("dumpsys activity activities", 6000);
        if (!dump.ok || dump.out.isEmpty()) return;
        int extW = 2560, extH = 1440;
        Display d = extDisplay();
        if (d != null) {
            android.graphics.Point sz = new android.graphics.Point();
            d.getRealSize(sz);
            if (sz.x > 0 && sz.y > 0) { extW = sz.x; extH = sz.y; }
        }
        String[] lines = dump.out.split("\n");
        boolean inExt = false;
        for (String line : lines) {
            if (line.contains("Display #")) inExt = line.contains("Display #" + extId + " ");
            if (!inExt) continue;
            if (line.contains("com.y700.desk/.MainActivity") && line.contains("Task{")) {
                int hashIdx = line.indexOf(" #");
                if (hashIdx > 0) {
                    int end = hashIdx + 2;
                    while (end < line.length() && Character.isDigit(line.charAt(end))) end++;
                    String tid = line.substring(hashIdx + 2, end);
                    RootExec.run("am task resize " + tid + " 0 0 " + extW + " " + extH, 4000);
                }
            }
        }
    }

    void openRecents(final Activity hostAct, final ToastSink sink) {
        main.post(new Runnable() {
            @Override public void run() {
                // 优先无障碍全局动作（连按无任何闪烁）
                if (DeskA11yService.doGlobal(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_RECENTS)) {
                    return;
                }
                // 若 App 未开无障碍（普通桌面菜单流程里），直接引导开启无障碍；后台再异步尝试 root
                io.execute(new Runnable() {
                    @Override public void run() {
                        RootExec.Result probe = RootExec.run("echo ok", 1500);
                        if (probe.ok) RootExec.run("/system/bin/input keyevent 187", 4000);
                    }
                });
                // 无 root 未开无障碍时引导用户一键开启（一次设置永久生效）
                if (sink != null) sink.toast("多任务需开启「Y700 Desk」无障碍权限（去开启）");
                try {
                    Intent it = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                    (hostAct != null ? hostAct : app).startActivity(it);
                } catch (Throwable ignored) { }
            }
        });
    }

    boolean isA11yEnabled() { return DeskA11yService.isConnected(); }

    void setTakeOverSecondaryHome(final boolean on, final ToastSink sink) {
        io.execute(new Runnable() {
            @Override public void run() {
                String action = on ? "pm disable " : "pm enable ";
                String cmd = action + "com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher; "
                        + action + "com.zui.desktoplauncher/.secondarydisplay.SecondaryDisplayLauncher; "
                        + action + "com.zui.desktoplauncher/.workmode.WorkLauncher";
                RootExec.Result r = RootExec.run(cmd, 10000);
                Store.sp(app).edit().putBoolean("sec_home_disabled", on && r.ok).apply();
                notifyAllMain();
                if (sink != null) main.post(new Runnable() {
                    @Override public void run() { sink.toast(r.ok ? (on ? "已接管外接屏默认桌面（可随时关闭恢复）" : "已恢复联想副屏桌面组件") : "操作未完成：" + r.out); }
                });
            }
        });
    }

    void toggleControlExt(final ToastSink sink) {
        final int extId = extDisplayId();
        boolean has = extId >= 0;
        boolean next = has ? !Store.controlExt(app) : false;
        Store.sp(app).edit().putBoolean("control_ext", next).apply();
        if (next && has) {
            MainActivity sub = DeskBus.activityOn(extId);
            if (sub == null || sub.isFinishing()) {
                // 外屏还没跑我们的桌面（例如停在联想副屏桌面）：写入扩展态并拉起外屏桌面
                Store.sp(app).edit().putInt("output_state", ST_EXTEND).apply();
                launchSecondaryDesk(DeskBus.mainActivity());
            } else {
                // 外屏桌面实例已存在（含 SECONDARY_HOME 直接拉起、output_state 仍为 0 的情况）：
                // 把外屏桌面任务提到外屏前台并重新申请隐藏导航栏，避免控制权切过去但屏幕被其他 App 盖住
                bringTaskToFront(sub);
                main.post(new Runnable() { @Override public void run() { sub.applyImmersive(); } });
            }
        }
        notifyAllMain();
        if (sink != null) sink.toast(!has ? "未连接外接屏，操控保持在平板桌面" : (next ? "手柄/遥控操控已切到外屏桌面" : "手柄/遥控操控已切回平板桌面"));
    }

    private void bringTaskToFront(Activity act) {
        try {
            android.app.ActivityManager am = (android.app.ActivityManager) app.getSystemService(Context.ACTIVITY_SERVICE);
            if (am != null) am.moveTaskToFront(act.getTaskId(), android.app.ActivityManager.MOVE_TASK_WITH_HOME);
        } catch (Throwable t) {
            android.util.Log.w("Y700Desk", "moveTaskToFront fail " + t);
        }
    }

    // ====== 有线投屏控制项：声音 / 方位 / 分辨率 ======

    int getOutputSound() {
        try { return Settings.System.getInt(app.getContentResolver(), "output_sound", 1); } catch (Throwable t) { return 1; }
    }

    void toggleAudioTarget(final ToastSink sink) {
        final int next = getOutputSound() == 1 ? 0 : 1;
        try {
            AudioManager am = (AudioManager) app.getSystemService(Context.AUDIO_SERVICE);
            if (am != null) {
                if (next == 1) {
                    am.setSpeakerphoneOn(false);
                    am.setParameters("CMD_SET_HDMI_AUDIO_DEVICE=AUX_DIGITAL");
                } else {
                    am.setParameters("CMD_SET_HDMI_AUDIO_DEVICE=SPK");
                    am.setSpeakerphoneOn(true);
                }
            }
        } catch (Throwable ignored) { }
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.run("settings put system output_sound " + next, 3000);
                notifyAllMain();
                if (sink != null) main.post(new Runnable() {
                    @Override public void run() { sink.toast(next == 1 ? "声音输出：显示器" : "声音输出：平板扬声器"); }
                });
            }
        });
    }

    int getExtPosition() {
        try { return Settings.System.getInt(app.getContentResolver(), "extend_screen_position", 0); } catch (Throwable t) { return 0; }
    }

    void cycleExtPosition(final ToastSink sink) {
        final int next = (getExtPosition() + 1) % 4;
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.run("settings put system extend_screen_position " + next, 3000);
                notifyAllMain();
                if (sink != null) main.post(new Runnable() {
                    @Override public void run() { sink.toast("显示器方位已切换（位置值 " + next + "）"); }
                });
            }
        });
    }

    static class ResOption {
        Display.Mode mode;
        String label;
        boolean current;
    }

    List<ResOption> resolutionOptions() {
        List<ResOption> out = new ArrayList<>();
        Display d = extDisplay();
        if (d == null) return out;
        try {
            int curModeId = d.getMode().getModeId();
            List<Display.Mode> modes = new ArrayList<>(Arrays.asList(d.getSupportedModes()));
            // 过滤掉过低的 50Hz 模式（对齐系统设置 7 档左右的清爽列表），保留其余物理模式
            List<Display.Mode> filtered = new ArrayList<>();
            for (Display.Mode m : modes) {
                float fps = m.getRefreshRate();
                int w = m.getPhysicalWidth();
                if (Math.abs(fps - 50f) < 1f && w < 2500) continue;
                filtered.add(m);
            }
            modes = filtered;
            modes.sort(new Comparator<Display.Mode>() {
                @Override public int compare(Display.Mode a, Display.Mode b) {
                    int wa = a.getPhysicalWidth() * a.getPhysicalHeight();
                    int wb = b.getPhysicalWidth() * b.getPhysicalHeight();
                    if (wa != wb) return wb - wa;
                    return Float.compare(b.getRefreshRate(), a.getRefreshRate());
                }
            });
            for (Display.Mode m : modes) {
                ResOption o = new ResOption();
                o.mode = m;
                o.current = m.getModeId() == curModeId;
                o.label = m.getPhysicalWidth() + "×" + m.getPhysicalHeight() + "  " + Math.round(m.getRefreshRate()) + "Hz";
                out.add(o);
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private String uidErr = "";

    private static String uniqueIdOf(Display d) {
        try {
            Class<?> infoCls = Class.forName("android.view.DisplayInfo");
            Object info = infoCls.newInstance();
            java.lang.reflect.Method m = Display.class.getMethod("getDisplayInfo", infoCls);
            m.invoke(d, info);
            Object v = infoCls.getField("uniqueId").get(info);
            return v != null ? v.toString() : "";
        } catch (Throwable t) {
            return "local:0";
        }
    }

    void setResolution(final int modeId, final ToastSink sink) {
        final Display d = extDisplay();
        if (d == null) { if (sink != null) sink.toast("未连接外接屏"); return; }
        long fidVal = -1;
        try {
            String uid = uniqueIdOf(d);
            fidVal = Long.parseLong(uid.replace("local:", "").trim());
        } catch (Throwable t) {
            if (sink != null) sink.toast("无法获取外屏物理 ID");
            return;
        }
        final long fid = fidVal;
        io.execute(new Runnable() {
            @Override public void run() {
                RootExec.Result r = RootExec.run("service call SurfaceFlinger 1035 i32 " + modeId + " i64 " + fid, 6000);
                notifyAllMain();
                if (sink != null) main.post(new Runnable() {
                    @Override public void run() { sink.toast(r.ok ? "已请求切换显示模式" : "切换失败：" + r.out); }
                });
            }
        });
    }
}
