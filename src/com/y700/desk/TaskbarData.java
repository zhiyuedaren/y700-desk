package com.y700.desk;

import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.os.BatteryManager;
import android.os.StatFs;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 任务栏数据采集：运行中任务列表（root 解析 `am stack list` + `ps` + /proc）与简易系统资源占用
 * （CPU / GPU / 内存 / 存储 / 电池温度）。
 *
 * 关键事实（2026-12-25 真机实测）：
 * - `am stack list` 输出 RootTask（含 displayId）与其下 taskId=xxx: pkg/cls ... visible=true/false ... topActivity=...，
 *   原生顺序即每屏从上到下；ZUI 的 am 不支持 task remove/move-to-front，所以关闭任务走 app_process 反射
 *   ActivityTaskManager.removeTask（见 TaskbarOps），置前走 ActivityManager.moveTaskToFront。
 * - GPU 占用：`/sys/class/kgsl/kgsl-3d0/gpu_busy_percentage`（"1 %"）、`gpuclk` / `max_gpuclk`（Hz）。
 * - 普通 App 读不到其它进程 /proc/<pid>/stat|status，所以任务的内存（ps RSS）与 CPU ticks 都随 root 命令一并采集。
 */
final class TaskbarData {
    static final class TaskItem {
        int taskId;
        int displayId;
        int pid;
        String pkg;       // 任务包名（topActivity 所属包，缺省用 base 包）
        String basePkg;   // 任务 baseIntent 包
        String baseCls;   // am stack list 的 taskId= 后组件（baseIntent 入口，用于跨屏重新投放）
        String cls;       // topActivity 类名
        String label;
        String page;      // 当前页面（topActivity 简单类名）
        boolean foreground; // 是否当前前台（本屏最上层可见的用户应用）
        long rssKb;
        long ticks = -1;  // 最近一次采样的 utime+stime
        float cpuPct;
        String comp() { return (basePkg != null ? basePkg : pkg) + "/" + baseCls; }
    }

    static final class Snapshot {
        long atMs;
        List<TaskItem> tasks = new ArrayList<>();
        float cpuPct;
        int gpuPct = -1;
        int gpuMhz, gpuMaxMhz;
        int cores = 8;
        long memUsedKb, memTotalKb;
        long storageUsed, storageTotal;
        int batteryPct = -1;
        float batteryTemp = Float.NaN;
        boolean charging;
        boolean plugged;
        boolean bypass, bypassKnown;
        int maintStopLevel;
        float inputW = -1f, batteryW = -1f;
    }

    private static final String CMD_GPU_STAT =
            "export PATH=/system/bin:/system_ext/bin:$PATH; echo '@@GPU'; "
                    + "cat /sys/class/kgsl/kgsl-3d0/gpu_busy_percentage 2>/dev/null; echo; "
                    + "cat /sys/class/kgsl/kgsl-3d0/gpuclk 2>/dev/null; echo; "
                    + "cat /sys/class/kgsl/kgsl-3d0/max_gpuclk 2>/dev/null; echo; "
                    + "echo '@@STAT'; head -1 /proc/stat; echo '@@MEM'; "
                    + "grep -E 'MemTotal|MemAvailable' /proc/meminfo 2>/dev/null; "
                    + "echo '@@PWR'; dumpsys zuibattery 2>/dev/null | grep -E 'Battery bypass status|AC powered|USB powered|Battery StopCharging Status'; "
                    + "echo '@@USB'; cat /sys/class/power_supply/usb/online /sys/class/power_supply/usb/voltage_now /sys/class/power_supply/usb/current_now /sys/class/power_supply/battery/current_now /sys/class/power_supply/battery/voltage_now 2>/dev/null";

    private static final Pattern ROOT_RE = Pattern.compile("^RootTask\\s+id=\\d+.*?displayId=(\\d+)");
    private static final Pattern TASK_RE = Pattern.compile(
            "^taskId=(\\d+):\\s+([A-Za-z0-9_.]+)/(\\S+)\\s+bounds=.*?\\bvisible=(true|false)(.*)$");
    private static final Pattern TOP_RE = Pattern.compile(
            "topActivity=ComponentInfo\\{([A-Za-z0-9_.]+)/([^}]+)\\}");
    private static final Pattern PS_RE = Pattern.compile("^\\s*(\\d+)\\s+(\\d+)\\s+(\\S+)\\s*$");

    // 仅采集线程读写
    private static long lastCpuTotal = -1, lastCpuIdle = -1;
    private static final Map<Integer, Long> pidTicks = new HashMap<>();

    private TaskbarData() { }

    static Snapshot collect(Context ctx, int curDisplayId) {
        Snapshot s = new Snapshot();
        s.atMs = System.currentTimeMillis();
        s.cores = Math.max(1, Runtime.getRuntime().availableProcessors());
        collectLocal(ctx, s);

        // 1) 任务列表（单独一次 root，避免与 ps 等大输出合并后超过 RootExec 32K 缓冲被截断）
        RootExec.Result r0 = RootExec.run("export PATH=/system/bin:/system_ext/bin:$PATH; am stack list 2>/dev/null", 3500);
        s.tasks = parseStackList(ctx, r0.out == null ? "" : r0.out);

        // 2) 任务主进程 pid（pidof）+ GPU + /proc/stat + /proc/meminfo
        StringBuilder pkgs = new StringBuilder();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (TaskItem t : s.tasks) {
            String p = t.basePkg != null ? t.basePkg : t.pkg;
            if (p != null && seen.add(p)) pkgs.append(' ').append(p);
        }
        String cmdB = "echo '@@P'; for p in" + (pkgs.length() == 0 ? " __none__" : pkgs)
                + "; do echo \"P $p $(pidof $p 2>/dev/null)\"; done; " + CMD_GPU_STAT;
        RootExec.Result r = RootExec.run(cmdB, 3500);
        String out = r.out == null ? "" : r.out;
        String pPart = section(out, "@@P", "@@GPU");
        String gpuPart = section(out, "@@GPU", "@@STAT");
        String statPart = section(out, "@@STAT", "@@MEM");
        String memPart = section(out, "@@MEM", "@@PWR");
        String pwrPart = section(out, "@@PWR", "@@USB");
        String usbPart = section(out, "@@USB", null);

        Map<String, Integer> pkgPid = new HashMap<>();
        for (String raw : pPart.split("\n")) {
            String line = raw.trim();
            if (!line.startsWith("P ")) continue;
            String[] ps = line.split("\\s+");
            if (ps.length < 3) continue;
            try { pkgPid.put(ps[1], Integer.parseInt(ps[2])); } catch (Throwable ignored) { }
        }
        for (TaskItem t : s.tasks) {
            Integer pid = pkgPid.get(t.basePkg);
            if (pid == null) pid = pkgPid.get(t.pkg);
            if (pid != null) t.pid = pid;
        }

        // 全局 CPU
        long deltaTotal = parseCpuStat(statPart, s);

        // 3) 单任务 RSS 与 CPU ticks（root 读 /proc/<pid>/status|stat 第 14/15 字段）
        Map<Integer, Long> nowTicks = new HashMap<>();
        StringBuilder pids = new StringBuilder();
        java.util.Set<Integer> seenPid = new java.util.HashSet<>();
        for (TaskItem t : s.tasks) {
            if (t.pid > 0 && seenPid.add(t.pid)) pids.append(' ').append(t.pid);
        }
        if (pids.length() > 0) {
            String cmdC = "export PATH=/system/bin:/system_ext/bin:$PATH; for p in" + pids
                    + "; do echo \"S $p $(awk '/VmRSS/{print $2}' /proc/$p/status 2>/dev/null) "
                    + "$(sed 's/^.*) //' /proc/$p/stat 2>/dev/null | awk '{print $12, $13}')\"; done";
            RootExec.Result tr = RootExec.run(cmdC, 2500);
            if (tr.out != null) {
                for (String line : tr.out.split("\n")) {
                    String[] ps = line.trim().split("\\s+");
                    if (ps.length < 2 || !"S".equals(ps[0])) continue;
                    try {
                        int pid = Integer.parseInt(ps[1]);
                        if (ps.length >= 3) {
                            long rss = Long.parseLong(ps[2]);
                            for (TaskItem t : s.tasks) if (t.pid == pid) t.rssKb = rss;
                        }
                        if (ps.length >= 5) {
                            long ut = Long.parseLong(ps[3]), st = Long.parseLong(ps[4]);
                            nowTicks.put(pid, ut + st);
                        }
                    } catch (Throwable ignored) { }
                }
            }
        }
        for (TaskItem t : s.tasks) {
            if (t.pid <= 0) continue;
            Long cur = nowTicks.get(t.pid);
            if (cur == null) continue;
            Long prev = pidTicks.get(t.pid);
            if (prev != null && deltaTotal > 0) {
                long dt = cur - prev;
                if (dt > 0) t.cpuPct = clampPct(dt * 100f / deltaTotal);
            }
            t.ticks = cur;
        }
        if (!nowTicks.isEmpty()) {
            pidTicks.clear();
            pidTicks.putAll(nowTicks);
        }

        // GPU
        parseGpu(gpuPart, s);

        // 旁路与输入/电池功率
        for (String raw : pwrPart.split("\n")) {
            String l = raw.trim();
            if (l.startsWith("Battery bypass status:")) {
                String v = l.substring(l.indexOf(':') + 1).trim().toLowerCase(java.util.Locale.US);
                if (v.startsWith("true") || v.startsWith("false")) { s.bypass = v.startsWith("true"); s.bypassKnown = true; }
            } else if (l.startsWith("AC powered:") && l.toLowerCase(java.util.Locale.US).endsWith("true")) s.plugged = true;
            else if (l.startsWith("Battery StopCharging Status:")) s.maintStopLevel = PowerMonitor.parseMaintStopLevel(l);
        }
        String[] uv = new String[8];
        int ui = 0;
        for (String raw : usbPart.split("\n")) { String t = raw.trim(); if (!t.isEmpty() && ui < uv.length) uv[ui++] = t; }
        if (ui >= 3) {
            try {
                if (Long.parseLong(uv[0]) == 1L) {
                    double v = Double.parseDouble(uv[1]), i = Double.parseDouble(uv[2]);
                    if (v > 1000000d) { s.inputW = (float) (v * Math.abs(i) / 1e12d); s.plugged = true; }
                }
                if (ui >= 5) {
                    double bi = Double.parseDouble(uv[3]), bv = Double.parseDouble(uv[4]);
                    if (bv > 1000000d) s.batteryW = (float) (Math.abs(bi) * bv / 1e12d);
                }
            } catch (Throwable ignored) { }
        }

        // 内存
        for (String line : memPart.split("\n")) {
            String[] ps = line.trim().split("\\s+");
            if (ps.length < 2) continue;
            try {
                if (ps[0].startsWith("MemTotal")) s.memTotalKb = Long.parseLong(ps[1]);
                else if (ps[0].startsWith("MemAvailable")) s.memUsedKb = s.memTotalKb - Long.parseLong(ps[1]);
            } catch (Throwable ignored) { }
        }
        if (s.memUsedKb < 0) s.memUsedKb = 0;

        // 排序：当前操控屏优先、前台优先，其余保持 am stack list 顺序
        final int cur = curDisplayId;
        List<TaskItem> sorted = new ArrayList<>();
        List<TaskItem> curList = new ArrayList<>(), otherList = new ArrayList<>();
        for (TaskItem t : s.tasks) {
            if (t.displayId == cur) curList.add(t); else otherList.add(t);
        }
        sorted.addAll(fgFirst(curList));
        sorted.addAll(fgFirst(otherList));
        s.tasks = sorted;
        return s;
    }

    private static List<TaskItem> fgFirst(List<TaskItem> in) {
        List<TaskItem> out = new ArrayList<>();
        for (TaskItem t : in) if (t.foreground) out.add(t);
        for (TaskItem t : in) if (!t.foreground) out.add(t);
        return out;
    }

    /** 仅获取任务列表（用于跨屏投放后确认新任务是否已建立）。 */
    static List<TaskItem> listTasksQuick(Context ctx) {
        RootExec.Result r = RootExec.run("am stack list 2>/dev/null", 3000);
        return parseStackList(ctx, r.out == null ? "" : r.out);
    }

    static List<TaskItem> parseStackList(Context ctx, String text) {
        List<TaskItem> list = new ArrayList<>();
        if (text == null) return list;
        String self = ctx.getPackageName();
        PackageManager pm = ctx.getPackageManager();
        int curDisp = 0;
        int prevDisp = -2;
        // topKind: 0 该屏还没碰到任何任务；1 顶部是我们桌面；2 顶部是任务栏浮层（其下第一个应用算前台）；3 已遇到其他应用（其后的都不算前台）
        // 注意：am stack list 中每个任务常各占一个 RootTask，是否「更靠上」取决于 RootTask 顺序而非 RootTask 内是否首行，
        // 因此 topKind 只在该屏第一个 RootTask 时复位，同一屏的后续 RootTask 继续沿用。
        int topKind = 0;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            Matcher rm = ROOT_RE.matcher(line);
            if (rm.find()) {
                try {
                    curDisp = Integer.parseInt(rm.group(1));
                    if (curDisp != prevDisp) { topKind = 0; prevDisp = curDisp; }
                } catch (Throwable ignored) { }
                continue;
            }
            Matcher tm = TASK_RE.matcher(line);
            if (!tm.find()) continue;
            try {
                int taskId = Integer.parseInt(tm.group(1));
                String pkg = tm.group(2);
                String baseCls = tm.group(3);
                String rest = tm.group(5);
                if ("unknown".equals(pkg) || pkg.startsWith("unknown")) continue;
                if (self.equals(pkg)) {
                    if (topKind == 0) {
                        topKind = baseCls.contains("TaskbarActivity") ? 2 : 1;
                    } else if (topKind == 2) {
                        topKind = 1; // 任务栏下面是自家桌面：本屏没有第三方前台应用
                    }
                    continue;
                }
                boolean fg = false;
                if (topKind == 0 || topKind == 2) {
                    fg = true;
                    topKind = 3;
                }
                TaskItem t = new TaskItem();
                t.taskId = taskId;
                t.displayId = curDisp;
                t.pkg = pkg;
                t.basePkg = pkg;
                t.baseCls = baseCls;
                t.cls = baseCls;
                Matcher top = TOP_RE.matcher(rest);
                if (top.find()) {
                    if (top.group(1) != null && !top.group(1).isEmpty()) t.pkg = top.group(1);
                    t.cls = top.group(2);
                }
                t.page = simpleName(t.cls);
                t.label = labelOf(pm, t.pkg);
                t.foreground = fg;
                list.add(t);
            } catch (Throwable ignored) { }
        }
        return list;
    }

    private static String simpleName(String cls) {
        if (cls == null) return "";
        int i = cls.lastIndexOf('.');
        String s = i >= 0 ? cls.substring(i + 1) : cls;
        int j = s.lastIndexOf('$');
        if (j >= 0) s = s.substring(j + 1);
        return s;
    }

    private static String labelOf(PackageManager pm, String pkg) {
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            CharSequence cs = ai.loadLabel(pm);
            if (cs != null && cs.length() > 0) return cs.toString();
        } catch (Throwable ignored) { }
        return pkg;
    }

    private static long parseCpuStat(String statPart, Snapshot s) {
        try {
            for (String line : statPart.split("\n")) {
                String l = line.trim();
                if (!l.startsWith("cpu ")) continue;
                String[] f = l.split("\\s+");
                if (f.length < 8) break;
                long total = 0, idle = 0;
                for (int i = 1; i < f.length && i <= 8; i++) {
                    long v = Long.parseLong(f[i]);
                    total += v;
                    if (i == 4 || i == 5) idle += v; // idle + iowait
                }
                if (lastCpuTotal > 0 && total > lastCpuTotal) {
                    long dt = total - lastCpuTotal, di = idle - lastCpuIdle;
                    s.cpuPct = clampPct((dt - di) * 100f / dt);
                    lastCpuTotal = total; lastCpuIdle = idle;
                    return dt;
                }
                lastCpuTotal = total; lastCpuIdle = idle;
                return 0;
            }
        } catch (Throwable ignored) { }
        return 0;
    }

    private static void parseGpu(String gpuPart, Snapshot s) {
        List<String> vals = new ArrayList<>();
        for (String raw : gpuPart.split("\n")) {
            String v = raw.trim();
            if (!v.isEmpty()) vals.add(v);
        }
        try {
            if (vals.size() > 0) {
                String p = vals.get(0).replace("%", "").trim();
                s.gpuPct = Math.round(Float.parseFloat(p));
                if (s.gpuPct < 0) s.gpuPct = 0;
            }
        } catch (Throwable ignored) { }
        try {
            if (vals.size() > 1) s.gpuMhz = hzToMhz(Double.parseDouble(vals.get(1).replace("%", "").trim()));
            if (vals.size() > 2) s.gpuMaxMhz = hzToMhz(Double.parseDouble(vals.get(2).replace("%", "").trim()));
        } catch (Throwable ignored) { }
    }

    private static int hzToMhz(double v) {
        if (v <= 0) return 0;
        if (v > 100000) return (int) Math.round(v / 1000000d);
        return (int) Math.round(v);
    }

    private static void collectLocal(Context ctx, Snapshot s) {
        try {
            Intent st = ctx.registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (st != null) {
                int lv = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = st.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lv >= 0 && sc > 0) s.batteryPct = Math.round(lv * 100f / sc);
                int temp = st.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, Integer.MIN_VALUE);
                if (temp != Integer.MIN_VALUE) s.batteryTemp = temp / 10f;
                int status = st.getIntExtra(BatteryManager.EXTRA_STATUS, -1);
                s.charging = status == BatteryManager.BATTERY_STATUS_CHARGING;
                s.plugged = st.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0;
            }
        } catch (Throwable ignored) { }
        try {
            StatFs sf = new StatFs("/data");
            s.storageTotal = sf.getTotalBytes();
            s.storageUsed = s.storageTotal - sf.getAvailableBytes();
        } catch (Throwable ignored) { }
    }

    private static float clampPct(double v) {
        if (v < 0) return 0f;
        if (v > 100) return 100f;
        return (float) v;
    }

    private static String section(String out, String startMarker, String endMarker) {
        int start = 0;
        if (startMarker != null) {
            int i = out.indexOf(startMarker);
            if (i < 0) return "";
            start = i + startMarker.length();
        }
        int end = out.length();
        if (endMarker != null) {
            int i = out.indexOf(endMarker, start);
            if (i >= 0) end = i;
        }
        return out.substring(start, end);
    }
}