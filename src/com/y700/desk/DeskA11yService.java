package com.y700.desk;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.WindowManager;
import android.view.accessibility.AccessibilityEvent;

/**
 * 桌面无障碍服务：
 * 1) 全局导航动作（返回/主页/多任务）；
 * 2) 提供 TYPE_ACCESSIBILITY_OVERLAY 全局悬浮小窗宿主——无需被 ZUI 强制重置的 SYSTEM_ALERT_WINDOW 权限，
 *    窗口位于系统无障碍层、天然悬浮于所有 App 之上，支持 FLAG_NOT_FOCUSABLE 不抢遥控/键盘焦点。
 */
public class DeskA11yService extends AccessibilityService {
    private static DeskA11yService sInst;
    private static final String COMP = "com.y700.desk/com.y700.desk.DeskA11yService";

    interface OverlayReadyCallback { void onReady(boolean ok); }

    @Override public void onServiceConnected() {
        super.onServiceConnected();
        sInst = this;
        Log.i("Y700DeskA11y", "service connected");
    }

    @Override public boolean onUnbind(android.content.Intent intent) {
        sInst = null;
        return super.onUnbind(intent);
    }

    @Override public void onDestroy() {
        sInst = null;
        super.onDestroy();
    }

    @Override public void onAccessibilityEvent(AccessibilityEvent event) { }
    @Override public void onInterrupt() { }

    static boolean isConnected() { return sInst != null; }

    static WindowManager overlayWindowManager() {
        DeskA11yService s = sInst;
        if (s == null) return null;
        try { return (WindowManager) s.getSystemService(Context.WINDOW_SERVICE); }
        catch (Throwable t) { return null; }
    }

    /** 确保无障碍服务已连接（未连接时尝试 root 开启并最多等待约 5 秒）。 */
    static void ensureOverlayService(final Context ctx, final OverlayReadyCallback cb) {
        if (sInst != null) { cb.onReady(true); return; }
        final Context app = ctx.getApplicationContext();
        final Handler h = new Handler(Looper.getMainLooper());
        new Thread(new Runnable() {
            @Override public void run() {
                try {
                    String cur = Settings.Secure.getString(app.getContentResolver(),
                            Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    String merged;
                    if (cur == null || cur.isEmpty() || "null".equals(cur)) merged = COMP;
                    else if (cur.contains("com.y700.desk")) merged = cur;
                    else merged = cur + ":" + COMP;
                    RootExec.run("settings put secure enabled_accessibility_services '" + merged
                            + "'; settings put secure accessibility_enabled 1", 6000);
                } catch (Throwable t) {
                    Log.w("Y700DeskA11y", "ensureOverlayService root err " + t);
                }
            }
        }, "a11y-enable").start();

        h.postDelayed(new Runnable() {
            int n = 0;
            @Override public void run() {
                if (sInst != null) { cb.onReady(true); return; }
                if (++n > 25) { cb.onReady(false); return; }
                h.postDelayed(this, 200);
            }
        }, 200);
    }

    static boolean doGlobal(int globalAction) {
        DeskA11yService s = sInst;
        if (s == null) return false;
        try { return s.performGlobalAction(globalAction); } catch (Throwable t) { return false; }
    }
}
