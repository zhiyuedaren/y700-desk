package com.y700.desk;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.system.Os;
import android.system.OsConstants;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.IOException;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Y700 Desk 统一输入路由与操控指示守护（root app_process 直接加载 APK 运行）。
 * 职责：
 * 1) 独占(EVIOCGRAB)遥控器物理输入节点并统一路由：
 *    - 房子键 102/172：按下即在该屏（InputDispatcher FocusedDisplayId）回主页，本地消费不注入系统；
 *    - 菜单键 127：短按松手把标准 KEYCODE_MENU 投给当前操控屏前台窗口（B站/桌面各弹各的菜单）；
 *      长按(>=520ms)直接消费切控制权（发广播复用 App toggleControlExt），不弹第三方 App 菜单；
 *    - 方向/OK/返回等导航键：带真实遥控器 deviceId 定向注入当前操控屏（setDisplayId）；
 *    - 音量/电源：原键值默认路由注入系统，保留系统音量与电源行为，绝不劫持。
 * 2) 只读监听触摸屏 BTN_TOUCH 感知手指触屏：触屏立即隐藏双屏悬浮图标；再按遥控器任意键恢复。
 * 3) 用 SurfaceControl 图层在「当前操控权所在屏」右上角画顶层遥控图标（绕开 ZUI App 悬浮窗 AppOp 限制；
 *    不依赖 WindowSession，不吃触摸不抢焦点，进程退出由 SurfaceFlinger 自动回收）。
 */
public class HomeKeyDaemon {
    private static final File LOCK_DIR = new File("/data/local/tmp/.y700_desk_home_mon.lock");
    private static final File PID_FILE = new File("/data/local/tmp/.y700_desk_home_mon.pid");
    private static final File STAMP_FILE = new File("/data/local/tmp/.y700_desk_home_mon.stamp");
    private static final File PREFS_XML = new File("/data/user/0/com.y700.desk/shared_prefs/y700desk.xml");

    private static final int EV_SYN = 0, EV_KEY = 1;
    private static final int KEY_HOME_LINUX = 102, KEY_COMPOSE_LINUX = 127, KEY_HOMEPAGE_LINUX = 172;
    private static final int BTN_TOUCH = 330;
    private static final int EVIOCGRAB = 0x40044590;
    private static final long MENU_LONG_MS = 520L;
    // 房子键：短按松手回主页，长按 ≥520ms 在「当前操控权所在屏」呼出任务栏（2026-12-25 新增）
    private static final long HOME_LONG_MS = 520L;
    private static volatile boolean homePressed = false, homeLongFired = false;
    private static volatile long homeDownMs = 0L;
    private static ScheduledFuture<?> homeFuture = null;
    private static final int BADGE_PX = 112;

    private static final Pattern TOP_DISP_RE = Pattern.compile("FocusedDisplayId:\\s*(\\d+)");
    private static final Pattern CTRL_EXT_RE = Pattern.compile("<boolean name=\"control_ext\" value=\"(true|false)\"");

    private static final Set<String> activeNodes = new HashSet<>();
    private static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "hk-timer"); t.setDaemon(true); return t;
    });

    // 输入状态
    static volatile boolean remoteActive = false; // 初始视为触屏态（不显示悬浮图标，按遥控器后激活）
    private static volatile boolean menuPressed = false;
    private static volatile boolean menuLongFired = false;
    private static volatile long menuDownMs = 0L;
    private static ScheduledFuture<?> menuFuture = null;
    private static volatile long lastHomeMs = 0L, lastHandoffMs = 0L;

    // Android 注入反射句柄
    private static Object inputManager;
    private static Method injectMethod, setDisplayMethod;

    // 悬浮图层状态（所有 badges 及错误熔断计数只在 LAYER_LOCK 下访问）
    private static final Object LAYER_LOCK = new Object();
    private static final Map<Integer, BadgeLayer> badges = new HashMap<>();
    private static volatile android.os.IBinder sfBinder = null;
    private static boolean sfBinderEverBound = false, sfDeathLinked = false;
    private static long lastSfAcquireAttemptMs = 0L;
    private static volatile long layersBlockedUntilMs = 0L;
    private static int layerErrCount = 0;
    private static long layerErrWindowStartMs = 0L;
    private static volatile long lastInjectErrLogMs = 0L;

    private static final android.os.IBinder.DeathRecipient SF_DEATH_REC = new android.os.IBinder.DeathRecipient() {
        @Override public void binderDied() {
            synchronized (LAYER_LOCK) {
                sfDeathLinked = false;
                sfBinder = null;
                layersBlockedUntilMs = SystemClock.uptimeMillis() + 2600L;
                invalidateGraphicsLayersLocked("sf_binder_died");
            }
            System.out.println("SurfaceFlinger binder died -> drop all cached layer handles locally (no old tx), cooldown 2.6s");
        }
    };

    private static Object dgmInstance;
    private static volatile android.content.Context sysCtx;
    private static volatile boolean sysCtxErrLogged, sysCtxLoggedOk;
    private static Method getDisplayInfoMethod;
    static class BadgeLayer {
        Object surfaceControl;
        Surface surface;
        int displayId;
        boolean shown;
        boolean mouseMode;
        float lastX = -1f, lastY = -1f;
        int lastLayerStack = Integer.MIN_VALUE;
    }

    public static void main(String[] args) {
        if (!LOCK_DIR.mkdir()) {
            System.out.println("HomeKeyDaemon already running (lock exists), exit.");
            return;
        }
        try {
            FileWriter fw = new FileWriter(PID_FILE);
            fw.write(String.valueOf(android.os.Process.myPid()));
            fw.close();
            FileWriter sw = new FileWriter(STAMP_FILE);
            sw.write(args != null && args.length > 0 ? args[0] : "");
            sw.close();
        } catch (Throwable ignored) { }

        try { android.os.Looper.prepareMainLooper(); } catch (Throwable ignored) { }
        initReflection();
        ensureSysCtx();
        try { PointerEngine.get(); } catch (Throwable t) { System.out.println("init PointerEngine err " + t); }
        System.out.println("HomeKeyDaemon started pid=" + android.os.Process.myPid());

        // 周期状态同步：刷新悬浮图标位置与显隐 + 同步真实遥控器 Android deviceId
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                try { tickBadges(); } catch (Throwable t) { System.out.println("badge tick err " + t); }
            }
        }, 300, 250, TimeUnit.MILLISECONDS);

        // 节点扫描器（遥控器节点 grab 独占路由；触摸屏节点只读感知）
        Thread scanner = new Thread(new Runnable() {
            @Override public void run() {
                while (LOCK_DIR.exists()) {
                    try { scanOnce(); } catch (Throwable ignored) { }
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                }
            }
        }, "hk-scan");
        scanner.setDaemon(true);
        scanner.start();

        // 主线程驻留；删除 lock 目录视为请求退出（释放所有 fd 自动解除 grab）
        while (LOCK_DIR.exists()) {
            try { Thread.sleep(1500); } catch (Throwable ignored) { }
        }
        System.out.println("HomeKeyDaemon lock removed, exiting");
        System.exit(0);
    }

    private static void initReflection() {
        try {
            Class<?> imgCls = Class.forName("android.hardware.input.InputManagerGlobal");
            inputManager = imgCls.getMethod("getInstance").invoke(null);
            injectMethod = imgCls.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
        } catch (Throwable t) { System.out.println("init IM err " + rootCause(t)); }
        try {
            setDisplayMethod = KeyEvent.class.getMethod("setDisplayId", int.class);
        } catch (Throwable t) { System.out.println("init method err " + t); }
        try {
            Class<?> dgmCls = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Object dgm = dgmCls.getMethod("getInstance").invoke(null);
            dgmInstance = dgm;
            getDisplayInfoMethod = dgmCls.getMethod("getDisplayInfo", int.class);
        } catch (Throwable t) { System.out.println("init DGM err " + rootCause(t)); }
    }

    private static Throwable rootCause(Throwable t) {
        Throwable c = t;
        while (c.getCause() != null) c = c.getCause();
        return c;
    }

    // ==================== 输入设备扫描与监听 ====================

    private static void scanOnce() {
        File dir = new File("/dev/input");
        File[] fs = dir.listFiles();
        if (fs == null) return;
        for (File f : fs) {
            String name = f.getName();
            if (!name.startsWith("event")) continue;
            String label = readNodeLabel(name);
            boolean remote = isRemoteDevice(label);
            boolean touch = isTouchScreenDevice(label);
            if (!remote && !touch) continue;
            final String path = f.getAbsolutePath();
            synchronized (activeNodes) {
                if (!activeNodes.add(path)) continue;
            }
            final boolean isRemote = remote;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { monitorNode(path, isRemote); }
            }, "hk-node-" + name + (isRemote ? "-rc" : "-ts"));
            t.setDaemon(true);
            t.start();
            System.out.println("HomeKeyDaemon attached " + path + " label=" + label + (isRemote ? " (GRAB remote)" : " (readonly touch)"));
        }
    }

    private static boolean isRemoteDevice(String label) {
        if (label == null) return false;
        String l = label.toLowerCase(Locale.ROOT);
        return label.contains("遥控") || l.contains("remote");
    }

    private static boolean isTouchScreenDevice(String label) {
        if (label == null) return false;
        String l = label.toLowerCase(Locale.ROOT);
        return l.contains("touchscreen") || label.contains("触摸屏");
    }

    private static String readNodeLabel(String eventName) {
        try (FileInputStream in = new FileInputStream("/sys/class/input/" + eventName + "/device/name")) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8").trim();
        } catch (Throwable t) { return ""; }
    }

    private static void monitorNode(String path, boolean isRemote) {
        FileDescriptorHolder holder = new FileDescriptorHolder();
        try {
            java.io.FileDescriptor fd = Os.open(path, OsConstants.O_RDONLY, 0);
            holder.fd = fd;
            if (isRemote) {
                try {
                    // EVIOCGRAB 内核不读第 3 参数，两参 ioctlInt 直接完成独占；close fd 自动释放
                    Method m = Class.forName("android.system.Os").getMethod("ioctlInt", java.io.FileDescriptor.class, int.class);
                    int r = (Integer) m.invoke(null, fd, EVIOCGRAB);
                    System.out.println("EVIOCGRAB " + path + " result=" + r);
                } catch (Throwable t) {
                    System.out.println("EVIOCGRAB err (fallback to non-grab? abort node for safety): " + t);
                    // grab 失败则不继续处理该遥控器，避免双份按键同时进系统
                    try { Os.close(fd); } catch (Throwable ignored) { }
                    holder.fd = null;
                    return;
                }
            }
            final byte[] b = new byte[24];
            while (true) {
                int off = 0;
                while (off < 24) {
                    int n = Os.read(fd, b, off, 24 - off);
                    if (n < 0) throw new IOException("eof");
                    off += n;
                }
                int type = (b[16] & 0xFF) | ((b[17] & 0xFF) << 8);
                int code = (b[18] & 0xFF) | ((b[19] & 0xFF) << 8);
                int value = (b[20] & 0xFF) | ((b[21] & 0xFF) << 8) | ((b[22] & 0xFF) << 16) | (b[23] << 24);
                if (isRemote) onRemoteEvent(code, type, value, holder);
                else if (type == EV_KEY && code == BTN_TOUCH && value == 1) {
                    try { PointerEngine.onPhysicalTouchExternal(); } catch (Throwable ignored) { }
                    if (remoteActive) {
                        remoteActive = false;
                        tickBadges();
                    }
                }
            }
        } catch (Throwable t) {
            System.out.println("node detached " + path + " err=" + t);
        } finally {
            // close 被 grab 的 fd 即自动解除内核独占，遥控器立即恢复系统原生通路
            if (holder.fd != null) {
                try { Os.close(holder.fd); } catch (Throwable ignored) { }
                holder.fd = null;
            }
            synchronized (activeNodes) { activeNodes.remove(path); }
            if (isRemote) {
                // 遥控器掉线/节点 ENODEV：取消挂起的长按定时器并复位按下状态，防止掉线后幽灵触发 HOME/菜单/返回注入
                synchronized (HomeKeyDaemon.class) {
                    homePressed = false; homeLongFired = false;
                    if (homeFuture != null) { homeFuture.cancel(false); homeFuture = null; }
                    menuPressed = false; menuLongFired = false;
                    if (menuFuture != null) { menuFuture.cancel(false); menuFuture = null; }
                    remoteActive = false;
                    cachedAndroidDeviceId = -2;
                    lastDevCheckMs = 0;
                }
                try { tickBadges(); } catch (Throwable ignored) { }
            }
        }
    }

    static class FileDescriptorHolder { java.io.FileDescriptor fd; }

    // ==================== 遥控器按键路由 ====================

    private static synchronized void onRemoteEvent(int rawCode, int type, int value, FileDescriptorHolder holder) {
        if (type != EV_KEY) return; // 忽略 MSC_SCAN 与 SYN

        // 任意有效按键按下（除长按中连发外）都视为遥控器活跃，恢复显示悬浮图标
        if (value == 1 && rawCode != KEY_COMPOSE_LINUX && rawCode != KEY_HOME_LINUX && rawCode != KEY_HOMEPAGE_LINUX) {
            if (!remoteActive) { remoteActive = true; PointerEngine.onRemoteWakeExternal(); }
        }

        // 1) 房子键：短按松手回主页（沿用原逻辑）；长按 ≥520ms 在当前操控权所在屏呼出任务栏；全程本地消费不注入系统
        if (rawCode == KEY_HOME_LINUX || rawCode == KEY_HOMEPAGE_LINUX) {
            if (value == 1) {
                remoteActive = true;
                PointerEngine.onRemoteWakeExternal();
                if (homePressed) return; // 按住期间内核连发忽略
                homePressed = true;
                homeLongFired = false;
                homeDownMs = SystemClock.uptimeMillis();
                if (homeFuture != null) homeFuture.cancel(false);
                homeFuture = scheduler.schedule(new Runnable() {
                    @Override public void run() {
                        synchronized (HomeKeyDaemon.class) {
                            if (!homePressed || homeLongFired) return;
                            homeLongFired = true;
                            remoteActive = true;
                        }
                        PointerEngine.resetTransientExternal("house_long");
                        openTaskbarOnControlDisplay();
                    }
                }, HOME_LONG_MS, TimeUnit.MILLISECONDS);
            } else if (value == 0) {
                boolean wasLong = homeLongFired;
                homePressed = false;
                homeLongFired = false;
                if (homeFuture != null) { homeFuture.cancel(false); homeFuture = null; }
                if (!wasLong) {
                    long now = SystemClock.uptimeMillis();
                    if (now - lastHomeMs > 350L) {
                        lastHomeMs = now;
                        PointerEngine.resetTransientExternal("house_short");
                        onHouseDown(rawCode, holder);
                    }
                }
                // 长按触发后松手：吞掉，不重复触发回主页
            }
            return;
        }

        // 2) 菜单键：短按透传给操控屏前台 App，长按切控制权
        if (rawCode == KEY_COMPOSE_LINUX) {
            // 全屏外屏监视器激活期间（相当于主屏不存在）：
            //   短按松手 <520ms：MENU 发给被监视外屏前台 App；
            //   长按 >=520ms：守护本地截获（全程不透传给外屏 App），发 MON_FULL_EXIT_SMALL 广播 → 退出全屏、交还主屏控制权并留悬浮小窗；
            //   暂停原「长按 ≡ 切 control_ext」行为，退出监视器自动恢复。
            if (isMonitorFull()) {
                if (value == 1) {
                    menuPressed = true;
                    menuLongFired = false;
                    menuDownMs = SystemClock.uptimeMillis();
                    if (menuFuture != null) { menuFuture.cancel(false); menuFuture = null; }
                    menuFuture = scheduler.schedule(new Runnable() {
                        @Override public void run() {
                            synchronized (HomeKeyDaemon.class) {
                                if (!menuPressed || menuLongFired || !isMonitorFull()) return;
                                menuLongFired = true;
                                remoteActive = true;
                            }
                            long nowMs = SystemClock.uptimeMillis();
                            if (nowMs - lastHandoffMs >= 800L) {
                                lastHandoffMs = nowMs;
                                PointerEngine.resetTransientExternal("monitor_exit");
                                System.out.println("monitor full: menu long-press -> exit to small + handoff tablet");
                                execAsync("/system/bin/am broadcast -n com.y700.desk/.HomeKeyReceiver -a com.y700.desk.action.MON_FULL_EXIT_SMALL >/dev/null 2>&1");
                            }
                            tickBadges();
                        }
                    }, MENU_LONG_MS, TimeUnit.MILLISECONDS);
                } else if (value == 0) {
                    boolean wasLong = menuLongFired;
                    boolean wasPressed = menuPressed;
                    menuPressed = false;
                    menuLongFired = false;
                    if (menuFuture != null) { menuFuture.cancel(false); menuFuture = null; }
                    if (wasPressed && !wasLong && isMonitorFull()) {
                        int extTarget = resolveKeyTargetDisplayId();
                        long now = SystemClock.uptimeMillis();
                        if (PointerEngine.isPointerTarget()) {
                            PointerEngine.toggleScrollLock();
                        } else {
                            injectKeyTo(extTarget, android.view.KeyEvent.KEYCODE_MENU, menuDownMs, now, KeyEvent.ACTION_DOWN, 0);
                            injectKeyTo(extTarget, android.view.KeyEvent.KEYCODE_MENU, menuDownMs, now, KeyEvent.ACTION_UP, 0);
                        }
                        remoteActive = true;
                        tickBadges();
                    }
                }
                return;
            }
            if (value == 1) {
                menuPressed = true;
                menuLongFired = false;
                menuDownMs = SystemClock.uptimeMillis();
                if (menuFuture != null) menuFuture.cancel(false);
                menuFuture = scheduler.schedule(new Runnable() {
                    @Override public void run() {
                        synchronized (HomeKeyDaemon.class) {
                            if (!menuPressed || menuLongFired) return;
                            menuLongFired = true;
                            remoteActive = true;
                        }
                        PointerEngine.resetTransientExternal("menu_long");
                        triggerHandoff();
                        tickBadges();
                    }
                }, MENU_LONG_MS, TimeUnit.MILLISECONDS);
            } else if (value == 0) {
                boolean wasLong = menuLongFired;
                menuPressed = false;
                menuLongFired = false;
                if (menuFuture != null) { menuFuture.cancel(false); menuFuture = null; }
                if (!wasLong) {
                    if (PointerEngine.isPointerTarget()) {
                        // 鼠标模式下短按 ≡ = 切换滚动锁定，不再给 App 发 KEYCODE_MENU
                        PointerEngine.toggleScrollLock();
                    } else {
                        // 短按松手才补发标准 MENU 到当前操控屏前台（桌面/B站各收标准 KEYCODE_MENU）
                        long now = SystemClock.uptimeMillis();
                        injectKey(android.view.KeyEvent.KEYCODE_MENU, menuDownMs, now, KeyEvent.ACTION_DOWN, 0, true);
                        injectKey(android.view.KeyEvent.KEYCODE_MENU, menuDownMs, now, KeyEvent.ACTION_UP, 0, true);
                    }
                    remoteActive = true;
                }
                // 长按后的抬起直接吞掉，TV App 全程收不到任何菜单键，绝不弹它自己的菜单
            }
            return;
        }

        // 2.5) 返回键（158）：长按 0.6s 在「当前操控屏前台 App」上切换 原生遥控 / 模拟鼠标（按包名记忆）；
        //      指针模式下短按返回承担 退出滚动锁/取消拖动/普通返回；两种模式统一由 PointerEngine 计时，绝不透传原始长按给 App
        if (rawCode == 158) {
            remoteActive = true;
            PointerEngine.onRemoteWakeExternal();
            PointerEngine.onBackKeyExternal(value);
            return;
        }

        // 2.6) 鼠标模式接管方向键与 OK：本地移动光标/点击/拖动/滚动，不再注入 DPAD/ENTER
        if (rawCode == 103 || rawCode == 108 || rawCode == 105 || rawCode == 106 || rawCode == 28) {
            if (PointerEngine.isPointerTarget()) {
                remoteActive = true;
                PointerEngine.onPointerKeyExternal(rawCode, value);
                return;
            }
        }

        // 3) 其他实体按键：映射 Android keyCode 注入
        int akc = mapLinuxKey(rawCode);
        if (akc <= 0) return;
        boolean globalDefault = (akc == KeyEvent.KEYCODE_VOLUME_UP || akc == KeyEvent.KEYCODE_VOLUME_DOWN
                || akc == KeyEvent.KEYCODE_POWER || akc == KeyEvent.KEYCODE_MUTE); // 音量/电源/静音不绑定操控屏，走系统默认路由

        long now = SystemClock.uptimeMillis();
        if (value == 1) {
            remoteActive = true;
            injectKey(akc, now, now, KeyEvent.ACTION_DOWN, 0, !globalDefault);
        } else if (value == 0) {
            injectKey(akc, now - 80, now, KeyEvent.ACTION_UP, 0, !globalDefault);
        } else if (value == 2) {
            // 内核长按连发：转 ACTION_DOWN 并递增 repeatCount（桌面焦点连走与 TV App 长按连发都依赖 ACTION_DOWN）
            injectKey(akc, now - 400, now, KeyEvent.ACTION_DOWN, 1, !globalDefault);
        }
    }

    private static int mapLinuxKey(int rawCode) {
        switch (rawCode) {
            case 103: return KeyEvent.KEYCODE_DPAD_UP;      // KEY_UP
            case 108: return KeyEvent.KEYCODE_DPAD_DOWN;    // KEY_DOWN
            case 105: return KeyEvent.KEYCODE_DPAD_LEFT;    // KEY_LEFT
            case 106: return KeyEvent.KEYCODE_DPAD_RIGHT;   // KEY_RIGHT
            case 28:  return KeyEvent.KEYCODE_ENTER;        // KEY_ENTER
            case 158: return KeyEvent.KEYCODE_BACK;         // KEY_BACK
            case 115: return KeyEvent.KEYCODE_VOLUME_UP;    // KEY_VOLUMEUP
            case 114: return KeyEvent.KEYCODE_VOLUME_DOWN;  // KEY_VOLUMEDOWN
            case 116: return KeyEvent.KEYCODE_POWER;        // KEY_POWER（原样放行）
            case 113: return KeyEvent.KEYCODE_MUTE;         // KEY_MUTE
            default:  return -1;
        }
    }

    /** 操控权当前目标屏 displayId：control_ext=true 且外屏在线则外屏 displayId，否则内置屏 0。 */
    private static int resolveControlTargetDisplayId() {
        if (!readControlExtPref()) return 0;
        int ext = findExternalDisplayId();
        return ext > 0 ? ext : 0;
    }

    private static void injectKey(int keyCode, long downMs, long eventMs, int action, int repeat, boolean setTargetDisplay) {
        int target = setTargetDisplay ? resolveKeyTargetDisplayId() : -1;
        injectKeyTo(target, keyCode, downMs, eventMs, action, repeat);
    }

    static void injectKeyTo(int targetDisp, int keyCode, long downMs, long eventMs, int action, int repeat) {
        if (inputManager == null || injectMethod == null) return;
        try {
            int devId = findAndroidRemoteDeviceId();
            int scancode = 0;
            KeyEvent ev = new KeyEvent(downMs, eventMs, action, keyCode, repeat, 0, devId, scancode, 0, InputDevice.SOURCE_KEYBOARD);
            if (targetDisp >= 0 && setDisplayMethod != null) {
                setDisplayMethod.invoke(ev, targetDisp);
            }
            injectMethod.invoke(inputManager, ev, 0);
        } catch (Throwable t) {
            long now = SystemClock.uptimeMillis();
            if (now - lastInjectErrLogMs > 5000L) {
                lastInjectErrLogMs = now;
                System.out.println("injectKey err code=" + keyCode + " root=" + rootCause(t));
            }
        }
    }

    private static volatile int cachedAndroidDeviceId = -2, lastDevCheckMs = 0;

    private static int findAndroidRemoteDeviceId() {
        if (inputManager == null) return -1;
        int now = (int) (SystemClock.uptimeMillis() % Integer.MAX_VALUE);
        if (cachedAndroidDeviceId != -2 && Math.abs(now - lastDevCheckMs) < 3000) return cachedAndroidDeviceId;
        lastDevCheckMs = now;
        try {
            java.lang.reflect.Method mIds = inputManager.getClass().getMethod("getInputDeviceIds");
            java.lang.reflect.Method mGet = inputManager.getClass().getMethod("getInputDevice", int.class);
            int[] ids = (int[]) mIds.invoke(inputManager);
            for (int id : ids) {
                InputDevice d = (InputDevice) mGet.invoke(inputManager, id);
                if (d != null && isRemoteDevice(d.getName()) && !d.isVirtual()) {
                    cachedAndroidDeviceId = id;
                    return id;
                }
            }
        } catch (Throwable t) {
            System.out.println("findRemoteDevId err root=" + rootCause(t));
        }
        cachedAndroidDeviceId = -1;
        return -1;
    }

    private static void triggerHandoff() {
        if (isMonitorFull()) return; // 全屏监视器内禁切操控权
        long now = SystemClock.uptimeMillis();
        if (now - lastHandoffMs < 800L) return;
        lastHandoffMs = now;
        System.out.println("menu long-press -> handoff control");
        execAsync("/system/bin/am broadcast -n com.y700.desk/.HomeKeyReceiver -a com.y700.desk.action.HANDOFF_CONTROL");
    }

    private static void onHouseDown(int rawCode, FileDescriptorHolder holder) {
        // 全屏监视器内短按房子键：回到被监视外屏自己的主屏（外屏桌面切到前台），平板保持全屏预览不退出；
        // 非全屏状态则回到当前焦点所在屏主屏。
        int me = isMonitorFull() ? monitorExtId() : -1;
        int displayId = me > 0 ? me : resolveFocusedDisplayId();
        System.out.println("house down code=" + rawCode + " -> target display " + displayId);
        String homeComp = displayId != 0 ? "com.y700.desk/.ExtHomeActivity" : "com.y700.desk/.MainActivity";
        execAsync("/system/bin/am start --display " + displayId + " --windowingMode 1 -f 0x10000000 -n " + homeComp + " -a android.intent.action.MAIN >/dev/null 2>&1");
        execAsync("/system/bin/am broadcast -n com.y700.desk/.HomeKeyReceiver -a com.y700.desk.action.HOME_RESET --ei displayId " + displayId + " >/dev/null 2>&1");
    }

    /** 长按房子键：在「当前操控权所在屏」（control_ext=true → 外接屏，否则平板 0）拉起任务栏浮层。 */
    private static void openTaskbarOnControlDisplay() {
        int target = isMonitorFull() ? resolveKeyTargetDisplayId() : resolveControlTargetDisplayId();
        System.out.println("house long-press -> open taskbar on display " + target);
        execAsync("/system/bin/am start --display " + target + " --windowingMode 1 -f 0x10000000 -n com.y700.desk/.TaskbarActivity >/dev/null 2>&1");
    }

    static void execAsync(String cmd) {
        try {
            new ProcessBuilder("sh", "-c", "export PATH=/system/bin:/system_ext/bin:$PATH; " + cmd).start();
        } catch (Throwable t) {
            System.out.println("execAsync err " + t);
        }
    }

    private static int resolveFocusedDisplayId() {
        Process p = null;
        try {
            p = new ProcessBuilder("sh", "-c", "export PATH=/system/bin:$PATH; dumpsys input 2>/dev/null | grep -m1 FocusedDisplayId").start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                Matcher m = TOP_DISP_RE.matcher(line);
                if (m.find()) {
                    int id = Integer.parseInt(m.group(1));
                    try { br.close(); } catch (Throwable ignored) { }
                    p.destroyForcibly();
                    return id >= 0 ? id : 0;
                }
            }
            try { br.close(); } catch (Throwable ignored) { }
        } catch (Throwable ignored) { }
        finally { if (p != null) p.destroyForcibly(); }
        return 0;
    }

    // ==================== 操控权悬浮图标（SurfaceControl 顶层图层） ====================

    private static String readPrefsXmlString() {
        try (FileInputStream in = new FileInputStream(PREFS_XML)) {
            byte[] buf = new byte[16384];
            int total = 0, n;
            while (total < buf.length && (n = in.read(buf, total, buf.length - total)) > 0) total += n;
            return new String(buf, 0, total, "UTF-8");
        } catch (Throwable t) { return null; }
    }

    private static boolean readControlExtPref() {
        String s = readPrefsXmlString();
        if (s == null) return false;
        Matcher m = CTRL_EXT_RE.matcher(s);
        return m.find() && "true".equals(m.group(1));
    }

    private static boolean isMonitorFull() {
        String s = readPrefsXmlString();
        return s != null && s.contains("<boolean name=\"monitor_full\" value=\"true\"");
    }

    private static int monitorExtId() {
        String s = readPrefsXmlString();
        if (s == null) return -1;
        Matcher m = java.util.regex.Pattern.compile("<int name=\"monitor_ext_id\" value=\"(\\d+)\"").matcher(s);
        if (m.find()) try { return Integer.parseInt(m.group(1)); } catch (Throwable ignored) { }
        return -1;
    }

    static int resolveKeyTargetDisplayId() {
        if (isMonitorFull()) {
            int me = monitorExtId();
            if (me > 0) return me; // 全屏监视（无本地工具栏）：方向/OK/返回全部发往被监视外屏
        }
        return resolveControlTargetDisplayId();
    }

    /** 动态枚举当前非内置屏 displayId（绝写死 145）。 */
    private static int findExternalDisplayId() {
        try {
            if (sysCtx != null) {
                android.hardware.display.DisplayManager dm =
                        (android.hardware.display.DisplayManager) ((android.content.Context) sysCtx).getSystemService(android.content.Context.DISPLAY_SERVICE);
                if (dm != null) {
                    android.view.Display[] ds = dm.getDisplays();
                    for (android.view.Display d : ds) if (d != null && d.getDisplayId() != 0) return d.getDisplayId();
                }
            }
        } catch (Throwable ignored) { }
        return -1;
    }

    private static void ensureSysCtx() {
        if (sysCtx != null) return;
        try {
            if (android.os.Looper.myLooper() == null) android.os.Looper.prepare();
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("systemMain").invoke(null);
            sysCtx = (android.content.Context) at.getMethod("getSystemContext").invoke(atObj);
            System.out.println("sysCtx ready pkg=" + sysCtx.getPackageName());
        } catch (Throwable t) {
            if (!sysCtxErrLogged) { sysCtxErrLogged = true; System.out.println("sysCtx init err " + rootCause(t)); }
        }
    }

    /** 查询/同步当前 SurfaceFlinger Binder，并注册 DeathRecipient（SF 死亡会触发系统软重启但不杀本 root 守护）。 */
    private static void syncSfBinder() {
        android.os.IBinder cur = null;
        try {
            Class<?> smCls = Class.forName("android.os.ServiceManager");
            Method m = smCls.getMethod("getService", String.class);
            cur = (android.os.IBinder) m.invoke(null, "SurfaceFlinger");
        } catch (Throwable ignored) { }
        synchronized (LAYER_LOCK) {
            long now = SystemClock.uptimeMillis();
            if (cur != null && cur == sfBinder && cur.isBinderAlive() && sfDeathLinked) return;
            if (cur != sfBinder) {
                if (sfBinder != null || sfBinderEverBound) {
                    // binder 更换（SF 已重启）：所有旧图层句柄立刻作废，绝不再发往新 SF
                    invalidateGraphicsLayersLocked("sf_binder_changed");
                    layersBlockedUntilMs = Math.max(layersBlockedUntilMs, now + 1500L);
                }
                sfBinder = cur;
            }
            sfBinderEverBound = true;
            sfDeathLinked = false;
            if (cur != null && cur.isBinderAlive()) {
                try {
                    cur.linkToDeath(SF_DEATH_REC, 0);
                    sfDeathLinked = true;
                } catch (Throwable t) {
                    sfBinder = null;
                }
            }
            if (cur != null && now - lastSfAcquireAttemptMs > 1000L) lastSfAcquireAttemptMs = now;
        }
    }

    /** 快速无锁检查（可被 PointerEngine 高频调用）：模式静默期/SF 冷却期/无活 Binder 时一律不允许触碰图层。 */
    static boolean isLayerGraphicsSafe() {
        if (ModeController.isSystemQuiet()) return false;
        long now = SystemClock.uptimeMillis();
        if (now < layersBlockedUntilMs) return false;
        android.os.IBinder b = sfBinder;
        return b != null && b.isBinderAlive();
    }

    /** 图层绘制或事务失败时调用：短暂错误累计 3 次（或出现 DeadObject/RemoteException）立即熔断 8 秒并清空句柄缓存。 */
    static void noteLayerFailure(String where, Throwable t) {
        boolean fatal = false;
        Throwable walk = t;
        String leaf = rootCause(t).toString();
        while (walk != null) {
            String cn = walk.getClass().getName();
            if (cn.contains("DeadObjectException") || cn.contains("RemoteException") || cn.contains("OutOfResourcesException")) { fatal = true; break; }
            walk = walk.getCause();
        }
        synchronized (LAYER_LOCK) {
            long now = SystemClock.uptimeMillis();
            if (now - layerErrWindowStartMs > 5000L) { layerErrWindowStartMs = now; layerErrCount = 0; }
            layerErrCount++;
            if (fatal || layerErrCount >= 3) {
                layersBlockedUntilMs = now + 8000L;
                layerErrCount = 0;
                layerErrWindowStartMs = now + 8000L;
                invalidateGraphicsLayersLocked("circuit_breaker:" + where);
                System.out.println("layer circuit breaker OPEN 8s reason=" + where + " err=" + leaf);
            } else {
                System.out.println("layer err (" + layerErrCount + ") at " + where + ": " + leaf);
            }
        }
    }

    /** 仅在本地释放图层缓存（绝不对旧 SurfaceControl 调用 Transaction.apply/hide，保护新起的 SF）。调用方需持 LAYER_LOCK。 */
    private static void invalidateGraphicsLayersLocked(String reason) {
        for (BadgeLayer b : badges.values()) {
            b.shown = false;
            b.surfaceControl = null;
            if (b.surface != null) {
                try { b.surface.release(); } catch (Throwable ignored) { }
                b.surface = null;
            }
        }
        badges.clear();
        try { PointerEngine.onSfLayerHandlesInvalidatedExternal(reason); } catch (Throwable ignored) { }
    }

    private static void tickBadges() {
        syncSfBinder();
        ensureSysCtx();
        if (sysCtx == null) return;
        int extId = findExternalDisplayId();
        int targetDisp = (remoteActive && readControlExtPref() && extId > 0) ? extId : 0;
        boolean showBadge = remoteActive; // 触屏态一律不显示；遥控态显示在 targetDisp 屏
        if (isMonitorFull()) {
            if (remoteActive) {
                int me = monitorExtId();
                targetDisp = me > 0 ? me : (extId > 0 ? extId : 0);
                showBadge = true; // 全屏遥控态：所有输入给外屏，角标跟随被控外屏
            }
        }

        Set<Integer> aliveDisps = new HashSet<>();
        aliveDisps.add(0);
        if (extId > 0) aliveDisps.add(extId);
        boolean layerOk = isLayerGraphicsSafe();
        synchronized (LAYER_LOCK) {
            // 移除已拔掉的 display 图层；SF 不安全时直接本地丢弃句柄不发事务
            java.util.Iterator<Map.Entry<Integer, BadgeLayer>> it = badges.entrySet().iterator();
            while (it.hasNext()) {
                Map.Entry<Integer, BadgeLayer> e = it.next();
                if (!aliveDisps.contains(e.getKey())) {
                    if (layerOk) { try { hideBadge(e.getValue()); } catch (Throwable ignored) { } }
                    try { if (e.getValue().surface != null) e.getValue().surface.release(); } catch (Throwable ignored) { }
                    e.getValue().surfaceControl = null;
                    it.remove();
                }
            }
            for (Integer dId : aliveDisps) {
                boolean wantThis = showBadge && dId == targetDisp;
                try {
                    BadgeLayer b = badges.get(dId);
                    // 仅在需要显示时才创建图层（纯触屏模式零 SurfaceControl、零 SF 事务）
                    if (!wantThis) {
                        if (b != null) {
                            if (layerOk) hideBadge(b);
                            else { badges.remove(dId); if (b.surface != null) b.surface.release(); b.surfaceControl = null; }
                        }
                        continue;
                    }
                    if (!layerOk) continue;
                    if (b == null) { b = createBadge(dId); badges.put(dId, b); }
                    boolean wantMouse = PointerEngine.isPointerModeOnDisp(dId);
                    showBadge(b, dId, wantMouse);
                } catch (Throwable t) {
                    noteLayerFailure("badge tick disp=" + dId, t);
                }
            }
        }
    }

    private static BadgeLayer createBadge(int displayId) throws Exception {
        Class<?> bCls = Class.forName("android.view.SurfaceControl$Builder");
        Object builder = bCls.getConstructor().newInstance();
        bCls.getMethod("setName", String.class).invoke(builder, "y700_ctrl_badge_" + displayId);
        bCls.getMethod("setBufferSize", int.class, int.class).invoke(builder, BADGE_PX, BADGE_PX);
        bCls.getMethod("setFormat", int.class).invoke(builder, PixelFormat.RGBA_8888);
        bCls.getMethod("setOpaque", boolean.class).invoke(builder, false);
        Object sc = bCls.getMethod("build").invoke(builder);

        Constructor<Surface> scC = Surface.class.getConstructor(Class.forName("android.view.SurfaceControl"));
        scC.setAccessible(true);
        Surface s = scC.newInstance(sc);
        BadgeLayer b = new BadgeLayer();
        b.surfaceControl = sc; b.surface = s; b.displayId = displayId;
        b.mouseMode = false;
        return b;
    }

    private static boolean drawBadgeBitmap(Surface s, boolean mouseMode) {
        Throwable lastErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                if (!isLayerGraphicsSafe()) return false;
                Canvas c = s.lockCanvas(null);
                if (c == null) { Thread.sleep(40); continue; }
                c.drawColor(0, PorterDuff.Mode.CLEAR);
                float cx = BADGE_PX / 2f, cy = BADGE_PX / 2f;
                float k = BADGE_PX / 108f;
                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setColor(0xFF2B6BFF);
                c.drawCircle(cx, cy, 52f * k, p);

                if (!mouseMode) {
                    // 原生遥控模式：保持既有白线遥控器图标不变
                    p.setColor(Color.WHITE);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(5f * k);
                    c.drawRoundRect(new RectF(34f * k, 20f * k, 74f * k, 88f * k), 10f * k, 10f * k, p);
                    c.drawCircle(cx, 45f * k, 13f * k, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(cx, 45f * k, 5f * k, p);
                    c.drawRoundRect(new RectF(44f * k, 70f * k, 64f * k, 75f * k), 2f * k, 2f * k, p);
                } else {
                    // 鼠标模式：左后白色小遥控器（微倾，蓝色 OK 环+菜单线） + 右前白色鼠标箭头（蓝边隔离）
                    int blue = 0xFF2B6BFF;
                    c.save();
                    c.rotate(-12f, 42f * k, 54f * k);
                    p.setStyle(Paint.Style.FILL);
                    p.setColor(Color.WHITE);
                    c.drawRoundRect(new RectF(29f * k, 28f * k, 55f * k, 80f * k), 7.5f * k, 7.5f * k, p);
                    p.setColor(blue);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(2.6f * k);
                    c.drawCircle(42f * k, 44f * k, 6.5f * k, p);
                    p.setStyle(Paint.Style.FILL);
                    c.drawCircle(42f * k, 44f * k, 1.8f * k, p);
                    c.drawRoundRect(new RectF(37f * k, 58f * k, 47f * k, 61f * k), 1.5f * k, 1.5f * k, p);
                    c.drawRoundRect(new RectF(37f * k, 65f * k, 47f * k, 68f * k), 1.5f * k, 1.5f * k, p);
                    c.restore();

                    float[][] pts = {
                        {57f, 49f}, {57f, 81f}, {65f, 73.5f}, {71.5f, 87f},
                        {79f, 83.5f}, {72.5f, 70f}, {84f, 70f}
                    };
                    Path ap = new Path();
                    ap.moveTo(pts[0][0] * k, pts[0][1] * k);
                    for (int i = 1; i < pts.length; i++) ap.lineTo(pts[i][0] * k, pts[i][1] * k);
                    ap.close();
                    p.setColor(blue);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(6.5f * k);
                    p.setStrokeJoin(Paint.Join.ROUND);
                    p.setStrokeCap(Paint.Cap.ROUND);
                    c.drawPath(ap, p);
                    p.setColor(Color.WHITE);
                    p.setStyle(Paint.Style.FILL);
                    c.drawPath(ap, p);
                }
                s.unlockCanvasAndPost(c);
                return true;
            } catch (Throwable t) {
                lastErr = t;
                try { Thread.sleep(40); } catch (Throwable ignored) { }
            }
        }
        if (lastErr != null) noteLayerFailure("drawBadgeBitmap", lastErr);
        else noteLayerFailure("drawBadgeBitmap lockCanvas null x3", new IllegalStateException("lockCanvas null"));
        return false;
    }

    private static void showBadge(BadgeLayer b, int displayId, boolean mouseMode) throws Exception {
        if (b.surfaceControl == null || b.surface == null || !isLayerGraphicsSafe()) return;
        if (!b.shown || b.mouseMode != mouseMode) {
            if (!drawBadgeBitmap(b.surface, mouseMode)) return;
            b.mouseMode = mouseMode;
        }
        int layerStack = getLayerStack(displayId);
        int dispW = getLogicalWidth(displayId);
        float posX = (float) (dispW - BADGE_PX - 56), posY = 96f;
        // 幂等保护：图层已显示且位置/layerStack/模式都没变时，绝不再向 SF 发多余事务
        if (b.shown && b.lastLayerStack == layerStack && b.lastX == posX && b.lastY == posY) return;

        Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
        Object tx = txCls.getConstructor().newInstance();
        Class<?> scClass = Class.forName("android.view.SurfaceControl");
        txCls.getMethod("setLayerStack", scClass, int.class).invoke(tx, b.surfaceControl, layerStack);
        txCls.getMethod("setPosition", scClass, float.class, float.class).invoke(tx, b.surfaceControl, posX, posY);
        txCls.getMethod("setLayer", scClass, int.class).invoke(tx, b.surfaceControl, 2000000);
        txCls.getMethod("show", scClass).invoke(tx, b.surfaceControl);
        txCls.getMethod("apply").invoke(tx);
        b.shown = true;
        b.lastLayerStack = layerStack;
        b.lastX = posX;
        b.lastY = posY;
    }

    private static void hideBadge(BadgeLayer b) {
        if (!b.shown) return;
        if (!isLayerGraphicsSafe() || b.surfaceControl == null) { b.shown = false; return; }
        try {
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getConstructor().newInstance();
            txCls.getMethod("hide", Class.forName("android.view.SurfaceControl")).invoke(tx, b.surfaceControl);
            txCls.getMethod("apply").invoke(tx);
            b.shown = false;
        } catch (Throwable t) {
            b.shown = false;
            noteLayerFailure("hideBadge", t);
        }
    }

    static int getLayerStack(int displayId) {
        try {
            Object info = getDisplayInfoMethod.invoke(dgmInstance, displayId);
            Field f = info.getClass().getField("layerStack");
            return f.getInt(info);
        } catch (Throwable t) { return displayId == 0 ? 0 : displayId; }
    }

    static boolean isDaemonAlive() { return LOCK_DIR.exists(); }

    private static int getLogicalWidth(int displayId) {
        try {
            Object info = getDisplayInfoMethod.invoke(dgmInstance, displayId);
            Field f = info.getClass().getField("logicalWidth");
            return f.getInt(info);
        } catch (Throwable t) { return displayId == 0 ? 3040 : 2560; }
    }
}
