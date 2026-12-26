package com.y700.desk;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 电源与旁路充电共享状态（App 侧缓存 + 后台 root 采集，主页状态行 / 设置弹窗 / 任务栏共用同一份事实）。
 * - 充电/插电源/温度基线：粘性广播 ACTION_BATTERY_CHANGED（无 root 也可用）；
 * - 权威旁路状态：root `dumpsys zuibattery` 的 `Battery bypass status:`（老项目 Injector 已验证口径）；
 * - 旁路开关：root `app_process` 调 TaskbarOps bypass → ZuiBatteryManager.setBypassChargingStatus（游戏助手同接口）；
 * - 功耗估算：充电器输入功率 = usb voltage_now(µV) × current_now(µA)；电池功率 = |battery current_now| × battery voltage_now。
 */
final class PowerMonitor {
    static final class Snap {
        int level = -1;
        boolean plugged;
        boolean charging;
        boolean bypass;
        boolean bypassKnown;
        int maintStopLevel; // 电池保养限充阈值（0=未开启限充停充，如 80；<0=开启但阈值未知）
        float tempC = Float.NaN;
        float inputW = -1f;
        float batteryW = -1f;
        long atMs;
    }

    interface BypassCallback {
        void onDone(boolean ok, boolean actualBypassOn);
    }

    private static final Handler MAIN = new Handler(Looper.getMainLooper());
    private static final ExecutorService BG = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "y700-power"); t.setDaemon(true); return t;
    });
    private static volatile Snap CUR = new Snap();
    private static volatile boolean queued = false;
    private static volatile long lastEnqMs = 0L;
    static volatile boolean bypassPending = false;

    private PowerMonitor() { }

    static Snap peek() { return CUR; }

    static Snap get(Context ctx) {
        long now = SystemClock.uptimeMillis();
        if (now - CUR.atMs > 2500L) refreshAsync(ctx);
        return CUR;
    }

    static void refreshAsync(Context ctx) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        long now = SystemClock.uptimeMillis();
        synchronized (PowerMonitor.class) {
            if (queued || now - lastEnqMs < 900L) return;
            queued = true;
            lastEnqMs = now;
        }
        BG.execute(new Runnable() {
            @Override public void run() {
                try {
                    collectNowLocked(app);
                } catch (Throwable ignored) {
                } finally {
                    synchronized (PowerMonitor.class) { queued = false; }
                }
            }
        });
    }

    static void collectNowLocked(Context ctx) {
        Snap s = new Snap();
        s.atMs = SystemClock.uptimeMillis();
        try {
            Intent st = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (st != null) {
                int lv = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = st.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lv >= 0 && sc > 0) s.level = Math.round(lv * 100f / sc);
                int temp = st.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (temp != Integer.MIN_VALUE) s.tempC = temp / 10f;
                int status = st.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                int plug = st.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                s.plugged = plug != 0;
                s.charging = status == BatteryManager.BATTERY_STATUS_CHARGING;
            }
        } catch (Throwable ignored) { }

        String cmd = "export PATH=/system/bin:/system_ext/bin:$PATH; "
                + "echo @@D; dumpsys zuibattery 2>/dev/null | grep -E 'AC powered|USB powered|level:|status:|Battery bypass status|Battery StopCharging Status'; "
                + "echo @@U; cat /sys/class/power_supply/usb/online /sys/class/power_supply/usb/voltage_now /sys/class/power_supply/usb/current_now 2>/dev/null; "
                + "echo @@B; cat /sys/class/power_supply/battery/current_now /sys/class/power_supply/battery/voltage_now 2>/dev/null";
        RootExec.Result r = RootExec.run(cmd, 4000);
        String out = r.out == null ? "" : r.out;
        String dSec = section(out, "@@D", "@@U");
        String uSec = section(out, "@@U", "@@B");
        String bSec = section(out, "@@B", null);
        if (dSec.length() > 0) {
            for (String raw : dSec.split("\n")) {
                String l = raw.trim();
                if (l.startsWith("AC powered:")) {
                    boolean ac = l.toLowerCase(java.util.Locale.US).endsWith("true");
                    s.plugged = s.plugged || ac;
                } else if (l.startsWith("USB powered:")) {
                    if (l.toLowerCase(java.util.Locale.US).endsWith("true")) s.plugged = true;
                } else if (l.startsWith("status:")) {
                    try { s.charging = Integer.parseInt(l.substring(7).trim()) == 2; } catch (Throwable ignored) { }
                } else if (l.startsWith("Battery bypass status:")) {
                    String v = l.substring("Battery bypass status:".length()).trim().toLowerCase(java.util.Locale.US);
                    if (v.startsWith("true") || v.startsWith("false")) {
                        s.bypass = v.startsWith("true");
                        s.bypassKnown = true;
                    }
                } else if (l.startsWith("Battery StopCharging Status:")) {
                    s.maintStopLevel = parseMaintStopLevel(l);
                }
            }
        }
        // @@U: online / voltage_now(µV) / current_now(µA)
        String[] uv = nonEmptyLines(uSec);
        if (uv.length >= 3) {
            try {
                long on = Long.parseLong(uv[0]);
                double v = Double.parseDouble(uv[1]), i = Double.parseDouble(uv[2]);
                if (on == 1L && v > 1000000d) {
                    s.inputW = (float) (v * Math.abs(i) / 1e12d);
                    s.plugged = true;
                }
            } catch (Throwable ignored) { }
        }
        // @@B: battery current_now(µA) / voltage_now(µV)
        String[] bv = nonEmptyLines(bSec);
        if (bv.length >= 2) {
            try {
                double i = Double.parseDouble(bv[0]), v = Double.parseDouble(bv[1]);
                if (v > 1000000d) s.batteryW = (float) (Math.abs(i) * v / 1e12d);
            } catch (Throwable ignored) { }
        }
        if (s.level < 0) s.level = CUR.level;
        CUR = s;
    }

    /** 同步切换旁路并校验权威状态（后台线程调用）。 */
    static boolean setBypassSync(Context ctx, boolean target) {
        try {
            synchronized (PowerMonitor.class) {
                bypassPending = true;
                try {
                    TaskbarOps.setBypassCharging(ctx, target);
                    Thread.sleep(700L);
                    collectNowLocked(ctx);
                    for (int i = 0; i < 2 && (CUR.bypassKnown && CUR.bypass != target || !CUR.bypassKnown); i++) {
                        Thread.sleep(700L);
                        collectNowLocked(ctx);
                    }
                    boolean ok = CUR.bypassKnown && CUR.bypass == target;
                    if (ok) Store.sp(ctx.getApplicationContext()).edit().putBoolean("bypass_on", target).apply();
                    return ok;
                } finally {
                    bypassPending = false;
                }
            }
        } catch (Throwable t) {
            return false;
        }
    }

    static void setBypassAsync(final Context ctx, final boolean target, final BypassCallback cb) {
        final Context app = ctx.getApplicationContext();
        BG.execute(new Runnable() {
            @Override public void run() {
                final boolean ok = setBypassSync(app, target);
                MAIN.post(new Runnable() {
                    @Override public void run() {
                        if (cb != null) cb.onDone(ok, CUR.bypass);
                    }
                });
            }
        });
    }

    /** 保养限充开启时返回阈值百分比（如 80），未开启返回 0。 */
    static int parseMaintStopLevel(String line) {
        if (line == null) return 0;
        int idx = line.indexOf("Battery StopCharging Status:");
        if (idx < 0) return 0;
        String v = line.substring(idx + "Battery StopCharging Status:".length()).trim().toLowerCase(java.util.Locale.US);
        if (!v.startsWith("true")) return 0;
        int li = v.indexOf("l:");
        if (li < 0) return -1;
        StringBuilder num = new StringBuilder();
        for (int i = li + 2; i < v.length(); i++) {
            char ch = v.charAt(i);
            if (ch >= '0' && ch <= '9') num.append(ch); else if (num.length() > 0) break;
        }
        try { return Integer.parseInt(num.toString()); } catch (Throwable t) { return -1; }
    }

    /**
     * 统一的电池充/停充状态文案（「插电未充」区分：旁路直供 / 保养限充停充 / 普通停充）：
     * - 旁路开启且插电：电源绕过电池直供主板，电池不进电是正常的 →「旁路直供」；
     * - 电池保养限充开启停充 →「限充XX%」（阈值未知则「保养停充」）。
     */
    static String chargeStatusText(boolean plugged, boolean charging, boolean bypass, int maintStopLevel) {
        if (plugged && bypass) return "旁路直供";
        if (charging) return "充电中";
        if (plugged && maintStopLevel != 0) return maintStopLevel > 0 ? "限充" + maintStopLevel + "%" : "保养停充";
        if (plugged) return "插电未充";
        return "未充电";
    }

    private static String[] nonEmptyLines(String s) {
        if (s == null) return new String[0];
        java.util.ArrayList<String> list = new java.util.ArrayList<>();
        for (String raw : s.split("\n")) {
            String t = raw.trim();
            if (!t.isEmpty()) list.add(t);
        }
        return list.toArray(new String[0]);
    }

    private static String section(String out, String startMarker, String endMarker) {
        int i = out.indexOf(startMarker);
        if (i < 0) return "";
        int start = i + startMarker.length();
        int end = out.length();
        if (endMarker != null) {
            int j = out.indexOf(endMarker, start);
            if (j >= 0) end = j;
        }
        return out.substring(start, end);
    }
}
