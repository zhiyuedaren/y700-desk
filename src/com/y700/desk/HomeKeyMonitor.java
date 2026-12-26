package com.y700.desk;

import android.content.Context;
import android.os.Process;

/** 负责确保强绑定房子键的只读 root 监听守护（HomeKeyDaemon）在线（App 作为默认 HOME 启动时自动拉起，支持开机自启）。 */
final class HomeKeyMonitor {
    private static final String PID_FILE = "/data/local/tmp/.y700_desk_home_mon.pid";
    private static final String LOCK_DIR = "/data/local/tmp/.y700_desk_home_mon.lock";
    private static final String STAMP_FILE = "/data/local/tmp/.y700_desk_home_mon.stamp";
    private static volatile long lastCheckMs = 0;

    static void ensureStartedAsync(final Context context) {
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < 10000) return;
        lastCheckMs = now;
        final String apkPath = context.getApplicationInfo().sourceDir;
        final String apkStamp = String.valueOf(new java.io.File(apkPath).lastModified());
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    // 1) 检查已有守护进程是否仍在运行且加载的是当前 APK（避免升级 APK 后旧代码残留）
                    String aliveCheck = "PID=$(cat " + PID_FILE + " 2>/dev/null); "
                            + "if [ -n \"$PID\" ] && [ -d /proc/$PID ] && grep -q HomeKeyDaemon /proc/$PID/cmdline 2>/dev/null; then echo RUNNING; else echo DEAD; fi";
                    RootExec.Result st = RootExec.run(aliveCheck, 3000);
                    boolean running = st.ok && st.out.contains("RUNNING");
                    RootExec.Result stampRes = RootExec.run("cat " + STAMP_FILE + " 2>/dev/null", 2000);
                    boolean stampMatch = stampRes.ok && stampRes.out.trim().equals(apkStamp);

                    if (running && stampMatch) return;

                    // 2) 清理旧守护（仅按 pidfile 精确 kill 自己的进程，绝不动老项目 Injector 守护）
                    String cleanup = "PID=$(cat " + PID_FILE + " 2>/dev/null); "
                            + "if [ -n \"$PID\" ] && [ -d /proc/$PID ] && grep -q HomeKeyDaemon /proc/$PID/cmdline 2>/dev/null; then kill $PID 2>/dev/null; sleep 0.2; kill -9 $PID 2>/dev/null; fi; "
                            + "rm -rf " + LOCK_DIR;
                    RootExec.run(cleanup, 3000);

                    // 3) 启动新守护（setsid 脱离 su 进程组防被清理；全部重定向防 RootExec 管道阻塞），并自检一次未起则补拉一次
                    String startCmd = "export PATH=/system/bin:$PATH; "
                            + "CLASSPATH='" + apkPath + "' setsid nohup /system/bin/app_process /system/bin "
                            + "com.y700.desk.HomeKeyDaemon " + apkStamp + " </dev/null >/data/local/tmp/y700_desk_homekey.log 2>&1 &";
                    for (int attempt = 1; attempt <= 2; attempt++) {
                        RootExec.run(startCmd, 4000);
                        try { Thread.sleep(1200L); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                        RootExec.Result chk = RootExec.run(aliveCheck + " && echo LOCK_OK:$(test -d " + LOCK_DIR + " && echo 1 || echo 0)", 3000);
                        boolean okNow = chk.ok && chk.out.contains("RUNNING") && chk.out.contains("LOCK_OK:1");
                        android.util.Log.i("Y700DeskHK", "HomeKeyDaemon ensured start attempt=" + attempt + " ok=" + okNow + " prevRunning=" + running);
                        if (okNow) break;
                    }
                } catch (Throwable t) {
                    android.util.Log.w("Y700DeskHK", "ensureStarted err", t);
                }
            }
        }, "hk-ensure");
        t.setDaemon(true);
        t.start();
    }
}
