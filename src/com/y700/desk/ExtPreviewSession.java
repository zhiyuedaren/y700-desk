// 源自 y700-extend-cast @ 42b639870ccd9ae21a6e4fea302156ada256db04：probe/src/com/y700/probe/ExtPreviewSession.java
// （改动说明：包名改为 com.y700.desk；Binder 获取改走本仓库 MonitorClient/MonitorBridge，去除老 VdBridge/Bridge 依赖；
//   在 lockHardwareCanvas 返回 null 时补回收 bmp 防 bitmap 泄漏）
package com.y700.desk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.ColorSpace;
import android.graphics.RectF;
import android.hardware.HardwareBuffer;
import android.os.SystemClock;
import android.util.Log;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;

import java.util.Locale;

/**
 * 可复用的「外接屏抓帧回显会话」（App 侧，挂在一个已有的预览 SurfaceView 上）。
 * 拉取式：工作线程调 MonitorClient.next() 拉 HardwareBuffer，在本 App 进程内画自己的 Surface。
 * 守护从不持有/绘制 App 的 Surface，App 被杀或 Surface 重建都不会让守护崩溃。
 */
public class ExtPreviewSession implements SurfaceHolder.Callback {
    static final String TAG = "Y700DeskPV";

    private final Context appCtx;
    private final SurfaceView sv;
    private final Object surfaceLock = new Object();

    private Thread worker;
    private volatile boolean enabled = true;
    private volatile boolean running;
    private volatile boolean paused;

    private volatile int displayId = -1;
    private volatile int capW = 0, capH = 0;
    private volatile int targetFps = 60;
    private Surface mSurface;

    public volatile float fps;
    public volatile float avgCapMs;
    public volatile float avgDrawMs;
    public volatile boolean secure;
    public volatile String lastError = "";
    public volatile long totalFrames;

    public interface Listener {
        void onSecureChanged(boolean secure);
    }
    private volatile Listener listener;

    public ExtPreviewSession(Context ctx, SurfaceView sv) {
        this.appCtx = ctx.getApplicationContext();
        this.sv = sv;
        sv.getHolder().addCallback(this);
    }

    public void setListener(Listener l) { this.listener = l; }

    public void setSource(int extDisplayId, int capW, int capH, int fps) {
        boolean dispChanged = this.displayId != extDisplayId;
        this.displayId = extDisplayId;
        this.capW = capW;
        this.capH = capH;
        if (fps > 0) this.targetFps = Math.min(120, fps);
        if (dispChanged) secure = false;
        synchronized (surfaceLock) {
            if (shouldRunLocked() && (worker == null || !worker.isAlive())) {
                running = true;
                worker = new Thread(this::loop, "desk-ext-preview");
                worker.start();
            }
        }
    }

    public void setFps(int fps) {
        if (fps > 0) this.targetFps = Math.min(120, fps);
    }

    public void setEnabled(boolean on) { enabled = on; syncWorker(); }
    public void setPaused(boolean p) { paused = p; syncWorker(); }
    public boolean isPaused() { return paused; }
    public void start() { enabled = true; paused = false; syncWorker(); }
    public void stop() { enabled = false; syncWorker(); }

    public void release() {
        stop();
        sv.getHolder().removeCallback(this);
    }

    private boolean shouldRunLocked() {
        return enabled && !paused && displayId > 0 && mSurface != null && mSurface.isValid();
    }

    private void syncWorker() {
        Thread toJoin = null;
        synchronized (surfaceLock) {
            if (shouldRunLocked()) {
                if (worker == null || !worker.isAlive()) {
                    running = true;
                    worker = new Thread(this::loop, "desk-ext-preview");
                    worker.start();
                }
            } else {
                running = false;
                toJoin = worker;
            }
        }
        if (toJoin != null && toJoin != Thread.currentThread()) joinQuiet(toJoin, 800);
        synchronized (surfaceLock) {
            if (!running) worker = null;
        }
    }

    private static void joinQuiet(Thread t, long ms) {
        try { t.join(ms); } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
        if (t.isAlive()) Log.w(TAG, "worker still alive after join " + ms + "ms");
    }

    @Override public void surfaceCreated(SurfaceHolder h) {
        synchronized (surfaceLock) { mSurface = h.getSurface(); }
        syncWorker();
    }

    @Override public void surfaceChanged(SurfaceHolder h, int format, int w, int height) {
        synchronized (surfaceLock) { mSurface = h.getSurface(); }
        syncWorker();
    }

    @Override public void surfaceDestroyed(SurfaceHolder h) {
        synchronized (surfaceLock) { mSurface = null; running = false; }
        Thread t;
        synchronized (surfaceLock) { t = worker; }
        if (t != null && t != Thread.currentThread()) joinQuiet(t, 800);
        synchronized (surfaceLock) { if (worker == t) worker = null; }
    }

    private void loop() {
        android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_DISPLAY);
        Bitmap prevBmp = null;
        HardwareBuffer prevHb = null;
        long tWinStart = SystemClock.uptimeMillis();
        long nFrames = 0, sumCap = 0, sumDraw = 0;
        long nextFrameNs = 0;
        int lastFw = 0, lastFh = 0;

        try {
            while (running) {
                int disp, w, h, fpsLimit;
                Surface s;
                synchronized (surfaceLock) {
                    if (!shouldRunLocked()) break;
                    disp = displayId; w = capW; h = capH; fpsLimit = targetFps; s = mSurface;
                }

                long intervalNs = 1_000_000_000L / Math.max(1, fpsLimit);
                long nowNs = System.nanoTime();
                if (nextFrameNs == 0 || nowNs > nextFrameNs + 50_000_000L) nextFrameNs = nowNs;
                long remNs = nextFrameNs - nowNs;
                if (remNs > 2_500_000L) {
                    long sleepMs = (remNs - 2_000_000L) / 1_000_000L;
                    try { Thread.sleep(Math.max(1, sleepMs)); } catch (InterruptedException ignored) { }
                    while (running && System.nanoTime() < nextFrameNs) { /* short spin */ }
                }
                nextFrameNs += intervalNs;
                long tDraw0 = SystemClock.uptimeMillis();

                if (MonitorClient.binder() == null) {
                    MonitorClient.ensureBinder(appCtx, 600);
                    synchronized (surfaceLock) { if (!shouldRunLocked()) break; }
                    if (MonitorClient.binder() == null) {
                        lastError = "no_binder";
                        SystemClock.sleep(200);
                        continue;
                    }
                }

                MonitorClient.Reply rep = MonitorClient.next(disp, w, h);
                synchronized (surfaceLock) {
                    if (!running || s != mSurface || !mSurface.isValid()) {
                        if (rep.hb != null) rep.hb.close();
                        break;
                    }
                }

                if (rep.secure != secure) {
                    secure = rep.secure;
                    Listener l = listener;
                    if (l != null) try { l.onSecureChanged(secure); } catch (Throwable ignored) { }
                }

                if (rep.hb == null) {
                    lastError = rep.err != null ? rep.err : "null frame";
                    SystemClock.sleep(20);
                    continue;
                }

                Canvas c = null;
                boolean drew = false;
                try {
                    ColorSpace cs = resolveColorSpace(rep.csName);
                    Bitmap bmp = Bitmap.wrapHardwareBuffer(rep.hb, cs);
                    synchronized (surfaceLock) {
                        Surface cur = mSurface;
                        if (running && cur != null && cur == s && cur.isValid() && bmp != null) {
                            c = cur.lockHardwareCanvas();
                            if (c != null) {
                                int vw = c.getWidth(), vh = c.getHeight();
                                int bw = bmp.getWidth(), bh = bmp.getHeight();
                                c.drawColor(Color.BLACK);
                                float k = Math.min(vw / (float) bw, vh / (float) bh);
                                float dw = bw * k, dh = bh * k;
                                float l = (vw - dw) * 0.5f, tp = (vh - dh) * 0.5f;
                                RectF dst = new RectF(l, tp, l + dw, tp + dh);
                                c.drawBitmap(bmp, null, dst, null);
                                cur.unlockCanvasAndPost(c);
                                drew = true;
                            }
                        }
                    }
                    if (drew) {
                        lastFw = rep.hb.getWidth();
                        lastFh = rep.hb.getHeight();
                        if (prevBmp != null) prevBmp.recycle();
                        if (prevHb != null) prevHb.close();
                        prevBmp = bmp; prevHb = rep.hb; bmp = null;
                        long nowMs = SystemClock.uptimeMillis();
                        nFrames++;
                        totalFrames++;
                        sumCap += rep.capMs;
                        sumDraw += (nowMs - tDraw0);
                        if (lastError.length() > 0) lastError = "";
                    }
                    if (bmp != null) bmp.recycle();
                } catch (Throwable t) {
                    lastError = t.toString();
                    Log.w(TAG, "draw err " + t);
                } finally {
                    if (rep.hb != null && rep.hb != prevHb) rep.hb.close();
                }

                long now = SystemClock.uptimeMillis();
                if (now - tWinStart >= 1000) {
                    long dt = now - tWinStart;
                    ExtPreviewSession.this.fps = nFrames * 1000f / dt;
                    avgCapMs = nFrames > 0 ? (float) (sumCap / (double) nFrames) : 0;
                    avgDrawMs = nFrames > 0 ? (float) (sumDraw / (double) nFrames) : 0;
                    Log.i(TAG, String.format(Locale.US, "size=%dx%d fps=%.1f cap=%.1fms draw=%.1fms secure=%b",
                            lastFw, lastFh, ExtPreviewSession.this.fps, avgCapMs, avgDrawMs, secure)
                            + (lastError.isEmpty() ? "" : " err=" + lastError));
                    nFrames = 0; sumCap = 0; sumDraw = 0; tWinStart = now;
                }
            }
        } catch (Throwable t) {
            lastError = t.toString();
            Log.e(TAG, "loop fatal " + t);
        } finally {
            if (prevBmp != null) try { prevBmp.recycle(); } catch (Throwable ignored) { }
            if (prevHb != null) try { prevHb.close(); } catch (Throwable ignored) { }
            Log.i(TAG, "loop exit disp=" + displayId);
        }
    }

    private static ColorSpace resolveColorSpace(String name) {
        if (name != null && !name.isEmpty()) {
            try { return ColorSpace.get(ColorSpace.Named.valueOf(name)); } catch (Throwable ignored) { }
        }
        return ColorSpace.get(ColorSpace.Named.SRGB);
    }

    public static float[] mapToExt(float vx, float vy, float viewW, float viewH, int extW, int extH) {
        if (viewW <= 0 || viewH <= 0 || extW <= 0 || extH <= 0) return new float[]{0, 0};
        float k = Math.min(viewW / extW, viewH / extH);
        float dw = extW * k, dh = extH * k;
        float l = (viewW - dw) * 0.5f, tp = (viewH - dh) * 0.5f;
        float x = Math.max(l, Math.min(l + dw - 0.5f, vx));
        float y = Math.max(tp, Math.min(tp + dh - 0.5f, vy));
        return new float[]{(x - l) / dw * extW, (y - tp) / dh * extH};
    }

    public static boolean insidePicture(float vx, float vy, float viewW, float viewH, int extW, int extH) {
        if (viewW <= 0 || viewH <= 0 || extW <= 0 || extH <= 0) return false;
        float k = Math.min(viewW / extW, viewH / extH);
        float dw = extW * k, dh = extH * k;
        float l = (viewW - dw) * 0.5f, tp = (viewH - dh) * 0.5f;
        return vx >= l && vx <= l + dw && vy >= tp && vy <= tp + dh;
    }
}
