package com.y700.desk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.app.ActivityOptions;
import android.view.InputDevice;
import android.view.KeyEvent;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;

/**
 * 外屏第三方 App 启动器：温和拉起 + 按需注入联想官方「全屏」快捷键（Meta/Win + DPAD_UP）。
 *
 * 真机定位结论（ZUI PC 扩展模式 inPcmode=2，2026-12-25 验证）：
 * 1. 外屏 DefaultTaskDisplayArea override-mode=FREEFORM；普通可缩放 App（Via、视界 mpv、网易爆米花等）默认被塞进
 *    freeform（52px 顶部白底标题栏 •••），B 站等 manifest 带 resizeableActivity=false 的 App 豁免直接全屏。
 * 2. 联想官方物理键盘快捷键「Win(左Meta, KEYCODE=117) + 方向上(KEYCODE_DPAD_UP=19)」在 PhoneWindowManager.
 *    interceptSystemKeysAndShortcuts 中拦截（条件：action==DOWN、isMetaPressed、!isCtrlPressed、enableOvBase），
 *    调 StatusBarManagerInternal.moveFocusedTaskToFullscreen(getTargetDisplayIdForKeyEvent(event)) -> SystemUI
 *    内部 enterFullscreen（actionType=2）链路执行，能把当前全屏外屏窗口 100% 铺满（setBounds 空 Rect + transits 1108），
 *    且对已全屏窗口幂等（再按一次仍保持 fullscreen，不会来回切换）。同样支持内部自定义 keyCode=800。
 * 3. 已证伪勿重试：
 *    - am start --windowingMode 1 对已有 freeform Task 无效；removeTask+force-stop 洗白受 recents 历史记忆影响仍落 freeform；
 *    - 外部 IWindowOrganizerController.applyTransaction 只改 WMS 字段不改 SF 图层（WindowManagerShell 忽略外部 transition）；
 *    - OneModeManager.sendMsgRouteCallback("com.android.SystemUI", 0, bundle) 只是状态广播通知，不执行切窗；
 *    - 直接调 IStatusBar.moveFocusedTaskToFullscreen(int) 经 CommandQueue 后未触发 PC 全屏路径（实测 Via 保持 freeform）；
 *    - `input keyevent 117 19` 是先后松开单按两键而非组合键，无效；必须用 KeyEvent 同时携带 metaState=META_META_ON。
 * 4. 当前方案：温和 am start（不杀进程、不 removeTask、不设 launchBounds）→ 轮询该 App 在目标 display 的 Task 窗口模式，
 *    若已是 fullscreen 直接收工（B 站零打扰）；若落入 freeform 则注入 Win+↑ 到目标 displayId，最多尝试 2 次。
 *
 * 打包在主 APK classes.dex 内，以 root app_process 单进程方式调用（main 入口执行完即退出）。
 */
final class ExtAppLauncher {
    static void launchAsync(final Context ctx, final AppRepo.Item it, final int extId, final Runnable fallback) {
        if (ctx == null || it == null) return;
        final String pkg = it.pkg;
        final String cls = resolveCls(it);
        new Thread(new Runnable() {
            @Override public void run() {
                boolean ok = false;
                try {
                    String apkPath = ctx.getApplicationInfo().sourceDir;
                    String clsArg = (cls != null && cls.length() > 0) ? cls : "-";
                    String cmd = "CLASSPATH='" + apkPath + "' /system/bin/app_process /system/bin "
                            + "com.y700.desk.ExtAppLauncher " + pkg + " " + clsArg + " " + extId;
                    RootExec.Result r = RootExec.run(cmd, 25000);
                    ok = r.ok && r.out.contains("LAUNCH_OK");
                    android.util.Log.i("Y700DeskFS", "ext launch pkg=" + pkg + " ext=" + extId + " ok=" + ok);
                    for (String ln : r.out.split("\n")) {
                        if (ln.trim().length() > 0) android.util.Log.i("Y700DeskFS", "  | " + (ln.length() > 900 ? ln.substring(0, 900) : ln));
                    }
                } catch (Throwable t) {
                    android.util.Log.w("Y700DeskFS", "ext root launch err", t);
                }
                if (!ok && fallback != null) {
                    new android.os.Handler(android.os.Looper.getMainLooper()).post(new Runnable() {
                        @Override public void run() {
                            try { fallback.run(); } catch (Throwable ignored) { }
                        }
                    });
                }
            }
        }, "ext-fs-launch").start();
    }

    private static String resolveCls(AppRepo.Item it) {
        try {
            if (it.launch != null && it.launch.getComponent() != null) return it.launch.getComponent().getClassName();
        } catch (Throwable ignored) { }
        if (it.cls == null) return null;
        return it.cls.startsWith(".") ? it.pkg + it.cls : it.cls;
    }

    /** 任务栏「投到副屏」用：同步版（调用方已在后台线程），按 pkg/组件在目标屏拉起并做 freeform→全屏自愈。 */
    static boolean launchBlocking(android.content.Context ctx, String pkg, String cls, int extId) {
        try {
            if (ctx == null || pkg == null || pkg.length() == 0 || extId <= 0) return false;
            String apkPath = ctx.getApplicationInfo().sourceDir;
            String clsArg = (cls != null && cls.length() > 0) ? cls : "-";
            String cmd = "CLASSPATH='" + apkPath + "' /system/bin/app_process /system/bin "
                    + "com.y700.desk.ExtAppLauncher " + pkg + " " + clsArg + " " + extId;
            RootExec.Result r = RootExec.run(cmd, 25000);
            boolean ok = r.ok && r.out != null && r.out.contains("LAUNCH_OK");
            android.util.Log.i("Y700DeskFS", "ext launchBlocking pkg=" + pkg + " ext=" + extId + " ok=" + ok);
            return ok;
        } catch (Throwable t) {
            android.util.Log.w("Y700DeskFS", "ext launchBlocking err", t);
            return false;
        }
    }

    static boolean injectFullscreenShortcutPub(int dispId) {
        return injectFullscreenShortcut(dispId);
    }

    static void launchFallback(Context host, AppRepo.Item it, int extId) {
        try {
            Intent l = new Intent(it.launch);
            l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ActivityOptions opt = ActivityOptions.makeBasic().setLaunchDisplayId(extId);
            host.startActivity(l, opt.toBundle());
        } catch (Throwable ignored) { }
    }

    // ==================== 以下为 root app_process main 执行逻辑 ====================

    public static void main(String[] args) {
        try {
            String pkg = args[0];
            String cls = (args.length > 1 && !"-".equals(args[1])) ? args[1] : "";
            int extId = args.length > 2 ? Integer.parseInt(args[2]) : -1;
            if (extId <= 0 || pkg.length() == 0) { System.out.println("BAD_ARGS"); return; }
            if (cls.startsWith(".")) cls = pkg + cls;

            Object atm = atmService();
            String startComp = cls.length() > 0 ? (pkg + "/" + cls) : resolveTopOrLauncher(atm, extId, pkg);
            if (startComp == null) {
                System.out.println("NO_COMPONENT");
                return;
            }

            String stOut = runShell(new String[]{"/system/bin/am", "start", "--display", String.valueOf(extId),
                    "--windowingMode", "1", "-f", "0x10020000", "-n", startComp}, 8000);
            System.out.println("START_OUT=" + stOut);
            if (!stOut.contains("code=0")) {
                System.out.println("LAUNCH_FAIL");
                return;
            }

            // 轮询窗口模式：已是全屏（如 B 站）直接收工，不打扰；落入 freeform 则按需注入官方全屏快捷键 Win+↑
            boolean fs = waitFullscreen(atm, extId, pkg, 2500);
            int tries = 0;
            while (!fs && tries < 2) {
                tries++;
                boolean inj = injectFullscreenShortcut(extId);
                System.out.println("INJ_WIN_UP #" + tries + " -> " + inj);
                fs = waitFullscreen(atm, extId, pkg, tries == 1 ? 1500 : 1200);
            }
            System.out.println("FS_OK=" + (fs ? "1" : "0") + " tries=" + tries);
            System.out.println("LAUNCH_OK");
        } catch (Throwable t) {
            System.out.println("ERR " + t);
        }
    }

    private static String resolveTopOrLauncher(Object atm, int extId, String pkg) {
        List<Object> matched = findPkgTasks(atm, extId, pkg);
        if (matched.size() > 0) {
            ComponentName top = readField(matched.get(0), "topActivity", ComponentName.class);
            if (top != null) return top.getPackageName() + "/" + top.getClassName();
        }
        // 通过 cmd package resolve-activity 解析默认桌面入口 Activity
        String out = runShell(new String[]{"/system/bin/cmd", "package", "resolve-activity", "--brief",
                "-a", "android.intent.action.MAIN", "-c", "android.intent.category.LAUNCHER", pkg}, 5000);
        for (String line : out.split("\\|")) {
            String s = line.trim();
            if (s.startsWith(pkg + "/")) return s;
        }
        return null;
    }

    private static boolean waitFullscreen(Object atm, int extId, String pkg, long timeoutMs) {
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (System.currentTimeMillis() < deadline) {
            List<Object> list = findPkgTasks(atm, extId, pkg);
            if (list.size() > 0) {
                boolean allFs = true;
                for (Object t : list) {
                    if (!isFullscreen(t)) { allFs = false; break; }
                }
                if (allFs) return true;
            }
            try { Thread.sleep(200); } catch (InterruptedException ignored) { }
        }
        return false;
    }

    /** 用 InputManagerGlobal 注入带 displayId 与 META_META_ON 的 Meta(117) + DPAD_UP(19) 组合键。 */
    private static boolean injectFullscreenShortcut(int dispId) {
        try {
            Class<?> imc = Class.forName("android.hardware.input.InputManagerGlobal");
            Object im = imc.getMethod("getInstance").invoke(null);
            Method inject = imc.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
            Method setDisp = KeyEvent.class.getMethod("setDisplayId", int.class);
            Method setDev = null;
            try { setDev = KeyEvent.class.getMethod("setDeviceId", int.class); } catch (Throwable ignored) { }

            int devId = -1;
            try {
                int[] ids = (int[]) imc.getMethod("getInputDeviceIds").invoke(im);
                for (int id : ids) {
                    Object dev = imc.getMethod("getInputDevice", int.class).invoke(im, id);
                    if (dev != null) {
                        InputDevice d = (InputDevice) dev;
                        if (!d.isVirtual() && d.supportsSource(InputDevice.SOURCE_KEYBOARD)) { devId = id; break; }
                    }
                }
            } catch (Throwable ignored) { }

            long now = System.currentTimeMillis();
            int meta = KeyEvent.META_META_ON | KeyEvent.META_META_LEFT_ON;
            sendKey(inject, im, setDisp, setDev, now, now, KeyEvent.ACTION_DOWN, 117, meta, dispId, devId);
            Thread.sleep(40);
            sendKey(inject, im, setDisp, setDev, now, now + 40, KeyEvent.ACTION_DOWN, 19, meta, dispId, devId);
            Thread.sleep(70);
            sendKey(inject, im, setDisp, setDev, now, now + 110, KeyEvent.ACTION_UP, 19, meta, dispId, devId);
            Thread.sleep(40);
            sendKey(inject, im, setDisp, setDev, now, now + 150, KeyEvent.ACTION_UP, 117, 0, dispId, devId);
            return true;
        } catch (Throwable t) {
            System.out.println("INJ_ERR " + t);
            return false;
        }
    }

    private static void sendKey(Method inject, Object im, Method setDisp, Method setDev,
                                long dt, long et, int action, int code, int meta, int dispId, int devId) throws Exception {
        KeyEvent k = new KeyEvent(dt, et, action, code, 0, meta, 0, 0, 0, InputDevice.SOURCE_KEYBOARD);
        setDisp.invoke(k, dispId);
        if (setDev != null && devId > 0) {
            try { setDev.invoke(k, devId); } catch (Throwable ignored) { }
        }
        inject.invoke(im, k, 0);
    }

    private static Object atmService() throws Exception {
        Method m = Class.forName("android.app.ActivityTaskManager").getDeclaredMethod("getService");
        m.setAccessible(true);
        return m.invoke(null);
    }

    private static List<Object> findPkgTasks(Object atm, int extId, String pkg) {
        List<Object> out = new ArrayList<>();
        try {
            for (Method m : atm.getClass().getMethods()) {
                if (m.getName().equals("getAllRootTaskInfosOnDisplay") && m.getParameterTypes().length == 1
                        && m.getParameterTypes()[0] == int.class) {
                    List<?> list = (List<?>) m.invoke(atm, extId);
                    if (list == null) continue;
                    for (Object item : list) {
                        String p = taskPkg(item);
                        if (pkg.equals(p)) out.add(item);
                    }
                    break;
                }
            }
        } catch (Throwable ignored) { }
        return out;
    }

    private static String taskPkg(Object t) {
        ComponentName top = readField(t, "topActivity", ComponentName.class);
        if (top != null) return top.getPackageName();
        Intent bi = readField(t, "baseIntent", Intent.class);
        if (bi != null && bi.getComponent() != null) return bi.getComponent().getPackageName();
        return null;
    }

    private static boolean isFullscreen(Object t) {
        try {
            Object cfg = readFieldObj(t, "configuration");
            if (cfg != null) {
                Object wc = readFieldObj(cfg, "windowConfiguration");
                Object wm = wc != null ? readFieldObj(wc, "mWindowingMode") : null;
                if (!(wm instanceof Integer) && wc != null) wm = readFieldObj(wc, "windowingMode");
                if (wm instanceof Integer) return ((Integer) wm) == 1;
            }
        } catch (Throwable ignored) { }
        return String.valueOf(t).contains("mWindowingMode=fullscreen");
    }

    private static Field findField(Class<?> c, String name) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try { return k.getDeclaredField(name); } catch (NoSuchFieldException ignored) { }
        }
        return null;
    }

    @SuppressWarnings("unchecked")
    private static <T> T readField(Object o, String name, Class<T> type) {
        Object v = readFieldObj(o, name);
        return type.isInstance(v) ? (T) v : null;
    }

    private static Object readFieldObj(Object o, String name) {
        try {
            if (o == null) return null;
            Field f = findField(o.getClass(), name);
            if (f == null) return null;
            f.setAccessible(true);
            return f.get(o);
        } catch (Throwable ignored) { return null; }
    }

    private static String runShell(String[] cmd, long timeoutMs) {
        try {
            Process p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            boolean exited = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!exited) { p.destroyForcibly(); return "TIMEOUT"; }
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            StringBuilder sb = new StringBuilder();
            String line;
            while ((line = br.readLine()) != null) {
                if (sb.length() < 600) sb.append(line).append(" | ");
            }
            br.close();
            return "code=" + p.exitValue() + " " + sb.toString();
        } catch (Throwable t) { return "EX " + t; }
    }
}
