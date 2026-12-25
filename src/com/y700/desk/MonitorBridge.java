package com.y700.desk;

import android.content.Context;
import android.util.Log;

/** 拉起/保活 MonitorDaemon（root app_process，setsid 脱离 su 进程组 + 独立 mkdir 锁 + APK stamp 随升级换血）。 */
final class MonitorBridge {
    private static final String TAG = "MonitorBridge";
    private static final String PID_FILE = "/data/local/tmp/.y700_desk_mon.pid";
    private static final String LOCK_DIR = "/data/local/tmp/.y700_desk_mon.lock";
    private static final String STAMP_FILE = "/data/local/tmp/.y700_desk_mon.stamp";
    private static volatile long lastCheckMs = 0;

    static void ensureStartedAsync(final Context context) {
        long now = System.currentTimeMillis();
        if (now - lastCheckMs < 8000) return;
        lastCheckMs = now;
        final String apkPath = context.getApplicationInfo().sourceDir;
        final String apkStamp = String.valueOf(new java.io.File(apkPath).lastModified());
        Thread t = new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String aliveCheck = "PID=$(cat " + PID_FILE + " 2>/dev/null); "
                            + "if [ -n \"$PID\" ] && [ -d /proc/$PID ] && grep -q MonitorDaemon /proc/$PID/cmdline 2>/dev/null; then echo RUNNING; else echo DEAD; fi";
                    RootExec.Result st = RootExec.run(aliveCheck, 3000);
                    boolean running = st.ok && st.out.contains("RUNNING");
                    if (!running && !st.ok) {
                        Log.w(TAG, "root unavailable for MonitorDaemon: " + st.out);
                    }
                    RootExec.Result stampRes = RootExec.run("cat " + STAMP_FILE + " 2>/dev/null", 2000);
                    boolean stampMatch = stampRes.ok && stampRes.out.trim().equals(apkStamp);
                    if (running && stampMatch) return;

                    String cleanup = "PID=$(cat " + PID_FILE + " 2>/dev/null); "
                            + "if [ -n \"$PID\" ] && [ -d /proc/$PID ] && grep -q MonitorDaemon /proc/$PID/cmdline 2>/dev/null; then kill $PID 2>/dev/null; sleep 0.2; kill -9 $PID 2>/dev/null; fi; "
                            + "rm -rf " + LOCK_DIR;
                    RootExec.run(cleanup, 3000);

                    String startCmd = "export PATH=/system/bin:$PATH; "
                            + "CLASSPATH='" + apkPath + "' setsid nohup /system/bin/app_process /system/bin "
                            + "com.y700.desk.MonitorDaemon " + apkStamp + " </dev/null >/data/local/tmp/y700_desk_mon.log 2>&1 &";
                    RootExec.run(startCmd, 4000);
                    Log.i(TAG, "MonitorDaemon ensured start runningPrev=" + running + " stampMatch=" + stampMatch);
                } catch (Throwable t) {
                    Log.w(TAG, "ensureStarted err", t);
                }
            }
        }, "mon-ensure");
        t.setDaemon(true);
        t.start();
    }
}
