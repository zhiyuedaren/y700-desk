package com.y700.desk;

import android.content.Context;
import android.content.Intent;
import android.hardware.HardwareBuffer;
import android.os.IBinder;
import android.os.Parcel;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** App 侧与新 desk 的 root 守护 MonitorDaemon 的 Binder 客户端（无 FIFO、无系统服务名）。 */
public final class MonitorClient {
    public static final int CODE_CAPTURE_ONCE = 10;
    private static final String IFACE = "y700desk.mon";

    private static volatile IBinder binder;
    private static volatile long lastPingMs;
    private static final ExecutorService keyExecutor = Executors.newSingleThreadExecutor();

    public static final class Reply {
        public HardwareBuffer hb;
        public String csName;
        public boolean secure;
        public long capMs;
        public String err;
    }

    private MonitorClient() { }

    static IBinder binder() { return binder; }

    static void attach(IBinder b) {
        if (b == null) return;
        IBinder old = binder;
        if (old == b) return;
        try {
            b.linkToDeath(new IBinder.DeathRecipient() {
                @Override public void binderDied() {
                    if (binder == b) binder = null;
                }
            }, 0);
        } catch (Throwable ignored) { }
        binder = b;
        android.util.Log.i("MonitorClient", "binder attached " + b);
    }

    static IBinder ensureBinder(final Context ctx, long waitMs) {
        IBinder b = binder;
        if (b != null && b.isBinderAlive()) return b;
        long now = System.currentTimeMillis();
        if (now - lastPingMs > 1500) {
            lastPingMs = now;
            try {
                MonitorBridge.ensureStartedAsync(ctx.getApplicationContext());
                Intent ping = new Intent("com.y700.desk.action.PING_MON_DAEMON");
                ctx.getApplicationContext().sendBroadcast(ping);
            } catch (Throwable ignored) { }
        }
        long deadline = System.currentTimeMillis() + Math.max(0, Math.min(waitMs, 1500));
        while (System.currentTimeMillis() < deadline) {
            b = binder;
            if (b != null && b.isBinderAlive()) return b;
            try { Thread.sleep(50); } catch (InterruptedException e) { Thread.currentThread().interrupt(); break; }
        }
        return binder;
    }

    static Reply next(int displayId, int capW, int capH) {
        Reply out = new Reply();
        IBinder b = binder;
        if (b == null) {
            out.err = "no_binder";
            return out;
        }
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(IFACE);
            d.writeInt(displayId);
            d.writeInt(capW);
            d.writeInt(capH);
            boolean ok = b.transact(CODE_CAPTURE_ONCE, d, r, 0);
            if (!ok) {
                out.err = "transact false";
                return out;
            }
            r.readException();
            out.err = r.readString();
            out.csName = r.readString();
            out.secure = r.readInt() != 0;
            out.capMs = r.readLong();
            if (r.readInt() != 0) {
                HardwareBuffer hb = HardwareBuffer.CREATOR.createFromParcel(r);
                if (out.err == null || out.err.isEmpty()) out.hb = hb;
                else hb.close();
            }
            if (out.err != null && out.err.isEmpty()) out.err = null;
            return out;
        } catch (Throwable t) {
            out.err = String.valueOf(t);
            binder = null;
            return out;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** 同步 Binder 串行注入多点触摸（保证同一调用线程 DOWN/MOVE/UP 严格按序到达守护）。 */
    static boolean injectTouch(int targetDisplayId, int maskedAction, int actionIndex, long downTime,
                               float[] xs, float[] ys, int[] ids, int n) {
        IBinder b = binder;
        if (b == null || n <= 0) return false;
        Parcel d = Parcel.obtain(), r = Parcel.obtain();
        try {
            d.writeInterfaceToken(IFACE);
            d.writeInt(targetDisplayId);
            d.writeInt(maskedAction);
            d.writeInt(actionIndex);
            d.writeLong(downTime);
            d.writeInt(n);
            for (int i = 0; i < n; i++) {
                d.writeFloat(xs[i]);
                d.writeFloat(ys[i]);
                d.writeInt(ids[i]);
            }
            boolean ok = b.transact(20, d, r, 0);
            if (!ok) return false;
            r.readException();
            return r.readInt() != 0;
        } catch (Throwable t) {
            android.util.Log.w("MonitorClient", "injectTouch err " + t);
            binder = null;
            return false;
        } finally {
            d.recycle();
            r.recycle();
        }
    }

    /** 异步向指定 displayId 注入一次按键（DOWN+UP），供「外屏返回」等本机工具栏按钮调用。 */
    static void injectKeyAsync(final int targetDisplayId, final int keyCode) {
        if (targetDisplayId < 0) return;
        keyExecutor.execute(new Runnable() {
            @Override public void run() {
                IBinder b = binder;
                if (b == null) return;
                Parcel d = Parcel.obtain(), r = Parcel.obtain();
                try {
                    d.writeInterfaceToken(IFACE);
                    d.writeInt(targetDisplayId);
                    d.writeInt(keyCode);
                    if (b.transact(21, d, r, 0)) {
                        r.readException();
                        r.readInt();
                    }
                } catch (Throwable t) {
                    android.util.Log.w("MonitorClient", "injectKey err " + t);
                } finally {
                    d.recycle();
                    r.recycle();
                }
            }
        });
    }

    /** 异步向指定 displayId 注入指定动作的按键事件（DOWN/UP + repeatCount），供全屏手柄直控外屏。 */
    static void injectKeyActionAsync(final int targetDisplayId, final int keyCode, final int action,
                                     final long downTime, final int repeat) {
        if (targetDisplayId < 0) return;
        keyExecutor.execute(new Runnable() {
            @Override public void run() {
                IBinder b = binder;
                if (b == null) return;
                Parcel d = Parcel.obtain(), r = Parcel.obtain();
                try {
                    d.writeInterfaceToken(IFACE);
                    d.writeInt(targetDisplayId);
                    d.writeInt(keyCode);
                    d.writeInt(action);
                    d.writeLong(downTime > 0 ? downTime : android.os.SystemClock.uptimeMillis());
                    d.writeInt(repeat);
                    if (b.transact(23, d, r, 0)) {
                        r.readException();
                        r.readInt();
                    }
                } catch (Throwable t) {
                    android.util.Log.w("MonitorClient", "injectKeyAction err " + t);
                } finally {
                    d.recycle();
                    r.recycle();
                }
            }
        });
    }
}
