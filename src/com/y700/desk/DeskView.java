package com.y700.desk;

import android.app.ActivityOptions;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.net.Uri;
import android.os.BatteryManager;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.View;
import android.widget.OverScroller;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

    /** 纯 Java 自绘桌面视图：平板与外接屏共用视觉语言，完整支持手柄与小米遥控器。 */
final class DeskView extends View implements ModeController.Listener, AppRepo.Listener {
    private static final String TAG = "Y700DeskView";

    private static final int POP_NONE = 0, POP_MODE = 1, POP_SETTINGS = 2, POP_CTX = 3, POP_RES = 4, POP_HELP = 5;
    private static final String[] CATS = {"全部", "影音娱乐", "游戏", "社交", "效率工具"};
    private static final String[] WEEK = {"星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"};

    private static final int K_GRID = 1, K_HERO = 2, K_DOCK = 3, K_DRAWER = 4, K_CAT = 5, K_MODAL = 6, K_ALLAPPS = 7, K_SETTINGS = 8;

    static class Hit {
        final RectF touch;
        final RectF ring;
        final String key;
        final int kind;
        Hit(float x, float y, float w, float h, float rx, float ry, float rw, float rh, String key, int kind) {
            touch = new RectF(x, y, x + w, y + h);
            ring = new RectF(rx, ry, rx + rw, ry + rh);
            this.key = key;
            this.kind = kind;
        }
    }

    private static final class HItem {
        final String cap, text;
        HItem(String cap, String text) { this.cap = cap; this.text = text; }
    }

    private final MainActivity host;
    private final ModeController mc;
    private final InputTracker tracker;
    private final AppRepo repo;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final SimpleDateFormat tf = new SimpleDateFormat("HH:mm", Locale.getDefault());

    private boolean isExternal;
    private Theme th;
    private String focusKey = "grid:0";
    private String savedFocusKey = "grid:0";
    private List<Hit> lastHits = new ArrayList<>();
    private final Map<String, String> modalActions = new HashMap<>();
    private final RectF modalCard = new RectF();

    private static final float FAV_CW = (1520f - 96f - 4 * 20f) / 5f;
    private static final float FAV_COL_STRIDE = FAV_CW + 20f;
    private static final float FAV_VIEW_W = 5 * FAV_COL_STRIDE - 20f;
    private static final float FAV_GRID_TOP = 360f;
    private static final float FAV_GRID_H = 2 * 168f + 14f;
    // 外接屏「常用应用」区（独立配置）：1920×1080 画布，6 列 × 2 行、横向连续像素滑动，交互与主屏横屏一致
    private static final float EXT_FAV_MARGIN = 110f;
    private static final int EXT_FAV_VISIBLE_COLS = 6;
    private static final float EXT_FAV_TOP = 392f;
    private static final float EXT_FAV_CW = (1920f - 2f * EXT_FAV_MARGIN - (EXT_FAV_VISIBLE_COLS - 1) * 20f) / EXT_FAV_VISIBLE_COLS;
    private static final float EXT_FAV_ROW_H = 176f;
    private static final float EXT_FAV_GRID_H = 2f * EXT_FAV_ROW_H + 14f;
    private static final float TOUCH_SLOP = 14f;
    private static final float BACK_SWIPE_MIN_DX = 110f;

    private boolean drawerOpen = false;
    private int drawerCat = 0;
    private int drawerFirstRow = 0;
    private float drawerScroll = 0f;
    private final OverScroller drawerScroller;
    private String searchQuery = "";
    private List<AppRepo.Item> drawerCache = new ArrayList<>();

    private int popup = POP_NONE;
    private AppRepo.Item ctxItem = null;
    private long restoreConfirmUntil = 0;

    private String toastText = "";
    private long toastUntil = 0;

    private float downX, downY, lastTouchX, lastTouchY;
    private int touchAxis = 0; // 0 未锁定方向, 1 纵向像素滚动, 2 右往左横滑返回
    private VelocityTracker velTracker = null;
    private Hit downHit = null;
    private boolean touchMoved = false, longTouchFired = false;

    private int batteryPct = 80;
    private long lastBatQueryMs = 0;
    private boolean bypassToggling = false;
    private final Runnable powerTick = new Runnable() {
        @Override public void run() {
            if (!isAttachedToWindow()) return;
            PowerMonitor.get(host.getApplicationContext());
            invalidate();
            h.postDelayed(this, 2800L);
        }
    };
    private List<AppRepo.Item> favCache = new ArrayList<>();
    private long favCacheTime = 0;
    private float favScrollX = 0f;
    private final OverScroller favScroller;
    private float portFavScroll = 0f;
    private final OverScroller portFavScroller;

    // 首页拖拽移动（常用 <-> Dock）状态与投放热区（每次 onDraw 更新）
    private boolean dragging = false;
    private boolean holdMenuActive = false; // 长按触摸弹出的菜单：松手保留菜单，继续拖动则转为拖拽图标
    private AppRepo.Item dragItem = null;
    private float dragX, dragY;
    private final RectF favDropZone = new RectF();
    private final RectF dockDropZone = new RectF();

    private final Runnable touchLongTask = new Runnable() {
        @Override public void run() {
            if (touchMoved || downHit == null || dragging) return;
            AppRepo.Item it = itemForHit(downHit);
            if (it != null) {
                longTouchFired = true;
                // 首页长按：先弹菜单（松手可点菜单项）；若手指继续移动则自动收菜单转为拖拽
                openCtxMenu(it);
                if (!drawerOpen && popup == POP_CTX
                        && (downHit.kind == K_GRID || downHit.kind == K_DOCK)) {
                    holdMenuActive = true;
                }
                invalidate();
            }
        }
    };

    DeskView(MainActivity act, boolean isExternal) {
        super(act);
        this.host = act;
        this.isExternal = isExternal;
        this.mc = ModeController.get(act);
        this.tracker = InputTracker.get(act);
        this.repo = MainActivity.sharedRepo(act);
        this.drawerScroller = new OverScroller(act);
        this.favScroller = new OverScroller(act);
        this.portFavScroller = new OverScroller(act);
        // 必须 false：若设为 true，ZUI 在遥控器/手柄按键使窗口退出 touchMode 拿到 View 焦点时，
        // 会给窗口叠加一层约 25% 黑纱（表现为情境提示出现时屏幕灰蒙蒙变暗）。自绘焦点由 Activity 按键分发驱动。
        setFocusable(false);
        h.postDelayed(powerTick, 2800L);
        setFocusableInTouchMode(false);
        refreshTheme();
        focusKey = isExternal ? "dock:0" : "grid:0";
    }

    void setExternalMode(boolean ext) {
        if (this.isExternal != ext) {
            this.isExternal = ext;
            focusKey = homeDefaultFocus();
            drawerOpen = false;
            popup = POP_NONE;
            favCacheTime = 0;
            favScroller.abortAnimation();
            removeCallbacks(favAnimFrame);
            favScrollX = 0f;
        }
    }

    /** 首页默认焦点：主屏固定常用首项；外屏常用为空时落 Dock（有 Dock 项落第一项，否则落「全部应用」）。 */
    private String homeDefaultFocus() {
        if (!isExternal) return "grid:0";
        if (!getFavsCached().isEmpty()) return "grid:0";
        return repo.dock(true).isEmpty() ? "dock_all" : "dock:0";
    }

    private List<AppRepo.Item> currentDock() { return repo.dock(isExternal); }

    private void refreshTheme() {
        boolean dark = Store.dark(host);
        if (th == null || th.dark != dark) th = new Theme(dark);
    }

    void cleanup() {
        h.removeCallbacks(touchLongTask);
        removeCallbacks(scrollAnimFrame);
        removeCallbacks(favAnimFrame);
        removeCallbacks(portFavAnimFrame);
        drawerScroller.abortAnimation();
        favScroller.abortAnimation();
        portFavScroller.abortAnimation();
    }

    void resetToHome() {
        drawerOpen = false;
        dragging = false;
        dragItem = null;
        resetDrawerScroll();
        favScroller.abortAnimation();
        removeCallbacks(favAnimFrame);
        favScrollX = 0f;
        portFavScroller.abortAnimation();
        removeCallbacks(portFavAnimFrame);
        portFavScroll = 0f;
        popup = POP_NONE;
        focusKey = homeDefaultFocus();
        invalidate();
    }

    @Override public void onModeChanged() { refreshTheme(); postInvalidate(); }

    @Override public void onAppsChanged() { favCacheTime = 0; postInvalidate(); }

    void toast(String s) {
        toastText = s;
        toastUntil = android.os.SystemClock.uptimeMillis() + 2300;
        h.removeCallbacks(toastClear);
        h.postDelayed(toastClear, 2400);
        postInvalidate();
    }

    private final Runnable toastClear = new Runnable() { @Override public void run() { postInvalidate(); } };

    private boolean isControlledScreen() {
        MainActivity target = MainActivity.resolveTargetInstance(host);
        return target == host;
    }

    private boolean shouldDrawFocus() {
        return tracker.hasAny() && !tracker.touchMode && isControlledScreen() && !isPointerDesktopUi();
    }

    private boolean isPortrait() { return !isExternal && getHeight() > getWidth(); }
    private float designW() { return isExternal ? 1920f : (isPortrait() ? 1080f : 1520f); }
    private float designH() {
        if (isExternal) return 1080f;
        if (isPortrait()) return getWidth() > 0 ? (1080f * getHeight() / (float) getWidth()) : 1725f;
        return 952f;
    }

    private float[] toDesign(float x, float y) {
        float dw = designW(), dh = designH();
        float s = Math.min(getWidth() / dw, getHeight() / dh);
        float ox = (getWidth() - dw * s) * 0.5f;
        float oy = (getHeight() - dh * s) * 0.5f;
        return new float[]{(x - ox) / s, (y - oy) / s};
    }

    // ==================== 主绘制入口 ====================
    @Override protected void onDraw(Canvas c) {
        this.cHelper = c;
        super.onDraw(c);
        refreshTheme();
        long now = android.os.SystemClock.uptimeMillis();
        if (now - lastBatQueryMs > 20000) queryBattery();

        int w = getWidth(), h = getHeight();
        if (w <= 0 || h <= 0) return;
        Theme.drawWallpaper(c, w, h, th.dark);

        float dw = designW(), dh = designH();
        float s = Math.min(w / dw, h / dh);
        float ox = (w - dw * s) * 0.5f;
        float oy = (h - dh * s) * 0.5f;

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);

        List<Hit> hits = new ArrayList<>();
        modalActions.clear();

        if (popup != POP_NONE) {
            // 底层照常画当前所在页面（抽屉长按菜单时底层仍是抽屉，不跳回首页）但不可聚焦
            drawBaseLayer(c, new ArrayList<Hit>());
            c.drawRect(0, 0, dw, dh, Theme.paint(0x780A162C));
            if (popup == POP_MODE) drawModePopup(c, hits);
            else if (popup == POP_SETTINGS) drawSettingsPopup(c, hits);
            else if (popup == POP_HELP) drawHelpPopup(c, hits);
            else if (popup == POP_CTX) drawCtxPopup(c, hits);
            else if (popup == POP_RES) drawResPopup(c, hits);
        } else {
            drawBaseLayer(c, hits);
        }

        lastHits = new ArrayList<>(hits);
        Hit cur = findHit(hits, focusKey);
        if (cur == null && !hits.isEmpty()) {
            // 默认落到更安全的焦点：优先当前同类网格项（避免焦点因滑动离屏后跳到搜索框或模式卡）
            int preferKind = drawerOpen ? K_DRAWER : (focusKey != null && focusKey.startsWith("grid:") ? K_GRID : -1);
            cur = null;
            for (Hit cand : hits) if (cand.kind == preferKind) { cur = cand; break; }
            if (cur == null) cur = hits.get(0);
            focusKey = cur.key;
        }

        if (shouldDrawFocus() && cur != null) {
            float r = Math.min(cur.ring.width(), 30f);
            c.drawRoundRect(cur.ring.left - 4, cur.ring.top - 4, cur.ring.right + 4, cur.ring.bottom + 4, r + 6, r + 6,
                    Theme.stroke(withAlpha(th.blue, 0x44), 10f));
            c.drawRoundRect(cur.ring.left - 1.5f, cur.ring.top - 1.5f, cur.ring.right + 1.5f, cur.ring.bottom + 1.5f, r, r,
                    Theme.stroke(th.blue, 3.2f));
        }

        if (dragging && dragItem != null) {
            drawDragOverlay(c, dw, dh);
        }

        if (now < toastUntil && toastText != null && !toastText.isEmpty()) {
            Paint tp = Theme.text(18f, Color.WHITE, false);
            tp.setTextAlign(Paint.Align.CENTER);
            float tw = tp.measureText(toastText) + 48f;
            float tx = (dw - tw) / 2f, ty = 66f;
            rr(c, tx, ty, tw, 44f, 22f, Theme.paint(0xE6162A4B));
            tp.setTextAlign(Paint.Align.LEFT);
            c.drawText(toastText, tx + 24f, ty + 29f, tp);
        }

        c.restore();
    }

    private static Hit scaleHit(Hit h, float ks, float ox, float oy) {
        return new Hit(
                h.touch.left * ks + ox, h.touch.top * ks + oy,
                h.touch.width() * ks, h.touch.height() * ks,
                h.ring.left * ks + ox, h.ring.top * ks + oy,
                h.ring.width() * ks, h.ring.height() * ks,
                h.key, h.kind);
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private void queryBattery() {
        lastBatQueryMs = android.os.SystemClock.uptimeMillis();
        try {
            Intent st = host.getApplicationContext().registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (st != null) {
                int lv = st.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
                int sc = st.getIntExtra(BatteryManager.EXTRA_SCALE, -1);
                if (lv >= 0 && sc > 0) batteryPct = Math.round(lv * 100f / sc);
            }
        } catch (Throwable ignored) { }
    }

    private List<AppRepo.Item> getFavsCached() {
        long now = android.os.SystemClock.uptimeMillis();
        if (now - favCacheTime > 2000) {
            favCache = repo.favorites(isExternal);
            favCacheTime = now;
        }
        return favCache;
    }

    private void drawBaseLayer(Canvas c, List<Hit> hits) {
        if (isExternal) {
            float dw = designW(), dh = designH();
            List<Hit> baseHits = new ArrayList<>();
            drawExternal(c, baseHits);
            if (drawerOpen) {
                float ks = Math.min(dw / 1520f, dh / 952f);
                float kox = (dw - 1520f * ks) / 2f, koy = (dh - 952f * ks) / 2f;
                c.save();
                c.translate(kox, koy);
                c.scale(ks, ks);
                List<Hit> dhits = new ArrayList<>();
                drawDrawer(c, dhits);
                c.restore();
                for (Hit item : dhits) hits.add(scaleHit(item, ks, kox, koy));
            } else {
                hits.addAll(baseHits);
            }
        } else if (drawerOpen) {
            drawDrawer(c, hits);
        } else {
            drawTablet(c, hits);
        }
    }

    private void drawStatusRow(Canvas c, float dw) {
        c.drawText("Y700 Desk", 48, 35, Theme.text(19f, th.textMain, true));
        int st = mc.state();
        String modeLabel = st == ModeController.ST_EXTEND ? "扩展模式" : st == ModeController.ST_MIRROR ? "镜像模式" : (mc.isCableConnected() ? "已插线待连" : "未接外屏");
        float chipW = modeLabel.length() * 14f + 36f;
        rr(c, 166, 16, chipW, 26, 13, Theme.paint(th.blueSoft));
        c.drawCircle(179, 29, 3.2f, Theme.paint(th.blue));
        c.drawText(modeLabel, 190, 35, Theme.text(13.5f, th.dark ? 0xFF8EC2FF : th.blueStrong, true));

        // 右上角状态行：统一中心线 cy，时钟右对齐，电量文字与电池图标中心对齐，WiFi 图标清晰可辨
        float cy = 28.5f;
        String timeStr = tf.format(Calendar.getInstance().getTime());
        Paint timeP = Theme.text(19f, th.textMain, true);
        timeP.setTextAlign(Paint.Align.RIGHT);
        c.drawText(timeStr, dw - 44, cy + 19f * 0.35f, timeP);
        float curX = dw - 44 - timeP.measureText(timeStr) - 28f;

        PowerMonitor.Snap ps = PowerMonitor.get(host.getApplicationContext());
        if (ps != null && ps.level >= 0) batteryPct = ps.level;
        int batCol = ps != null && ps.charging ? (th.dark ? 0xFF4ADE80 : 0xFF16A34A) : (ps != null && ps.bypass ? th.blue : th.textSub);
        float batW = 30f, batH = 18f, batX = curX - batW;
        rr(c, batX, cy - batH / 2f, batW, batH, 4.5f, Theme.stroke(batCol, 2.2f));
        rr(c, batX + batW - 0.5f, cy - 4f, 3f, 8f, 1.2f, Theme.paint(batCol));
        float innerW = (batW - 7f) * Math.max(0, Math.min(100, batteryPct)) / 100f;
        if (innerW > 0.8f) rr(c, batX + 3.5f, cy - 5.5f, innerW, 11f, 2f, Theme.paint(batCol));
        Paint bp = Theme.text(15f, th.textSub, false);
        bp.setTextAlign(Paint.Align.RIGHT);
        String bstr = batteryPct + "%";
        c.drawText(bstr, batX - 10f, cy + 15f * 0.35f, bp);
        curX = batX - 10f - bp.measureText(bstr) - 14f;

        if (!isExternal) {
            String csTxt = ps != null
                    ? PowerMonitor.chargeStatusText(ps.plugged, ps.charging, ps.bypass, ps.maintStopLevel) : "未充电";
            int cBg, cFg, cDot;
            if ("充电中".equals(csTxt)) {
                cBg = th.dark ? 0x2622C55E : 0x1622C55E;
                cFg = th.dark ? 0xFF4ADE80 : 0xFF15803D;
                cDot = th.dark ? 0xFF4ADE80 : 0xFF22C55E;
            } else if ("旁路直供".equals(csTxt)) {
                cBg = th.blueSoft; cFg = th.blueStrong; cDot = th.blue;
            } else if (csTxt.startsWith("限充") || "保养停充".equals(csTxt)) {
                cBg = th.dark ? 0x26F59E0B : 0x1AD97706;
                cFg = th.dark ? 0xFFFBBF24 : 0xFFB45309;
                cDot = th.dark ? 0xFFFBBF24 : 0xFFF59E0B;
            } else if (ps != null && ps.plugged) {
                cBg = th.blueSoft; cFg = th.blueStrong; cDot = th.blue;
            } else {
                cBg = th.glass; cFg = th.textSub; cDot = th.textFaint;
            }
            curX = drawStatusChip(c, curX, cy, csTxt, cBg, cFg, cDot) - 8f;
            boolean bOn = ps != null && ps.bypass;
            String bTxt = (ps == null || !ps.bypassKnown) ? "旁路 未知" : (bOn ? "旁路 已开" : "旁路 未开");
            curX = drawStatusChip(c, curX, cy, bTxt,
                    bOn ? th.blue : th.glass,
                    bOn ? Color.WHITE : th.textSub,
                    bOn ? Color.WHITE : th.textFaint) - 12f;
        }

        Theme.drawIcon(c, "wifi", curX - 13.5f, cy, 27, th.textSub);
        curX -= 27f + 14f;
        if (tracker.hasGamepad) {
            Theme.drawIcon(c, "gamepad", curX - 12.5f, cy, 25, tracker.activeType == InputTracker.GAMEPAD ? th.blue : th.textSub);
            curX -= 25f + 14f;
        }
        if (tracker.hasRemote) {
            Theme.drawIcon(c, "remote", curX - 11f, cy, 22, tracker.activeType == InputTracker.REMOTE ? th.blue : th.textSub);
        }
    }

    private float drawStatusChip(Canvas c, float rightX, float cy, String txt, int bgCol, int fgCol, int dotCol) {
        Paint tp = Theme.text(12.5f, fgCol, true);
        float w = tp.measureText(txt) + 30f;
        float l = rightX - w;
        rr(c, l, cy - 13f, w, 26f, 13f, Theme.paint(bgCol));
        c.drawCircle(l + 12f, cy, 3.8f, Theme.paint(dotCol));
        c.drawText(txt, l + 21f, cy + 4.5f, tp);
        return l;
    }

    /** 动态宽度 Dock：只画真实 Dock 应用 + 全部应用入口（K_ALLAPPS 独立类型，不与 dock 索引冲突）。 */
    private void drawHomeDock(Canvas c, List<Hit> hits, float dw, float dy0, float dockH) {
        List<AppRepo.Item> dk = repo.dock(false);
        int n = dk.size();
        float L = 24f, R = 108f, padR = 24f, FP = 114f;
        // 固定尾区宽度 = 竖线前偏移(18) + 两个固定槽(FP + R) + 右留白(padR)，加上左 L 后常量合计 264
        float fixedConst = 18f + FP + R + L + padR;
        float pitch = n > 0 ? Math.min(114f, Math.max(80f, (dw - 96f - fixedConst) / n)) : 114f;
        float sepOffset = L + n * pitch + 4f;
        float fix1 = sepOffset + 14f;
        float fix2 = fix1 + FP;
        float dockW = fix2 + R + padR;
        float dx0 = (dw - dockW) / 2f;
        rr(c, dx0, dy0, dockW, dockH, 34, Theme.paint(th.glass));
        rr(c, dx0, dy0, dockW, dockH, 34, Theme.stroke(th.glassBorder, 1.5f));
        float slotY = dy0 + (dockH - 120f) / 2f + 10f;
        float itemX = dx0 + L;
        for (int i = 0; i < n; i++) {
            AppRepo.Item it = dk.get(i);
            drawDockItem(c, it.label, it, null, itemX, slotY, false);
            hits.add(new Hit(itemX - 6, dy0 + 4, 108, 112, itemX, dy0 + 8, 96, 102, "dock:" + i, K_DOCK));
            itemX += pitch;
        }
        // 分隔竖线 + 两个固定位（全部应用、我们自己的桌面设置）始终保留，空 Dock 也完整显示
        float sepX = dx0 + sepOffset;
        c.drawRect(sepX, dy0 + 34, sepX + 1.5f, dy0 + dockH - 34, Theme.paint(th.glassBorder));
        float fix1X = dx0 + fix1, fix2X = dx0 + fix2;
        drawDockItem(c, "全部应用", null, "allapps", fix1X, slotY, true);
        hits.add(new Hit(fix1X - 6, dy0 + 4, 108, 112, fix1X, dy0 + 8, 96, 102, "dock_all", K_ALLAPPS));
        drawDockItem(c, "桌面设置", null, "settings", fix2X, slotY, true);
        hits.add(new Hit(fix2X - 6, dy0 + 4, 108, 112, fix2X, dy0 + 8, 96, 102, "dock_settings", K_SETTINGS));
        dockDropZone.set(dx0 - 12f, dy0 - 12f, dx0 + dockW + 12f, dy0 + dockH + 12f);
    }

    // ==================== 平板桌面 ====================
    private void drawTablet(Canvas c, List<Hit> hits) {
        if (isPortrait()) { drawTabletPortrait(c, hits); return; }
        float dw = 1520f;
        drawStatusRow(c, dw);

        Calendar cal = Calendar.getInstance();
        c.drawText(tf.format(cal.getTime()), 48, 170, Theme.text(82f, th.textMain, false));
        String date = (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日  " + WEEK[cal.get(Calendar.DAY_OF_WEEK) - 1];
        c.drawText(date, 48, 208, Theme.text(20f, th.textSub, false));

        float ex = dw - 48 - 344, ey = 104, ew = 344, eh = 132;
        rr(c, ex, ey, ew, eh, 26, Theme.paint(th.glass));
        rr(c, ex, ey, ew, eh, 26, Theme.stroke(th.glassBorder, 1.5f));
        rr(c, ex + 22, ey + 36, 60, 60, 16, Theme.paint(th.blueSoft));
        Theme.drawIcon(c, "monitor", ex + 52, ey + 66, 34, th.blue);
        c.drawText("外接显示器", ex + 100, ey + 56, Theme.text(20f, th.textMain, true));
        c.drawText(heroSubText(), ex + 100, ey + 86, Theme.text(14.5f, th.textSub, false));
        c.drawText("›", ex + ew - 26, ey + 38, Theme.text(22f, th.textFaint, false));
        hits.add(new Hit(ex, ey, ew, eh, ex, ey, ew, eh, "hero", K_HERO));

        c.drawText("常用应用", 48, 339, Theme.text(21f, th.textMain, true));
        c.drawText(isControlledScreen() ? "方向键移动焦点 · 左右滑翻页 · 长按拖到 Dock" : "左右滑动切换常用应用", 158, 338, Theme.text(14f, th.textFaint, false));

        List<AppRepo.Item> favs = getFavsCached();
        setFavScrollPx(favScrollX);
        int totalCols = favTotalCols(favs.size());
        int totalPages = Math.max(1, (totalCols + 4) / 5);
        if (totalPages > 1) {
            int curPage = Math.min(totalPages - 1, (int) Math.round(favScrollX / FAV_COL_STRIDE) / 5);
            float dotAreaW = totalPages * 14f + 12f, dotX = dw - 48 - dotAreaW, dotY = 330f;
            for (int p = 0; p < totalPages; p++) {
                if (p == curPage) rr(c, dotX + p * 14f, dotY - 3f, 22f, 6f, 3f, Theme.paint(th.blue));
                else c.drawCircle(dotX + p * 14f + 4f, dotY, 3.2f, Theme.paint(th.textFaint));
            }
        }

        // 常用应用横向连续像素滑动：按列成对排列（idx = col*2 + row），滑动时每列 2 个图标连续推进无分页跳变
        float gx = 48, gy = FAV_GRID_TOP, cw = FAV_CW, ch = 168;
        c.save();
        c.clipRect(gx, gy - 8f, gx + FAV_VIEW_W, gy + FAV_GRID_H + 8f);
        int firstVisCol = (int) Math.floor(favScrollX / FAV_COL_STRIDE);
        float xOff = favScrollX - firstVisCol * FAV_COL_STRIDE;
        for (int vc = 0; vc < totalCols - firstVisCol; vc++) {
            float x = gx + vc * FAV_COL_STRIDE - xOff;
            if (x > gx + FAV_VIEW_W) break;
            int col = firstVisCol + vc;
            for (int row = 0; row < 2; row++) {
                int idx = col * 2 + row;
                if (col >= 5 && idx >= favs.size()) continue;
                if (col < 5 && idx >= favs.size()) {
                    float pcx2 = x + cw / 2f, pcy2 = gy + row * (ch + 14);
                    rr(c, pcx2 - 43, pcy2 + 12, 86, 86, 23, Theme.paint(th.blueSoft));
                    drawCenteredText(c, "空", pcx2, pcy2 + 140, 18, th.textFaint, false, cw - 16);
                    continue;
                }
                AppRepo.Item it = favs.get(idx);
                float y = gy + row * (ch + 14), icx = x + cw / 2f;
                drawAppIcon(c, it, icx - 43, y + 12, 86, 23);
                drawCenteredText(c, it.label, icx, y + 140, 18, th.textMain, false, cw - 16);
                float hl = Math.max(x, gx), hr = Math.min(x + cw, gx + FAV_VIEW_W);
                if (hr - hl > cw * 0.4f) {
                    hits.add(new Hit(hl, y, hr - hl, ch, icx - 78, y, 156, ch - 4, "grid:" + idx, K_GRID));
                }
            }
        }
        c.restore();
        favDropZone.set(gx - 8f, gy - 12f, gx + FAV_VIEW_W + 8f, gy + FAV_GRID_H + 12f);

        drawHomeDock(c, hits, dw, 806f, 120f);
        drawTabletBottomHint(c, dw / 2f, 773f);
    }

    // ==================== 竖屏首页（1080 宽等比画布，s 横纵一致不变形） ====================
    private static final float PORT_ROW_STRIDE = 196f;
    private static final int PORT_VISIBLE_ROWS = 4;

    private void drawTabletPortrait(Canvas c, List<Hit> hits) {
        float dw = designW(), dh = designH();
        drawStatusRow(c, dw);

        Calendar cal = Calendar.getInstance();
        drawCenteredText(c, tf.format(cal.getTime()), dw / 2f, 292f, 124f, th.textMain, false, dw - 120f);
        String date = (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日  " + WEEK[cal.get(Calendar.DAY_OF_WEEK) - 1];
        drawCenteredText(c, date, dw / 2f, 350f, 26f, th.textSub, false, dw - 120f);

        float ex = 56f, ey = 396f, ew = dw - 112f, eh = 136f;
        rr(c, ex, ey, ew, eh, 28, Theme.paint(th.glass));
        rr(c, ex, ey, ew, eh, 28, Theme.stroke(th.glassBorder, 1.5f));
        rr(c, ex + 24, ey + 38, 60, 60, 16, Theme.paint(th.blueSoft));
        Theme.drawIcon(c, "monitor", ex + 54, ey + 68, 34, th.blue);
        c.drawText("外接显示器", ex + 104, ey + 60, Theme.text(23f, th.textMain, true));
        c.drawText(heroSubText(), ex + 104, ey + 94, Theme.text(17f, th.textSub, false));
        hits.add(new Hit(ex, ey, ew, eh, ex, ey, ew, eh, "hero", K_HERO));

        c.drawText("常用应用", 56, 622, Theme.text(28f, th.textMain, true));
        c.drawText("上下滑动 · 长按拖到 Dock", 210, 621, Theme.text(17f, th.textFaint, false));

        List<AppRepo.Item> favs = getFavsCached();
        setPortFavScroll(portFavScroll);
        float gx = 56f, gy = 664f;
        int cols = 4;
        float cw = (dw - 2 * gx - (cols - 1) * 20f) / cols;
        float viewH = PORT_VISIBLE_ROWS * PORT_ROW_STRIDE;
        c.save();
        c.clipRect(gx, gy - 8f, dw - gx, gy + viewH + 8f);
        int firstVisRow = (int) Math.floor(portFavScroll / PORT_ROW_STRIDE);
        float yOff = portFavScroll - firstVisRow * PORT_ROW_STRIDE;
        for (int r = 0; r <= PORT_VISIBLE_ROWS; r++) {
            int rowIdx = firstVisRow + r;
            float y = gy + r * PORT_ROW_STRIDE - yOff;
            for (int col = 0; col < cols; col++) {
                int idx = rowIdx * cols + col;
                if (idx >= favs.size()) break;
                float x = gx + col * (cw + 20f), icx = x + cw / 2f;
                drawAppIcon(c, favs.get(idx), icx - 48, y + 6, 96, 25);
                drawCenteredText(c, favs.get(idx).label, icx, y + 134, 22f, th.textMain, false, cw - 8);
                float ht = Math.max(y, gy), hb = Math.min(y + PORT_ROW_STRIDE - 6, gy + viewH);
                if (hb > ht + 20) {
                    hits.add(new Hit(x, ht, cw, hb - ht, icx - 80, y, 160, 160, "grid:" + idx, K_GRID));
                }
            }
        }
        c.restore();
        favDropZone.set(gx - 8f, gy - 12f, dw - gx + 8f, gy + viewH + 14f);

        float dockY = dh - 178f;
        drawHomeDock(c, hits, dw, dockY, 124f);
        drawTabletBottomHint(c, dw / 2f, dockY - 46f);
    }

    private float portFavMaxScroll() {
        int rows = (getFavsCached().size() + 3) / 4;
        return Math.max(0f, rows * PORT_ROW_STRIDE - PORT_VISIBLE_ROWS * PORT_ROW_STRIDE);
    }

    private void setPortFavScroll(float v) {
        float max = portFavMaxScroll();
        portFavScroll = Math.max(0f, Math.min(max, v));
    }

    private void ensurePortFavRowVisible(int row) {
        float top = row * PORT_ROW_STRIDE, bot = top + PORT_ROW_STRIDE;
        float vh = PORT_VISIBLE_ROWS * PORT_ROW_STRIDE;
        if (portFavScroll > top) animatePortFavTo(top);
        else if (portFavScroll + vh < bot) animatePortFavTo(bot - vh);
    }

    private void animatePortFavTo(float target) {
        removeCallbacks(portFavAnimFrame);
        portFavScroller.startScroll(0, (int) portFavScroll, 0, (int) (target - portFavScroll), 240);
        postOnAnimation(portFavAnimFrame);
    }

    private final Runnable portFavAnimFrame = new Runnable() {
        @Override public void run() {
            if (portFavScroller.computeScrollOffset()) {
                setPortFavScroll(portFavScroller.getCurrY());
                postInvalidateOnAnimation();
                postOnAnimation(this);
            } else {
                setPortFavScroll(portFavScroll);
                invalidate();
            }
        }
    };

    private String extSummaryText() {
        String s = mc.extSummary();
        if (mc.extDisplayId() >= 0) return "已连接 · " + s;
        return mc.isCableConnected() ? "已插线 · 外屏待恢复，点按连接" : "未连接 · 点按设置有线投屏";
    }

    private String heroSubText() {
        if (!isExternal && host.isSmallMonitorOpen()) return "小窗预览中 · 点击查看";
        return extSummaryText();
    }

    /** 常用区横向滚动几何：平板横屏 5 列 / 外屏 6 列，均按「每列 2 个、连续像素滑动」排列。 */
    private int favVisibleCols() { return isExternal ? EXT_FAV_VISIBLE_COLS : 5; }
    private float favCw() { return isExternal ? EXT_FAV_CW : FAV_CW; }
    private float favStride() { return favCw() + 20f; }
    private float favViewW() { return favVisibleCols() * favStride() - 20f; }

    private int favTotalCols(int favCount) {
        return Math.max(favVisibleCols(), (favCount + 1) / 2);
    }

    private float favMaxScrollX() {
        float contentW = (favTotalCols(getFavsCached().size()) - 1) * favStride() + favCw();
        return Math.max(0f, contentW - favViewW());
    }

    private void setFavScrollPx(float v) {
        float max = favMaxScrollX();
        if (v < 0) v = 0;
        if (v > max) v = max;
        favScrollX = v;
    }

    private void animateFavScrollTo(float target) {
        float t = Math.max(0f, Math.min(favMaxScrollX(), target));
        removeCallbacks(favAnimFrame);
        favScroller.startScroll((int) favScrollX, 0, (int) (t - favScrollX), 0, 260);
        postOnAnimation(favAnimFrame);
    }

    private void ensureFavColVisible(int col) {
        float colLeft = col * favStride(), colRight = colLeft + favCw();
        if (favScrollX > colLeft) animateFavScrollTo(colLeft);
        else if (favScrollX + favViewW() < colRight) animateFavScrollTo(colRight - favViewW());
    }

    private final Runnable favAnimFrame = new Runnable() {
        @Override public void run() {
            if (favScroller.computeScrollOffset()) {
                setFavScrollPx(favScroller.getCurrX());
                postInvalidateOnAnimation();
                postOnAnimation(this);
            } else {
                setFavScrollPx(favScrollX);
                invalidate();
            }
        }
    };

    private void drawDockItem(Canvas c, String label, AppRepo.Item it, String customGlyph, float x, float y, boolean isAll) {
        float ix = x + 20, iy = y + 6;
        if (isAll) {
            rr(c, ix, iy, 56, 56, 16, Theme.paint(th.blueSoft));
            Theme.drawIcon(c, customGlyph != null ? customGlyph : "allapps", ix + 28, iy + 28, 34, th.blue);
            drawCenteredText(c, label, x + 48, y + 88, 13.5f, th.blue, true, 94);
        } else {
            drawAppIcon(c, it, ix, iy, 56, 16);
            drawCenteredText(c, label, x + 48, y + 88, 13.5f, th.textMain, false, 94);
        }
    }

    private void drawAppIcon(Canvas c, AppRepo.Item it, float x, float y, float size, float radius) {
        Bitmap bmp = it != null ? repo.iconFor(it) : null;
        if (bmp != null) {
            Theme.drawBitmapRounded(c, bmp, new RectF(x, y, x + size, y + size), radius);
        } else {
            rr(c, x, y, size, size, radius, Theme.paint(th.blueSoft));
            if (it != null && it.label != null && !it.label.isEmpty()) {
                drawCenteredText(c, it.label.substring(0, 1), x + size / 2, y + size * 0.68f, size * 0.46f, th.blue, true, size);
            }
        }
    }

    private void drawCenteredText(Canvas c, String s, float cx, float baseline, float size, int color, boolean bold, float maxWidth) {
        if (s == null) return;
        String text = ellipsize(s, size, maxWidth);
        Paint p = Theme.text(size, color, bold);
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(text, cx, baseline, p);
    }

    private String ellipsize(String s, float size, float maxW) {
        Paint p = Theme.text(size, 0, false);
        if (p.measureText(s) <= maxW) return s;
        String ell = "…";
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + ell) > maxW) n--;
        return s.substring(0, Math.max(1, n)) + ell;
    }

    // ==================== 外屏桌面 ====================
    private void drawExternal(Canvas c, List<Hit> hits) {
        float dw = 1920f, dh = 1080f;
        favDropZone.setEmpty();
        dockDropZone.setEmpty();
        Calendar cal = Calendar.getInstance();
        c.drawText(tf.format(cal.getTime()), 110, 218, Theme.text(128f, th.textMain, false));
        String date = (cal.get(Calendar.MONTH) + 1) + "月" + cal.get(Calendar.DAY_OF_MONTH) + "日  " + WEEK[cal.get(Calendar.DAY_OF_WEEK) - 1];
        String ctrlSub = (tracker.hasAny() && !tracker.touchMode) ? (isControlledScreen() ? "  ·  手柄/遥控操控中" : "  ·  手柄/遥控在平板") : "";
        c.drawText(date + "  ·  扩展桌面" + ctrlSub, 110, 274, Theme.text(32f, th.textSub, false));

        // 外屏独立的常用应用区（ext_favs），与主屏常用互不影响
        drawExtFavs(c, hits);

        boolean extDockOn = Store.extDock(host);
        float dockH = 146f, dockTop = dh - 48 - dockH;
        if (extDockOn) {
            drawExtDock(c, hits, dw, dockTop, dockH);
        }

        if (isPointerDesktopUi()) {
            float hintY = extDockOn ? (dockTop - 48) : (dh - 64);
            drawPointerBottomHint(c, dw / 2f, hintY);
        } else if (tracker.hasAny() && !tracker.touchMode) {
            float hintY = extDockOn ? (dockTop - 48) : (dh - 64);
            if (isControlledScreen()) drawExtControlledHint(c, dw / 2f, hintY);
            else drawStandbyText(c, standbyMessage(true), dw / 2f, hintY, true);
        }
    }

    /** 外屏「常用应用」区：独立配置（ext_favs，默认空），6 列 × 2 行横向连续像素滑动，与主屏横屏交互一致。 */
    private void drawExtFavs(Canvas c, List<Hit> hits) {
        float dw = designW();
        List<AppRepo.Item> favs = getFavsCached();
        c.drawText("常用应用", 110, 360, Theme.text(24f, th.textMain, true));
        c.drawText(isControlledScreen() ? "方向键移动焦点 · 左右滑翻页 · 长按应用固定到常用或拖到 Dock" : "左右滑动切换常用应用",
                226, 359, Theme.text(17f, th.textFaint, false));

        float gx = EXT_FAV_MARGIN, gy = EXT_FAV_TOP, viewW = favViewW(), gridH = EXT_FAV_GRID_H;
        if (favs.isEmpty()) {
            // 默认空态：给一条虚线提示；仍保留整块投放热区，便于从 Dock 直接拖入固定到常用
            favDropZone.set(gx - 8f, gy - 12f, gx + viewW + 8f, gy + gridH + 12f);
            float h = 150f, y = gy + (gridH - h) / 2f;
            rr(c, gx, y, viewW, h, 26f, Theme.paint(withAlpha(th.blue, 0x0D)));
            Paint dp = Theme.stroke(withAlpha(th.blue, 0x88), 2f);
            dp.setPathEffect(new DashPathEffect(new float[]{10f, 8f}, 0));
            rr(c, gx, y, viewW, h, 26f, dp);
            drawCenteredText(c, "常用区为空 · 长按应用可固定到常用，或从 Dock 拖到这里", gx + viewW / 2f, y + h / 2f + 7f, 20f, th.textSub, false, viewW - 40f);
            return;
        }

        setFavScrollPx(favScrollX);
        float stride = favStride(), cw = favCw(), ch = EXT_FAV_ROW_H;
        int visCols = favVisibleCols();
        int totalCols = favTotalCols(favs.size());
        int totalPages = Math.max(1, (totalCols + visCols - 1) / visCols);
        if (totalPages > 1) {
            int curPage = Math.min(totalPages - 1, (int) Math.round(favScrollX / stride) / visCols);
            float dotAreaW = totalPages * 14f + 12f, dotX = dw - 110f - dotAreaW, dotY = 346f;
            for (int p = 0; p < totalPages; p++) {
                if (p == curPage) rr(c, dotX + p * 14f, dotY - 3f, 22f, 6f, 3f, Theme.paint(th.blue));
                else c.drawCircle(dotX + p * 14f + 4f, dotY, 3.2f, Theme.paint(th.textFaint));
            }
        }

        c.save();
        c.clipRect(gx, gy - 8f, gx + viewW, gy + gridH + 8f);
        int firstVisCol = (int) Math.floor(favScrollX / stride);
        float xOff = favScrollX - firstVisCol * stride;
        for (int vc = 0; vc < totalCols - firstVisCol; vc++) {
            float x = gx + vc * stride - xOff;
            if (x > gx + viewW) break;
            int col = firstVisCol + vc;
            for (int row = 0; row < 2; row++) {
                int idx = col * 2 + row;
                if (idx >= favs.size()) continue;
                AppRepo.Item it = favs.get(idx);
                float y = gy + row * (ch + 14f), icx = x + cw / 2f;
                drawAppIcon(c, it, icx - 46, y + 12, 92, 25);
                drawCenteredText(c, it.label, icx, y + 152, 20, th.textMain, false, cw - 16);
                float hl = Math.max(x, gx), hr = Math.min(x + cw, gx + viewW);
                if (hr - hl > cw * 0.4f) {
                    hits.add(new Hit(hl, y, hr - hl, ch, icx - 80, y, 164, ch - 4, "grid:" + idx, K_GRID));
                }
            }
        }
        c.restore();
        favDropZone.set(gx - 8f, gy - 12f, gx + viewW + 8f, gy + gridH + 12f);
    }

    private String standbyMessage(boolean onExternal) {
        boolean gp = tracker.activeType == InputTracker.GAMEPAD;
        String keyTip = gp ? "按 Select" : "长按 ≡ 菜单键";
        if (onExternal) return "手柄/遥控正在操控平板  ·  " + keyTip + " 切到外屏桌面";
        return "手柄/遥控正在操控外屏  ·  " + keyTip + " 切回平板桌面";
    }

    /** 外屏 Dock：使用外屏独立配置（ext_dock），尾区只有「分隔线 + 全部应用」；桌面设置只在平板主 App 提供。 */
    private void drawExtDock(Canvas c, List<Hit> hits, float dw, float dockTop, float dockH) {
        List<AppRepo.Item> dk = repo.dock(true);
        int n = dk.size();
        float padL = 32f, padR = 28f, slotMax = 140f, slotMin = 96f;
        float slot = n > 0 ? Math.min(slotMax, Math.max(slotMin, (dw - 380f - padL - padR) / (n + 1f))) : slotMax;
        float sepOffset = padL + n * slot + 14f;
        float fix1Off = sepOffset + 14f;
        float dockW = fix1Off + slot + padR;
        float dx0 = (dw - dockW) / 2f;
        rr(c, dx0, dockTop, dockW, dockH, 40, Theme.paint(th.glass));
        rr(c, dx0, dockTop, dockW, dockH, 40, Theme.stroke(th.glassBorder, 1.5f));
        float itemX = dx0 + padL;
        for (int i = 0; i < n; i++) {
            AppRepo.Item it = dk.get(i);
            drawExtDockItem(c, it.label, it, null, itemX, dockTop, slot);
            hits.add(new Hit(itemX, dockTop + 6, slot, dockH - 12, itemX + 8, dockTop + 8, slot - 16, dockH - 16, "dock:" + i, K_DOCK));
            itemX += slot;
        }
        c.drawRect(dx0 + sepOffset, dockTop + 32, dx0 + sepOffset + 1.5f, dockTop + dockH - 32, Theme.paint(th.glassBorder));
        float fix1X = dx0 + fix1Off;
        drawExtDockItem(c, "全部应用", null, "allapps", fix1X, dockTop, slot);
        hits.add(new Hit(fix1X, dockTop + 6, slot, dockH - 12, fix1X + 8, dockTop + 8, slot - 16, dockH - 16, "dock_all", K_ALLAPPS));
        dockDropZone.set(dx0 - 12f, dockTop - 12f, dx0 + dockW + 12f, dockTop + dockH + 12f);
    }

    private void drawExtDockItem(Canvas c, String label, AppRepo.Item it, String customGlyph, float x, float y, float w) {
        float ix = x + (w - 64f) / 2f;
        if (customGlyph != null) {
            rr(c, ix, y + 20, 64, 64, 18, Theme.paint(th.blueSoft));
            Theme.drawIcon(c, customGlyph, ix + 32, y + 52, 38, th.blue);
            drawCenteredText(c, label, x + w / 2f, y + 118, 17f, th.blue, true, w - 8);
        } else {
            drawAppIcon(c, it, ix, y + 20, 64, 16);
            drawCenteredText(c, label, x + w / 2f, y + 118, 17f, th.textMain, false, w - 8);
        }
    }

    // ==================== 抽屉 ====================
    private int drawerCols() { return isPortrait() ? 4 : 8; }
    private float drawerRowStride() { return isPortrait() ? 172f : 126f; }
    private float drawerGridTop() { return isPortrait() ? 166f : 114f; }
    private float drawerViewH() {
        float dh = isPortrait() ? designH() : 952f;
        int rows = Math.max(2, (int) Math.floor((dh - 92f - drawerGridTop()) / drawerRowStride()));
        return rows * drawerRowStride();
    }
    private int drawerFullRows() { return Math.max(2, Math.round(drawerViewH() / drawerRowStride())); }

    private void drawDrawer(Canvas c, List<Hit> hits) {
        boolean port = isPortrait();
        float dw = port ? designW() : 1520f;
        float dh = port ? designH() : 952f;
        c.drawRect(0, 0, dw, dh, Theme.paint(th.glassStrong));
        c.drawText("全部应用", 48, port ? 74 : 78, Theme.text(28f, th.textMain, true));

        float sx = port ? 48 : 240, sy = port ? 96 : 40, sw = port ? (dw - 96) : 440, sh = port ? 46 : 44;
        rr(c, sx, sy, sw, sh, 23, Theme.paint(th.glass));
        rr(c, sx, sy, sw, sh, 23, Theme.stroke(th.glassBorder, 1.5f));
        Theme.drawIcon(c, "search", sx + 25, sy + sh / 2f, 20, th.textFaint);
        String searchKeyTip = (tracker.hasAny() && !tracker.touchMode)
                ? ("（" + (tracker.activeType == InputTracker.REMOTE ? "OK 键" : "X 键") + "也可打开）") : "";
        String stext = searchQuery.isEmpty()
                ? ("点击搜索应用名称" + searchKeyTip)
                : ("搜索：" + searchQuery + "（点按清除）");
        c.drawText(stext, sx + 46, sy + sh * 0.63f, Theme.text(port ? 16f : 14.5f, th.textFaint, false));
        hits.add(new Hit(sx, sy, sw, sh, sx, sy, sw, sh, "search", K_CAT));

        // 分类标签：横屏与搜索框同行，竖屏放在第一行标题右侧
        float catY = port ? 42 : sy + 5;
        float[] cws = new float[CATS.length];
        float totalCw = 0;
        float fontSize = port ? 17f : 14f;
        for (int i = 0; i < CATS.length; i++) {
            cws[i] = Theme.text(fontSize, th.textMain, false).measureText(CATS[i]) + 30f;
            totalCw += cws[i];
        }
        totalCw += (CATS.length - 1) * 10f;
        float cx = dw - 48 - totalCw;
        for (int i = 0; i < CATS.length; i++) {
            boolean on = i == drawerCat;
            Paint p = Theme.text(fontSize, on ? th.blueStrong : th.textSub, on);
            rr(c, cx, catY, cws[i], 34, 17, Theme.paint(on ? th.blueSoft : th.glass));
            c.drawText(CATS[i], cx + 15, catY + 23, p);
            hits.add(new Hit(cx, catY - 5, cws[i], 44, cx, catY - 2, cws[i], 38, "cat:" + i, K_CAT));
            cx += cws[i] + 10;
        }

        drawerCache = filterApps();
        setDrawerScrollPx(drawerScroll);
        Set<String> favPkgs = new HashSet<>();
        for (AppRepo.Item f : getFavsCached()) favPkgs.add(f.pkg);
        Set<String> dockPkgs = new HashSet<>();
        for (AppRepo.Item d : currentDock()) dockPkgs.add(d.pkg);

        // 像素级连续滚动：横屏 8 列、竖屏 4 列；已固定到首页常用的显示小钉角标
        int dcols = drawerCols();
        float rowStride = drawerRowStride(), gTop = drawerGridTop(), vH = drawerViewH();
        float iconSz = port ? 84f : 68f, labelY = port ? 128f : 102f, labelSz = port ? 20f : 15f;
        float gx = 48, cw = (dw - 96 - (dcols - 1) * 14f) / dcols;
        c.save();
        c.clipRect(0, gTop - 4f, dw, gTop + vH);
        int firstVisRow = (int) Math.floor(drawerScroll / rowStride);
        float yOff = drawerScroll - firstVisRow * rowStride;
        for (int r = 0; r <= drawerFullRows(); r++) {
            int rowIdx = firstVisRow + r;
            float y = gTop + r * rowStride - yOff;
            if (y >= gTop + vH) break;
            for (int col = 0; col < dcols; col++) {
                int globalIdx = rowIdx * dcols + col;
                if (globalIdx >= drawerCache.size()) break;
                AppRepo.Item it = drawerCache.get(globalIdx);
                float x = gx + col * (cw + 14);
                drawAppIcon(c, it, x + cw / 2 - iconSz / 2f, y + 4, iconSz, iconSz * 0.26f);
                drawCenteredText(c, it.label, x + cw / 2, y + labelY, labelSz, th.textMain, false, cw - 4);
                // 固定在「常用」= 蓝底小图钉；固定在「Dock」= 青蓝底 Dock 横栏图标（互斥，不会同时出现）
                if (favPkgs.contains(it.pkg) || dockPkgs.contains(it.pkg)) {
                    boolean isFavPin = favPkgs.contains(it.pkg);
                    float pcx = x + cw / 2f + iconSz * 0.46f, pcy = y + 12f;
                    float pr = port ? 14f : 11.5f;
                    int badgeBg = isFavPin ? th.blue : (th.dark ? 0xFF0E9F8C : 0xFF0D9488);
                    c.drawCircle(pcx, pcy, pr, Theme.paint(badgeBg));
                    c.drawCircle(pcx, pcy, pr, Theme.stroke(Color.WHITE, 1.8f));
                    Theme.drawIcon(c, isFavPin ? "pin" : "dock", pcx, pcy, port ? 19f : 15f, Color.WHITE);
                }
                float ht = Math.max(y, gTop), hb = Math.min(y + rowStride - 4, gTop + vH);
                if (hb > ht + 12) {
                    hits.add(new Hit(x, ht, cw, hb - ht, x + 4, y, cw - 8, rowStride - 8, "drawer:" + globalIdx, K_DRAWER));
                }
            }
        }
        c.restore();

        if (isPointerDesktopUi() || (tracker.hasAny() && !tracker.touchMode)) drawDrawerBottomHint(c, dw / 2f, dh - 42);
    }

    private int drawerMaxFirstRow() {
        int dc = drawerCols();
        return Math.max(0, (drawerCache.size() + dc - 1) / dc - drawerFullRows());
    }

    private float drawerMaxScroll() {
        return drawerMaxFirstRow() * drawerRowStride();
    }

    private void setDrawerScrollPx(float v) {
        float max = drawerMaxScroll();
        if (v < 0) v = 0;
        if (v > max) v = max;
        drawerScroll = v;
        drawerFirstRow = Math.max(0, Math.min(drawerMaxFirstRow(), Math.round(v / drawerRowStride())));
    }

    private void resetDrawerScroll() {
        removeCallbacks(scrollAnimFrame);
        drawerScroller.abortAnimation();
        drawerScroll = 0f;
        drawerFirstRow = 0;
    }

    private void animateDrawerToRow(int firstRow) {
        int targetRow = Math.max(0, Math.min(drawerMaxFirstRow(), firstRow));
        removeCallbacks(scrollAnimFrame);
        drawerScroller.startScroll(0, (int) drawerScroll, 0, (int) (targetRow * drawerRowStride() - drawerScroll), 260);
        postOnAnimation(scrollAnimFrame);
    }

    private final Runnable scrollAnimFrame = new Runnable() {
        @Override public void run() {
            if (drawerScroller.computeScrollOffset()) {
                setDrawerScrollPx(drawerScroller.getCurrY());
                postInvalidateOnAnimation();
                postOnAnimation(this);
            } else {
                setDrawerScrollPx(drawerScroll);
                invalidate();
            }
        }
    };

    private List<AppRepo.Item> filterApps() {
        List<AppRepo.Item> out = new ArrayList<>();
        String q = searchQuery.toLowerCase(Locale.US);
        for (AppRepo.Item it : repo.all) {
            if (drawerCat != 0 && it.cat != drawerCat) continue;
            if (!q.isEmpty() && it.label.toLowerCase(Locale.US).indexOf(q) < 0 && it.pkg.toLowerCase(Locale.US).indexOf(q) < 0) continue;
            out.add(it);
        }
        return out;
    }

    // ==================== 提示条绘制 ====================
    private void drawTabletBottomHint(Canvas c, float cx, float yCenter) {
        if (isPointerDesktopUi()) { drawPointerBottomHint(c, cx, yCenter); return; }
        if (!tracker.hasAny() || tracker.touchMode) return;
        if (!isControlledScreen()) {
            drawStandbyText(c, standbyMessage(false), cx, yCenter, false);
            return;
        }
        boolean gp = tracker.activeType == InputTracker.GAMEPAD;
        List<HItem> items = new ArrayList<>();
        boolean extState2 = mc.extDisplayId() >= 0 && mc.state() == ModeController.ST_EXTEND;
        if (extState2) items.add(new HItem("OWN", "当前操控：平板桌面"));
        if (gp) {
            items.add(new HItem("A", "打开"));
            if (mc.extDisplayId() >= 0) items.add(new HItem("X", "投到外屏"));
            items.add(new HItem("Y", "全部应用"));
            if (extState2) items.add(new HItem("Select", "切到外屏"));
            else items.add(new HItem("Start", "桌面设置"));
        } else {
            items.add(new HItem("OK", "打开"));
            if (extState2) items.add(new HItem("PLAIN", "长按≡ 切到外屏"));
            else {
                items.add(new HItem("RMENU", "桌面菜单"));
                items.add(new HItem("RBACK", "返回"));
            }
            items.add(new HItem("PLAIN", "长按返回 切换鼠标模式"));
        }
        drawHintItems(c, items, cx, yCenter, false);
    }

    private void drawExtControlledHint(Canvas c, float cx, float y) {
        boolean gp = tracker.activeType == InputTracker.GAMEPAD;
        List<HItem> items = new ArrayList<>();
        items.add(new HItem("OWN", "当前操控：外屏桌面"));
        if (gp) {
            items.add(new HItem("A", "打开"));
            items.add(new HItem("Y", "全部应用"));
            items.add(new HItem("Select", "切回平板"));
        } else {
            items.add(new HItem("OK", "打开"));
            items.add(new HItem("PLAIN", "长按OK 应用菜单"));
            items.add(new HItem("PLAIN", "长按≡ 切回平板"));
        }
        drawHintItems(c, items, cx, y, true);
    }

    private void drawStandbyText(Canvas c, String msg, float cx, float yCenter, boolean external) {
        float ts = external ? 19f : 15f;
        Paint p = Theme.text(ts, th.textSub, false);
        float w = p.measureText(msg) + (external ? 68f : 50f);
        float h = external ? 46f : 34f;
        float x = cx - w / 2f, y = yCenter - h / 2f;
        rr(c, x, y, w, h, h / 2f, Theme.paint(th.glass));
        Paint st = Theme.stroke(th.blue, 1.5f);
        st.setPathEffect(new DashPathEffect(new float[]{8f, 6f}, 0));
        rr(c, x, y, w, h, h / 2f, st);
        c.drawCircle(x + 20, yCenter, 4.5f, Theme.paint(th.textFaint));
        c.drawText(msg, x + 36, yCenter + ts * 0.36f, p);
    }

    private void drawDrawerBottomHint(Canvas c, float cx, float y) {
        if (isPointerDesktopUi()) { drawPointerBottomHint(c, cx, y); return; }
        List<HItem> items = new ArrayList<>();
        if (tracker.activeType == InputTracker.GAMEPAD) {
            items.add(new HItem("A", "打开应用"));
            items.add(new HItem("X", "搜索筛选"));
            items.add(new HItem("LB/RB", "切换分类"));
            items.add(new HItem("B", "返回桌面"));
        } else {
            items.add(new HItem("OK", "打开应用"));
            items.add(new HItem("PLAIN", "长按OK 应用菜单"));
            items.add(new HItem("RMENU", "切换分类"));
            items.add(new HItem("RBACK", "返回桌面"));
        }
        drawHintItems(c, items, cx, y, false);
    }

    private void drawHintItems(Canvas c, List<HItem> items, float cx, float yCenter, boolean external) {
        if (items == null || items.isEmpty()) return;
        float ts = external ? 18f : 14f;
        Paint tp = Theme.text(ts, th.textSub, false);
        float padH = external ? 24f : 18f;
        float gap = external ? 24f : 18f;
        float itemGap = external ? 9f : 7f;

        float[] segWidths = new float[items.size()];
        float totalW = padH * 2;
        for (int i = 0; i < items.size(); i++) {
            HItem it = items.get(i);
            float w;
            if ("OWN".equals(it.cap)) {
                w = Theme.text(ts - 1.5f, Color.WHITE, true).measureText(it.text) + 42f;
            } else if ("PLAIN".equals(it.cap)) {
                w = tp.measureText(it.text);
            } else {
                float kw = keycapWidth(it.cap);
                w = kw + itemGap + tp.measureText(it.text);
            }
            segWidths[i] = w;
            totalW += w + (i > 0 ? gap : 0);
        }

        float x = cx - totalW / 2f, h = external ? 44f : 34f, top = yCenter - h / 2f;
        rr(c, x, top, totalW, h, h / 2f, Theme.paint(th.hintBg));
        rr(c, x, top, totalW, h, h / 2f, Theme.stroke(th.glassBorder, 1.2f));

        float cur = x + padH;
        for (int i = 0; i < items.size(); i++) {
            HItem it = items.get(i);
            if (i > 0) cur += gap;
            if ("OWN".equals(it.cap)) {
                Paint op = Theme.text(ts - 1.5f, Color.WHITE, true);
                float bh = h - 10f;
                rr(c, cur, yCenter - bh / 2f, segWidths[i], bh, bh / 2f, Theme.paint(th.blue));
                c.drawCircle(cur + 15, yCenter, 3.2f, Theme.paint(Color.WHITE));
                c.drawText(it.text, cur + 26, yCenter + (ts - 1.5f) * 0.36f, op);
            } else if ("PLAIN".equals(it.cap)) {
                c.drawText(it.text, cur, yCenter + ts * 0.36f, tp);
            } else {
                float kw = keycapWidth(it.cap);
                drawKeycap(c, it.cap, cur, yCenter, kw, external);
                c.drawText(it.text, cur + kw + itemGap, yCenter + ts * 0.36f, tp);
            }
            cur += segWidths[i];
        }
    }

    private float keycapWidth(String cap) {
        if (cap.equals("Select")) return 54f;
        if (cap.equals("Start")) return 48f;
        if (cap.equals("LB/RB")) return 58f;
        if (cap.equals("A") || cap.equals("B") || cap.equals("X") || cap.equals("Y")) return 26f;
        if (cap.equals("OK")) return 32f;
        return 26f;
    }

    private void drawKeycap(Canvas c, String cap, float x, float cy, float kw, boolean external) {
        float kh = external ? 32f : 26f, ky = cy - kh / 2f;
        if (cap.equals("Select")) {
            rr(c, x, ky, kw, kh, 7f, Theme.paint(th.blueSoft));
            rr(c, x, ky, kw, kh, 7f, Theme.stroke(th.blue, 1.5f));
            drawTextCenterIn(c, "Select", x + kw / 2, yBaseline(cy, 13f), Theme.text(external ? 14f : 12f, th.dark ? 0xFF9CCAFF : th.blueStrong, true));
            return;
        }
        if (cap.equals("Start") || cap.equals("LB/RB")) {
            rr(c, x, ky, kw, kh, 8f, Theme.paint(th.keyBg));
            drawTextCenterIn(c, cap, x + kw / 2, yBaseline(cy, 12f), Theme.text(external ? 14f : 12f, th.keyFg, true));
            return;
        }
        c.drawCircle(x + kw / 2f, cy, kh / 2f, Theme.paint(th.keyBg));
        if (cap.equals("RBACK") || cap.equals("RMENU") || cap.equals("RHOME")) {
            String icon = cap.equals("RBACK") ? "back" : cap.equals("RMENU") ? "menu" : "home";
            Theme.drawIcon(c, icon, x + kw / 2f, cy, external ? 20f : 16f, th.keyFg);
        } else {
            Paint cp = Theme.text(cap.equals("OK") ? (external ? 12f : 10.5f) : (external ? 16f : 13.5f), th.keyFg, true);
            cp.setTextAlign(Paint.Align.CENTER);
            c.drawText(cap, x + kw / 2f, cy + (cap.equals("OK") ? 4f : 5f), cp);
        }
    }

    private float yBaseline(float cy, float size) { return cy + size * 0.36f; }

    private void drawTextCenterIn(Canvas c, String s, float cx, float baseline, Paint p) {
        p.setTextAlign(Paint.Align.CENTER);
        c.drawText(s, cx, baseline, p);
    }

    // ==================== 弹窗 ====================
    private float drawModalFrame(Canvas c, String title, String sub, float w, float h) {
        float dw = designW(), dh = designH();
        w = Math.min(w, dw - 48f);
        h = Math.min(h, dh - 48f);
        float x = (dw - w) / 2f, y = (dh - h) / 2f;
        modalCard.set(x, y, x + w, y + h);
        rr(c, x + 6, y + 10, w, h, 32, Theme.paint(0x26000000));
        rr(c, x, y, w, h, 32, Theme.paint(th.glassStrong));
        rr(c, x, y, w, h, 32, Theme.stroke(th.glassBorder, 1.8f));
        c.drawText(title, x + 40, y + 58, Theme.text(28f, th.textMain, true));
        if (sub != null) c.drawText(sub, x + 40, y + 90, Theme.text(15f, th.textSub, false));
        Paint cl = Theme.text(15f, th.textFaint, false);
        cl.setTextAlign(Paint.Align.RIGHT);
        c.drawText("返回键关闭", x + w - 32, y + 56, cl);
        return y + 116;
    }

    private void addModalItem(List<Hit> hits, int idx, RectF rect, String label, String value, String action, boolean selected, boolean card) {
        rr(cHelper, rect.left, rect.top, rect.width(), rect.height(), card ? 22f : 14f, Theme.paint(selected ? th.blueSoft : th.glass));
        rr(cHelper, rect.left, rect.top, rect.width(), rect.height(), card ? 22f : 14f, Theme.stroke(selected ? th.blue : th.glassBorder, selected ? 2f : 1.2f));

        if (card) {
            drawCenteredText(cHelper, label, rect.centerX(), rect.top + 48, 21f, selected ? th.blueStrong : th.textMain, true, rect.width() - 22);
            if (!value.isEmpty()) drawCenteredText(cHelper, value, rect.centerX(), rect.top + 80, 14f, th.textSub, false, rect.width() - 22);
            if (selected) drawCenteredText(cHelper, "✓ 当前", rect.centerX(), rect.bottom - 18, 13.5f, th.blueStrong, true, rect.width() - 22);
        } else {
            cHelper.drawText(label, rect.left + 24, rect.centerY() + 7, Theme.text(18f, th.textMain, false));
            if (value != null && !value.isEmpty()) {
                Paint vp = Theme.text(16.5f, selected ? th.blueStrong : th.textSub, false);
                vp.setTextAlign(Paint.Align.RIGHT);
                cHelper.drawText(value, rect.right - 24, rect.centerY() + 7, vp);
            }
        }
        String key = "m:" + idx;
        hits.add(new Hit(rect.left, rect.top, rect.width(), rect.height(), rect.left, rect.top, rect.width(), rect.height(), key, K_MODAL));
        modalActions.put(key, action);
    }

    private Canvas cHelper;

    private final Runnable modePopupTick = new Runnable() {
        @Override public void run() {
            if (popup == POP_MODE) {
                invalidate();
                h.removeCallbacks(this);
                h.postDelayed(this, (mc.isSwitchingMode() || mc.isSwitchingAudio()) ? 400L : 1200L);
            }
        }
    };

    private void drawModePopup(Canvas c, List<Hit> hits) {
        float w = Math.min(1080f, designW() - 48f), mh = Math.min(656f, designH() - 48f);
        boolean extOk = mc.extDisplayId() >= 0;
        boolean cableOk = extOk || mc.isCableConnected();
        int realSt = mc.state();
        boolean switching = mc.isSwitchingMode();
        boolean audioSw = mc.isSwitchingAudio();
        String sub = extOk
                ? ("已连接 · 当前为" + (realSt == ModeController.ST_EXTEND ? "扩展模式" : "镜像模式") + " · " + mc.extSummary())
                : (cableOk ? "已插线 · 外屏显示尚未就绪，点击下方模式即可恢复连接"
                           : "未连接外接显示器 · 插上 USB-C / HDMI 线后可切换模式与声音");
        drawModalFrame(c, "外接显示器", sub, w, mh);
        float yTop = modalCard.top;
        float x = modalCard.left + 32, R = modalCard.right - 32;
        float bw = R - x;
        boolean smallOn = host.isSmallMonitorOpen();

        // 1) 外屏画面回显入口卡（小窗预览 / 全屏预览）
        float blockTop = yTop + 110f, blockH = 158f;
        rr(c, x, blockTop, bw, blockH, 24, Theme.paint(th.blueSoft));
        rr(c, x, blockTop, bw, blockH, 24, Theme.stroke(withAlpha(th.blue, extOk ? 0x4D : 0x22), 1.5f));

        float iconS = 72f, icX = x + 24, icY = blockTop + (blockH - iconS) * 0.5f;
        rr(c, icX, icY, iconS, iconS, 20, Theme.paint(extOk ? th.blue : th.textFaint));
        Theme.drawIcon(c, "monitor", icX + iconS * 0.5f, icY + iconS * 0.5f, 36, Color.WHITE);

        float tx = icX + iconS + 20;
        c.drawText("外屏画面回显（平板监视器）", tx, blockTop + 44, Theme.text(20f, th.textMain, true));
        c.drawText("物理外屏直抓 · 不中断外屏当前 App", tx, blockTop + 74, Theme.text(13.5f, th.textSub, false));
        c.drawText("小窗可无极缩放 · 全屏触屏直控外屏", tx, blockTop + 96, Theme.text(13.5f, th.textSub, false));
        int badgeBg = extOk ? 0x1F10B981 : 0x1F64748B;
        int badgeFg = extOk ? 0xFF0B8A5C : th.textFaint;
        String badgeTxt = extOk ? (realSt == ModeController.ST_EXTEND ? "扩展桌面在线，可直接打开预览" : "镜像画面在线，可直接预览") : "未连接外屏 · 连接后可开启回显";
        float badgeW = Theme.text(12f, badgeFg, true).measureText(badgeTxt) + 24f;
        float badgeY = blockTop + blockH - 34;
        rr(c, tx, badgeY, badgeW, 24, 12, Theme.paint(badgeBg));
        c.drawText(badgeTxt, tx + 12, badgeY + 17, Theme.text(12f, badgeFg, true));

        float bGap = 14f, btnW = 208f;
        float b2L = R - 20f - btnW, b1L = b2L - bGap - btnW;
        float bTop = blockTop + 26f, bH = blockH - 52f;

        rr(c, b1L, bTop, btnW, bH, 16, Theme.paint(th.dark ? 0xCC162D50 : 0xFFEEF4FF));
        rr(c, b1L, bTop, btnW, bH, 16, Theme.stroke(withAlpha(th.blue, extOk ? 0x4D : 0x22), 2f));
        Theme.drawIcon(c, "pip", b1L + 30, bTop + 34, 24, extOk ? th.blue : th.textFaint);
        c.drawText(smallOn ? "关闭小窗" : "小窗预览", b1L + 48, bTop + 40, Theme.text(19f, extOk ? th.textMain : th.textFaint, true));
        c.drawText(smallOn ? "点击停止小窗回显" : "悬浮边看边用", b1L + 20, bTop + bH - 20, Theme.text(13f, th.textSub, false));
        hits.add(new Hit(b1L, bTop, btnW, bH, b1L, bTop, btnW, bH, "m_small", K_MODAL));
        modalActions.put("m_small", "mon:small");

        rr(c, b2L, bTop, btnW, bH, 16, Theme.paint(extOk ? th.blue : 0xFF93B4F5));
        Theme.drawIcon(c, "expand", b2L + 30, bTop + 34, 24, Color.WHITE);
        c.drawText("全屏预览", b2L + 48, bTop + 40, Theme.text(19f, Color.WHITE, true));
        c.drawText("触屏直控外屏", b2L + 20, bTop + bH - 20, Theme.text(13f, 0xDFFFFFFF, false));
        hits.add(new Hit(b2L, bTop, btnW, bH, b2L, bTop, btnW, bH, "m_full", K_MODAL));
        modalActions.put("m_full", "mon:full");

        // 2) 外屏输出模式（与系统一致的真实两态：扩展 / 镜像；反显直接读系统实时状态）
        float modeLblY = yTop + 298f;
        c.drawText("外屏输出模式", x, modeLblY, Theme.text(16.5f, th.textMain, true));
        Paint hintP = Theme.text(13.5f, switching ? th.blueStrong : th.textSub, switching);
        hintP.setTextAlign(Paint.Align.RIGHT);
        String hintTxt = switching ? "正在切换中，系统过渡约需几秒，请勿重复点击…"
                : (extOk ? "状态实时同步系统 · 切镜像会关闭外屏已打开的应用"
                         : (cableOk ? "外屏逻辑屏待恢复 · 点击模式即可重新连接" : "连接外接显示器后即可切换"));
        c.drawText(hintTxt, R, modeLblY, hintP);

        int[] modeVals = {ModeController.ST_EXTEND, ModeController.ST_MIRROR};
        String[] mTitles = {"扩展模式", "镜像模式"};
        String[] mSubs = {"外屏独立桌面 · 与平板同时运行不同内容", "外屏 1:1 同步复刻平板画面 · 适合演示"};
        String[] mIcons = {"expand", "monitor"};
        String[] mKeys = {"mode_ext", "mode_mirror"};
        float mTop = yTop + 314f, mH = 118f, mGap = 20f, mW = (bw - mGap) * 0.5f;
        for (int i = 0; i < 2; i++) {
            int val = modeVals[i];
            boolean sel = extOk && realSt == val;
            boolean isTarget = switching && mc.switchingTargetMode() == val;
            float l = x + i * (mW + mGap), t = mTop;
            rr(c, l, t, mW, mH, 22, Theme.paint(sel ? th.blueSoft : (th.dark ? 0xB3192D4B : 0xD9FFFFFF)));
            rr(c, l, t, mW, mH, 22, Theme.stroke(sel ? th.blue : (cableOk ? withAlpha(th.blue, 0x55) : th.glassBorder), sel ? 2.4f : 1.3f));

            int fg = !cableOk ? th.textFaint : (sel ? th.blueStrong : th.textMain);
            rr(c, l + 22, t + 32, 54, 54, 15, Theme.paint(cableOk ? (sel ? th.blue : th.blueSoft) : th.glass));
            Theme.drawIcon(c, mIcons[i], l + 49, t + 59, 28, cableOk && sel ? Color.WHITE : (cableOk ? th.blue : th.textFaint));

            c.drawText(mTitles[i], l + 92, t + 45, Theme.text(21f, fg, true));
            c.drawText(extOk ? mSubs[i] : (cableOk ? "已插线 · 点击重新连接" : "未连接外接显示器"), l + 92, t + 75, Theme.text(13.5f, cableOk ? th.textSub : th.textFaint, false));

            String pillTxt = isTarget ? "切换中…" : (sel ? "● 当前模式" : (extOk ? "点击切换" : (cableOk ? "恢复连接" : "未连接")));
            Paint pp = Theme.text(13f, isTarget || sel ? th.blueStrong : (cableOk ? th.blue : th.textFaint), true);
            float pw = pp.measureText(pillTxt) + 26f;
            rr(c, l + mW - pw - 20, t + 20, pw, 28, 14, Theme.paint(isTarget || sel ? th.blueSoft : (th.dark ? 0x33FFFFFF : 0x14000000)));
            c.drawText(pillTxt, l + mW - pw - 20 + 13, t + 39, pp);

            hits.add(new Hit(l, t, mW, mH, l, t, mW, mH, mKeys[i], K_MODAL));
            modalActions.put(mKeys[i], "mode:" + val);
        }

        // 3) 声音输出与分辨率/刷新率（已按需求移除「方位」项）
        float rY = yTop + 450f, rH = 80f;
        RectF sR = new RectF(x, rY, x + mW, rY + rH);
        String soundVal = audioSw ? "切换中…" : (mc.getOutputSound() == 1 ? "显示器声音 ›" : "平板扬声器 ›");
        if (!extOk && mc.getOutputSound() != 1 && !audioSw) soundVal = "平板扬声器（未接外屏）›";
        addModalItem(hits, 20, sR, "声音输出（点击切换）", soundVal, "disp:0", mc.getOutputSound() == 1 && extOk, false);

        RectF pR = new RectF(x + mW + mGap, rY, x + mW + mGap + mW, rY + rH);
        String resVal = extOk ? mc.extSummary() + " ›" : "分辨率 / 刷新率 ›";
        addModalItem(hits, 21, pR, "外屏分辨率 / 帧率", resVal, "disp:2", false, false);

        String[] foot = {mc.isDefaultHome() ? "默认桌面：已是 Y700 Desk" : "设为默认桌面", "更多设置", "关闭"};
        float fw = (bw - 40) / 3f;
        for (int i = 0; i < 3; i++) {
            RectF r = new RectF(x + i * (fw + 20), modalCard.bottom - 88, x + i * (fw + 20) + fw, modalCard.bottom - 30);
            addModalItem(hits, 6 + i, r, foot[i], "", "modefoot:" + i, false, false);
        }

        h.removeCallbacks(modePopupTick);
        h.postDelayed(modePopupTick, switching || audioSw ? 400L : 1200L);
        lastHits = new ArrayList<>(hits);
    }

    private void drawSettingsPopup(Canvas c, List<Hit> hits) {
        float w = Math.min(980f, designW() - 48f), h = Math.min(880f, designH() - 48f);
        float top = drawModalFrame(c, "Y700 Desk 设置", "方向键移动焦点，A / OK 切换选项，B / 返回键关闭", w, h);
        float x = modalCard.left + 40, rw = w - 80;
        long now = android.os.SystemClock.uptimeMillis();

        String[][] rows = new String[][]{
            {"默认桌面（HOME）", mc.isDefaultHome() ? "当前：Y700 Desk ✓" : "未设为默认（点击设置）", "role"},
            {"多任务（最近任务）", mc.isA11yEnabled() ? "点击直接打开（已就绪）" : "需开启无障碍（点击开启）", "recents"},
            {"系统导航方式（虚拟键/手势）", "点击打开系统导航页切换", "navmode"},
            {"外观主题", th.dark ? "深蓝深色" : "白蓝浅色", "theme"},
            {"外屏显示 Dock", Store.extDock(host) ? "开启（可隐藏）" : "已隐藏", "extdock"},
            {"插线自动进入扩展模式", Store.autoExtOnPlug(host) ? "开启" : "关闭（手动切换）", "autoplug"},
            {"手柄确认键位置", Store.confirmRight(host) ? "右方 B（Switch 布局）" : "下方 A（Xbox 布局）", "confirmpos"},
            {"手柄/遥控器当前操控屏", mc.extDisplayId() >= 0 ? (Store.controlExt(host) ? "外屏桌面" : "平板桌面") : "平板桌面（未接外屏）", "control"},
            {"帮助", "模拟鼠标与遥控器操作说明 ›", "help"},
            {"旁路充电", bypassSettingValue(), "bypass"},
            {"一键恢复联想默认桌面", now < restoreConfirmUntil ? "再按一次确认恢复！" : "无 root 也可恢复（点两次执行）", "restore"},
            {"关闭设置", "返回桌面", "close"}
        };
        float rh = 52f, gap = 6f;
        for (int i = 0; i < rows.length; i++) {
            float ry = top + i * (rh + gap);
            if (ry + rh > modalCard.bottom - 18) break;
            RectF r = new RectF(x, ry, x + rw, ry + rh);
            addModalItem(hits, i, r, rows[i][0], rows[i][1], "set:" + rows[i][2], false, false);
        }
    }

    // 帮助页：纯矢量绘制遥控器示意图 + 模拟鼠标四态说明卡（内联 Canvas 自绘，任何分辨率/深浅主题均清晰无锯齿）
    private void drawHelpPopup(Canvas c, List<Hit> hits) {
        float w = Math.min(1440f, designW() - 32f), h = Math.min(884f, designH() - 32f);
        float x = (designW() - w) / 2f, y = (designH() - h) / 2f;
        modalCard.set(x, y, x + w, y + h);
        int cardBg = th.dark ? 0xFF0F1C32 : 0xFFFFFFFF;
        int innerBg = th.dark ? 0xFF16253E : 0xFFF3F7FE;
        rr(c, x + 6, y + 10, w, h, 30, Theme.paint(0x40000000));
        rr(c, x, y, w, h, 30, Theme.paint(cardBg));
        rr(c, x, y, w, h, 30, Theme.stroke(th.blue, 1.8f));

        final float CW = 1400f, CH = 800f;
        float hs = Math.min((w - 24f) / CW, (h - 24f) / CH);
        float ox = x + (w - CW * hs) / 2f, oy = y + (h - CH * hs) / 2f;

        c.save();
        c.translate(ox, oy);
        c.scale(hs, hs);

        // 标题栏
        c.drawText("帮助 · 模拟鼠标与遥控器操作", 22, 44, Theme.text(28f, th.textMain, true));
        c.drawText("TV 版默认原生遥控 · 普通应用默认模拟鼠标 · 长按 ‹ 手动切换并记忆", 22, 73, Theme.text(15f, th.textSub, false));
        Paint trp = Theme.text(14f, th.textFaint, false);
        trp.setTextAlign(Paint.Align.RIGHT);
        c.drawText("桌面设置 → 帮助 可随时查看", CW - 22, 44, trp);

        // 左侧：小米遥控器矢量图 + 高亮键圈
        rr(c, 20, 90, 344, 584, 22, Theme.paint(innerBg));
        rr(c, 20, 90, 344, 584, 22, Theme.stroke(th.glassBorder, 1.3f));
        drawCenteredText(c, "小米蓝牙遥控器", 192, 123, 18f, th.textMain, true, 300);

        // 机身
        float bx = 112f, by = 138f, bw = 160f, bh = 362f;
        rr(c, bx - 3, by - 3, bw + 6, bh + 6, 32, Theme.paint(0xFF3A507C));
        rr(c, bx, by, bw, bh, 29, Theme.paint(0xFF23324E));
        // 顶部语音键
        rr(c, 168, 156, 48, 26, 12, Theme.paint(0xFF34486E));
        drawCenteredText(c, "语音", 192, 174, 11.5f, 0xFFD7E2F8, false, 40);

        // 方向环与 OK
        Paint dpBg = Theme.paint(0xFF2D4066);
        c.drawCircle(192, 262, 51f, dpBg);
        c.drawCircle(192, 262, 51f, Theme.stroke(0xFF4B6391, 1.5f));
        c.drawCircle(192, 262, 29f, Theme.paint(0x442B6BFF));
        c.drawCircle(192, 262, 23f, Theme.paint(0xFF1B2842));
        c.drawCircle(192, 262, 23f, Theme.stroke(th.blue, 2.5f));
        drawCenteredText(c, "OK", 192, 267, 13f, Color.WHITE, true, 40);
        Paint triP = Theme.paint(0xFFDCE6FF);
        for (float[] t : new float[][]{{192, 219}, {192, 305}, {149, 262}, {235, 262}}) {
            Path tp = new Path();
            if (t[1] < 262) { tp.moveTo(t[0], t[1] - 5); tp.lineTo(t[0] - 5, t[1] + 3); tp.lineTo(t[0] + 5, t[1] + 3); }
            else if (t[1] > 262) { tp.moveTo(t[0], t[1] + 5); tp.lineTo(t[0] - 5, t[1] - 3); tp.lineTo(t[0] + 5, t[1] - 3); }
            else if (t[0] < 192) { tp.moveTo(t[0] - 5, t[1]); tp.lineTo(t[0] + 3, t[1] - 5); tp.lineTo(t[0] + 3, t[1] + 5); }
            else { tp.moveTo(t[0] + 5, t[1]); tp.lineTo(t[0] - 3, t[1] - 5); tp.lineTo(t[0] - 3, t[1] + 5); }
            tp.close();
            c.drawPath(tp, triP);
        }

        // 底部三键：‹ 返回（橙圈高亮）/ 房子 / ≡ 菜单（青绿圈高亮）
        float ky = 362f;
        float[] kxs = {140f, 192f, 244f};
        for (float kx : kxs) c.drawCircle(kx, ky, 21f, dpBg);
        // 橙圈（‹）
        c.drawCircle(140, ky, 34f, Theme.paint(0x26F59E0B));
        c.drawCircle(140, ky, 27f, Theme.stroke(0xFFF59E0B, 4f));
        // 青绿圈（≡）
        c.drawCircle(244, ky, 34f, Theme.paint(0x260D9488));
        c.drawCircle(244, ky, 27f, Theme.stroke(0xFF0D9488, 4f));
        // ‹ 符号
        Paint wl = new Paint(Paint.ANTI_ALIAS_FLAG);
        wl.setColor(Color.WHITE); wl.setStyle(Paint.Style.STROKE); wl.setStrokeWidth(3.4f);
        wl.setStrokeCap(Paint.Cap.ROUND); wl.setStrokeJoin(Paint.Join.ROUND);
        Path bl = new Path(); bl.moveTo(144, ky - 8); bl.lineTo(135, ky); bl.lineTo(144, ky + 8);
        c.drawPath(bl, wl);
        // 房子图标（纯几何）
        Path hp = new Path();
        hp.moveTo(183, ky); hp.lineTo(192, ky - 8); hp.lineTo(201, ky);
        c.drawPath(hp, wl);
        c.drawLine(186, ky - 2, 186, ky + 8, wl); c.drawLine(198, ky - 2, 198, ky + 8, wl);
        c.drawLine(186, ky + 8, 198, ky + 8, wl);
        // ≡ 三横线
        for (int i = -1; i <= 1; i++) c.drawLine(236, ky + i * 6f, 252, ky + i * 6f, wl);

        // 语音与下方说明图例（彩色圆点，不用 emoji）
        float[] ly = {526f, 570f, 614f};
        int[] dotC = {0xFFF59E0B, 0xFF0D9488, th.blue};
        String[] lTxt = {
            "长按 ‹ 0.6s = 切换鼠标 / 原生",
            "鼠标态短按 ≡ = 滚动锁定",
            "OK 点击 / 长按 OK 进拖动锁"
        };
        for (int i = 0; i < 3; i++) {
            c.drawCircle(44, ly[i] - 5, 7, Theme.paint(dotC[i]));
            c.drawText(lTxt[i], 62, ly[i], Theme.text(15.5f, th.textMain, true));
        }
        drawCenteredText(c, "语音键后续预留 · 音量±始终调系统音量", 192, 652, 12f, th.textFaint, false, 310);

        // 右侧：核心切换横幅
        float rx = 380f, rw = 1000f;
        rr(c, rx, 90, rw, 106, 20, Theme.paint(th.blueSoft));
        rr(c, rx, 90, rw, 106, 20, Theme.stroke(th.blue, 1.6f));
        rr(c, rx, 90, 7, 106, 4, Theme.paint(th.blue));
        c.drawText("长按 ‹ 返回 0.6 秒", rx + 26, 133, Theme.text(27f, th.blueStrong, true));
        c.drawText("切换「原生遥控 / 模拟鼠标」", rx + 272, 133, Theme.text(22f, th.textMain, true));
        c.drawText("自动识别默认：有 TV（Leanback）入口的默认原生遥控，普通应用默认模拟鼠标；手动切过的 App 会记住偏好", rx + 26, 173, Theme.text(15.5f, th.textSub, false));

        // 四张模式卡
        drawHelpModeCard(c, rx, 210, 492, 198, innerBg, th.blueStrong, 0,
                "原生遥控模式（TV 版默认）",
                new String[]{
                    "方向键：移动界面焦点（按住连续移动）",
                    "OK 短按：打开/确认 · 长按 OK：应用菜单",
                    "短按 ≡：App 菜单 · 长按 ≡：切操控屏",
                    "短按 ‹：返回上一页 · 长按 ‹：开启鼠标"
                });
        drawHelpModeCard(c, 888, 210, 492, 198, innerBg, th.blue, 1,
                "模拟鼠标 · 普通态（普通 App 默认）",
                new String[]{
                    "方向键：移动光标（按住加速、平滑跟随）",
                    "OK 短按：左键点击（带蓝色涟漪反馈）",
                    "长按 OK 0.45s：进拖动锁 · 短按 ≡：滚动锁",
                    "短按 ‹：正常返回 · 长按 ‹ 0.6s：切回原生"
                });
        drawHelpModeCard(c, rx, 422, 492, 198, innerBg, 0xFF0D9488, 2,
                "滚动锁定态（青绿光标）",
                new String[]{
                    "方向 上/下：滚轮加速飞滚 + 松手惯性滑行",
                    "方向 左/右：横滑当前卡片行（不误切 Tab）",
                    "OK 锁定中不点击防误触 · 想点击请先解锁",
                    "再按 ≡ 或 短按 ‹：退出锁定回普通鼠标态"
                });
        drawHelpModeCard(c, 888, 422, 492, 198, innerBg, 0xFFF59E0B, 3,
                "拖动锁态（琥珀橙光标）",
                new String[]{
                    "进入即按住触点：拖图标 / 滑滑块 / 拖进度",
                    "方向键：移动触点拖动屏幕上的内容",
                    "再按 OK：放下 · 原地不动放下 = 长按菜单",
                    "短按 ‹：取消本次拖动（收起长按菜单）"
                });

        // 底部提示条（双行 4 点）
        rr(c, rx, 634, rw, 42, 12, Theme.paint(innerBg));
        c.drawText("· 光标 5 秒不动自动隐藏，任意方向/OK 一动原位亮起     · 手指一触屏立即收起光标与提示条，按遥控键恢复", rx + 16, 653, Theme.text(13.5f, th.textSub, false));
        c.drawText("· 鼠标只作用于当前操控屏（看右上角遥控/鼠标角标）     · 全屏监视外屏时鼠标固定作用于外屏", rx + 16, 671, Theme.text(13.5f, th.textSub, false));

        c.restore();

        // 底部两颗可操作按钮（画在外层坐标系，直接注册缩放后的 Hit 供焦点框与触摸命中）
        drawHelpButton(c, ox, oy, hs, 470f, 700f, 220f, 56f, "返回桌面设置", "m:0", "help:settings", true, hits);
        drawHelpButton(c, ox, oy, hs, 710f, 700f, 220f, 56f, "关闭帮助", "m:1", "help:close", false, hits);
    }

    private void drawHelpModeCard(Canvas c, float x, float y, float w, float h, int bg, int accent, int cursorStyle, String title, String[] lines) {
        rr(c, x, y, w, h, 18, Theme.paint(bg));
        rr(c, x, y, w, h, 18, Theme.stroke(th.glassBorder, 1.2f));
        rr(c, x, y, 6, h, 3, Theme.paint(accent));
        if (cursorStyle >= 1) {
            int cc = cursorStyle == 1 ? th.blue : (cursorStyle == 2 ? 0xFF0D9488 : 0xFFF59E0B);
            drawHelpMiniArrow(c, x + 22, y + 16, 0.52f, cc);
            c.drawText(title, x + 52, y + 37, Theme.text(18.5f, th.textMain, true));
        } else {
            c.drawText(title, x + 20, y + 37, Theme.text(18.5f, accent, true));
        }
        for (int i = 0; i < lines.length; i++) {
            int lineCol = i != 3 ? th.textSub : ((cursorStyle == 3 && !th.dark) ? 0xFFB45309 : accent);
            c.drawText(lines[i], x + 20, y + 72 + i * 32f, Theme.text(14.5f, lineCol, i == 3));
        }
    }

    private void drawHelpMiniArrow(Canvas c, float x, float y, float s, int color) {
        Path p = new Path();
        p.moveTo(0, 0); p.lineTo(0, 43); p.lineTo(11, 33); p.lineTo(20, 54);
        p.lineTo(28, 50); p.lineTo(19, 29); p.lineTo(34, 29); p.close();
        c.save(); c.translate(x, y); c.scale(s, s);
        Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
        st.setStyle(Paint.Style.STROKE); st.setStrokeWidth(9f); st.setStrokeJoin(Paint.Join.ROUND); st.setColor(Color.WHITE);
        c.drawPath(p, st);
        st.setStrokeWidth(5f); st.setColor(0xFF10203E); c.drawPath(p, st);
        st.setStyle(Paint.Style.FILL); st.setColor(color); c.drawPath(p, st);
        c.restore();
    }

    private void drawHelpButton(Canvas c, float ox, float oy, float hs, float lx, float ly, float lw, float lh,
                                String label, String key, String action, boolean primary, List<Hit> hits) {
        float sx = ox + lx * hs, sy = oy + ly * hs, sw = lw * hs, sh = lh * hs;
        boolean focused = key.equals(focusKey);
        boolean showFocus = focused && !tracker.touchMode;
        if (primary) {
            rr(c, sx, sy, sw, sh, 28, Theme.paint(th.blue));
            if (showFocus) rr(c, sx - 4, sy - 4, sw + 8, sh + 8, 32, Theme.stroke(0xFF8CC0FF, 2.5f));
            drawCenteredText(c, label, sx + sw / 2f, sy + sh / 2f + 7, 18f, Color.WHITE, true, sw - 20);
        } else {
            rr(c, sx, sy, sw, sh, 28, Theme.paint(th.blueSoft));
            if (showFocus) rr(c, sx - 4, sy - 4, sw + 8, sh + 8, 32, Theme.stroke(th.blue, 2.5f));
            rr(c, sx, sy, sw, sh, 28, Theme.stroke(th.blue, 1.5f));
            drawCenteredText(c, label, sx + sw / 2f, sy + sh / 2f + 7, 18f, th.blueStrong, true, sw - 20);
        }
        hits.add(new Hit(sx, sy, sw, sh, sx, sy, sw, sh, key, K_MODAL));
        modalActions.put(key, action);
    }

    private void drawCtxPopup(Canvas c, List<Hit> hits) {
        if (ctxItem == null) { popup = POP_NONE; return; }
        boolean hasExt = mc.extDisplayId() > 0;
        String pkg = ctxItem.pkg;
        // 归属按当前所在屏读取独立配置：外屏只看 ext_favs/ext_dock，主屏只看 favs/dock
        boolean inFav = repo.isFavorite(isExternal, pkg);
        boolean inDock = repo.isInDock(isExternal, pkg);
        List<String[]> items = new ArrayList<>();
        items.add(new String[]{"打开应用", "ctx:open"});
        if (hasExt && !isExternal) items.add(new String[]{"在外接屏全屏打开", "ctx:ext"});
        // Dock 与首页常用互斥：固定到另一处会自动从原处移走
        if (inFav) {
            items.add(new String[]{"固定到 Dock", "ctx:to_dock"});
            items.add(new String[]{"移出常用应用", "ctx:fav_remove"});
        } else if (inDock) {
            items.add(new String[]{"固定到常用", "ctx:to_fav"});
            items.add(new String[]{"移出 Dock", "ctx:dock_remove"});
        } else {
            items.add(new String[]{"固定到常用应用", "ctx:to_fav"});
            items.add(new String[]{"固定到 Dock", "ctx:to_dock"});
        }
        items.add(new String[]{"应用详情", "ctx:info"});

        float w = Math.min(660f, designW() - 48f), h = 168 + items.size() * 68f;
        h = Math.min(h, designH() - 48f);
        float top = drawModalFrame(c, ctxItem.label, "Dock 与常用互斥，移动到一边会自动离开另一边", w, h);
        float x = modalCard.left + 36, rw = w - 72;
        float avail = modalCard.bottom - top - 24f;
        float step = items.isEmpty() ? 68f : Math.min(68f, avail / items.size());
        float rh = Math.min(56f, step - 8f);
        for (int i = 0; i < items.size(); i++) {
            float ry = top + i * step;
            if (ry + rh > modalCard.bottom - 12f) break;
            RectF r = new RectF(x, ry, x + rw, ry + rh);
            addModalItem(hits, i, r, items.get(i)[0], "", items.get(i)[1], false, false);
        }
    }

    private void drawResPopup(Canvas c, List<Hit> hits) {
        List<ModeController.ResOption> opts = mc.resolutionOptions();
        float w = Math.min(960f, designW() - 48f), h = Math.min(820f, designH() - 48f);
        float top = drawModalFrame(c, "选择外接屏分辨率与帧率", "外接屏当前：" + mc.extSummary() + "（不改平板内屏分辨率）", w, h);
        float x = modalCard.left + 40, colW = (w - 80 - 24) / 2f;
        int maxItems = Math.min(opts.size(), 8);
        for (int i = 0; i < maxItems; i++) {
            int col = i % 2, row = i / 2;
            float rx = x + col * (colW + 24), ry = top + row * 82;
            RectF r = new RectF(rx, ry, rx + colW, ry + 68);
            ModeController.ResOption o = opts.get(i);
            addModalItem(hits, i, r, o.label, "", "res:" + o.mode.getModeId(), o.current, false);
        }
        RectF cb = new RectF(x, modalCard.bottom - 88, x + w - 80, modalCard.bottom - 30);
        addModalItem(hits, 90, cb, "关闭", "", "close", false, false);
    }

    // ==================== 动作处理 ====================
    private Hit findHit(List<Hit> list, String key) {
        for (Hit h : list) if (h.key.equals(key)) return h;
        return null;
    }

    void handleAction(String action) {
        Log.i(TAG, "action=" + action + " ext=" + isExternal);
        if ("back".equals(action)) {
            if (popup == POP_HELP) backFromHelp();
            else if (popup != POP_NONE) closePopup();
            else if (drawerOpen) closeDrawer();
            return;
        }
        if (popup != POP_NONE) {
            if ("up".equals(action) || "down".equals(action) || "left".equals(action) || "right".equals(action)) moveFocus(action);
            else if ("ok".equals(action)) {
                String ma = modalActions.get(focusKey);
                Log.i(TAG, "modal ok focus=" + focusKey + " act=" + ma);
                if (ma != null) runModalAction(ma);
            }
            return;
        }

        if ("menu".equals(action)) {
            if (drawerOpen && tracker.activeType == InputTracker.REMOTE) {
                drawerCat = (drawerCat + 1) % CATS.length;
                resetDrawerScroll();
                toast("已切换分类：" + CATS[drawerCat]);
                invalidate();
            } else if (!isExternal) {
                // 外屏不提供任何桌面设置入口：所有配置（主题/默认桌面/外屏 Dock 开关等）只在平板主 App 里做
                openSettings();
            }
            return;
        }
        if ("y".equals(action)) {
            if (drawerOpen) closeDrawer();
            else {
                drawerOpen = true;
                savedFocusKey = focusKey;
                focusKey = "drawer:0";
                resetDrawerScroll();
                invalidate();
            }
            return;
        }
        if ("l1".equals(action) || "r1".equals(action)) {
            if (drawerOpen) {
                drawerCat = (drawerCat + ("r1".equals(action) ? 1 : -1) + CATS.length) % CATS.length;
                resetDrawerScroll();
                focusKey = "drawer:0";
                invalidate();
            }
            return;
        }
        if ("x".equals(action)) {
            if (drawerOpen) { openSearchDialog(); return; }
            if (mc.extDisplayId() > 0) {
                AppRepo.Item it = focusedAppItem();
                if (it != null) { launchItemOnExt(it, mc.extDisplayId()); return; }
            }
            toast("未连接外接显示器");
            return;
        }
        if ("long_ok".equals(action)) {
            AppRepo.Item it = focusedAppItem();
            if (it != null) openCtxMenu(it);
            return;
        }
        if ("ok".equals(action)) {
            Hit h = findHit(lastHits, focusKey);
            if (h != null) activateHit(h);
            else if (!lastHits.isEmpty()) activateHit(lastHits.get(0));
            return;
        }
        if ("up".equals(action) || "down".equals(action) || "left".equals(action) || "right".equals(action)) {
            moveFocus(action);
        }
    }

    private void runModalAction(String ma) {
        if ("mon:small".equals(ma)) {
            popup = POP_NONE;
            if (mc.extDisplayId() < 0) { toast("请先连接外接显示器"); invalidate(); return; }
            host.toggleSmallMonitor();
            invalidate();
        } else if ("mon:full".equals(ma)) {
            popup = POP_NONE;
            if (mc.extDisplayId() < 0) { toast("请先连接外接显示器"); invalidate(); return; }
            host.openMonitorFull();
            invalidate();
        } else if (ma.startsWith("mode:")) {
            int s = Integer.parseInt(ma.substring(5));
            if (s == ModeController.ST_DAILY) s = ModeController.ST_MIRROR;
            if (mc.isSwitchingMode()) { toast("正在切换输出模式，请稍候…"); return; }
            // 保持弹窗打开，让用户实时看到切换中状态与切完后的真实反显
            mc.setOutputState(s, host, toastSink());
            invalidate();
        } else if ("disp:0".equals(ma)) {
            mc.toggleAudioTarget(toastSink());
            invalidate();
        } else if ("disp:2".equals(ma)) {
            if (mc.extDisplayId() < 0) { toast("请先连接外接显示器"); return; }
            popup = POP_RES;
            focusKey = "m:0";
            invalidate();
        } else if (ma.startsWith("modefoot:")) {
            int i = Integer.parseInt(ma.substring(9));
            if (i == 0) { popup = POP_NONE; mc.requestDefaultHome(host); }
            else if (i == 1) openSettings();
            else closePopup();
        } else if (ma.startsWith("set:")) {
            String k = ma.substring(4);
            if ("role".equals(k)) { popup = POP_NONE; mc.requestDefaultHome(host); }
            else if ("recents".equals(k)) { popup = POP_NONE; mc.openRecents(host, toastSink()); }
            else if ("navmode".equals(k)) {
                closePopup();
                openSystemNavSettings();
            }
            else if ("theme".equals(k)) {
                Store.sp(host).edit().putBoolean("dark", !th.dark).apply();
                refreshTheme(); invalidate();
            } else if ("extdock".equals(k)) {
                Store.sp(host).edit().putBoolean("ext_dock", !Store.extDock(host)).apply();
                mc.notifyAllMain(); invalidate();
            } else if ("autoplug".equals(k)) {
                Store.sp(host).edit().putBoolean("auto_ext_plug", !Store.autoExtOnPlug(host)).apply();
                invalidate();
            } else if ("confirmpos".equals(k)) {
                Store.sp(host).edit().putBoolean("confirm_right", !Store.confirmRight(host)).apply();
                invalidate();
            } else if ("control".equals(k)) {
                mc.toggleControlExt(toastSink());
            } else if ("takeover".equals(k)) {
                boolean cur = Store.sp(host).getBoolean("sec_home_disabled", false);
                mc.setTakeOverSecondaryHome(!cur, toastSink());
            } else if ("restore".equals(k)) {
                long now = android.os.SystemClock.uptimeMillis();
                if (now < restoreConfirmUntil) {
                    restoreConfirmUntil = 0;
                    popup = POP_NONE;
                    mc.restoreLenovoHome(host, toastSink());
                } else {
                    restoreConfirmUntil = now + 4000;
                    toast("确认恢复联想默认桌面？请 4 秒内再按一次确认");
                    h.postDelayed(new Runnable() { @Override public void run() { invalidate(); } }, 4100);
                    invalidate();
                }
            } else if ("help".equals(k)) {
                openHelp();
            } else if ("bypass".equals(k)) {
                toggleBypassFromSettings();
            } else if ("close".equals(k)) closePopup();
        } else if (ma.startsWith("ctx:")) {
            if (ctxItem == null) { closePopup(); return; }
            String k = ma.substring(4);
            AppRepo.Item it = ctxItem;
            if ("open".equals(k)) {
                closePopup();
                if (isExternal) launchItemOnExt(it, host.getWindowManager().getDefaultDisplay().getDisplayId());
                else launchItem(it);
            }
            else if ("ext".equals(k)) { closePopup(); launchItemOnExt(it, mc.extDisplayId()); }
            else if ("to_fav".equals(k)) {
                closePopup();
                boolean ok = repo.placeApp(isExternal, it.pkg, AppRepo.AREA_FAV, -1);
                favCacheTime = 0;
                toast(ok ? "已固定到常用应用" : "固定失败");
            } else if ("to_dock".equals(k)) {
                closePopup();
                boolean ok = repo.placeApp(isExternal, it.pkg, AppRepo.AREA_DOCK, -1);
                favCacheTime = 0;
                toast(ok ? "已固定到 Dock" : "Dock 已满（最多 " + AppRepo.MAX_DOCK + " 个），请先移出一些应用");
            } else if ("fav_remove".equals(k)) {
                closePopup();
                repo.removeFromFav(isExternal, it.pkg);
                favCacheTime = 0;
                toast("已移出常用应用");
            } else if ("dock_remove".equals(k)) {
                closePopup();
                repo.removeFromDock(isExternal, it.pkg);
                favCacheTime = 0;
                toast("已移出 Dock");
            } else if ("info".equals(k)) { closePopup(); openAppDetails(it.pkg); }
        } else if (ma.startsWith("res:")) {
            int modeId = Integer.parseInt(ma.substring(4));
            closePopup();
            mc.setResolution(modeId, toastSink());
        } else if ("help:settings".equals(ma)) {
            backFromHelp();
        } else if ("help:close".equals(ma)) {
            closePopup();
        } else if ("close".equals(ma)) closePopup();
    }

    private ModeController.ToastSink toastSink() {
        return new ModeController.ToastSink() { @Override public void toast(String s) { DeskView.this.toast(s); } };
    }

    private void openSettings() {
        savedFocusKey = focusKey;
        popup = POP_SETTINGS;
        focusKey = "m:0";
        invalidate();
    }

    private void openCtxMenu(AppRepo.Item it) {
        savedFocusKey = focusKey;
        ctxItem = it;
        popup = POP_CTX;
        focusKey = "m:0";
        invalidate();
    }

    void closePopup() {
        popup = POP_NONE;
        restoreConfirmUntil = 0;
        focusKey = savedFocusKey != null ? savedFocusKey : homeDefaultFocus();
        invalidate();
    }

    // ==================== 模拟鼠标态 UI 配合与帮助页 ====================

    private boolean isPointerDesktopUi() {
        android.view.Display d = getDisplay();
        int myDisp = d != null ? d.getDisplayId() : (isExternal ? -1 : 0);
        return PointerUiState.modeActive && PointerUiState.dispId == myDisp
                && PointerUiState.awake && !tracker.touchMode;
    }

    public void onPointerStateChanged(int disp, boolean active, boolean awake, int sub, String msg) {
        invalidate();
        if (msg != null && !msg.isEmpty()) {
            android.view.Display d = getDisplay();
            int myDisp = d != null ? d.getDisplayId() : (isExternal ? -1 : 0);
            if (disp == myDisp) toast(msg);
        }
    }

    private void drawPointerBottomHint(Canvas c, float cx, float yCenter) {
        List<HItem> items = new ArrayList<>();
        int subMode = PointerUiState.sub;
        if (subMode == 1) {
            items.add(new HItem("OWN", "滚动锁定"));
            items.add(new HItem("PLAIN", "上下 滚页面"));
            items.add(new HItem("PLAIN", "左右 滑当前行"));
            items.add(new HItem("RMENU", "解锁"));
            items.add(new HItem("RBACK", "退出锁定"));
            items.add(new HItem("PLAIN", "长按返回 切换鼠标模式"));
        } else if (subMode == 2) {
            items.add(new HItem("OWN", "拖动锁定"));
            items.add(new HItem("PLAIN", "方向 拖动"));
            items.add(new HItem("OK", "放下"));
            items.add(new HItem("PLAIN", "原地放下=菜单"));
            items.add(new HItem("RBACK", "取消拖动"));
            items.add(new HItem("PLAIN", "长按返回 切换鼠标模式"));
        } else {
            items.add(new HItem("OWN", "模拟鼠标"));
            items.add(new HItem("PLAIN", "方向 移动光标"));
            items.add(new HItem("OK", "点击"));
            items.add(new HItem("PLAIN", "长按OK 拖动"));
            items.add(new HItem("RMENU", "滚动锁定"));
            items.add(new HItem("RBACK", "返回"));
            items.add(new HItem("PLAIN", "长按返回 切换鼠标模式"));
        }
        drawHintItems(c, items, cx, yCenter, isExternal);
    }

    private void openHelp() {
        savedFocusKey = focusKey;
        popup = POP_HELP;
        focusKey = "m:0";
        invalidate();
    }

    private String bypassSettingValue() {
        PowerMonitor.Snap ps = PowerMonitor.get(host.getApplicationContext());
        String s = ps.bypassKnown ? (ps.bypass ? "已开启 ✓（点击关闭）" : "未开启（点击开启）") : "状态检测中…";
        return s + (ps.plugged ? " · " + PowerMonitor.chargeStatusText(ps.plugged, ps.charging, ps.bypass, ps.maintStopLevel) : " · 未接电源");
    }

    private void toggleBypassFromSettings() {
        if (bypassToggling || PowerMonitor.bypassPending) { toast("正在切换旁路充电，请稍候…"); return; }
        final PowerMonitor.Snap ps = PowerMonitor.get(host.getApplicationContext());
        final boolean target = !(ps != null && ps.bypass);
        final boolean wasPlugged = ps != null && ps.plugged;
        bypassToggling = true;
        toast(target ? "正在开启旁路充电…" : "正在关闭旁路充电…");
        invalidate();
        PowerMonitor.setBypassAsync(host.getApplicationContext(), target, new PowerMonitor.BypassCallback() {
            @Override public void onDone(boolean ok, boolean actualOn) {
                bypassToggling = false;
                if (ok) {
                    String tip = target ? (wasPlugged ? "旁路充电已开启（全局直供，电池不充电）" : "旁路充电已开启（接上充电器后即直供）")
                            : "旁路充电已关闭";
                    toast(tip);
                } else {
                    toast("旁路切换未生效（请确认已授予桌面 root 权限）");
                }
                invalidate();
            }
        });
    }

    private void backFromHelp() {
        popup = POP_SETTINGS;
        focusKey = "m:8"; // drawSettingsPopup 中「帮助」位于第 9 项（0 基索引 8）
        invalidate();
    }

    private void closeDrawer() {
        drawerOpen = false;
        resetDrawerScroll();
        focusKey = (savedFocusKey != null && !savedFocusKey.startsWith("drawer:"))
                ? savedFocusKey : homeDefaultFocus();
        invalidate();
    }

    private void moveFocus(String dir) {
        if (!isControlledScreen() && popup == POP_NONE) return;

        if (isPortrait() && !drawerOpen && popup == POP_NONE && focusKey.startsWith("grid:")) {
            List<AppRepo.Item> fl = getFavsCached();
            int idx = Integer.parseInt(focusKey.substring(5));
            int col = idx % 4;
            int next = -1;
            if ("left".equals(dir) && col > 0) next = idx - 1;
            else if ("right".equals(dir) && col < 3 && idx + 1 < fl.size()) next = idx + 1;
            else if ("up".equals(dir) && idx - 4 >= 0) next = idx - 4;
            else if ("down".equals(dir) && idx + 4 < fl.size()) next = idx + 4;
            if (next >= 0) {
                focusKey = "grid:" + next;
                ensurePortFavRowVisible(next / 4);
                tracker.touchMode = false; invalidate(); return;
            }
        }

        if (!isPortrait() && popup == POP_NONE && focusKey.startsWith("grid:")) {
            // 平板横屏与外屏共用：每列 2 个，左右跨列、上下行内移动（外屏常用区与主屏横屏一致）
            List<AppRepo.Item> fl = getFavsCached();
            int idx = Integer.parseInt(focusKey.substring(5));
            if ("right".equals(dir) && idx + 2 < fl.size()) {
                focusKey = "grid:" + (idx + 2);
                ensureFavColVisible((idx + 2) / 2);
                tracker.touchMode = false; invalidate(); return;
            } else if ("left".equals(dir) && idx - 2 >= 0) {
                focusKey = "grid:" + (idx - 2);
                ensureFavColVisible((idx - 2) / 2);
                tracker.touchMode = false; invalidate(); return;
            } else if ("up".equals(dir) && idx % 2 == 1) {
                focusKey = "grid:" + (idx - 1);
                tracker.touchMode = false; invalidate(); return;
            } else if ("down".equals(dir) && idx % 2 == 0 && idx + 1 < fl.size()) {
                focusKey = "grid:" + (idx + 1);
                tracker.touchMode = false; invalidate(); return;
            }
        }

        if (drawerOpen && popup == POP_NONE && focusKey.startsWith("drawer:")) {
            int dc = drawerCols();
            int idx = Integer.parseInt(focusKey.substring(7));
            int row = idx / dc;
            int baseFirst = Math.max(0, Math.min(drawerMaxFirstRow(), drawerFirstRow));
            if ("down".equals(dir) && row >= baseFirst + (drawerFullRows() - 1) && idx + dc < drawerCache.size()) {
                int nextFirst = Math.min(drawerMaxFirstRow(), baseFirst + 1);
                animateDrawerToRow(nextFirst);
                focusKey = "drawer:" + Math.min(drawerCache.size() - 1, idx + dc);
                invalidate(); return;
            } else if ("up".equals(dir) && row <= baseFirst && baseFirst > 0) {
                int nextFirst = Math.max(0, baseFirst - 1);
                animateDrawerToRow(nextFirst);
                focusKey = "drawer:" + Math.max(0, idx - dc);
                invalidate(); return;
            }
        }

        List<Hit> list = lastHits;
        if (list.isEmpty()) { invalidate(); return; }
        Hit cur = findHit(list, focusKey);
        if (cur == null) cur = list.get(0);
        float cx = cur.ring.centerX(), cy = cur.ring.centerY();
        Hit best = null;
        float bestScore = Float.MAX_VALUE;
        for (Hit el : list) {
            if (el == cur) continue;
            float ex = el.ring.centerX(), ey = el.ring.centerY();
            float dx = ex - cx, dy = ey - cy;
            boolean ok = false;
            float score = 0;
            if ("left".equals(dir) && dx < -6) { ok = true; score = Math.abs(dx) + Math.abs(dy) * 2.6f; }
            else if ("right".equals(dir) && dx > 6) { ok = true; score = Math.abs(dx) + Math.abs(dy) * 2.6f; }
            else if ("up".equals(dir) && dy < -6) { ok = true; score = Math.abs(dy) + Math.abs(dx) * 1.4f; }
            else if ("down".equals(dir) && dy > 6) { ok = true; score = Math.abs(dy) + Math.abs(dx) * 1.4f; }
            if (ok && score < bestScore) { bestScore = score; best = el; }
        }
        if (best != null) focusKey = best.key;
        tracker.touchMode = false;
        invalidate();
    }

    private void activateHit(Hit h) {
        switch (h.kind) {
            case K_GRID: {
                int idx = Integer.parseInt(h.key.substring(5));
                List<AppRepo.Item> list = getFavsCached();
                if (idx >= 0 && idx < list.size()) {
                    if (isExternal) launchItemOnExt(list.get(idx), host.getWindowManager().getDefaultDisplay().getDisplayId());
                    else launchItem(list.get(idx));
                }
                break;
            }
            case K_HERO:
                savedFocusKey = focusKey;
                popup = POP_MODE;
                focusKey = "m_full";
                invalidate();
                break;
            case K_DOCK: {
                int i = Integer.parseInt(h.key.substring(h.key.indexOf(':') + 1));
                List<AppRepo.Item> dk = currentDock();
                if (i >= 0 && i < dk.size()) {
                    AppRepo.Item it = dk.get(i);
                    if (isExternal) launchItemOnExt(it, host.getWindowManager().getDefaultDisplay().getDisplayId());
                    else launchItem(it);
                }
                break;
            }
            case K_ALLAPPS: {
                openDrawerFromDock();
                break;
            }
            case K_SETTINGS: {
                openSettings();
                break;
            }
            case K_DRAWER: {
                int idx = Integer.parseInt(h.key.substring(7));
                if (drawerCache == null || drawerCache.isEmpty()) drawerCache = filterApps();
                if (idx >= 0 && idx < drawerCache.size()) {
                    AppRepo.Item it = drawerCache.get(idx);
                    if (isExternal) launchItemOnExt(it, host.getWindowManager().getDefaultDisplay().getDisplayId());
                    else launchItem(it);
                }
                break;
            }
            case K_CAT:
                if (h.key.equals("search")) {
                    if (!searchQuery.isEmpty()) { searchQuery = ""; resetDrawerScroll(); toast("已清除搜索"); invalidate(); }
                    else openSearchDialog();
                } else if (h.key.startsWith("cat:")) {
                    drawerCat = Integer.parseInt(h.key.substring(4));
                    resetDrawerScroll();
                    focusKey = "drawer:0";
                    invalidate();
                }
                break;
            case K_MODAL: {
                String ma = modalActions.get(h.key);
                if (ma != null) runModalAction(ma);
                break;
            }
        }
    }

    private void openDrawerFromDock() {
        drawerOpen = true;
        savedFocusKey = focusKey;
        resetDrawerScroll();
        focusKey = "drawer:0";
        invalidate();
    }

    private void drawDragOverlay(Canvas c, float dw, float dh) {
        // 目标热区高亮：常用区与 Dock 区都亮蓝框，手指所在的目标区用实底浅蓝强调
        boolean overDock = dockDropZone.contains(dragX, dragY);
        boolean overFav = favDropZone.contains(dragX, dragY);
        rr(c, favDropZone.left, favDropZone.top, favDropZone.width(), favDropZone.height(), 24,
                Theme.paint(overFav ? withAlpha(th.blue, 0x26) : withAlpha(th.blue, 0x0D)));
        rr(c, favDropZone.left, favDropZone.top, favDropZone.width(), favDropZone.height(), 24,
                Theme.stroke(overFav ? th.blue : withAlpha(th.blue, 0x88), overFav ? 3.5f : 2f));
        rr(c, dockDropZone.left, dockDropZone.top, dockDropZone.width(), dockDropZone.height(), 32,
                Theme.paint(overDock ? withAlpha(th.blue, 0x2E) : withAlpha(th.blue, 0x12)));
        rr(c, dockDropZone.left, dockDropZone.top, dockDropZone.width(), dockDropZone.height(), 32,
                Theme.stroke(overDock ? th.blue : withAlpha(th.blue, 0xAA), overDock ? 4f : 2.4f));

        // 被拖起的图标（浮在指尖上方，避免被手指或目标区文字遮挡）
        float isz = isPortrait() ? 92f : 86f;
        float icTop = dragY - isz - 56f, icCx = dragX;
        rr(c, icCx - isz / 2f + 4f, icTop + 10f, isz, isz, isz * 0.26f, Theme.paint(0x2E000000));
        drawAppIcon(c, dragItem, icCx - isz / 2f, icTop, isz, isz * 0.26f);
        String lb = dragItem.label != null && dragItem.label.length() > 8 ? dragItem.label.substring(0, 7) + "…" : dragItem.label;
        float lw = Theme.text(isPortrait() ? 20f : 17f, th.textMain, true).measureText(lb) + 26f;
        rr(c, icCx - lw / 2f, icTop + isz + 10f, lw, 30f, 15f, Theme.paint(th.glassStrong));
        drawCenteredText(c, lb, icCx, icTop + isz + 31f, isPortrait() ? 20f : 17f, th.textMain, true, 220f);
    }

    private void handleDrop(float x, float y) {
        int targetArea = 0;
        if (dockDropZone.contains(x, y)) targetArea = AppRepo.AREA_DOCK;
        else if (favDropZone.contains(x, y)) targetArea = AppRepo.AREA_FAV;
        if (targetArea == 0 || dragItem == null) return; // 放在空白处：取消移动，保持原位

        // 按落点最近的可见槽位计算插入索引
        int wantKind = targetArea == AppRepo.AREA_DOCK ? K_DOCK : K_GRID;
        int targetIdx = -1;
        float bestD = Float.MAX_VALUE;
        for (Hit hh : lastHits) {
            if (hh.kind != wantKind) continue;
            float d = (hh.ring.centerX() - x) * (hh.ring.centerX() - x) + (hh.ring.centerY() - y) * (hh.ring.centerY() - y);
            if (d < bestD) {
                bestD = d;
                try { targetIdx = Integer.parseInt(hh.key.substring(hh.key.indexOf(':') + 1)); } catch (Throwable ignored) { }
            }
        }
        if (targetArea == AppRepo.AREA_DOCK && bestD > 400 * 400) targetIdx = -1;

        // 同列表内移动时，先移除自身再插入会导致后面的索引前移 1 位
        List<AppRepo.Item> curList = targetArea == AppRepo.AREA_DOCK ? currentDock() : getFavsCached();
        int origIdx = -1;
        for (int i = 0; i < curList.size(); i++) if (curList.get(i).pkg.equals(dragItem.pkg)) { origIdx = i; break; }
        if (targetIdx >= 0 && origIdx >= 0 && origIdx < targetIdx) targetIdx--;

        boolean ok = repo.placeApp(isExternal, dragItem.pkg, targetArea, targetIdx);
        favCacheTime = 0;
        if (!ok) toast("Dock 已满（最多 " + AppRepo.MAX_DOCK + " 个），请先移出一些应用");
        else toast(targetArea == AppRepo.AREA_DOCK ? "已放入 Dock" : "已放入常用");
    }

    private AppRepo.Item itemForHit(Hit h) {
        try {
            if (h.kind == K_ALLAPPS || h.kind == K_SETTINGS) return null;
            int idx = Integer.parseInt(h.key.substring(h.key.indexOf(':') + 1));
            if (h.kind == K_GRID && idx < getFavsCached().size()) return getFavsCached().get(idx);
            if (h.kind == K_DRAWER) {
                List<AppRepo.Item> l = filterApps();
                if (idx < l.size()) return l.get(idx);
            }
            if (h.kind == K_DOCK && idx >= 0 && idx < currentDock().size()) return currentDock().get(idx);
        } catch (Throwable ignored) { }
        return null;
    }

    private AppRepo.Item focusedAppItem() {
        Hit h = findHit(lastHits, focusKey);
        return h != null ? itemForHit(h) : null;
    }

    private void launchItem(AppRepo.Item it) {
        if (it == null || it.launch == null) { toast("暂无可启动入口"); return; }
        try {
            Intent l = new Intent(it.launch);
            l.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(l);
        } catch (Throwable t) { toast("无法启动 " + it.label); }
    }

    private void launchItemOnExt(final AppRepo.Item it, final int extId) {
        if (it == null || it.launch == null || extId < 0) { launchItem(it); return; }
        // 统一交给 ExtAppLauncher：温和 am start 拉起（不杀进程），若落入 freeform 则按需注入官方全屏快捷键 Win+↑；
        // 已是全屏（如 B 站）不打扰；无 root 时回退不带 setLaunchBounds 的普通启动。
        ExtAppLauncher.launchAsync(host, it, extId, new Runnable() {
            @Override public void run() {
                ExtAppLauncher.launchFallback(host, it, extId);
            }
        });
    }

    private void openSystemNavSettings() {
        try {
            Intent it = new Intent().setClassName("com.android.settings", "com.android.settings.Settings$NavigationSettingsActivity")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(it);
        } catch (Throwable t) {
            try { host.startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); } catch (Throwable ignored) { }
        }
    }

    private void openAppDetails(String pkg) {
        try {
            Intent it = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            host.startActivity(it);
        } catch (Throwable t) { toast("无法打开应用详情"); }
    }

    private void openSearchDialog() {
        try {
            final android.widget.EditText et = new android.widget.EditText(host);
            et.setHint("输入应用名称（拼音/汉字/英文）");
            et.setSingleLine(true);
            new android.app.AlertDialog.Builder(host)
                .setTitle("搜索应用")
                .setView(et)
                .setPositiveButton("筛选", new android.content.DialogInterface.OnClickListener() {
                    @Override public void onClick(android.content.DialogInterface dialog, int which) {
                        searchQuery = et.getText() != null ? et.getText().toString().trim() : "";
                        drawerOpen = true;
                        resetDrawerScroll();
                        focusKey = "drawer:0";
                        invalidate();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
        } catch (Throwable t) { toast("搜索暂不可用"); }
    }

    // ==================== 触摸 ====================
    @Override public boolean onTouchEvent(MotionEvent ev) {
        tracker.noteMotion(ev);
        float[] d = toDesign(ev.getX(), ev.getY());
        float x = d[0], y = d[1];
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            removeCallbacks(scrollAnimFrame);
            removeCallbacks(favAnimFrame);
            removeCallbacks(portFavAnimFrame);
            drawerScroller.abortAnimation();
            favScroller.abortAnimation();
            portFavScroller.abortAnimation();
            dragging = false; dragItem = null; holdMenuActive = false;
            downX = x; downY = y; lastTouchX = x; lastTouchY = y;
            touchAxis = 0; touchMoved = false; longTouchFired = false;
            downHit = findHitAt(x, y);
            if (velTracker != null) velTracker.recycle();
            velTracker = VelocityTracker.obtain();
            velTracker.addMovement(ev);
            h.removeCallbacks(touchLongTask);
            boolean homeDraggable = !drawerOpen && popup == POP_NONE && downHit != null
                    && (downHit.kind == K_GRID || downHit.kind == K_DOCK);
            if (downHit != null && itemForHit(downHit) != null) h.postDelayed(touchLongTask, homeDraggable ? 440 : 600);
            invalidate();
            return true;
        } else if (a == MotionEvent.ACTION_MOVE) {
            if (velTracker != null) velTracker.addMovement(ev);
            if (dragging) {
                dragX = x; dragY = y;
                touchMoved = true;
                h.removeCallbacks(touchLongTask);
                invalidate();
                return true;
            }
            if (holdMenuActive && popup == POP_CTX && ctxItem != null && Math.hypot(x - downX, y - downY) > 24f) {
                AppRepo.Item di = ctxItem;
                holdMenuActive = false;
                longTouchFired = true;
                touchMoved = true;
                closePopup();
                dragging = true;
                dragItem = di;
                dragX = x; dragY = y;
                toast("拖到 Dock 或常用区即可移动");
                invalidate();
                return true;
            }
            float dx = x - downX, dy = y - downY;
            if (!touchMoved && Math.hypot(dx, dy) > TOUCH_SLOP) {
                touchMoved = true;
                h.removeCallbacks(touchLongTask);
            }
            boolean inDrawer = drawerOpen && popup == POP_NONE;
            boolean canBackSwipe = drawerOpen || popup != POP_NONE;
            if (touchAxis == 0) {
                if (inDrawer && Math.abs(dy) > TOUCH_SLOP && Math.abs(dy) >= Math.abs(dx)) {
                    touchAxis = 1;
                    lastTouchY = y;
                    lastTouchX = x;
                } else if (canBackSwipe && dx < -TOUCH_SLOP && -dx > Math.abs(dy) * 1.2f) {
                    touchAxis = 2;
                    h.removeCallbacks(touchLongTask);
                } else if (!drawerOpen && popup == POP_NONE && !isExternal && isPortrait()
                        && Math.abs(dy) > TOUCH_SLOP && Math.abs(dy) >= Math.abs(dx)) {
                    touchAxis = 4; // 竖屏首页常用上下像素滑动
                    lastTouchY = y;
                    lastTouchX = x;
                    h.removeCallbacks(touchLongTask);
                } else if (!drawerOpen && popup == POP_NONE && !isPortrait()
                        && Math.abs(dx) > TOUCH_SLOP && Math.abs(dx) > Math.abs(dy)) {
                    // 横屏与扩展屏首页常用应用左右横向滑动
                    touchAxis = 3;
                    lastTouchX = x;
                    h.removeCallbacks(touchLongTask);
                }
            }
            if (touchAxis == 1 && inDrawer) {
                float stepY = y - lastTouchY;
                lastTouchY = y;
                setDrawerScrollPx(drawerScroll - stepY);
                invalidate();
            } else if (touchAxis == 4 && isPortrait() && !drawerOpen && popup == POP_NONE) {
                float stepY = y - lastTouchY;
                lastTouchY = y;
                setPortFavScroll(portFavScroll - stepY);
                invalidate();
            } else if (touchAxis == 3 && !drawerOpen && popup == POP_NONE) {
                float stepX = x - lastTouchX;
                lastTouchX = x;
                setFavScrollPx(favScrollX - stepX);
                invalidate();
            }
            return true;
        } else if (a == MotionEvent.ACTION_UP) {
            h.removeCallbacks(touchLongTask);
            float vxD = 0, vyD = 0;
            if (velTracker != null) {
                velTracker.addMovement(ev);
                velTracker.computeCurrentVelocity(1000);
                float sc = Math.min(getWidth() / designW(), getHeight() / designH());
                if (sc <= 0) sc = 1f;
                vxD = velTracker.getXVelocity() / sc;
                vyD = velTracker.getYVelocity() / sc;
                velTracker.recycle();
                velTracker = null;
            }
            if (dragging) {
                handleDrop(x, y);
                dragging = false;
                dragItem = null;
                longTouchFired = false;
                touchMoved = true;
                touchAxis = 0;
                invalidate();
                return true;
            }
            if (holdMenuActive) {
                // 长按后未拖动直接松手：保留弹出的应用菜单供点选
                holdMenuActive = false;
                longTouchFired = false;
                touchAxis = 0;
                return true;
            }
            if (longTouchFired) {
                longTouchFired = false;
                touchAxis = 0;
                return true;
            }
            if (!touchMoved) {
                Hit h = findHitAt(x, y);
                if (h != null) activateHit(h);
                else if (popup != POP_NONE && !modalCard.contains(x, y)) closePopup();
            } else if (touchAxis == 1 && drawerOpen && popup == POP_NONE) {
                if (Math.abs(vyD) > 120f) {
                    removeCallbacks(scrollAnimFrame);
                    drawerScroller.fling(0, (int) drawerScroll, 0, (int) (-vyD), 0, 0, 0, (int) drawerMaxScroll());
                    postOnAnimation(scrollAnimFrame);
                }
                Log.i(TAG, "drawer fling vy=" + (int) vyD + " scrollPx=" + (int) drawerScroll);
            } else if (touchAxis == 2) {
                float backDist = downX - x;
                if (backDist >= BACK_SWIPE_MIN_DX || (backDist >= 48f && vxD <= -650f)) {
                    Log.i(TAG, "swipe right-to-left back dx=" + (int) backDist + " vx=" + (int) vxD);
                    handleAction("back");
                }
            } else if (touchAxis == 3 && !drawerOpen && popup == POP_NONE) {
                if (Math.abs(vxD) > 120f && favMaxScrollX() > 0f) {
                    removeCallbacks(favAnimFrame);
                    favScroller.fling((int) favScrollX, 0, (int) (-vxD), 0, 0, (int) favMaxScrollX(), 0, 0);
                    postOnAnimation(favAnimFrame);
                }
                Log.i(TAG, "home favs h-fling vx=" + (int) vxD + " scrollX=" + (int) favScrollX);
            } else if (touchAxis == 4 && isPortrait() && !drawerOpen && popup == POP_NONE) {
                if (Math.abs(vyD) > 120f && portFavMaxScroll() > 0f) {
                    removeCallbacks(portFavAnimFrame);
                    portFavScroller.fling(0, (int) portFavScroll, 0, (int) (-vyD), 0, 0, 0, (int) portFavMaxScroll());
                    postOnAnimation(portFavAnimFrame);
                }
            }
            touchAxis = 0;
            return true;
        } else if (a == MotionEvent.ACTION_CANCEL) {
            h.removeCallbacks(touchLongTask);
            dragging = false;
            dragItem = null;
            holdMenuActive = false;
            touchMoved = true;
            touchAxis = 0;
            if (velTracker != null) { velTracker.recycle(); velTracker = null; }
            return true;
        }
        return true;
    }

    private Hit findHitAt(float x, float y) {
        for (int i = lastHits.size() - 1; i >= 0; i--) {
            Hit h = lastHits.get(i);
            if (h.touch.contains(x, y)) return h;
        }
        return null;
    }

    private void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(x, y, x + w, y + h, r, r, p);
    }
}
