package com.y700.desk;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.os.Binder;
import android.os.Bundle;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.Process;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileWriter;
import java.lang.reflect.Method;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 新 desk 自带的 root 拉帧与定向触控守护（app_process 启动，独立于 HomeKeyDaemon，互不 grab 冲突）：
 * - 不注册系统 ServiceManager 服务名（彻底无服务名冲突、无 hidden API/SELinux getService 限制）；
 * - 本地 Binder 通过广播 Bundle.putBinder 直接交给 com.y700.desk（action=com.y700.desk.HANDOVER）；
 * - code 10：拉取一帧（ScreenCaptureSource.captureOnce，直接抓物理外接屏）；
 * - code 20：多点触摸注入到参数指定的 targetDisplayId（无全局 injDisp 状态，deviceId=-1，tprof=2 策略）；
 * - code 21：定向按键注入到参数指定的 displayId（供工具栏「外屏返回」等使用）；
 * - code 22：存活探测。
 */
public final class MonitorDaemon {
    private static final String LOCK_DIR = "/data/local/tmp/.y700_desk_mon.lock";
    private static final String PID_FILE = "/data/local/tmp/.y700_desk_mon.pid";
    private static final String STAMP_FILE = "/data/local/tmp/.y700_desk_mon.stamp";
    private static final String IFACE = "y700desk.mon";
    private static final File PREFS_XML = new File("/data/user/0/com.y700.desk/shared_prefs/y700desk.xml");

    private static Context sysCtx;
    private static Object inputManager;
    private static Method injectMethod, motionSetDisplay, keySetDisplay;
    private static final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();

    public static void main(String[] args) {
        File lock = new File(LOCK_DIR);
        if (!lock.mkdir()) {
            System.out.println("MonitorDaemon lock exists, exit");
            return;
        }
        try {
            FileWriter fw = new FileWriter(PID_FILE);
            fw.write(String.valueOf(Process.myPid()));
            fw.close();
            FileWriter sw = new FileWriter(STAMP_FILE);
            sw.write(args != null && args.length > 0 ? args[0] : "");
            sw.close();
        } catch (Throwable ignored) { }

        try { Looper.prepareMainLooper(); } catch (Throwable ignored) { }
        initReflection();
        // ActivityThread.systemMain 必须在已 prepare 的主线程调用
        ensureSysCtx();
        ScreenCaptureSource.setContext(sysCtx);
        System.out.println("MonitorDaemon started pid=" + Process.myPid() + " sysCtx=" + (sysCtx != null));

        final IBinder svc = new Binder() {
            @Override
            protected boolean onTransact(int code, Parcel data, Parcel reply, int flags) {
                try {
                    if (code < 10 || code > 23) return super.onTransact(code, data, reply, flags);
                    data.enforceInterface(IFACE);
                    switch (code) {
                        case 10: return handleCapture(data, reply);
                        case 20: return handleTouch(data, reply);
                        case 21: return handleKey(data, reply);
                        case 23: return handleKeyAction(data, reply);
                        case 22:
                            reply.writeNoException();
                            reply.writeInt(1);
                            return true;
                        default:
                            return super.onTransact(code, data, reply, flags);
                    }
                } catch (Throwable t) {
                    try {
                        if (reply != null) {
                            reply.setDataSize(0);
                            reply.setDataPosition(0);
                            reply.writeException(t instanceof Exception ? (Exception) t : new RuntimeException(t));
                        }
                    } catch (Throwable ignored) { }
                    return true;
                }
            }
        };

        // 周期把 Binder 推给本 App（App 重启进程后 ≤3 秒自动重获 Binder，无需任何跨包文件权限）
        scheduler.scheduleWithFixedDelay(new Runnable() {
            @Override public void run() { sendHandover(svc); }
        }, 300, 3000, TimeUnit.MILLISECONDS);

        // App 主动请求立即交接：App 发 action=PING_MON_DAEMON 广播，守护收到马上回发 HANDOVER
        try {
            BroadcastReceiver req = new BroadcastReceiver() {
                @Override public void onReceive(Context context, Intent intent) { sendHandover(svc); }
            };
            IntentFilter f = new IntentFilter("com.y700.desk.action.PING_MON_DAEMON");
            if (sysCtx != null) {
                if (android.os.Build.VERSION.SDK_INT >= 33) {
                    sysCtx.registerReceiver(req, f, 2); // Context.RECEIVER_EXPORTED
                } else {
                    sysCtx.registerReceiver(req, f);
                }
            }
        } catch (Throwable t) {
            System.out.println("register req receiver err " + t);
        }

        while (lock.exists()) {
            try { Thread.sleep(1500); } catch (Throwable ignored) { }
        }
        System.out.println("MonitorDaemon lock removed, exiting");
        System.exit(0);
    }

    private static void sendHandover(IBinder svc) {
        try {
            if (sysCtx == null) return;
            Intent it = new Intent("com.y700.desk.HANDOVER");
            it.setPackage("com.y700.desk");
            Bundle b = new Bundle();
            b.putBinder("binder", svc);
            it.putExtra("b", b);
            sysCtx.sendBroadcast(it);
        } catch (Throwable t) {
            System.out.println("sendHandover err " + t);
        }
    }

    private static void initReflection() {
        try {
            Class<?> imgCls = Class.forName("android.hardware.input.InputManagerGlobal");
            inputManager = imgCls.getMethod("getInstance").invoke(null);
            injectMethod = imgCls.getMethod("injectInputEvent", android.view.InputEvent.class, int.class);
        } catch (Throwable t) { System.out.println("init IM err " + t); }
        try { motionSetDisplay = MotionEvent.class.getMethod("setDisplayId", int.class); } catch (Throwable t) { System.out.println("setDisplay Motion err " + t); }
        try { keySetDisplay = KeyEvent.class.getMethod("setDisplayId", int.class); } catch (Throwable t) { System.out.println("setDisplay Key err " + t); }
    }

    private static void ensureSysCtx() {
        if (sysCtx != null) return;
        try {
            Class<?> at = Class.forName("android.app.ActivityThread");
            Object atObj = at.getMethod("systemMain").invoke(null);
            sysCtx = (Context) at.getMethod("getSystemContext").invoke(atObj);
        } catch (Throwable t) {
            System.out.println("sysCtx init err " + t);
        }
    }

    private static boolean handleCapture(Parcel data, Parcel reply) {
        int dispId = data.readInt();
        int capW = data.readInt();
        int capH = data.readInt();
        long token = Binder.clearCallingIdentity();
        ScreenCaptureSource.Frame fr = null;
        String err = null;
        try {
            fr = ScreenCaptureSource.captureOnce(dispId, capW, capH);
            err = fr.err;
        } catch (Throwable t) {
            err = String.valueOf(t);
        } finally {
            Binder.restoreCallingIdentity(token);
        }
        reply.writeNoException();
        reply.writeString(err);
        reply.writeString(fr != null && fr.cs != null ? fr.cs.getName() : null);
        reply.writeInt(fr != null && fr.secure ? 1 : 0);
        reply.writeLong(fr != null ? fr.capMs : 0L);
        if (fr != null && fr.hb != null) {
            try {
                reply.writeInt(1);
                fr.hb.writeToParcel(reply, 0);
            } finally {
                fr.hb.close();
            }
        } else {
            reply.writeInt(0);
        }
        return true;
    }

    private static boolean handleTouch(Parcel data, Parcel reply) {
        int targetDisp = data.readInt();
        int masked = data.readInt();
        int idx = data.readInt();
        long downTime = data.readLong();
        int n = data.readInt();
        boolean ok = false;
        MotionEvent ev = null;
        try {
            if (n > 0 && n <= 10 && targetDisp > 0) {
                MotionEvent.PointerProperties[] props = new MotionEvent.PointerProperties[n];
                MotionEvent.PointerCoords[] coords = new MotionEvent.PointerCoords[n];
                for (int i = 0; i < n; i++) {
                    float x = data.readFloat();
                    float y = data.readFloat();
                    int pid = data.readInt();
                    MotionEvent.PointerProperties pp = new MotionEvent.PointerProperties();
                    pp.id = pid;
                    pp.toolType = MotionEvent.TOOL_TYPE_FINGER;
                    props[i] = pp;
                    MotionEvent.PointerCoords pc = new MotionEvent.PointerCoords();
                    pc.x = x;
                    pc.y = y;
                    pc.pressure = 1f;
                    pc.size = 1f;
                    coords[i] = pc;
                }
                int action = masked | (idx << MotionEvent.ACTION_POINTER_INDEX_SHIFT);
                long now = SystemClock.uptimeMillis();
                // deviceId 必须 -1（Via 等 Chromium WebView 才认拖拽 MOVE）；tprof=2：mode=1 异步 + 当前时间戳
                ev = MotionEvent.obtain(downTime, now, action, n, props, coords,
                        0, 0, 1f, 1f, -1, 0, InputDevice.SOURCE_TOUCHSCREEN, 0);
                if (motionSetDisplay != null) motionSetDisplay.invoke(ev, targetDisp);
                ok = (Boolean) injectMethod.invoke(inputManager, ev, 1);
            }
        } catch (Throwable t) {
            System.out.println("inject touch err " + t);
        } finally {
            if (ev != null) ev.recycle();
        }
        reply.writeNoException();
        reply.writeInt(ok ? 1 : 0);
        return true;
    }

    private static boolean handleKey(Parcel data, Parcel reply) {
        int targetDisp = data.readInt();
        int keyCode = data.readInt();
        boolean ok = false;
        try {
            long now = SystemClock.uptimeMillis();
            int devId = -1;
            KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0, 0, devId, 0, 0, InputDevice.SOURCE_KEYBOARD);
            KeyEvent up = new KeyEvent(now, now + 30, KeyEvent.ACTION_UP, keyCode, 0, 0, devId, 0, 0, InputDevice.SOURCE_KEYBOARD);
            if (keySetDisplay != null) {
                keySetDisplay.invoke(down, targetDisp);
                keySetDisplay.invoke(up, targetDisp);
            }
            boolean r1 = (Boolean) injectMethod.invoke(inputManager, down, 0);
            boolean r2 = (Boolean) injectMethod.invoke(inputManager, up, 0);
            ok = r1 && r2;
        } catch (Throwable t) {
            System.out.println("inject key err " + t);
        }
        reply.writeNoException();
        reply.writeInt(ok ? 1 : 0);
        return true;
    }

    private static boolean handleKeyAction(Parcel data, Parcel reply) {
        int targetDisp = data.readInt();
        int keyCode = data.readInt();
        int action = data.readInt();
        long downTime = data.readLong();
        int repeat = data.readInt();
        boolean ok = false;
        try {
            long now = SystemClock.uptimeMillis();
            KeyEvent ev = new KeyEvent(downTime > 0 ? downTime : now, now, action, keyCode, repeat, 0, -1, 0, 0, InputDevice.SOURCE_KEYBOARD);
            if (keySetDisplay != null) keySetDisplay.invoke(ev, targetDisp);
            ok = (Boolean) injectMethod.invoke(inputManager, ev, 0);
        } catch (Throwable t) {
            System.out.println("inject key action err " + t);
        }
        reply.writeNoException();
        reply.writeInt(ok ? 1 : 0);
        return true;
    }
}
