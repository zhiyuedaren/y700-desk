package com.y700.desk;

import android.view.InputDevice;
import android.view.KeyEvent;

import java.lang.reflect.Method;

/**
 * 任务栏 root 侧操作（app_process 单进程执行，打完即退）：
 *   TaskbarOps remove <taskId> [taskId...]    → ActivityTaskManager.removeTask 关闭任务（可批量）
 *   TaskbarOps fullscreen <displayId>         → 注入联想官方 Win+↑，把目标屏当前焦点窗口切全屏（兜底）
 *
 * 普通 App 无法调用隐藏的 ActivityTaskManager（非 SDK 接口限制 + 权限），沿用 ExtAppLauncher 已验证的
 * CLASSPATH=<apk> app_process 方式以 root 身份反射调用。
 */
final class TaskbarOps {
    private TaskbarOps() { }

    public static void main(String[] args) {
        try {
            if (args == null || args.length < 2) { System.out.println("BAD_ARGS"); return; }
            String cmd = args[0];
            if ("remove".equals(cmd)) {
                Object atm = atmService();
                Method m = null;
                for (Method cand : atm.getClass().getMethods()) {
                    if (cand.getName().equals("removeTask") && cand.getParameterTypes().length == 1
                            && cand.getParameterTypes()[0] == int.class) { m = cand; break; }
                }
                if (m == null) { System.out.println("NO_REMOVE_METHOD"); return; }
                int ok = 0;
                for (int i = 1; i < args.length; i++) {
                    try {
                        int id = Integer.parseInt(args[i]);
                        m.invoke(atm, id);
                        ok++;
                        System.out.println("REMOVED " + id);
                    } catch (Throwable t) {
                        System.out.println("REMOVE_ERR " + args[i] + " " + t);
                    }
                }
                System.out.println("REMOVE_OK=" + ok);
            } else if ("bypass".equals(cmd)) {
                boolean on = "1".equals(args[1]) || "on".equalsIgnoreCase(args[1]) || "true".equalsIgnoreCase(args[1]);
                boolean ok = false;
                try {
                    Class<?> c = Class.forName("android.hardware.battery.ZuiBatteryManager");
                    Object svc = c.getMethod("getService").invoke(null);
                    Object r = svc == null ? Boolean.FALSE : c.getMethod("setBypassChargingStatus", boolean.class).invoke(svc, on);
                    ok = Boolean.TRUE.equals(r);
                } catch (Throwable t) {
                    System.out.println("BYPASS_ERR " + t);
                }
                System.out.println("BYPASS_SET=" + ok);
                return;
            } else if ("fullscreen".equals(cmd)) {
                int dispId = Integer.parseInt(args[1]);
                boolean ok = ExtAppLauncher.injectFullscreenShortcutPub(dispId);
                System.out.println("FULLSCREEN_INJ=" + ok);
            } else if ("audio".equals(cmd)) {
                // 严格复刻 ZuiSettings ChooseVoiceSourceListPreferenceController.switchVoiceSource 官方顺序：
                // 显示器(1)：output_sound=1 → setSpeakerphoneOn(false) → CMD_SET_HDMI_AUDIO_DEVICE=AUX_DIGITAL
                // 平板(0)：  output_sound=0 → CMD_SET_HDMI_AUDIO_DEVICE=SPK → setSpeakerphoneOn(true)
                // 注意：root app_process 用 systemMain() 上下文调 ContentResolver 会报
                // Unable to find app for caller IApplicationThread，故 Settings 写读走 shell settings 子命令。
                int target = "1".equals(args[1]) ? 1 : 0;
                android.media.AudioManager am = audioManager();
                String putOut = runProcOut("/system/bin/settings", "put", "system", "output_sound", String.valueOf(target));
                if (target == 1) {
                    if (am != null) am.setSpeakerphoneOn(false);
                    if (am != null) am.setParameters("CMD_SET_HDMI_AUDIO_DEVICE=AUX_DIGITAL");
                } else {
                    if (am != null) am.setParameters("CMD_SET_HDMI_AUDIO_DEVICE=SPK");
                    if (am != null) am.setSpeakerphoneOn(true);
                }
                Thread.sleep(700);
                String getOut = runProcOut("/system/bin/settings", "get", "system", "output_sound").trim();
                int now = -1;
                try { now = Integer.parseInt(getOut); } catch (Throwable ignored) { }
                System.out.println("AUDIO_NOW=" + now + " SPK_ON=" + (am != null && am.isSpeakerphoneOn()) + " PUT=" + putOut.trim());
                System.out.println("AUDIO_OK=" + (now == target));
                return;
            } else if ("mode".equals(cmd)) {
                int v = "1".equals(args[1]) ? 1 : 0;
                runProcOut("/system/bin/settings", "put", "system", "zui_dp_display_pc_mode", String.valueOf(v));
                runProcOut("/system/bin/settings", "put", "system", "projection_mode_last_value", String.valueOf(v));
                Thread.sleep(150);
                String getOut = runProcOut("/system/bin/settings", "get", "system", "zui_dp_display_pc_mode").trim();
                int now = -1;
                try { now = Integer.parseInt(getOut); } catch (Throwable ignored) { }
                System.out.println("MODE_NOW=" + now);
                System.out.println("MODE_OK=" + (now == v));
                return;
            } else {
                System.out.println("UNKNOWN_CMD " + cmd);
            }
        } catch (Throwable t) {
            System.out.println("ERR " + t);
        }
    }

    private static android.content.Context cachedSysCtx;

    private static android.content.Context systemContext() throws Exception {
        if (cachedSysCtx != null) return cachedSysCtx;
        if (android.os.Looper.myLooper() == null) android.os.Looper.prepareMainLooper();
        Class<?> atCls = Class.forName("android.app.ActivityThread");
        Object at = atCls.getMethod("systemMain").invoke(null);
        cachedSysCtx = (android.content.Context) atCls.getMethod("getSystemContext").invoke(at);
        return cachedSysCtx;
    }

    private static android.media.AudioManager cachedAm;

    private static android.media.AudioManager audioManager() {
        try {
            if (cachedAm != null) return cachedAm;
            android.content.Context ctx = systemContext();
            cachedAm = (android.media.AudioManager) ctx.getSystemService("audio");
            return cachedAm;
        } catch (Throwable t) {
            System.out.println("AM_ERR " + t);
            return null;
        }
    }

    private static String runProcOut(String... argv) {
        Process p = null;
        try {
            p = new ProcessBuilder(argv).redirectErrorStream(true).start();
            java.io.BufferedReader br = new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() < 2000) sb.append(line).append('\n');
            }
            br.close();
            p.waitFor();
            return sb.toString();
        } catch (Throwable t) {
            return "PROC_ERR " + t;
        } finally {
            if (p != null) p.destroyForcibly();
        }
    }

    private static Object atmService() throws Exception {
        Method m = Class.forName("android.app.ActivityTaskManager").getDeclaredMethod("getService");
        m.setAccessible(true);
        return m.invoke(null);
    }

    // ==================== App 内调用封装 ====================

    /** 关闭若干任务，返回实际成功数。 */
    static int removeTasks(android.content.Context ctx, java.util.List<Integer> ids) {
        if (ctx == null || ids == null || ids.isEmpty()) return 0;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            StringBuilder sb = new StringBuilder("CLASSPATH='").append(apk)
                    .append("' /system/bin/app_process /system/bin com.y700.desk.TaskbarOps remove");
            for (int id : ids) sb.append(' ').append(id);
            RootExec.Result r = RootExec.run(sb.toString(), 10000);
            android.util.Log.i("Y700Taskbar", "removeTasks " + ids + " ok=" + r.ok + " out=" + r.out);
            return parseOk(r.out);
        } catch (Throwable t) {
            android.util.Log.w("Y700Taskbar", "removeTasks err", t);
            return 0;
        }
    }

    static boolean setBypassCharging(android.content.Context ctx, boolean on) {
        if (ctx == null) return false;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            String cmd = "CLASSPATH='" + apk + "' /system/bin/app_process /system/bin com.y700.desk.TaskbarOps bypass " + (on ? "1" : "0");
            RootExec.Result r = RootExec.run(cmd, 10000);
            android.util.Log.i("Y700Power", "setBypassCharging on=" + on + " ok=" + r.ok + " out=" + r.out);
            return r.out != null && r.out.contains("BYPASS_SET=true");
        } catch (Throwable t) {
            return false;
        }
    }

    static volatile int lastAudioNow = -1;
    static volatile int lastModeNow = -1;

    private static int parseTagInt(String out, String tag) {
        if (out == null) return -1;
        int i = out.lastIndexOf(tag);
        if (i < 0) return -1;
        int s = i + tag.length(), e = s;
        if (e < out.length() && out.charAt(e) == '-') e++;
        while (e < out.length() && Character.isDigit(out.charAt(e))) e++;
        if (e == s || (e == s + 1 && out.charAt(s) == '-')) return -1;
        try { return Integer.parseInt(out.substring(s, e)); } catch (Throwable t) { return -1; }
    }

    static boolean setAudioOutput(android.content.Context ctx, int target) {
        if (ctx == null) return false;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            String cmd = "CLASSPATH='" + apk + "' /system/bin/app_process /system/bin com.y700.desk.TaskbarOps audio " + (target == 1 ? "1" : "0");
            RootExec.Result r = RootExec.run(cmd, 12000);
            android.util.Log.i("Y700DeskMode", "setAudioOutput target=" + target + " ok=" + r.ok + " out=" + r.out);
            int now = parseTagInt(r.out, "AUDIO_NOW=");
            if (now == 0 || now == 1) lastAudioNow = now;
            return now == (target == 1 ? 1 : 0) || (r.out != null && r.out.contains("AUDIO_OK=true"));
        } catch (Throwable t) {
            return false;
        }
    }

    static boolean setSystemMode(android.content.Context ctx, int pcModeVal) {
        if (ctx == null) return false;
        try {
            String apk = ctx.getApplicationInfo().sourceDir;
            String cmd = "CLASSPATH='" + apk + "' /system/bin/app_process /system/bin com.y700.desk.TaskbarOps mode " + (pcModeVal == 1 ? "1" : "0");
            RootExec.Result r = RootExec.run(cmd, 15000);
            android.util.Log.i("Y700DeskMode", "setSystemMode v=" + pcModeVal + " ok=" + r.ok + " out=" + r.out);
            int now = parseTagInt(r.out, "MODE_NOW=");
            if (now == 0 || now == 1) lastModeNow = now;
            return now == (pcModeVal == 1 ? 1 : 0) || (r.out != null && r.out.contains("MODE_OK=true"));
        } catch (Throwable t) {
            return false;
        }
    }

    static int parseOk(String out) {
        if (out == null) return 0;
        int i = out.indexOf("REMOVE_OK=");
        if (i < 0) return 0;
        try {
            String s = out.substring(i + "REMOVE_OK=".length());
            int end = 0;
            while (end < s.length() && Character.isDigit(s.charAt(end))) end++;
            return end > 0 ? Integer.parseInt(s.substring(0, end)) : 0;
        } catch (Throwable t) { return 0; }
    }
}