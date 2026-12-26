package com.y700.desk;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.PorterDuff;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.MotionEvent;
import android.view.Surface;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 小米遥控器「模拟鼠标」引擎（运行于 HomeKeyDaemon root app_process 进程内，独立单线程调度串行化所有状态）。
 * 复用老项目 PointerController 已验证手感参数（0.48 插值、55ms 步进加速、AXIS_VSCROLL 负值向下滚、横向合成触摸只滑当前行），
 * 去掉老 VD / FIFO / Bridge 依赖：
 *  - 鼠标 hover/点击/滚轮：直接 InputManagerGlobal 注入 SOURCE_MOUSE（deviceId=-1，无系统原生光标重影）；
 *  - 拖动锁与横向横滑：直接注入 SOURCE_TOUCHSCREEN（deviceId=-1，兼容 Chromium/WebView 与 RecyclerView）；
 *  - 光标绘制：SurfaceControl 纯几何图层（严禁 drawText，裸 app_process 无字体必崩），三态变色 + 右下角状态徽标 + 点击涟漪。
 */
final class PointerEngine {
    static final int SUB_NORMAL = 0, SUB_SCROLL = 1, SUB_DRAG = 2;

    private static final long BACK_LONG_MS = 600L;
    private static final long OK_LONG_MS = 450L;
    private static final long POINTER_TICK_MS = 16L;
    private static final long POINTER_HIDE_MS = 5000L;
    private static final long CLICK_RIPPLE_MS = 380L;
    private static final long PULSE_RING_MS = 650L;

    // 竖向滚轮：负值向下/后续内容，正值返回上方（老项目在网易爆米花实测参数）
    private static final float SCROLL_START = 0.022f;
    private static final float SCROLL_ACC = 0.0032f;
    private static final float SCROLL_MAX = 0.095f;
    private static final float SCROLL_COAST = 0.88f;
    private static final float SCROLL_MIN = 0.004f;
    private static final float POINTER_FOLLOW = 0.48f;
    // 横向合成触摸滑动参数（避免横向滚轮误切顶部 ViewPager/Tab）
    private static final float HZ_START_SPEED = 650f;
    private static final float HZ_ACC = 2800f;
    private static final float HZ_MAX_SPEED = 3650f;
    private static final float HZ_ANCHOR_LOW = 0.28f;
    private static final float HZ_ANCHOR_HIGH = 0.72f;
    private static final float HZ_EDGE_LOW = 0.12f;
    private static final float HZ_EDGE_HIGH = 0.88f;

    private static final int BUF = 224;
    private static final float TIP_BX = 110f, TIP_BY = 102f;

    private static final Pattern DISP_HDR_RE = Pattern.compile("^Display #(\\d+)");
    private static final Pattern TOP_PKG_RE = Pattern.compile("topResumedActivity=ActivityRecord\\{[^\\s]+\\s+u\\d+\\s+([a-zA-Z0-9_.]+)/");
    private static final File MODE_FILE = new File("/data/user/0/com.y700.desk/files/pointer_apps.txt");

    private static PointerEngine sInst;
    static synchronized PointerEngine get() {
        if (sInst == null) sInst = new PointerEngine();
        return sInst;
    }

    // ==================== 快速同步查询（供 HomeKeyDaemon 按键入口调用） ====================
    /** 右上角角标用：指定逻辑屏当前前台包是否已开启模拟鼠标（与光标瞬时显隐无关）。 */
    static boolean isPointerModeOnDisp(int disp) {
        try {
            PointerEngine e = sInst;
            return e != null && disp >= 0 && e.isPointerOnDisp(disp);
        } catch (Throwable t) { return false; }
    }

    static boolean isPointerTarget() {
        try {
            PointerEngine e = get();
            int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
            String pkg = e.topPkgs.get(disp);
            return pkg != null && e.isPointerPkg(pkg);
        } catch (Throwable t) { return false; }
    }

    // 异步提交到串行执行器的方法
    static void toggleScrollLock() { get().submit(new Runnable() { @Override public void run() { get().doToggleScroll(); } }); }
    static void resetTransientExternal(String why) { get().submit(new Runnable() { @Override public void run() { get().resetTransient("ext:" + why, true); } }); }
    static void onRemoteWakeExternal() { get().submit(new Runnable() { @Override public void run() { get().noteRemoteActivity(false); } }); }
    static void onPhysicalTouchExternal() { get().submit(new Runnable() { @Override public void run() { get().onPhysicalTouch(); } }); }
    static void onPointerKeyExternal(final int rawCode, final int value) {
        get().submit(new Runnable() { @Override public void run() { get().doPointerKey(rawCode, value); } });
    }
    static void onBackKeyExternal(final int value) {
        get().submit(new Runnable() { @Override public void run() { get().doBackKey(value); } });
    }

    // ==================== 状态字段（仅在 ptr 单线程执行器内读写，除标注 volatile 外） ====================
    private final ScheduledExecutorService ptr = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "y700-ptr"); t.setDaemon(true); return t;
    });
    private void submit(Runnable r) { try { ptr.execute(r); } catch (Throwable ignored) { } }

    // 覆盖名单（长按 ‹ 显式指定）：ptrOverridePkgs 强制鼠标，nativeOverridePkgs 强制原生；未列入者按 TV/非TV 自动判定
    private final Set<String> ptrOverridePkgs = ConcurrentHashMap.newKeySet();
    private final Set<String> nativeOverridePkgs = ConcurrentHashMap.newKeySet();
    private volatile Set<String> leanbackPkgs = new HashSet<>();
    private volatile long leanbackAtMs = 0L;
    private final Map<Integer, String> topPkgs = new ConcurrentHashMap<>();
    private volatile long lastFgPollMs = 0L;

    private Object im;
    private Method injectMethod, setDisplayMethod;
    private Object dgmInstance;
    private Method getDisplayInfoMethod;

    // 当前激活跟踪的目标屏与前台包
    private int currentDisp = -1;
    private String currentPkg = null;
    private int W = 1920, H = 1080;

    // 子模式与光标位置
    private int sub = SUB_NORMAL;
    private float x = 960f, y = 540f, targetX = 960f, targetY = 540f;
    private boolean posInitialized = false;
    private final Map<Integer, float[]> lastPosByDisp = new HashMap<>();
    private boolean moveAnimRunning = false;

    // 方向键按住步进（普通与拖动态）：按下立即走 1 步，按住 >220ms 后每 55ms 加速连步
    private boolean dU, dD, dL, dR;
    private int holdRepeat = 0;
    private long dirPressStartMs = 0L, lastHoldStepMs = 0L;

    // OK 状态
    private boolean okPressed, okLongFired;
    private ScheduledFuture<?> okFuture = null;

    // 返回键状态
    private boolean backPressed, backLongFired;
    private long backDownMs = 0L;
    private ScheduledFuture<?> backFuture = null;

    // 拖动锁
    private boolean dragging = false;
    private long dragDownTime = 0L;
    private int touchDisp = -1; // 触点 DOWN 所在屏，释放时一定发回该屏防卡键

    // 滚动锁定
    private boolean scrollHeld = false;
    private int scrollDir = -1;
    private float scrollVel = 0f;
    private long scrollNextTickMs = 0L;

    // 横向滑动
    private boolean hzActive = false, hzHeld = false, hzRestartPending = false;
    private int hzDir = -1, hzDisp = -1;
    private long hzDownTime = 0L;
    private float hzX = 0f, hzY = 0f, hzSpeed = 0f, hzDist = 0f;
    private long hzNextTickMs = 0L;

    // 视觉与定时器
    private long lastActivityMs = 0L, clickAtMs = 0L, pulseAtMs = 0L;
    private boolean lastCursorShown = false, lastSentActive = false, lastSentAwake = false;
    private int lastSentSub = -1, lastSentDisp = -999;
    private long nextFrameMs = 0L;

    // 光标 SurfaceControl 图层
    private Object cursorSc = null;
    private Surface cursorSurface = null;
    private boolean cursorLayerShown = false;
    private int cursorLayerDisp = -999, cursorLayerStyle = -1;

    private PointerEngine() {
        initReflection();
        loadModes();
        // 光标图层改为惰性创建：仅在真正需要显示且 SF 图层安全时才创建，不在启动时提前建空图层
        // 前台包轮询线程（每 600ms 一次 dumpsys activity activities，轻量解析 topResumedActivity）
        Thread fg = new Thread(new Runnable() {
            @Override public void run() {
                try { refreshLeanbackPackages(); } catch (Throwable ignored) { }
                while (HomeKeyDaemon.isDaemonAlive()) {
                    try { pollForeground(true); } catch (Throwable ignored) { }
                    if (SystemClock.uptimeMillis() - leanbackAtMs > 30000L) {
                        try { refreshLeanbackPackages(); } catch (Throwable ignored) { }
                    }
                    try { Thread.sleep(600); } catch (InterruptedException ignored) { }
                }
            }
        }, "y700-ptr-fg");
        fg.setDaemon(true);
        fg.start();

        // 统一 16ms 物理/光标动画循环（仅在鼠标相关活动时执行绘制与位置事务）
        ptr.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() {
                try { frameTick(); } catch (Throwable t) { System.out.println("ptr frame err " + t); }
            }
        }, 120L, 16L, TimeUnit.MILLISECONDS);
    }

    private void initReflection() {
        try {
            Class<?> imgCls = Class.forName("android.hardware.input.InputManagerGlobal");
            im = imgCls.getMethod("getInstance").invoke(null);
            injectMethod = imgCls.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
        } catch (Throwable t) { System.out.println("ptr IM err " + t); }
        try {
            setDisplayMethod = android.view.InputEvent.class.getDeclaredMethod("setDisplayId", int.class);
            setDisplayMethod.setAccessible(true);
        } catch (Throwable t) { System.out.println("ptr setDisp err " + t); }
        try {
            Class<?> dgmCls = Class.forName("android.hardware.display.DisplayManagerGlobal");
            dgmInstance = dgmCls.getMethod("getInstance").invoke(null);
            getDisplayInfoMethod = dgmCls.getMethod("getDisplayInfo", int.class);
        } catch (Throwable t) { System.out.println("ptr DGM err " + t); }
    }

    // ==================== 模式记忆（持久化到 App files 目录，重启/升级不丢） ====================

    private void loadModes() {
        ptrOverridePkgs.clear();
        nativeOverridePkgs.clear();
        try {
            if (!MODE_FILE.exists()) return;
            BufferedReader br = new BufferedReader(new InputStreamReader(new FileInputStream(MODE_FILE), "UTF-8"));
            String line;
            while ((line = br.readLine()) != null) {
                line = line.trim();
                if (line.startsWith("-") && line.length() > 4 && line.indexOf(' ') < 0) nativeOverridePkgs.add(line.substring(1));
                else if (line.length() > 2 && line.indexOf('.') > 0 && line.indexOf(' ') < 0) ptrOverridePkgs.add(line);
            }
            br.close();
            System.out.println("ptr loaded overrides ptr=" + ptrOverridePkgs.size() + " native=" + nativeOverridePkgs.size()
                    + " (auto: TV native / non-TV pointer)");
        } catch (Throwable t) { System.out.println("ptr loadModes err " + t); }
    }

    private void saveModes() {
        File tmp = new File(MODE_FILE.getAbsolutePath() + ".tmp");
        try {
            File dir = MODE_FILE.getParentFile();
            if (dir != null && !dir.exists()) dir.mkdirs();
            java.util.Set<String> all = new java.util.TreeSet<>();
            for (String p : ptrOverridePkgs) all.add(p);
            for (String p : nativeOverridePkgs) all.add("-" + p);
            FileWriter fw = new FileWriter(tmp, false);
            for (String line : all) fw.write(line + "\n");
            fw.close();
            if (!tmp.renameTo(MODE_FILE)) {
                FileWriter fw2 = new FileWriter(MODE_FILE, false);
                for (String line : all) fw2.write(line + "\n");
                fw2.close();
            }
            try {
                java.io.File parentDir = MODE_FILE.getParentFile();
                long uid = android.system.Os.stat(parentDir.getAbsolutePath()).st_uid;
                android.system.Os.chown(MODE_FILE.getAbsolutePath(), (int) uid, (int) uid);
                android.system.Os.chmod(MODE_FILE.getAbsolutePath(), 0660);
            } catch (Throwable ignored) { }
        } catch (Throwable t) { System.out.println("ptr saveModes err " + t); }
    }

    /** 自动默认规则（沿用老仓 AppInputRouter 的 Leanback 判定）：有 Leanback 入口的 TV 版默认原生遥控，普通 App 默认鼠标；桌面自身保持原生。 */
    private boolean defaultPointerFor(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if ("com.y700.desk".equals(pkg) || pkg.startsWith("com.android.systemui")) return false;
        return !leanbackPkgs.contains(pkg);
    }

    private boolean isPointerPkg(String pkg) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (ptrOverridePkgs.contains(pkg)) return true;
        if (nativeOverridePkgs.contains(pkg)) return false;
        return defaultPointerFor(pkg);
    }

    /** 查询全部声明了 CATEGORY_LEANBACK_LAUNCHER 入口的包（与老仓 AppInputRouter 同一特征源，root 查询不受应用可见性限制）。 */
    private void refreshLeanbackPackages() {
        Process pr = null;
        java.util.HashSet<String> set = new java.util.HashSet<>();
        try {
            pr = new ProcessBuilder("/system/bin/sh", "-c",
                    "export PATH=/system/bin:/system_ext/bin:$PATH; pm query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER --brief 2>/dev/null")
                    .redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(pr.getInputStream(), "UTF-8"));
            String line;
            java.util.regex.Pattern compRe = java.util.regex.Pattern.compile("^([a-zA-Z0-9_.]+)/[^\\s]+$");
            while ((line = br.readLine()) != null) {
                String t = line.trim();
                java.util.regex.Matcher m = compRe.matcher(t);
                if (m.matches()) set.add(m.group(1));
            }
            br.close();
            pr.waitFor(3, TimeUnit.SECONDS);
        } catch (Throwable t) {
            System.out.println("ptr leanback query err " + t);
        } finally {
            if (pr != null) try { pr.destroyForcibly(); } catch (Throwable ignored) { }
        }
        if (!set.isEmpty()) {
            leanbackPkgs = set;
            leanbackAtMs = SystemClock.uptimeMillis();
            System.out.println("ptr leanback pkgs count=" + set.size() + " " + set);
        }
    }

    private void doTogglePointerMode() {
        int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        pollForeground(true);
        String pkg = topPkgs.get(disp);
        if (pkg == null || pkg.isEmpty()) {
            System.out.println("ptr toggle ignore: foreground pkg unknown on disp=" + disp);
            return;
        }
        resetTransient("toggle_mode", true);
        boolean nowPointer = !isPointerPkg(pkg);
        boolean def = defaultPointerFor(pkg);
        if (nowPointer == def) {
            // 切回默认规则即移除手动覆盖，后续始终跟随 TV/非TV 自动默认
            ptrOverridePkgs.remove(pkg);
            nativeOverridePkgs.remove(pkg);
        } else if (nowPointer) {
            nativeOverridePkgs.remove(pkg);
            ptrOverridePkgs.add(pkg);
        } else {
            ptrOverridePkgs.remove(pkg);
            nativeOverridePkgs.add(pkg);
        }
        saveModes();
        sub = SUB_NORMAL;
        if (nowPointer) {
            resetPositionForDisp(disp, true);
            pulseAtMs = SystemClock.uptimeMillis();
            lastActivityMs = SystemClock.uptimeMillis();
        } else {
            lastPosByDisp.put(disp, new float[]{targetX, targetY});
        }
        HomeKeyDaemon.remoteActive = true;
        System.out.println("ptr toggle mode pkg=" + pkg + " disp=" + disp + " -> pointer=" + nowPointer);
        String tipMsg = (nowPointer ? "已切到模拟鼠标" : "已切回原生遥控") + (nowPointer == def ? "（自动默认）" : " · 已记住本应用偏好");
        forceBroadcastState(disp, nowPointer, tipMsg);
        syncCursorNow();
    }

    // ==================== 前台包与几何信息 ====================

    private void pollForeground() { pollForeground(false); }

    private void pollForeground(boolean force) {
        if (ModeController.isSystemQuiet()) return; // 模式切换静默期：禁止并发 dumpsys activity 争抢 WMS 锁
        long now = SystemClock.uptimeMillis();
        if (!force && now - lastFgPollMs < 400L) return;
        lastFgPollMs = now;
        Process p = null;
        Map<Integer, String> out = new HashMap<>();
        try {
            p = new ProcessBuilder("sh", "-c", "export PATH=/system/bin:/system_ext/bin:$PATH; dumpsys activity activities 2>/dev/null").start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"), 8192);
            int curDisp = -1;
            String line;
            while ((line = br.readLine()) != null) {
                Matcher dm = DISP_HDR_RE.matcher(line.trim());
                if (dm.find()) { curDisp = Integer.parseInt(dm.group(1)); continue; }
                if (curDisp >= 0 && !out.containsKey(curDisp) && line.contains("topResumedActivity=ActivityRecord{")) {
                    Matcher pm = TOP_PKG_RE.matcher(line);
                    if (pm.find()) out.put(curDisp, pm.group(1));
                }
            }
            br.close();
            p.destroyForcibly();
        } catch (Throwable t) {
            if (p != null) p.destroyForcibly();
        }
        if (!out.isEmpty()) {
            topPkgs.clear();
            topPkgs.putAll(out);
        }
    }

    private int[] screenSize(int dispId) {
        int w = dispId == 0 ? 3040 : 2560, h = dispId == 0 ? 1904 : 1440;
        try {
            Object info = getDisplayInfoMethod.invoke(dgmInstance, dispId);
            Field fw = info.getClass().getField("logicalWidth");
            Field fh = info.getClass().getField("logicalHeight");
            int lw = fw.getInt(info), lh = fh.getInt(info);
            if (lw > 0) w = lw;
            if (lh > 0) h = lh;
        } catch (Throwable ignored) { }
        return new int[]{w, h};
    }

    private void resetPositionForDisp(int dispId, boolean center) {
        int[] wh = screenSize(dispId);
        W = wh[0]; H = wh[1];
        float[] last = lastPosByDisp.get(dispId);
        if (center || last == null) {
            targetX = W * 0.5f; targetY = H * 0.44f;
        } else {
            targetX = clamp(last[0], 8f, W - 8f);
            targetY = clamp(last[1], 8f, H - 8f);
        }
        x = targetX; y = targetY;
        posInitialized = true;
        moveAnimRunning = false;
    }

    // ==================== 按键状态机入口（全部在 ptr 单线程执行） ====================

    private void doPointerKey(int rawCode, int value) {
        noteRemoteActivity(false);
        if (rawCode == 28) { // OK
            doOkKey(value);
            return;
        }
        if (rawCode == 103 || rawCode == 108 || rawCode == 105 || rawCode == 106) {
            handleDirKey(rawCode, value);
        }
    }

    private void doOkKey(int value) {
        if (value == 1) {
            if (okPressed) return;
            okPressed = true; okLongFired = false;
            lastActivityMs = SystemClock.uptimeMillis();
            if (okFuture != null) okFuture.cancel(false);
            okFuture = ptr.schedule(new Runnable() {
                @Override public void run() {
                    try {
                        if (!okPressed || okLongFired) return;
                        okLongFired = true;
                        if (sub == SUB_NORMAL) beginDrag();
                    } catch (Throwable t) { System.out.println("ptr okLong err " + t); }
                }
            }, OK_LONG_MS, TimeUnit.MILLISECONDS);
        } else if (value == 0) {
            if (!okPressed) return;
            okPressed = false;
            if (okFuture != null) { okFuture.cancel(false); okFuture = null; }
            lastActivityMs = SystemClock.uptimeMillis();
            if (okLongFired) { okLongFired = false; return; } // 进入拖动锁后的那次松手绝不放下
            if (sub == SUB_NORMAL) clickNow();
            else if (sub == SUB_DRAG) { endDrag("ok_drop", false); sub = SUB_NORMAL; notifyStateOnly(); }
            // SUB_SCROLL 锁定态 OK 禁用点击，防误触
        }
        // value==2 连发忽略，避免按住 OK 连点/连拖
        syncCursorNow();
    }

    private void doBackKey(int value) {
        if (value == 1) {
            if (backPressed) return;
            backPressed = true; backLongFired = false;
            backDownMs = SystemClock.uptimeMillis();
            if (backFuture != null) backFuture.cancel(false);
            backFuture = ptr.schedule(new Runnable() {
                @Override public void run() {
                    try {
                        if (!backPressed || backLongFired) return;
                        backLongFired = true;
                        doTogglePointerMode();
                    } catch (Throwable t) { System.out.println("ptr backLong err " + t); }
                }
            }, BACK_LONG_MS, TimeUnit.MILLISECONDS);
        } else if (value == 0) {
            if (!backPressed) return;
            backPressed = false;
            if (backFuture != null) { backFuture.cancel(false); backFuture = null; }
            if (backLongFired) { backLongFired = false; return; }
            long now = SystemClock.uptimeMillis();
            int target = HomeKeyDaemon.resolveKeyTargetDisplayId();
            // 指针态下短按返回：子模式先解锁/取消拖动；普通态才给 App 发标准 BACK
            if (isPointerOnDisp(target)) {
                if (sub == SUB_SCROLL) { exitScroll("back_unlock"); return; }
                if (sub == SUB_DRAG || dragging) { endDrag("back_cancel", true); sub = SUB_NORMAL; noteRemoteActivity(true); notifyStateOnly(); syncCursorNow(); return; }
            }
            // 普通态 / 原生态：发标准 KEYCODE_BACK 到目标屏（用真实遥控 deviceId 使桌面正常退出 touchMode）
            HomeKeyDaemon.injectKeyTo(target, android.view.KeyEvent.KEYCODE_BACK, backDownMs, now, android.view.KeyEvent.ACTION_DOWN, 0);
            HomeKeyDaemon.injectKeyTo(target, android.view.KeyEvent.KEYCODE_BACK, backDownMs, now, android.view.KeyEvent.ACTION_UP, 0);
            noteRemoteActivity(false);
            syncCursorNow();
        }
        // value==2 忽略
    }

    private void doToggleScroll() {
        if (!isPointerTarget()) return;
        noteRemoteActivity(false);
        if (sub == SUB_SCROLL) exitScroll("menu_toggle");
        else enterScroll();
        syncCursorNow();
    }

    private void handleDirKey(int rawCode, int value) {
        if (rawCode == 103) { if (value == 0) dU = false; else dU = true; }
        else if (rawCode == 108) { if (value == 0) dD = false; else dD = true; }
        else if (rawCode == 105) { if (value == 0) dL = false; else dL = true; }
        else if (rawCode == 106) { if (value == 0) dR = false; else dR = true; }

        if (sub == SUB_SCROLL) {
            if (rawCode == 103 || rawCode == 108) {
                int d = rawCode;
                if (value == 1) startVScroll(d);
                else if (value == 0 && scrollDir == d) scrollHeld = false; // 松手进入惯性滑行
            } else {
                if (value == 1) startHzScroll(rawCode);
                else if (value == 0) releaseHzScroll(rawCode);
            }
        } else if (value == 1) {
            // 按下立即执行首步（短按必动 1 步，不等定时器）；连步交给 frameTick 按按住时长触发
            stepMoveOnce(1.0f);
            dirPressStartMs = SystemClock.uptimeMillis();
            lastHoldStepMs = dirPressStartMs;
            holdRepeat = 0;
        }
        noteRemoteActivity(false);
    }

    private void stepMoveOnce(float factor) {
        float step = Math.max(24f, W / 72f);
        float vx = (dR ? 1f : 0f) - (dL ? 1f : 0f);
        float vy = (dD ? 1f : 0f) - (dU ? 1f : 0f);
        if (vx != 0f && vy != 0f) { vx *= 0.7071f; vy *= 0.7071f; }
        if (vx == 0f && vy == 0f) return;
        targetX = clamp(targetX + vx * step * factor, 6f, W - 6f);
        targetY = clamp(targetY + vy * step * factor, 6f, H - 6f);
        lastActivityMs = SystemClock.uptimeMillis();
    }

    // ==================== 点击 / 拖动 / 滚轮 / 横滑执行 ====================

    private void clickNow() {
        settlePointer();
        clickAtMs = SystemClock.uptimeMillis();
        lastActivityMs = clickAtMs;
        int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        long t0 = SystemClock.uptimeMillis();
        // 与旧版 mouseClick 一致：先 HOVER 再 DOWN/UP（SOURCE_MOUSE BUTTON_PRIMARY，deviceId=-1）
        injectMouse(disp, t0, t0, MotionEvent.ACTION_HOVER_MOVE, 0, x, y, 0f, 1); // async hover
        boolean ok1 = injectMouse(disp, t0, t0, MotionEvent.ACTION_DOWN, MotionEvent.BUTTON_PRIMARY, x, y, 0f, 0);
        SystemClock.sleep(18);
        long t2 = SystemClock.uptimeMillis();
        boolean ok2 = injectMouse(disp, t0, t2, MotionEvent.ACTION_UP, 0, x, y, 0f, 0);
        System.out.println("ptr click disp=" + disp + " at=" + (int) x + "," + (int) y + " r=" + ok1 + "/" + ok2);
        syncCursorNow();
    }

    private void beginDrag() {
        if (dragging) return;
        settlePointer();
        dragging = true;
        sub = SUB_DRAG;
        dragDownTime = SystemClock.uptimeMillis();
        touchDisp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        injectTouch(touchDisp, MotionEvent.ACTION_DOWN, dragDownTime, SystemClock.uptimeMillis(), x, y, 0);
        System.out.println("ptr beginDrag disp=" + touchDisp + " at=" + (int) x + "," + (int) y);
        lastActivityMs = dragDownTime;
        notifyStateOnly();
    }

    private void endDrag(String why, boolean cancel) {
        if (!dragging) { dragging = false; return; }
        int d = touchDisp > 0 || touchDisp == 0 ? touchDisp : HomeKeyDaemon.resolveKeyTargetDisplayId();
        long now = SystemClock.uptimeMillis();
        injectTouch(d, cancel ? MotionEvent.ACTION_CANCEL : MotionEvent.ACTION_UP, dragDownTime, now, x, y, 0);
        dragging = false;
        dragDownTime = 0L;
        touchDisp = -1;
        lastActivityMs = now;
        System.out.println("ptr endDrag why=" + why + " cancel=" + cancel + " disp=" + d);
        notifyStateOnly();
    }

    private void startVScroll(int rawDir) {
        // 与已有左右方向互斥：竖向按下先停横向手势
        if (hzActive || hzRestartPending || hzHeld) abortHz();
        int dir = rawDir;
        if (!scrollHeld || scrollDir != dir) scrollVel = SCROLL_START;
        scrollDir = dir;
        scrollHeld = true;
        scrollNextTickMs = 0L;
        lastActivityMs = SystemClock.uptimeMillis();
    }

    private void startHzScroll(int rawDir) {
        if (scrollDir >= 0 && (scrollDir == 103 || scrollDir == 108)) {
            scrollHeld = false; // 换横向时停止竖向滚轮
        }
        if (hzActive || hzRestartPending || (hzHeld && hzDir == rawDir)) {
            if (hzHeld && hzDir == rawDir) return; // 已在按同一方向
            abortHz();
        }
        hzDir = rawDir; hzHeld = true; hzRestartPending = false;
        hzSpeed = HZ_START_SPEED; hzDist = 0f;
        int[] wh = screenSize(HomeKeyDaemon.resolveKeyTargetDisplayId());
        hzY = clamp(y, wh[1] * 0.20f, wh[1] * 0.82f);
        hzBeginGesture(false);
        hzNextTickMs = 0L;
        lastActivityMs = SystemClock.uptimeMillis();
    }

    private void releaseHzScroll(int rawDir) {
        if (hzDir != rawDir || !hzHeld) return;
        hzHeld = false;
        int td = hzDisp >= 0 ? hzDisp : HomeKeyDaemon.resolveKeyTargetDisplayId();
        if (hzActive) {
            long now = SystemClock.uptimeMillis();
            if (hzDist < 32f) {
                float sign = hzDir == 106 ? -1f : 1f;
                hzX += sign * (32f - hzDist);
                hzDist = 32f;
                injectTouch(td, MotionEvent.ACTION_MOVE, hzDownTime, now, hzX, hzY, 1);
            }
            injectTouch(td, MotionEvent.ACTION_UP, hzDownTime, now, hzX, hzY, 0);
        }
        hzActive = false; hzRestartPending = false; hzDir = -1;
        lastActivityMs = SystemClock.uptimeMillis();
    }

    private void abortHz() {
        if (hzActive) {
            long now = SystemClock.uptimeMillis();
            int td = hzDisp >= 0 ? hzDisp : HomeKeyDaemon.resolveKeyTargetDisplayId();
            injectTouch(td, MotionEvent.ACTION_UP, hzDownTime, now, hzX, hzY, 0);
        }
        hzActive = false; hzHeld = false; hzRestartPending = false; hzDir = -1; hzDisp = -1;
    }

    private void hzBeginGesture(boolean keepSpeed) {
        int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        int[] wh = screenSize(disp);
        W = wh[0]; H = wh[1];
        boolean right = hzDir == 106;
        hzX = W * (right ? HZ_ANCHOR_HIGH : HZ_ANCHOR_LOW);
        hzY = clamp(hzY, H * 0.2f, H * 0.82f);
        if (!keepSpeed) hzSpeed = HZ_START_SPEED;
        hzDist = 0f;
        hzDownTime = SystemClock.uptimeMillis();
        hzActive = true;
        hzDisp = disp;
        injectTouch(disp, MotionEvent.ACTION_DOWN, hzDownTime, hzDownTime, hzX, hzY, 1);
    }

    private void enterScroll() {
        if (dragging) endDrag("enter_scroll", false);
        settlePointer();
        sub = SUB_SCROLL;
        okPressed = false; okLongFired = false;
        if (okFuture != null) { okFuture.cancel(false); okFuture = null; }
        scrollVel = 0f; scrollHeld = false; scrollDir = -1;
        noteRemoteActivity(true);
        System.out.println("ptr enter scroll lock");
        forceBroadcastState(HomeKeyDaemon.resolveKeyTargetDisplayId(), true, null);
    }

    private void exitScroll(String why) {
        abortHz();
        scrollHeld = false; scrollDir = -1; scrollVel = 0f;
        sub = SUB_NORMAL;
        noteRemoteActivity(true);
        System.out.println("ptr exit scroll lock why=" + why);
        forceBroadcastState(HomeKeyDaemon.resolveKeyTargetDisplayId(), true, null);
    }

    private void resetTransient(String why, boolean releaseTouch) {
        dU = dD = dL = dR = false; holdRepeat = 0;
        okPressed = false; okLongFired = false;
        if (okFuture != null) { okFuture.cancel(false); okFuture = null; }
        if (backFuture != null) { backFuture.cancel(false); backFuture = null; }
        backPressed = false; backLongFired = false;
        abortHz();
        scrollHeld = false; scrollDir = -1; scrollVel = 0f;
        if (dragging) {
            if (releaseTouch) endDrag(why, false);
            dragging = false; touchDisp = -1;
        }
        if (sub != SUB_NORMAL) sub = SUB_NORMAL;
        lastActivityMs = SystemClock.uptimeMillis();
        notifyStateOnly();
    }

    private void onPhysicalTouch() {
        // 手指触屏：立即释放鼠标遗留触点、隐藏光标与提示条
        if (dragging || hzActive) resetTransient("finger_touch", true);
        lastActivityMs = -100000L; // 强制使 5s 空闲条件不成立
        syncCursorNow();
    }

    // ==================== 16ms 主循环：移动插值、加速步进、滚轮、惯性、横滑、光标图层 ====================

    private void frameTick() {
        long now = SystemClock.uptimeMillis();
        // 1) 目标屏/前台包/屏幕尺寸跟踪
        int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        int[] wh = screenSize(disp);
        W = wh[0]; H = wh[1];
        String pkg = topPkgs.get(disp);
        if (disp != currentDisp || (pkg != null && !pkg.equals(currentPkg))) {
            if (currentDisp != -1 && disp != currentDisp) {
                // 操控屏切换：安全释放旧屏触点与临时子态
                resetTransient("control_disp_change", true);
            } else if (pkg != null && !pkg.equals(currentPkg) && currentPkg != null) {
                // 同屏切 App（例如按房子回桌面、App 内跳 Activity 同包则不变）：只记忆模式不记忆临时锁
                resetTransient("top_pkg_change", true);
            }
            currentDisp = disp; currentPkg = pkg;
            System.out.println("ptr target disp=" + disp + " pkg=" + pkg + " pointer=" + isPointerOnDisp(disp) + " defPtr=" + defaultPointerFor(pkg));
            if (!posInitialized || lastPosByDisp.get(disp) != null && (x < 0 || x > W || y < 0 || y > H)) {
                resetPositionForDisp(disp, lastPosByDisp.get(disp) == null);
            } else {
                targetX = clamp(targetX, 8f, W - 8f); targetY = clamp(targetY, 8f, H - 8f);
                x = clamp(x, 8f, W - 8f); y = clamp(y, 8f, H - 8f);
            }
        }
        if (x < 8 || x > W - 8 || y < 8 || y > H - 8) resetPositionForDisp(disp, true);

        // 光标可见条件：当前目标屏前台包是鼠标模式 + 遥控活跃 + (非空闲超时 或 拖动/滚轮进行中)
        boolean modeHere = isPointerOnDisp(disp);
        boolean activeNow = HomeKeyDaemon.remoteActive;
        boolean idleVisible = (now - lastActivityMs < POINTER_HIDE_MS) || dragging || (sub == SUB_SCROLL && (scrollHeld || scrollVel > SCROLL_MIN)) || hzActive;
        boolean wantShown = modeHere && activeNow && idleVisible && posInitialized;
        if (!modeHere || !activeNow || posInitialized) {
            // 保存最近位置供下次恢复
            lastPosByDisp.put(disp, new float[]{targetX, targetY});
        }

        // 2) 普通 / 拖动子态的方向步进（按下已立即走首步；按住 >220ms 后每 55ms 加速连步，16ms 插值平滑）
        boolean dirMoving = (dU || dD || dL || dR) && sub != SUB_SCROLL;
        if (dirMoving && modeHere) {
            if (dirPressStartMs > 0L && now - dirPressStartMs >= 220L && now - lastHoldStepMs >= 55L) {
                float factor = 1f + Math.min(holdRepeat, 10) * 0.15f;
                stepMoveOnce(factor);
                lastHoldStepMs = now;
                holdRepeat++;
            }
        } else if (!dirMoving) {
            holdRepeat = 0; dirPressStartMs = 0L;
        }

        // 3) 位置插值 + hover / 拖动 MOVE
        float dx = targetX - x, dy = targetY - y;
        if (Math.abs(dx) >= 0.45f || Math.abs(dy) >= 0.45f) {
            x += dx * POINTER_FOLLOW; y += dy * POINTER_FOLLOW;
            lastActivityMs = now;
            if (modeHere) {
                if (dragging) injectTouch(touchDisp >= 0 ? touchDisp : disp, MotionEvent.ACTION_MOVE, dragDownTime, now, x, y, 1);
                else injectMouse(disp, now, now, MotionEvent.ACTION_HOVER_MOVE, 0, x, y, 0f, 1);
            }
            wantShown = modeHere && activeNow;
        } else if (Math.abs(dx) + Math.abs(dy) > 0.001f) {
            x = targetX; y = targetY;
        }

        // 4) 滚动锁定：竖向滚轮（含惯性） + 横向分段横滑
        if (modeHere && sub == SUB_SCROLL) {
            if (scrollDir >= 0 && (scrollDir == 103 || scrollDir == 108)) {
                if (now >= scrollNextTickMs) {
                    if (scrollHeld) scrollVel = Math.min(SCROLL_MAX, scrollVel + SCROLL_ACC);
                    else {
                        scrollVel *= SCROLL_COAST;
                        if (scrollVel < SCROLL_MIN) { scrollVel = 0f; scrollDir = -1; }
                    }
                    if (scrollDir >= 0) {
                        float v = scrollDir == 103 ? scrollVel : -scrollVel;
                        injectMouse(disp, now, now, MotionEvent.ACTION_SCROLL, 0, x, y, v, 1);
                        lastActivityMs = now;
                        scrollNextTickMs = now + 16L;
                        wantShown = true;
                    }
                }
            }
            if (hzRestartPending) {
                hzRestartPending = false;
                hzBeginGesture(true);
                hzNextTickMs = now + 16L;
                wantShown = true;
            } else if (hzActive) {
                if (now >= hzNextTickMs) {
                    if (hzHeld) hzSpeed = Math.min(HZ_MAX_SPEED, hzSpeed + HZ_ACC * 0.016f);
                    float delta = hzSpeed * 0.016f;
                    boolean right = hzDir == 106;
                    float edge = right ? W * HZ_EDGE_LOW : W * HZ_EDGE_HIGH;
                    float nx = hzX + (right ? -delta : delta);
                    boolean hit = right ? nx <= edge : nx >= edge;
                    if (hit) nx = edge;
                    hzDist += Math.abs(nx - hzX); hzX = nx;
                    injectTouch(disp, MotionEvent.ACTION_MOVE, hzDownTime, now, hzX, hzY, 1);
                    lastActivityMs = now;
                    if (hit && hzHeld) {
                        injectTouch(disp, MotionEvent.ACTION_UP, hzDownTime, now, hzX, hzY, 0);
                        hzActive = false; hzRestartPending = true;
                    }
                    hzNextTickMs = now + 16L;
                    wantShown = true;
                }
            }
        }

        // 5) 同步光标图层位置 / 重绘
        boolean anim = (now - clickAtMs < CLICK_RIPPLE_MS) || (now - pulseAtMs < PULSE_RING_MS);
        if (!wantShown) {
            hideCursorLayer();
            lastCursorShown = false;
        } else if (!lastCursorShown || !cursorLayerShown || anim || sub != cursorLayerStyle || disp != cursorLayerDisp) {
            lastCursorShown = drawAndShowCursor(disp, anim, now);
        } else {
            updateCursorPositionOnly(disp);
        }

        // 6) 子状态/显隐状态变更时通知桌面更新情境提示条
        notifyStateIfChanged(disp, modeHere, activeNow);
    }

    private void settleOnlyTargetNear() { /* 滚轮位置用当前平滑坐标即可 */ }

    private void settlePointer() {
        if (Math.abs(targetX - x) > 0.01f || Math.abs(targetY - y) > 0.01f) {
            x = targetX; y = targetY;
            int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
            injectMouse(disp, SystemClock.uptimeMillis(), SystemClock.uptimeMillis(), MotionEvent.ACTION_HOVER_MOVE, 0, x, y, 0f, 1);
        }
        moveAnimRunning = false;
    }

    private boolean isPointerOnDisp(int disp) {
        return isPointerPkg(topPkgs.get(disp));
    }

    private void noteRemoteActivity(boolean forcePush) {
        long now = SystemClock.uptimeMillis();
        lastActivityMs = now;
    }

    private void notifyStateOnly() { int td = HomeKeyDaemon.resolveKeyTargetDisplayId(); notifyStateIfChanged(td, isPointerOnDisp(td), HomeKeyDaemon.remoteActive); }

    private void notifyStateIfChanged(int disp, boolean modeHere, boolean awake) {
        if (disp != lastSentDisp || modeHere != lastSentActive || awake != lastSentAwake || sub != lastSentSub) {
            forceBroadcastState(disp, modeHere, null);
        }
    }

    private void forceBroadcastState(int disp, boolean modeHere, String msg) {
        lastSentDisp = disp; lastSentActive = modeHere; lastSentAwake = HomeKeyDaemon.remoteActive; lastSentSub = sub;
        StringBuilder sb = new StringBuilder();
        sb.append("/system/bin/am broadcast -n com.y700.desk/.HomeKeyReceiver -a com.y700.desk.action.POINTER_STATE ")
          .append("--ei disp ").append(disp)
          .append(" --ez active ").append(modeHere)
          .append(" --ez awake ").append(HomeKeyDaemon.remoteActive)
          .append(" --ei sub ").append(sub);
        if (msg != null && !msg.isEmpty()) sb.append(" --es msg '").append(msg.replace("'", "")).append("'");
        sb.append(" >/dev/null 2>&1");
        HomeKeyDaemon.execAsync(sb.toString());
    }

    private void syncCursorAndBroadcast() {
        frameTick();
        syncCursorNow();
    }

    private void syncCursorNow() {
        long now = SystemClock.uptimeMillis();
        int disp = HomeKeyDaemon.resolveKeyTargetDisplayId();
        boolean modeHere = isPointerOnDisp(disp);
        boolean idleVisible = (now - lastActivityMs < POINTER_HIDE_MS) || dragging;
        boolean show = modeHere && HomeKeyDaemon.remoteActive && idleVisible && posInitialized;
        if (show) lastCursorShown = drawAndShowCursor(disp, (now - clickAtMs < CLICK_RIPPLE_MS) || (now - pulseAtMs < PULSE_RING_MS), now);
        else { hideCursorLayer(); lastCursorShown = false; }
        notifyStateIfChanged(disp, modeHere, HomeKeyDaemon.remoteActive);
    }

    // ==================== 注入实现 ====================

    private boolean injectMouse(int disp, long downTime, long eventTime, int action, int buttonState, float px, float py, float vScroll, int mode) {
        if (ModeController.isSystemQuiet()) return false;
        if (injectMethod == null || im == null || setDisplayMethod == null) return false;
        try {
            MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
            pp.id = 0; pp.toolType = MotionEvent.TOOL_TYPE_MOUSE;
            MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
            pc.x = px; pc.y = py; pc.pressure = 1f; pc.size = 1f;
            if (action == MotionEvent.ACTION_SCROLL) pc.setAxisValue(MotionEvent.AXIS_VSCROLL, vScroll);
            MotionEvent ev = MotionEvent.obtain(downTime, eventTime, action, 1,
                    new MotionEvent.PointerProperties[]{pp}, new MotionEvent.PointerCoords[]{pc},
                    0, buttonState, 1f, 1f, -1, 0, InputDevice.SOURCE_MOUSE, 0);
            setDisplayMethod.invoke(ev, disp);
            Object r = injectMethod.invoke(im, ev, mode);
            ev.recycle();
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            System.out.println("ptr injectMouse err " + t);
            return false;
        }
    }

    private boolean injectTouch(int disp, int action, long downTime, long eventTime, float px, float py, int mode) {
        if (ModeController.isSystemQuiet()) return false;
        if (injectMethod == null || im == null || setDisplayMethod == null) return false;
        try {
            long now = SystemClock.uptimeMillis();
            long et = mode == 1 ? now : eventTime; // 老项目 tprof=2：MOVE 异步且事件时间取注入时刻防 WebView 判定过期
            MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
            pp.id = 0; pp.toolType = MotionEvent.TOOL_TYPE_FINGER;
            MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
            pc.x = px; pc.y = py; pc.pressure = 1f; pc.size = 1f;
            MotionEvent ev = MotionEvent.obtain(downTime, et, action, 1,
                    new MotionEvent.PointerProperties[]{pp}, new MotionEvent.PointerCoords[]{pc},
                    0, 0, 1f, 1f, -1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
            setDisplayMethod.invoke(ev, disp);
            Object r = injectMethod.invoke(im, ev, mode);
            ev.recycle();
            return Boolean.TRUE.equals(r);
        } catch (Throwable t) {
            System.out.println("ptr injectTouch err " + t);
            return false;
        }
    }

    // ==================== SurfaceControl 纯几何光标（严禁 drawText） ====================
    // 线程模型：以下方法均在 ptr 单线程执行器内串行调用；SF 异常清理由 onSfLayerHandlesInvalidatedExternal 投递回 ptr 线程执行。

    static void onSfLayerHandlesInvalidatedExternal(final String why) {
        PointerEngine inst = get();
        inst.submit(new Runnable() {
            @Override public void run() {
                get().dropCursorHandlesLocal();
            }
        });
    }

    /** 本地丢弃光标图层句柄（绝不向 SF 发旧句柄事务）。仅在 ptr 线程调用。 */
    private void dropCursorHandlesLocal() {
        cursorLayerShown = false;
        lastCursorShown = false;
        cursorSc = null;
        cursorLayerDisp = -999;
        cursorLayerStyle = -1;
        if (cursorSurface != null) {
            try { cursorSurface.release(); } catch (Throwable ignored) { }
            cursorSurface = null;
        }
    }

    private float cursorScale() {
        return Math.max(1.05f, Math.min(1.85f, W / 1920f));
    }

    private boolean ensureCursorLayer() {
        if (cursorSc != null && cursorSurface != null) return true;
        if (!HomeKeyDaemon.isLayerGraphicsSafe()) return false;
        try {
            Class<?> bCls = Class.forName("android.view.SurfaceControl$Builder");
            Object builder = bCls.getConstructor().newInstance();
            bCls.getMethod("setName", String.class).invoke(builder, "y700_pointer_cursor");
            bCls.getMethod("setBufferSize", int.class, int.class).invoke(builder, BUF, BUF);
            bCls.getMethod("setFormat", int.class).invoke(builder, PixelFormat.RGBA_8888);
            bCls.getMethod("setOpaque", boolean.class).invoke(builder, false);
            Object sc = bCls.getMethod("build").invoke(builder);
            Constructor<Surface> scC = Surface.class.getConstructor(Class.forName("android.view.SurfaceControl"));
            scC.setAccessible(true);
            Surface s = scC.newInstance(sc);
            cursorSc = sc;
            cursorSurface = s;
            cursorLayerShown = false;
            cursorLayerStyle = -1;
            cursorLayerDisp = -999;
            return true;
        } catch (Throwable t) {
            HomeKeyDaemon.noteLayerFailure("ensureCursorLayer", t);
            return false;
        }
    }

    private boolean drawAndShowCursor(int disp, boolean anim, long now) {
        if (!HomeKeyDaemon.isLayerGraphicsSafe()) return false;
        if (!ensureCursorLayer() || cursorSc == null || cursorSurface == null) return false;
        // 仅在需要重绘状态/动画/换屏时重画缓冲
        boolean needDraw = anim || disp != cursorLayerDisp || cursorLayerStyle != sub || !cursorLayerShown;
        if (needDraw) {
            if (!drawCursorBitmap(disp, now)) return false;
            cursorLayerDisp = disp;
            cursorLayerStyle = sub;
        }
        float k = cursorScale();
        float px = x - TIP_BX, py = y - TIP_BY;
        int layerStack = HomeKeyDaemon.getLayerStack(disp);
        try {
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getConstructor().newInstance();
            Class<?> scClass = Class.forName("android.view.SurfaceControl");
            txCls.getMethod("setLayerStack", scClass, int.class).invoke(tx, cursorSc, layerStack);
            txCls.getMethod("setPosition", scClass, float.class, float.class).invoke(tx, cursorSc, px, py);
            txCls.getMethod("setLayer", scClass, int.class).invoke(tx, cursorSc, 2000001);
            txCls.getMethod("show", scClass).invoke(tx, cursorSc);
            txCls.getMethod("apply").invoke(tx);
            cursorLayerShown = true;
            lastAppliedCursorX = px; lastAppliedCursorY = py; lastAppliedLayerStack = layerStack;
            return true;
        } catch (Throwable t) {
            cursorLayerShown = false;
            HomeKeyDaemon.noteLayerFailure("drawAndShowCursor", t);
            return false;
        }
    }

    private float lastAppliedCursorX = -99999f, lastAppliedCursorY = -99999f;
    private int lastAppliedLayerStack = Integer.MIN_VALUE;

    private void updateCursorPositionOnly(int disp) {
        if (!cursorLayerShown || cursorSc == null || cursorLayerDisp != disp) return;
        if (!HomeKeyDaemon.isLayerGraphicsSafe()) return;
        float px = x - TIP_BX, py = y - TIP_BY;
        int layerStack = HomeKeyDaemon.getLayerStack(disp);
        // 幂等保护：位置与 layerStack 都没变就不发事务（把静止时的 60Hz 空转变事务降为 0）
        if (Math.abs(px - lastAppliedCursorX) < 0.05f && Math.abs(py - lastAppliedCursorY) < 0.05f && layerStack == lastAppliedLayerStack) return;
        try {
            Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
            Object tx = txCls.getConstructor().newInstance();
            Class<?> scClass = Class.forName("android.view.SurfaceControl");
            txCls.getMethod("setLayerStack", scClass, int.class).invoke(tx, cursorSc, layerStack);
            txCls.getMethod("setPosition", scClass, float.class, float.class).invoke(tx, cursorSc, px, py);
            txCls.getMethod("setLayer", scClass, int.class).invoke(tx, cursorSc, 2000001);
            txCls.getMethod("show", scClass).invoke(tx, cursorSc);
            txCls.getMethod("apply").invoke(tx);
            lastAppliedCursorX = px; lastAppliedCursorY = py; lastAppliedLayerStack = layerStack;
        } catch (Throwable t) {
            HomeKeyDaemon.noteLayerFailure("updateCursorPositionOnly", t);
        }
    }

    private void hideCursorLayer() {
        if (!cursorLayerShown || cursorSc == null) { cursorLayerShown = false; return; }
        if (HomeKeyDaemon.isLayerGraphicsSafe()) {
            try {
                Class<?> txCls = Class.forName("android.view.SurfaceControl$Transaction");
                Object tx = txCls.getConstructor().newInstance();
                txCls.getMethod("hide", Class.forName("android.view.SurfaceControl")).invoke(tx, cursorSc);
                txCls.getMethod("apply").invoke(tx);
            } catch (Throwable t) {
                HomeKeyDaemon.noteLayerFailure("hideCursorLayer", t);
            }
        }
        // 无论是 SF 死亡期还是正常期，本地都清 shown 状态；若 SF 异常回调已清 cursorSc 也不报错
        cursorLayerShown = false;
    }

    private boolean drawCursorBitmap(int disp, long now) {
        float s = cursorScale();
        Throwable lastErr = null;
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                if (!HomeKeyDaemon.isLayerGraphicsSafe()) return false;
                Canvas c = cursorSurface.lockCanvas(null);
                if (c == null) { Thread.sleep(20); continue; }
                c.drawColor(0, PorterDuff.Mode.CLEAR);

                int fillColor = sub == SUB_SCROLL ? 0xFF0D9488 : (sub == SUB_DRAG ? 0xFFF59E0B : 0xFF2B6BFF);
                float cx = TIP_BX, cy = TIP_BY;

                // 点击水波纹（双圈扩散，以尖端为中心）
                float sinceClick = now - clickAtMs;
                if (sinceClick >= 0f && sinceClick < CLICK_RIPPLE_MS) {
                    float p = sinceClick / CLICK_RIPPLE_MS;
                    int alpha = (int) (200 * (1f - p));
                    Paint rp = new Paint(Paint.ANTI_ALIAS_FLAG);
                    rp.setStyle(Paint.Style.STROKE); rp.setStrokeWidth(3.5f);
                    rp.setColor((alpha << 24) | (fillColor & 0x00FFFFFF));
                    c.drawCircle(cx, cy, (18f + p * 62f), rp);
                    Paint rp2 = new Paint(rp);
                    rp2.setStrokeWidth(2f); rp2.setColor((Math.min(120, alpha) << 24) | (fillColor & 0x00FFFFFF));
                    c.drawCircle(cx, cy, (8f + p * 36f), rp2);
                    Paint rf = new Paint(Paint.ANTI_ALIAS_FLAG);
                    rf.setColor((int) (36 * (1f - p)) << 24 | (fillColor & 0x00FFFFFF));
                    c.drawCircle(cx, cy, (12f + p * 42f), rf);
                }

                // 模式切换 / 状态切换脉冲光环（让用户在全屏监视等第三方 App 上也能立刻确认切换生效）
                float sincePulse = now - pulseAtMs;
                if (sincePulse >= 0f && sincePulse < PULSE_RING_MS) {
                    float p = sincePulse / PULSE_RING_MS;
                    int alpha = (int) (220 * (1f - p));
                    Paint pp = new Paint(Paint.ANTI_ALIAS_FLAG);
                    pp.setStyle(Paint.Style.STROKE); pp.setStrokeWidth(4f);
                    pp.setColor((alpha << 24) | (fillColor & 0x00FFFFFF));
                    c.drawCircle(cx, cy, 20f + p * 56f, pp);
                }

                c.save();
                c.translate(cx, cy);
                c.scale(s, s);

                // 经典 7 顶点箭头（尖端原点 0,0）
                Path arrow = new Path();
                arrow.moveTo(0f, 0f);
                arrow.lineTo(0f, 43f);
                arrow.lineTo(11f, 33f);
                arrow.lineTo(20f, 54f);
                arrow.lineTo(28f, 50f);
                arrow.lineTo(19f, 29f);
                arrow.lineTo(34f, 29f);
                arrow.close();

                Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
                p.setStyle(Paint.Style.STROKE); p.setStrokeJoin(Paint.Join.ROUND); p.setStrokeCap(Paint.Cap.ROUND);
                // 外圈白色光晕 + 内圈深墨蓝描边，深浅背景都高对比
                p.setStrokeWidth(11f); p.setColor(0xF2FFFFFF); c.drawPath(arrow, p);
                p.setStrokeWidth(6f); p.setColor(0xFF10203E); c.drawPath(arrow, p);

                p.setStyle(Paint.Style.FILL); p.setColor(fillColor); c.drawPath(arrow, p);
                p.setStrokeWidth(1.6f); p.setStyle(Paint.Style.STROKE); p.setColor(fillColor); c.drawPath(arrow, p);

                // 左上高光细线增强立体感
                Path gloss = new Path();
                gloss.moveTo(3.5f, 5f); gloss.lineTo(3.5f, 33f);
                p.setStrokeWidth(2.2f); p.setColor(0x88FFFFFF); c.drawPath(gloss, p);

                // 右下角状态小圆牌（纯几何，不用字体）
                if (sub != SUB_NORMAL) {
                    float bx = 29f, by = 46f, br = 14.5f;
                    c.drawCircle(bx, by, br + 3f, ThemePaint.white(0xFF10203E)); // 外描边底
                    c.drawCircle(bx, by, br + 1.5f, ThemePaint.white(Color.WHITE));
                    c.drawCircle(bx, by, br, ThemePaint.white(fillColor));
                    if (sub == SUB_SCROLL) {
                        // 上下双箭头（滚动）
                        Paint wp = new Paint(Paint.ANTI_ALIAS_FLAG);
                        wp.setColor(Color.WHITE); wp.setStyle(Paint.Style.STROKE); wp.setStrokeWidth(2.4f);
                        wp.setStrokeCap(Paint.Cap.ROUND); wp.setStrokeJoin(Paint.Join.ROUND);
                        Path u = new Path(); u.moveTo(bx - 4.5f, by - 3.5f); u.lineTo(bx, by - 8f); u.lineTo(bx + 4.5f, by - 3.5f);
                        Path dn = new Path(); dn.moveTo(bx - 4.5f, by + 3.5f); dn.lineTo(bx, by + 8f); dn.lineTo(bx + 4.5f, by + 3.5f);
                        c.drawPath(u, wp); c.drawPath(dn, wp);
                    } else {
                        // 抓手/拖块（圆角方块+白色抓手横杠）
                        c.drawRoundRect(new RectF(bx - 6f, by - 6f, bx + 6f, by + 6f), 2.5f, 2.5f, ThemePaint.white(Color.WHITE));
                        Paint op = new Paint(Paint.ANTI_ALIAS_FLAG); op.setColor(fillColor); op.setStrokeWidth(2f);
                        c.drawLine(bx - 3f, by - 2f, bx + 3f, by - 2f, op);
                        c.drawLine(bx - 3f, by + 2f, bx + 3f, by + 2f, op);
                    }
                }
                c.restore();
                cursorSurface.unlockCanvasAndPost(c);
                return true;
            } catch (Throwable t) {
                lastErr = t;
                try { Thread.sleep(20); } catch (Throwable ignored) { }
            }
        }
        if (lastErr != null) HomeKeyDaemon.noteLayerFailure("drawCursorBitmap", lastErr);
        else HomeKeyDaemon.noteLayerFailure("drawCursorBitmap lockCanvas null x3", new IllegalStateException("lockCanvas null"));
        return false;
    }

    static class ThemePaint {
        static Paint white(int color) {
            Paint p = new Paint(Paint.ANTI_ALIAS_FLAG); p.setColor(color); return p;
        }
    }

    private static float clamp(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
}
