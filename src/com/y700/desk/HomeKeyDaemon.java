// 只读旁路 evdev 监听模型源自 y700-extend-cast: probe/src/com/y700/probe/Injector.java（startRemoteHomeMonitor / handleRawRemoteEvent）
// 改动说明：只读监听遥控器房子键 KEY_HOME(102)/KEY_HOMEPAGE(172)，不 grab、不注入触摸、不碰 injDisp；
// 自带 mkdir 原子锁防多实例；捕获按下沿后通知 com.y700.desk 在当前输入焦点所在屏回主页。
package com.y700.desk;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.io.InputStreamReader;
import java.util.HashSet;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 独立轻量 root 守护 main 类（用 CLASSPATH=<apk> /system/bin/app_process /system/bin com.y700.desk.HomeKeyDaemon 启动）。
 * 小米蓝牙语音遥控器实体「房子键」内核码是 KEY_HOME(102)（Generic.kl 映射为 KEYCODE_MOVE_HOME 而非系统 HOME），
 * 172(KEY_HOMEPAGE) 一并兼容；系统 HOME 只回内置主屏，所以必须靠守护识别并在目标屏执行回主页。
 */
public class HomeKeyDaemon {
    private static final File LOCK_DIR = new File("/data/local/tmp/.y700_desk_home_mon.lock");
    private static final File PID_FILE = new File("/data/local/tmp/.y700_desk_home_mon.pid");
    private static final File STAMP_FILE = new File("/data/local/tmp/.y700_desk_home_mon.stamp");
    private static final Set<String> activeNodes = new HashSet<>();
    private static volatile long lastTriggerMs = 0L;
    private static final Pattern TOP_DISP_RE = Pattern.compile("FocusedDisplayId:\\s*(\\d+)");

    public static void main(String[] args) {
        if (!LOCK_DIR.mkdir()) {
            System.out.println("HomeKeyDaemon already running (lock exists), exit.");
            return;
        }
        try {
            FileWriter fw = new FileWriter(PID_FILE);
            fw.write(String.valueOf(android.os.Process.myPid()));
            fw.close();
            String stamp = (args != null && args.length > 0) ? args[0] : "";
            FileWriter sw = new FileWriter(STAMP_FILE);
            sw.write(stamp);
            sw.close();
        } catch (Throwable ignored) { }
        System.out.println("HomeKeyDaemon started pid=" + android.os.Process.myPid());

        final Thread scanner = new Thread(new Runnable() {
            @Override public void run() {
                while (true) {
                    try { scanOnce(); } catch (Throwable ignored) { }
                    try { Thread.sleep(2000); } catch (InterruptedException ignored) { }
                }
            }
        }, "hk-scan");
        scanner.setDaemon(true);
        scanner.start();

        // 主线程保持驻留；外部删除 lock 目录视为请求停止
        while (true) {
            try {
                Thread.sleep(2000);
                if (!LOCK_DIR.exists()) {
                    System.out.println("lock removed, exiting");
                    return;
                }
            } catch (Throwable ignored) { }
        }
    }

    private static void scanOnce() {
        File dir = new File("/dev/input");
        File[] fs = dir.listFiles();
        if (fs == null) return;
        Set<String> nowPresent = new HashSet<>();
        String extraTestNode = readExtraTestNode();
        for (File f : fs) {
            String name = f.getName();
            if (!name.startsWith("event")) continue;
            nowPresent.add(name);
            String label = readNodeLabel(name);
            boolean isTestNode = extraTestNode != null && name.equals(extraTestNode);
            if (!isRemoteDevice(label) && !isTestNode) continue;
            final String path = f.getAbsolutePath();
            synchronized (activeNodes) {
                if (activeNodes.contains(path)) continue;
                activeNodes.add(path);
            }
            final String labelF = label;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { monitorNode(path, labelF); }
            }, "hk-" + name);
            t.setDaemon(true);
            t.start();
            System.out.println("HomeKeyDaemon attached " + path + " name=" + label);
        }
    }

    private static int readExtraTestKey() {
        try (FileInputStream in = new FileInputStream("/data/local/tmp/.y700_desk_home_mon_test_key")) {
            byte[] b = new byte[16];
            int n = in.read(b);
            if (n <= 0) return -1;
            return Integer.parseInt(new String(b, 0, n, "UTF-8").trim());
        } catch (Throwable t) { return -1; }
    }

    /** 可选诊断测试节点（仅 root 可写该文件）：用于无实体遥控器时自测 evdev 监听链路，正式使用留空即可。 */
    private static String readExtraTestNode() {
        try (FileInputStream in = new FileInputStream("/data/local/tmp/.y700_desk_home_mon_extra_node")) {
            byte[] b = new byte[64];
            int n = in.read(b);
            if (n <= 0) return null;
            String s = new String(b, 0, n, "UTF-8").trim();
            return s.matches("event\\d+") ? s : null;
        } catch (Throwable t) { return null; }
    }

    private static boolean isRemoteDevice(String label) {
        if (label == null) return false;
        String l = label.toLowerCase(java.util.Locale.ROOT);
        return label.contains("遥控") || l.contains("remote");
    }

    private static String readNodeLabel(String eventName) {
        try (FileInputStream in = new FileInputStream("/sys/class/input/" + eventName + "/device/name")) {
            byte[] b = new byte[256];
            int n = in.read(b);
            return n <= 0 ? "" : new String(b, 0, n, "UTF-8").trim();
        } catch (Throwable t) { return ""; }
    }

    private static void monitorNode(String path, String label) {
        final byte[] b = new byte[24];
        try (FileInputStream in = new FileInputStream(new File(path))) {
            while (true) {
                int off = 0;
                while (off < 24) {
                    int n = in.read(b, off, 24 - off);
                    if (n < 0) throw new java.io.IOException("eof");
                    off += n;
                }
                int type = (b[16] & 0xFF) | ((b[17] & 0xFF) << 8);
                int code = (b[18] & 0xFF) | ((b[19] & 0xFF) << 8);
                int value = (b[20] & 0xFF) | ((b[21] & 0xFF) << 8) | ((b[22] & 0xFF) << 16) | (b[23] << 24);
                if (type == 1 && value == 1 && (code == 102 || code == 172 || (code == readExtraTestKey() && code > 0))) {
                    onHouseDown(code, path);
                }
            }
        } catch (Throwable t) {
            System.out.println("HomeKeyDaemon node detached " + path);
        } finally {
            synchronized (activeNodes) { activeNodes.remove(path); }
        }
    }

    private static void onHouseDown(int rawCode, String path) {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastTriggerMs < 350L) return; // 同一次按键若同时产生 102/172 只执行一次
        lastTriggerMs = now;
        int displayId = resolveFocusedDisplayId();
        System.out.println("house raw down code=" + rawCode + " node=" + path + " -> target display " + displayId);
        try {
            String env = "export PATH=/system/bin:/system_ext/bin:$PATH; ";
            // 1) 显式组件全屏拉起目标屏桌面（无实例则创建，有实例则提到该屏前台；绝不弹 Resolver）
            new ProcessBuilder("sh", "-c", env + "/system/bin/am start --display " + displayId
                    + " --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity -a android.intent.action.MAIN >/dev/null 2>&1")
                    .start();
            // 2) 发显式广播给 HomeKeyReceiver 兜底执行 resetToHome（收抽屉/关弹窗/复位滚动与焦点）
            new ProcessBuilder("sh", "-c", env + "/system/bin/am broadcast"
                    + " -n com.y700.desk/.HomeKeyReceiver -a com.y700.desk.action.HOME_RESET"
                    + " --ei displayId " + displayId + " >/dev/null 2>&1")
                    .start();
        } catch (Throwable t) {
            System.out.println("HomeKeyDaemon launch err " + t);
        }
    }

    /** 取 InputDispatcher 的 FocusedDisplayId（真正接收键盘事件的屏，= 用户正在操作的「该屏」）；取不到默认 0。 */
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
}
