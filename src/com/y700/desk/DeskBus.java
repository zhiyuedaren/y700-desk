package com.y700.desk;

import android.app.Activity;

import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.Map;

/** 进程内多屏 Activity 实例注册表（主屏桌面 / 外屏桌面）。 */
final class DeskBus {
    private static final Map<Integer, WeakReference<MainActivity>> instances = new HashMap<>();

    static synchronized void register(int displayId, MainActivity a) {
        instances.put(displayId, new WeakReference<>(a));
    }

    static synchronized void unregister(int displayId, MainActivity a) {
        WeakReference<MainActivity> r = instances.get(displayId);
        if (r != null && r.get() == a) instances.remove(displayId);
    }

    static synchronized MainActivity mainActivity() {
        WeakReference<MainActivity> r = instances.get(0);
        if (r != null && r.get() != null && !r.get().isFinishing()) return r.get();
        // 桌面 Activity 若不在 display 0（例如迁移过），找第一个非外屏专用实例
        for (Map.Entry<Integer, WeakReference<MainActivity>> e : instances.entrySet()) {
            if (e.getKey() != 0 && e.getValue().get() != null) return e.getValue().get();
        }
        return null;
    }

    static synchronized MainActivity activityOn(int displayId) {
        WeakReference<MainActivity> r = instances.get(displayId);
        MainActivity a = r != null ? r.get() : null;
        if (a != null && a.isFinishing()) return null;
        return a;
    }

    static synchronized boolean hasSecondaryOn(int extDisplayId) {
        MainActivity a = activityOn(extDisplayId);
        return a != null;
    }

    static synchronized java.util.List<MainActivity> allActivities() {
        java.util.ArrayList<MainActivity> out = new java.util.ArrayList<>();
        for (Map.Entry<Integer, WeakReference<MainActivity>> e : instances.entrySet()) {
            MainActivity a = e.getValue().get();
            if (a != null && !a.isFinishing()) out.add(a);
        }
        return out;
    }

    static synchronized void finishSecondary() {
        for (Map.Entry<Integer, WeakReference<MainActivity>> e : instances.entrySet()) {
            if (e.getKey() != 0) {
                final MainActivity a = e.getValue().get();
                if (a != null && !a.isFinishing()) a.runOnUiThread(new Runnable() {
                    @Override public void run() { a.finish(); }
                });
            }
        }
    }

    static synchronized void finishAllSecondaryImmediate(Activity caller) {
        for (Map.Entry<Integer, WeakReference<MainActivity>> e : instances.entrySet()) {
            if (e.getKey() != 0 && caller != e.getValue().get()) {
                final MainActivity a = e.getValue().get();
                if (a != null && !a.isFinishing()) a.runOnUiThread(new Runnable() {
                    @Override public void run() { a.finish(); }
                });
            }
        }
    }
}
