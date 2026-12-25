package com.y700.desk;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.LruCache;

import java.text.Collator;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** 应用列表、图标缓存、常用固定列表（后台加载不阻塞手柄焦点）。 */
final class AppRepo {
    static class Item {
        String pkg;
        String cls;
        String label;
        Intent launch;
        int cat = 4; // 0全部 1影音 2游戏 3社交 4工具
    }

    interface Listener { void onAppsChanged(); }

    private final Context ctx;
    private final PackageManager pm;
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final Handler main = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> iconCache = new LruCache<String, Bitmap>(80) {
        @Override protected int sizeOf(String key, Bitmap value) { return 1; }
    };
    private final List<Listener> listeners = new ArrayList<>();

    static final int MAX_DOCK = 7;
    static final int AREA_FAV = 1, AREA_DOCK = 2;

    volatile List<Item> all = new ArrayList<>();
    volatile Map<String, Item> byPkg = new ConcurrentHashMap<>();
    private volatile List<Item> dockMain = new ArrayList<>();
    private volatile List<Item> dockExt = new ArrayList<>();
    volatile boolean loading = false;
    private final List<String> defaultDockPkgs = new ArrayList<>();

    AppRepo(Context c) {
        ctx = c.getApplicationContext();
        pm = ctx.getPackageManager();
    }

    void addListener(Listener l) {
        synchronized (listeners) { if (!listeners.contains(l)) listeners.add(l); }
    }

    void removeListener(Listener l) {
        synchronized (listeners) { listeners.remove(l); }
    }

    private void notifyMain() {
        main.post(new Runnable() {
            @Override public void run() {
                List<Listener> copy;
                synchronized (listeners) { copy = new ArrayList<>(listeners); }
                for (Listener l : copy) l.onAppsChanged();
            }
        });
    }

    void loadAsync() {
        synchronized (this) {
            if (loading) return;
            loading = true;
        }
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    doLoad();
                } catch (Throwable ignored) {
                } finally {
                    loading = false;
                }
            }
        });
    }

    private void doLoad() {
        Intent intent = new Intent(Intent.ACTION_MAIN);
        intent.addCategory(Intent.CATEGORY_LAUNCHER);
        List<ResolveInfo> ris = pm.queryIntentActivities(intent, 0);
        List<Item> list = new ArrayList<>();
        Map<String, Item> map = new ConcurrentHashMap<>();
        String self = ctx.getPackageName();
        Collator col;
        try { col = Collator.getInstance(Locale.CHINA); } catch (Throwable t) { col = null; }
        final Collator fc = col;

        for (ResolveInfo ri : ris) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null || ai.packageName == null || self.equals(ai.packageName)) continue;
            Item it = new Item();
            it.pkg = ai.packageName;
            it.cls = ai.name;
            CharSequence lb = ri.loadLabel(pm);
            it.label = TextUtils.isEmpty(lb) ? ai.packageName : lb.toString();
            it.launch = new Intent(Intent.ACTION_MAIN)
                    .setComponent(new ComponentName(it.pkg, it.cls))
                    .addCategory(Intent.CATEGORY_LAUNCHER)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            it.cat = guessCat(pm, it.pkg, it.label);
            map.put(it.pkg, it);
            list.add(it);
        }
        Collections.sort(list, new Comparator<Item>() {
            @Override public int compare(Item a, Item b) {
                if (fc != null) return fc.compare(a.label, b.label);
                return a.label.compareToIgnoreCase(b.label);
            }
        });

        List<Item> dk = new ArrayList<>();
        Item browser = findFirstByPkg(map, "mark.via", "com.android.browser", "com.chrome.beta", "com.android.chrome");
        if (browser == null) browser = findLabelLike(list, "浏览器", "Browser");
        if (browser != null) dk.add(browser);
        else dk.add(makeSystemItem("浏览器", null, null));

        Item gallery = map.get("com.zui.gallery");
        if (gallery == null) gallery = findLabelLike(list, "图库", "相册");
        if (gallery != null) dk.add(gallery);
        else dk.add(makeSystemItem("图库", "com.zui.gallery", null));

        Item files = findLabelLike(list, "文件", "Files");
        if (files != null) dk.add(files);
        else dk.add(makeSystemItem("文件", "com.android.documentsui", null));

        Item settings = new Item();
        settings.pkg = "com.android.settings";
        settings.label = "设置";
        settings.launch = new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        settings.cat = 4;
        dk.add(settings);

        all = list;
        byPkg = map;
        defaultDockPkgs.clear();
        for (Item it : dk) if (it.pkg != null) defaultDockPkgs.add(it.pkg);
        refreshDock(false);
        refreshDock(true);
        main.post(new Runnable() {
            @Override public void run() { loadIconsInBackground(); }
        });
        notifyMain();
    }

    private void loadIconsInBackground() {
        io.execute(new Runnable() {
            @Override public void run() {
                List<Item> items = new ArrayList<>(all);
                items.addAll(dockMain);
                items.addAll(dockExt);
                int n = 0;
                for (Item it : items) {
                    if (iconCache.get(it.pkg) != null) continue;
                    Bitmap bmp = loadAppIcon(it);
                    if (bmp != null) iconCache.put(it.pkg, bmp);
                    n++;
                    if (n % 8 == 0) notifyMain();
                }
                notifyMain();
            }
        });
    }

    private Bitmap loadAppIcon(Item it) {
        try {
            Drawable d;
            if (it.cls != null) {
                ApplicationInfo ai = pm.getApplicationInfo(it.pkg, 0);
                // 取应用整体图标（比部分畸形 adaptive 前景更稳）
                d = ai.loadIcon(pm);
            } else {
                d = pm.getApplicationIcon(it.pkg);
            }
            if (d == null) return fallbackIcon(it.label);
            int sz = 160;
            Bitmap bmp = Bitmap.createBitmap(sz, sz, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bmp);
            d.setBounds(0, 0, sz, sz);
            d.draw(cv);
            return bmp;
        } catch (Throwable t) {
            return fallbackIcon(it.label);
        }
    }

    private Bitmap fallbackIcon(String label) {
        Bitmap bmp = Bitmap.createBitmap(160, 160, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(bmp);
        int color = (label != null && label.length() > 0) ? label.charAt(0) : 'A';
        int hue = (color * 47) % 360;
        PaintHolder.drawFallback(cv, android.graphics.Color.HSVToColor(new float[]{hue, 0.62f, 0.92f}),
                label != null && label.length() > 0 ? label.substring(0, 1) : "A");
        return bmp;
    }

    private static final class PaintHolder {
        static void drawFallback(Canvas cv, int bg, String text) {
            PaintCir(cv, bg);
            android.graphics.Paint p = Theme.text(84f, Color.WHITE, true);
            p.setTextAlign(android.graphics.Paint.Align.CENTER);
            cv.drawText(text, 80f, 106f, p);
        }
        static void PaintCir(Canvas cv, int color) {
            cv.drawRoundRect(0, 0, 160, 160, 36, 36, Theme.paint(color));
        }
    }

    Bitmap iconFor(Item it) {
        if (it == null) return null;
        Bitmap b = iconCache.get(it.pkg);
        if (b == null) {
            b = loadAppIcon(it);
            if (b != null) iconCache.put(it.pkg, b);
        }
        return b;
    }

    private Item findFirstByPkg(Map<String, Item> map, String... pkgs) {
        for (String p : pkgs) { Item it = map.get(p); if (it != null) return it; }
        return null;
    }

    private Item findLabelLike(List<Item> list, String... keys) {
        for (Item it : list) {
            for (String k : keys) if (it.label.contains(k)) return it;
        }
        return null;
    }

    private Item makeSystemItem(String label, String pkg, Intent launch) {
        Item it = new Item();
        it.label = label;
        it.pkg = pkg != null ? pkg : label;
        it.launch = launch;
        return it;
    }

    private int guessCat(PackageManager pm, String pkg, String label) {
        String p = (pkg + " " + label).toLowerCase(Locale.US);
        if (p.matches(".*(video|movie|player|film|music|bilibili|mpv|iqiyi|youku|qqmusic|netease|kugou|qqlive|migu|audio|影视|音乐|视频|播放|哔哩).*")) return 1;
        if (p.matches(".*(game|unity|unreal|mihoyo|tencent\\.tmgp|netease\\.game|游戏).*")) return 2;
        if (p.matches(".*(wechat|qq\\.com|social|chat|message|telegram|whatsapp|weibo|社交|聊天).*")) return 3;
        try {
            ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
            if (ai.category == ApplicationInfo.CATEGORY_VIDEO || ai.category == ApplicationInfo.CATEGORY_AUDIO) return 1;
            if (ai.category == ApplicationInfo.CATEGORY_GAME) return 2;
            if (ai.category == ApplicationInfo.CATEGORY_SOCIAL) return 3;
        } catch (Throwable ignored) { }
        return 4;
    }

    /** ext=false 平板主屏（沿用既有 favs/dock 键，兼容老数据）；ext=true 外接屏独立配置（extscr_* 前缀，与外屏 Dock 显隐开关 ext_dock 等既有键隔离）。 */
    private static String key(String name, boolean ext) { return ext ? ("extscr_" + name) : name; }

    List<Item> dock(boolean ext) { return ext ? dockExt : dockMain; }

    List<Item> favorites(boolean ext) {
        SharedPreferences sp = Store.sp(ctx);
        boolean userSet = sp.getBoolean(key("favs_user_set", ext), false);
        List<Item> out = new ArrayList<>();
        Map<String, Item> map = byPkg;
        if (ext) {
            // 外屏默认不预置常用（用户自己固定）；用户在外屏配置过则只读外屏自己的 favs，不跟随主屏
            if (!userSet) return out;
            String csv = sp.getString(key("favs", ext), "");
            if (!csv.isEmpty()) {
                for (String p : csv.split(",")) {
                    if (p.isEmpty()) continue;
                    Item it = map.get(p);
                    if (it != null && !out.contains(it)) out.add(it);
                }
            }
            return out;
        }
        if (userSet) {
            String csv = sp.getString("favs", "");
            if (!csv.isEmpty()) {
                for (String p : csv.split(",")) {
                    if (p.isEmpty()) continue;
                    Item it = map.get(p);
                    if (it != null && !out.contains(it)) out.add(it);
                }
            }
            return out;
        }
        // 主屏用户未自定义前：每次动态计算默认常用并填满 10 格
        for (String p : DEFAULT_PRIORITY) {
            Item it = map.get(p);
            if (it != null && !out.contains(it) && out.size() < 10) out.add(it);
        }
        for (Item it : all) {
            if (out.size() >= 10) break;
            if (!out.contains(it)) out.add(it);
        }
        return out;
    }

    private static final String[] DEFAULT_PRIORITY = {
        "tv.danmaku.bilibilihd", "com.visionmpv.vision_mpv_mobile", "com.visionmpv.tv",
        "mark.via", "com.tencent.mm", "com.zui.gallery", "com.netease.filmlytv",
        "cn.paperfly.workbench", "com.limelight.unofficialA", "com.zui.calendar",
        "com.quark.clouddrive", "com.chinasoul.bt", "com.zui.notes", "com.zui.deskclock"
    };

    private String buildDefaultFavsCsv() {
        String[] priority = {
            "tv.danmaku.bilibilihd", "com.visionmpv.vision_mpv_mobile", "com.visionmpv.tv",
            "mark.via", "com.tencent.mm", "com.zui.gallery", "com.netease.filmlytv",
            "cn.paperfly.workbench", "com.limelight.unofficialA", "com.zui.calendar",
            "com.quark.clouddrive", "com.chinasoul.bt", "com.zui.notes", "com.zui.deskclock"
        };
        List<String> pkgs = new ArrayList<>();
        for (String p : priority) {
            if (byPkg.containsKey(p) && !pkgs.contains(p) && pkgs.size() < 10) pkgs.add(p);
        }
        for (Item it : all) {
            if (pkgs.size() >= 10) break;
            if (!pkgs.contains(it.pkg)) pkgs.add(it.pkg);
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < pkgs.size(); i++) { if (i > 0) sb.append(','); sb.append(pkgs.get(i)); }
        return sb.toString();
    }

    boolean isFavorite(boolean ext, String pkg) {
        for (Item it : favorites(ext)) if (it.pkg.equals(pkg)) return true;
        return false;
    }

    void toggleFavorite(boolean ext, String pkg) {
        List<String> favs = currentFavPkgs(ext);
        List<String> dk = currentDockPkgs(ext);
        if (favs.contains(pkg)) { favs.remove(pkg); persistBoth(ext, favs, dk); }
        else { placeApp(ext, pkg, AREA_FAV, -1); }
    }

    private static String joinCsv(List<String> list) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < list.size(); i++) { if (i > 0) sb.append(','); sb.append(list.get(i)); }
        return sb.toString();
    }

    private List<String> csvToPkgs(String csv) {
        List<String> out = new ArrayList<>();
        if (csv != null && !csv.isEmpty()) {
            for (String p : csv.split(",")) {
                String t = p.trim();
                if (!t.isEmpty() && !out.contains(t)) out.add(t);
            }
        }
        return out;
    }

    private List<String> currentFavPkgs(boolean ext) {
        List<String> out = new ArrayList<>();
        for (Item it : favorites(ext)) out.add(it.pkg);
        return out;
    }

    private List<String> currentDockPkgs(boolean ext) {
        SharedPreferences sp = Store.sp(ctx);
        List<String> raw;
        if (sp.getBoolean(key("dock_user_set", ext), false)) {
            raw = csvToPkgs(sp.getString(key("dock", ext), ""));
        } else {
            // 默认 Dock 与常用互斥：已被常用占用的应用不再重复出现在默认 Dock
            // （外屏默认常用为空，所以外屏默认 Dock 取完整默认 Dock 候选，独立于主屏用户配置）
            Set<String> favSet = new HashSet<>(currentFavPkgs(ext));
            raw = new ArrayList<>();
            for (String p : defaultDockPkgs) if (!favSet.contains(p)) raw.add(p);
        }
        // 只保留已安装应用（防止卸载后残留无效包名）
        List<String> out = new ArrayList<>();
        for (String p : raw) if (byPkg.containsKey(p) && !out.contains(p)) out.add(p);
        return out;
    }

    void refreshDock(boolean ext) {
        List<Item> dl = new ArrayList<>();
        for (String p : currentDockPkgs(ext)) {
            Item it = byPkg.get(p);
            if (it != null) dl.add(it);
        }
        if (ext) dockExt = dl; else dockMain = dl;
    }

    boolean isInDock(boolean ext, String pkg) {
        if (pkg == null) return false;
        for (Item it : dock(ext)) if (pkg.equals(it.pkg)) return true;
        return false;
    }

    private void persistBoth(boolean ext, List<String> favs, List<String> dk) {
        Store.sp(ctx).edit()
                .putString(key("favs", ext), joinCsv(favs)).putBoolean(key("favs_user_set", ext), true)
                .putString(key("dock", ext), joinCsv(dk)).putBoolean(key("dock_user_set", ext), true)
                .apply();
        refreshDock(ext);
        notifyMain();
    }

    /** 将应用放到指定区（1=常用，2=Dock）的指定位置，自动从另一区移除，保证互斥。返回 false 表示目标已满未变更。 */
    boolean placeApp(boolean ext, String pkg, int area, int insertIndex) {
        if (pkg == null) return false;
        List<String> favs = currentFavPkgs(ext);
        List<String> dk = currentDockPkgs(ext);
        favs.remove(pkg);
        dk.remove(pkg);
        if (area == AREA_DOCK) {
            // 列表尚未落盘，容量不足直接 return 即无任何副作用（外屏与主屏同样上限 MAX_DOCK）
            if (dk.size() >= MAX_DOCK) return false;
            int pos = insertIndex < 0 ? dk.size() : Math.max(0, Math.min(insertIndex, dk.size()));
            dk.add(pos, pkg);
        } else {
            // 默认插入到最前面（置顶即靠前），拖拽指定位置时按显式 insertIndex 插入
            int pos = insertIndex < 0 ? 0 : Math.max(0, Math.min(insertIndex, favs.size()));
            favs.add(pos, pkg);
        }
        persistBoth(ext, favs, dk);
        return true;
    }

    void removeFromDock(boolean ext, String pkg) {
        List<String> favs = currentFavPkgs(ext);
        List<String> dk = currentDockPkgs(ext);
        if (dk.remove(pkg)) persistBoth(ext, favs, dk);
    }

    void removeFromFav(boolean ext, String pkg) {
        List<String> favs = currentFavPkgs(ext);
        List<String> dk = currentDockPkgs(ext);
        if (favs.remove(pkg)) persistBoth(ext, favs, dk);
    }
}
