// 源自 y700-extend-cast @ 42b639870ccd9ae21a6e4fea302156ada256db04：probe/src/com/y700/probe/ScreenCaptureSource.java
// （改动说明：包名改为 com.y700.desk；去掉对老守护 Injector.ctx() 的引用，改由 MonitorDaemon.setContext 注入系统 Context）
package com.y700.desk;

import android.content.Context;
import android.graphics.ColorSpace;
import android.hardware.HardwareBuffer;
import android.hardware.display.DisplayManager;
import android.os.IBinder;
import android.os.Parcel;
import android.os.SystemClock;
import android.util.Log;
import android.view.Display;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.HashMap;
import java.util.Map;

/**
 * 守护侧（root app_process）外接屏抓帧源：只负责 ScreenCapture.captureDisplay，
 * 不持有任何 App 的 Surface、不创建任何抓帧线程、不做绘制（拉取式，App 来一帧抓一帧）。
 */
public final class ScreenCaptureSource {
    static final String TAG = "Y700DeskCap";
    private static final Object LOCK = new Object();

    static final int MAX_CAP_W = 3040;
    static final int MAX_CAP_H = 1710;

    private static volatile Context sCtx;

    static void setContext(Context c) { sCtx = c; }

    public static final class Frame {
        public HardwareBuffer hb;
        public ColorSpace cs;
        public boolean secure;
        public long capMs;
        public String err;
    }

    private static final class Entry {
        long physicalId = -1;
        IBinder token;
        Object capArgs;
        int capW = -1, capH = -1;
    }

    private static final Map<Integer, Entry> ENTRIES = new HashMap<>();

    private static Class<?> scCls, dcaCls, bCls, shbCls;
    private static Constructor<?> bCtor;
    private static Method mSetSize, mBuild, mCapDisplay, mGetHb, mGetCs, mSecure;
    private static boolean reflectReady;

    private ScreenCaptureSource() { }

    private static synchronized boolean ensureReflect() {
        if (reflectReady) return true;
        try {
            scCls = Class.forName("android.window.ScreenCapture");
            dcaCls = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs");
            bCls = Class.forName("android.window.ScreenCapture$DisplayCaptureArgs$Builder");
            shbCls = Class.forName("android.window.ScreenCapture$ScreenshotHardwareBuffer");
            bCtor = bCls.getConstructor(IBinder.class);
            mSetSize = bCls.getMethod("setSize", int.class, int.class);
            mBuild = bCls.getMethod("build");
            mCapDisplay = scCls.getMethod("captureDisplay", dcaCls);
            mGetHb = shbCls.getMethod("getHardwareBuffer");
            mGetCs = shbCls.getMethod("getColorSpace");
            try {
                mSecure = shbCls.getMethod("containsSecureLayers");
            } catch (Throwable t) {
                mSecure = null;
            }
            reflectReady = true;
            return true;
        } catch (Throwable t) {
            Log.e(TAG, "reflect init fail " + t);
            return false;
        }
    }

    public static int[] sourceSize(int displayId) {
        try {
            Context c = sCtx;
            DisplayManager dm = c != null ? (DisplayManager) c.getSystemService(Context.DISPLAY_SERVICE) : null;
            Display d = dm != null ? dm.getDisplay(displayId) : null;
            if (d != null && d.getMode() != null) {
                int w = d.getMode().getPhysicalWidth(), h = d.getMode().getPhysicalHeight();
                if (w > 0 && h > 0) return new int[]{w, h};
            }
        } catch (Throwable t) {
            Log.w(TAG, "sourceSize err d=" + displayId + " " + t);
        }
        return new int[]{1280, 720};
    }

    public static int[] defaultCapSize(int displayId) {
        int[] src = sourceSize(displayId);
        double k = Math.min(1.0, Math.min(MAX_CAP_W / (double) src[0], MAX_CAP_H / (double) src[1]));
        int w = Math.max(64, ((int) Math.round(src[0] * k)) & ~1);
        int h = Math.max(64, ((int) Math.round(src[1] * k)) & ~1);
        return new int[]{w, h};
    }

    private static void buildCapArgs(Entry e, int w, int h) throws Exception {
        Object builder = bCtor.newInstance(e.token);
        mSetSize.invoke(builder, w, h);
        e.capArgs = mBuild.invoke(builder);
        e.capW = w;
        e.capH = h;
    }

    private static Entry getOrCreateEntry(int displayId, int w, int h) throws Exception {
        Entry e = ENTRIES.get(displayId);
        if (e == null || e.token == null) {
            long pid = physicalIdOfDisplay(displayId);
            if (pid < 0) throw new IllegalStateException("no physical id for display " + displayId);
            IBinder token = displayToken(pid);
            if (token == null) throw new IllegalStateException("no display token for physical " + pid);
            if (e == null) {
                e = new Entry();
                ENTRIES.put(displayId, e);
            }
            e.physicalId = pid;
            e.token = token;
            e.capW = e.capH = -1;
            Log.i(TAG, "token ready d=" + displayId + " physical=" + pid);
        }
        if (e.capArgs == null || e.capW != w || e.capH != h) {
            buildCapArgs(e, w, h);
            Log.i(TAG, "capArgs d=" + displayId + " " + w + "x" + h);
        }
        return e;
    }

    private static void invalidate(int displayId) {
        Entry e = ENTRIES.remove(displayId);
        if (e != null) {
            e.token = null;
            e.capArgs = null;
        }
    }

    public static Frame captureOnce(int displayId, int capW, int capH) {
        Frame out = new Frame();
        long t0 = SystemClock.uptimeMillis();
        if (displayId <= 0) {
            out.err = "bad displayId " + displayId;
            return out;
        }
        if (!ensureReflect()) {
            out.err = "ScreenCapture reflection unavailable";
            return out;
        }
        if (capW <= 0 || capH <= 0) {
            int[] def = defaultCapSize(displayId);
            capW = def[0];
            capH = def[1];
        }
        capW = Math.min(4096, Math.max(64, capW)) & ~1;
        capH = Math.min(4096, Math.max(64, capH)) & ~1;

        synchronized (LOCK) {
            for (int attempt = 0; attempt < 2; attempt++) {
                HardwareBuffer hb = null;
                try {
                    Entry e = getOrCreateEntry(displayId, capW, capH);
                    Object shb = mCapDisplay.invoke(null, e.capArgs);
                    if (shb == null) {
                        invalidate(displayId);
                        if (attempt == 0) continue;
                        out.err = "captureDisplay returned null";
                        return out;
                    }
                    hb = (HardwareBuffer) mGetHb.invoke(shb);
                    if (hb == null) {
                        invalidate(displayId);
                        if (attempt == 0) continue;
                        out.err = "HardwareBuffer null";
                        return out;
                    }
                    out.cs = (ColorSpace) mGetCs.invoke(shb);
                    if (mSecure != null) {
                        try { out.secure = (Boolean) mSecure.invoke(shb); } catch (Throwable ignored) { }
                    }
                    out.hb = hb;
                    out.capMs = SystemClock.uptimeMillis() - t0;
                    return out;
                } catch (Throwable t) {
                    if (hb != null) try { hb.close(); } catch (Throwable ignored) { }
                    invalidate(displayId);
                    out.err = t.toString();
                    if (attempt == 1) {
                        Log.w(TAG, "captureOnce err d=" + displayId + " " + t);
                        return out;
                    }
                }
            }
        }
        out.capMs = SystemClock.uptimeMillis() - t0;
        return out;
    }

    static long physicalIdOfDisplay(int displayId) {
        try {
            Class<?> dmg = Class.forName("android.hardware.display.DisplayManagerGlobal");
            Method gi = dmg.getDeclaredMethod("getInstance");
            gi.setAccessible(true);
            Object inst = gi.invoke(null);
            Method gdi = dmg.getDeclaredMethod("getDisplayInfo", int.class);
            gdi.setAccessible(true);
            Object info = gdi.invoke(inst, displayId);
            if (info == null) return -1;
            Object addr = info.getClass().getField("address").get(info);
            if (addr != null) {
                Class<?> pc = Class.forName("android.view.DisplayAddress$Physical");
                if (pc.isInstance(addr)) {
                    return (Long) pc.getMethod("getPhysicalDisplayId").invoke(addr);
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "physicalIdOfDisplay err " + t);
        }
        return -1;
    }

    static IBinder displayToken(long physicalId) {
        try {
            Class<?> sm = Class.forName("android.os.ServiceManager");
            Method gs = sm.getDeclaredMethod("getService", String.class);
            gs.setAccessible(true);
            IBinder sf = (IBinder) gs.invoke(null, "SurfaceFlingerAIDL");
            if (sf == null) return null;
            Parcel data = Parcel.obtain(), reply = Parcel.obtain();
            try {
                data.writeInterfaceToken("android.gui.ISurfaceComposer");
                data.writeLong(physicalId);
                boolean ok = sf.transact(7, data, reply, 0);
                if (!ok) return null;
                reply.readException();
                return reply.readStrongBinder();
            } finally {
                data.recycle();
                reply.recycle();
            }
        } catch (Throwable t) {
            Log.w(TAG, "displayToken err " + t);
            return null;
        }
    }
}
