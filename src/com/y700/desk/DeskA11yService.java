package com.y700.desk;

import android.accessibilityservice.AccessibilityService;
import android.util.Log;
import android.view.accessibility.AccessibilityEvent;

/** 仅用于全局导航动作（返回/主页/多任务），不读取窗口内容。 */
public class DeskA11yService extends AccessibilityService {
    private static DeskA11yService sInst;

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

    static boolean doGlobal(int globalAction) {
        DeskA11yService s = sInst;
        if (s == null) return false;
        try { return s.performGlobalAction(globalAction); } catch (Throwable t) { return false; }
    }
}
