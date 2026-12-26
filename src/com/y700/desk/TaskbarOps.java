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
            } else {
                System.out.println("UNKNOWN_CMD " + cmd);
            }
        } catch (Throwable t) {
            System.out.println("ERR " + t);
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