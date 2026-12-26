package com.y700.desk;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.DashPathEffect;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Log;
import android.view.MotionEvent;
import android.view.View;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 任务栏自绘视图（长按房子键呼出）：
 * - 顶部：标题 + 当前屏 + 任务数 + 资源实时刷新 / 清理全部胶囊
 * - 资源条：CPU / GPU / 内存 / 存储 / 电池（约 1.2 秒采样刷新）
 * - 运行中任务：横向 5 卡（超过 5 个按页翻），含图标、当前前台、所在屏徽标、页面名、内存 / CPU
 * - 任务操作条：打开并置前 / 投到主屏 / 投到副屏 / 关闭应用（对选中任务）
 * - 二态焦点（任务卡 ↔ 操作条）+ 清理全部二次确认弹窗 + 底部遥控器情境提示条
 * 第一版面向小米遥控器：方向键 / OK / 返回 / ≡(清理全部)；手柄二期复用同一状态机。
 */
final class TaskbarView extends View {
    private static final String TAG = "Y700Taskbar";

    interface Host {
        void closeTaskbar();
        void openTask(TaskbarData.TaskItem t);
        void moveTaskToDisplay(TaskbarData.TaskItem t, int targetDisplay);
        void closeTask(TaskbarData.TaskItem t);
        void closeAllTasks(List<TaskbarData.TaskItem> tasks);
        int extDisplayId();
    }

    private static final int FOCUS_TASK = 0, FOCUS_ACTION = 1, FOCUS_HEADER = 2;

    private static final class Hit {
        final RectF rect;
        final String key;
        Hit(RectF r, String key) { this.rect = new RectF(r); this.key = key; }
    }

    private static final class HItem {
        final String cap, text;
        HItem(String cap, String text) { this.cap = cap; this.text = text; }
    }

    private final Context appCtx;
    private final Host host;
    private final boolean isExternal;
    private final int displayId;
    private final Handler h = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    private final AppRepo repo;
    private final Map<String, AppRepo.Item> iconItems = new HashMap<>();

    private Theme th = new Theme(false);

    // 数据
    private volatile TaskbarData.Snapshot snap;
    private volatile boolean collecting = false;
    private volatile boolean running = false;

    // 状态机
    private int focusZone = FOCUS_TASK;
    private int selIdx = 0, selTaskId = -1;
    private int actIdx = 0, actTaskId = -1;
    private boolean confirmOpen = false;
    private int confirmIdx = 0; // 0 取消 / 1 全部关闭
    private boolean remoteMode = true;

    // toast
    private String toastText;
    private long toastUntil;

    // 设计坐标系 & 布局缓存
    private float dw = 1920f, dh = 1080f;
    private float cx0, cw;
    private float resTop, secTop, taskTop, headerTop;
    private float resW, taskW;
    private static final float RES_H = 122f, TASK_H = 240f, ACT_H = 84f, GAP = 18f;
    private static final float PAD_X = 54f;
    private final RectF panel = new RectF();
    private final RectF actionBar = new RectF();
    private final RectF bypassRect = new RectF();
    private long pendingBypassUntil = 0L;
    private boolean pendingBypassWant = false;
    private final RectF[] resRects = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};
    private final RectF[] taskRects = {new RectF(), new RectF(), new RectF(), new RectF(), new RectF()};
    private final RectF[] actRects = {new RectF(), new RectF(), new RectF(), new RectF()};
    private final RectF confirmCard = new RectF();
    private final RectF confirmBtn0 = new RectF(), confirmBtn1 = new RectF();
    private final List<Hit> hits = new ArrayList<>();
    private int pageStart = 0, pageCount = 1;

    TaskbarView(Context ctx, Host host, int displayId) {
        super(ctx);
        this.appCtx = ctx.getApplicationContext();
        this.host = host;
        this.displayId = displayId;
        this.isExternal = displayId != 0;
        this.repo = MainActivity.sharedRepo(this.appCtx);
        setFocusable(false); // 与桌面一致：绝不 setFocusable(true)，避免 ZUI 焦点灰纱
        setBackground(null);
    }

    // ==================== 生命周期 / 刷新 ====================

    void start() {
        running = true;
        repo.loadAsync();
        h.removeCallbacks(tick);
        h.post(tick);
    }

    void stop() {
        running = false;
        h.removeCallbacks(tick);
        h.removeCallbacks(toastHide);
    }

    void refreshSoon() {
        h.removeCallbacks(tick);
        h.postDelayed(tick, collecting ? 700 : 180);
    }

    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (!running) return;
            if (!collecting) {
                collecting = true;
                io.execute(new Runnable() {
                    @Override public void run() {
                        TaskbarData.Snapshot s = null;
                        try {
                            s = TaskbarData.collect(appCtx, displayId);
                        } catch (Throwable t) {
                            Log.w(TAG, "collect err", t);
                        }
                        collecting = false;
                        final TaskbarData.Snapshot fs = s;
                        if (fs != null) {
                            h.post(new Runnable() {
                                @Override public void run() { applySnapshot(fs); }
                            });
                        }
                    }
                });
            }
            h.removeCallbacks(tick);
            h.postDelayed(tick, 1200L);
        }
    };

    private void applySnapshot(final TaskbarData.Snapshot s) {
        if (Looper.myLooper() != Looper.getMainLooper()) { h.post(new Runnable() { @Override public void run() { applySnapshot(s); } }); return; }
        snap = s;
        List<TaskbarData.TaskItem> tasks = s.tasks;
        int n = tasks.size();
        int idx = selTaskId > 0 ? indexOfTask(tasks, selTaskId) : -1;
        if (idx >= 0) {
            selIdx = idx;
        } else {
            if (selIdx >= n) selIdx = n - 1;
            if (selIdx < 0) selIdx = 0;
            selTaskId = n > 0 ? tasks.get(selIdx).taskId : -1;
        }
        if (focusZone == FOCUS_ACTION) {
            int ai = actTaskId > 0 ? indexOfTask(tasks, actTaskId) : -1;
            if (n == 0) { focusZone = FOCUS_TASK; }
            else if (ai >= 0) { selIdx = ai; selTaskId = tasks.get(ai).taskId; }
            else { focusZone = FOCUS_TASK; }
        }
        invalidate();
    }

    private static int indexOfTask(List<TaskbarData.TaskItem> list, int taskId) {
        for (int i = 0; i < list.size(); i++) if (list.get(i).taskId == taskId) return i;
        return -1;
    }

    private List<TaskbarData.TaskItem> tasks() {
        TaskbarData.Snapshot s = snap;
        return s != null ? s.tasks : Collections.<TaskbarData.TaskItem>emptyList();
    }

    void toast(String s) {
        toastText = s;
        toastUntil = SystemClock.uptimeMillis() + 2200L;
        invalidate();
        h.removeCallbacks(toastHide);
        h.postDelayed(toastHide, 2300L);
    }

    private final Runnable toastHide = new Runnable() {
        @Override public void run() { toastText = null; invalidate(); }
    };

    // ==================== 按键动作 ====================

    void handle(String action) {
        remoteMode = true;
        if (confirmOpen) {
            if ("left".equals(action) || "right".equals(action)) {
                confirmIdx = 1 - confirmIdx;
                invalidate();
            } else if ("ok".equals(action)) {
                confirmOpen = false;
                if (confirmIdx == 1) {
                    List<TaskbarData.TaskItem> ts = new ArrayList<>(tasks());
                    invalidate();
                    if (!ts.isEmpty()) host.closeAllTasks(ts);
                } else {
                    invalidate();
                }
            } else if ("back".equals(action)) {
                confirmOpen = false;
                invalidate();
            }
            return;
        }

        List<TaskbarData.TaskItem> ts = tasks();
        int n = ts.size();

        if ("menu".equals(action)) {
            if (n > 0) { confirmOpen = true; confirmIdx = 0; invalidate(); }
            return;
        }

        if (focusZone == FOCUS_HEADER) {
            if ("ok".equals(action)) toggleBypass();
            else if ("down".equals(action) && n > 0) { focusZone = FOCUS_TASK; invalidate(); }
            else if ("back".equals(action)) { host.closeTaskbar(); }
            return;
        }
        if (focusZone == FOCUS_TASK) {
            if ("up".equals(action)) {
                focusZone = FOCUS_HEADER; invalidate();
            } else if ("left".equals(action)) {
                if (selIdx > 0) { selIdx--; selTaskId = ts.get(selIdx).taskId; invalidate(); }
            } else if ("right".equals(action)) {
                if (selIdx + 1 < n) { selIdx++; selTaskId = ts.get(selIdx).taskId; invalidate(); }
            } else if ("down".equals(action)) {
                if (n > 0) {
                    focusZone = FOCUS_ACTION;
                    actIdx = 0;
                    if (selIdx >= n) selIdx = n - 1;
                    actTaskId = ts.get(selIdx).taskId;
                    invalidate();
                }
            } else if ("ok".equals(action)) {
                if (n > 0) {
                    if (selIdx >= n) selIdx = 0;
                    host.openTask(ts.get(selIdx));
                }
            } else if ("back".equals(action)) {
                host.closeTaskbar();
            }
        } else {
            if ("left".equals(action)) { actIdx = (actIdx - 1 + 4) % 4; invalidate(); }
            else if ("right".equals(action)) { actIdx = (actIdx + 1) % 4; invalidate(); }
            else if ("up".equals(action)) { focusZone = FOCUS_TASK; invalidate(); }
            else if ("down".equals(action)) { /* 已最底，停留 */ }
            else if ("ok".equals(action)) { executeAction(actIdx); }
            else if ("back".equals(action)) { focusZone = FOCUS_TASK; invalidate(); }
        }
    }

    private void toggleBypass() {
        long now = SystemClock.uptimeMillis();
        TaskbarData.Snapshot cur = snap;
        boolean target = !(cur != null && cur.bypass);
        if (now < pendingBypassUntil || PowerMonitor.bypassPending) { toast("正在切换旁路充电，请稍候…"); return; }
        pendingBypassWant = target;
        pendingBypassUntil = now + 7000L;
        toast(target ? "正在开启旁路充电…" : "正在关闭旁路充电…");
        invalidate();
        io.execute(new Runnable() {
            @Override public void run() {
                final boolean ok = PowerMonitor.setBypassSync(appCtx, target);
                h.post(new Runnable() {
                    @Override public void run() {
                        if (ok && snap != null) { snap.bypass = target; snap.bypassKnown = true; }
                        pendingBypassUntil = 0L;
                        toast(ok ? (target ? "旁路充电已开启（全局直供，电池不充电）" : "旁路充电已关闭")
                                : "旁路切换未生效（请确认已授予桌面 root 权限）");
                        refreshSoon();
                    }
                });
            }
        });
    }

    private TaskbarData.TaskItem actionTask() {
        List<TaskbarData.TaskItem> ts = tasks();
        if (ts.isEmpty()) return null;
        int i = actTaskId > 0 ? indexOfTask(ts, actTaskId) : -1;
        if (i < 0) i = Math.min(Math.max(selIdx, 0), ts.size() - 1);
        return ts.get(i);
    }

    private void executeAction(int which) {
        TaskbarData.TaskItem t = actionTask();
        if (t == null) return;
        if (which == 0) {
            host.openTask(t);
        } else if (which == 1) {
            if (t.displayId == 0) { toast("任务已在平板，无需投放"); return; }
            host.moveTaskToDisplay(t, 0);
        } else if (which == 2) {
            int ext = host.extDisplayId();
            if (ext <= 0) { toast("未连接外接显示器"); return; }
            if (t.displayId == ext) { toast("任务已在外接屏，无需投放"); return; }
            host.moveTaskToDisplay(t, ext);
        } else if (which == 3) {
            host.closeTask(t);
        }
    }

    // ==================== 触摸（辅助；遥控器为主） ====================

    private float[] toDesign(float x, float y) {
        int w = getWidth(), ht = getHeight();
        if (w <= 0 || ht <= 0) return new float[]{x, y};
        float s = Math.min(w / dw, ht / dh);
        float ox = (w - dw * s) * 0.5f, oy = (ht - dh * s) * 0.5f;
        return new float[]{(x - ox) / s, (y - oy) / s};
    }

    @Override public boolean onTouchEvent(MotionEvent ev) {
        int a = ev.getActionMasked();
        if (a == MotionEvent.ACTION_DOWN) {
            remoteMode = false;
            float[] d = toDesign(ev.getX(), ev.getY());
            float x = d[0], y = d[1];
            if (confirmOpen) {
                if (confirmBtn0.contains(x, y)) { confirmIdx = 0; handle("ok"); }
                else if (confirmBtn1.contains(x, y)) { confirmIdx = 1; handle("ok"); }
                else if (!confirmCard.contains(x, y)) { confirmOpen = false; invalidate(); }
                return true;
            }
            List<TaskbarData.TaskItem> ts = tasks();
            for (Hit hit : hits) {
                if (!hit.rect.contains(x, y)) continue;
                if (hit.key.startsWith("card:")) {
                    int idx = Integer.parseInt(hit.key.substring(5));
                    if (idx < ts.size()) {
                        selIdx = idx; selTaskId = ts.get(idx).taskId;
                        host.openTask(ts.get(idx));
                    }
                } else if ("bypass".equals(hit.key)) {
                    toggleBypass();
                } else if (hit.key.startsWith("act:")) {
                    int idx = Integer.parseInt(hit.key.substring(4));
                    focusZone = FOCUS_ACTION; actIdx = idx;
                    actTaskId = selTaskId;
                    executeAction(idx);
                }
                return true;
            }
            if (!panel.contains(x, y)) {
                host.closeTaskbar();
                return true;
            }
            invalidate();
            return true;
        }
        return true;
    }

    // ==================== 绘制 ====================

    private void refreshTheme() {
        try { th = new Theme(Store.sp(appCtx).getBoolean("dark", false)); } catch (Throwable ignored) { }
    }

    private float designW() { return isExternal ? 1920f : (getHeight() > getWidth() ? 1080f : 1520f); }

    private float designH() {
        if (isExternal) return 1080f;
        int w = getWidth(), ht = getHeight();
        if (ht > w) return 1080f * ht / Math.max(1, w);
        return 952f;
    }

    @Override protected void onDraw(Canvas c) {
        super.onDraw(c);
        refreshTheme();
        int w = getWidth(), ht = getHeight();
        if (w <= 0 || ht <= 0) return;
        dw = designW(); dh = designH();
        float s = Math.min(w / dw, ht / dh);
        float ox = (w - dw * s) * 0.5f, oy = (ht - dh * s) * 0.5f;

        c.drawColor(th.dark ? 0x94041018 : 0x750A162C);

        c.save();
        c.translate(ox, oy);
        c.scale(s, s);

        hits.clear();
        layout();

        drawPanel(c);
        if (confirmOpen) drawConfirm(c);
        if (remoteMode) drawHintBar(c);
        drawToast(c);

        c.restore();
    }

    private void layout() {
        float panelW = Math.min(1620f, dw - 96f);
        float panelX = (dw - panelW) / 2f;
        cx0 = panelX + PAD_X;
        cw = panelW - PAD_X * 2f;
        headerTop = 56f + 40f;
        resTop = headerTop + 88f + 16f;
        resW = (cw - 5 * GAP) / 6f;
        for (int i = 0; i < 6; i++) {
            float x = cx0 + i * (resW + GAP);
            resRects[i].set(x, resTop, x + resW, resTop + RES_H);
        }
        secTop = resTop + RES_H + 20f;
        taskTop = secTop + 34f;
        taskW = (cw - 4 * GAP) / 5f;
        for (int i = 0; i < 5; i++) {
            float x = cx0 + i * (taskW + GAP);
            taskRects[i].set(x, taskTop, x + taskW, taskTop + TASK_H);
        }
        float actTop = taskTop + TASK_H + GAP;
        actionBar.set(cx0, actTop, cx0 + cw, actTop + ACT_H);
        // 空态不画操作条，面板底部收短避免大块留白
        float panelBottom = tasks().isEmpty() ? (actTop + 18f) : (actTop + ACT_H + 38f);
        panel.set(panelX, 56f, panelX + panelW, panelBottom);

        float ccw = 760f, cch = 360f;
        float ccx = (dw - ccw) / 2f, ccy = (dh - cch) / 2f;
        confirmCard.set(ccx, ccy, ccx + ccw, ccy + cch);
        float bw = 200f, bh = 66f;
        float by = ccy + cch - 104f;
        confirmBtn0.set(dw / 2f - bw - 12f, by, dw / 2f - 12f, by + bh);
        confirmBtn1.set(dw / 2f + 12f, by, dw / 2f + 12f + bw, by + bh);
    }

    private void drawPanel(Canvas c) {
        rr(c, panel.left + 6, panel.top + 10, panel.width(), panel.height(), 44, Theme.paint(0x26000000));
        // 主面板比 Theme.glassStrong 稍实一点（≥95%），避免下方视频/文字透出过多影响可读性
        rr(c, panel.left, panel.top, panel.width(), panel.height(), 44, Theme.paint(th.dark ? 0xF2182B4C : 0xF2F7FAFF));
        rr(c, panel.left, panel.top, panel.width(), panel.height(), 44, Theme.stroke(th.glassBorder, 1.8f));

        drawHeader(c);
        drawResRow(c);
        drawSectionHead(c);
        drawTasks(c);
        drawActionBar(c);
    }

    private void drawHeader(Canvas c) {
        float hx = panel.left + PAD_X, hy = headerTop;
        rr(c, hx, hy, 66, 66, 20, Theme.paint(th.blueSoft));
        drawTaskbarGlyph(c, hx + 16, hy + 16, 34, th.blue);
        c.drawText("任务栏", hx + 86, hy + 46, Theme.text(42f, th.textMain, true));
        int n = tasks().size();
        String sub = "长按房子键呼出 · 当前屏：" + (isExternal ? "外接屏" : "平板") + " · " + n + " 个运行中任务";
        c.drawText(sub, hx + 88, hy + 76, Theme.text(19f, th.textSub, false));

        // 右侧胶囊：清理全部 + 资源实时刷新
        float right = panel.right - PAD_X;
        float chipCy = hy + 33f, chipH = 44f;
        Paint cp = Theme.text(18f, th.textSub, true);
        String cleanTxt = "清理全部";
        float cleanW = 14 + 30 + 10 + cp.measureText(cleanTxt) + 18;
        float cleanX = right - cleanW;
        rr(c, cleanX, chipCy - chipH / 2, cleanW, chipH, chipH / 2, Theme.paint(th.glass));
        rr(c, cleanX, chipCy - chipH / 2, cleanW, chipH, chipH / 2, Theme.stroke(th.glassBorder, 1.2f));
        drawKeycap(c, "RMENU", cleanX + 14, chipCy, 30f, true);
        c.drawText(cleanTxt, cleanX + 14 + 30 + 10, chipCy + 6, cp);

        // 旁路充电全局开关胶囊（点击或遥控聚焦 OK 切换，反显权威旁路状态）
        TaskbarData.Snapshot bs = snap;
        long nowMs = SystemClock.uptimeMillis();
        boolean bpKnown = bs != null && bs.bypassKnown;
        boolean bpOn = (nowMs < pendingBypassUntil) ? pendingBypassWant : (bs != null && bs.bypass);
        String stateTxt = (!bpKnown && nowMs >= pendingBypassUntil) ? "未知" : (bpOn ? "已开启" : "未开启");
        Paint bpLp = Theme.text(19f, th.textMain, true);
        Paint bpSp = Theme.text(16f, bpOn ? th.dark ? 0xFF7DD3FC : th.blueStrong : th.textSub, true);
        float labelW = bpLp.measureText("旁路充电");
        float stW = bpSp.measureText(stateTxt);
        float trackW = 40f;
        float refW = 16f + 28f + 10f + labelW + 12f + stW + 10f + trackW + 16f;
        float refX = cleanX - 14 - refW;
        bypassRect.set(refX, chipCy - chipH / 2, refX + refW, chipCy + chipH / 2);
        hits.add(new Hit(bypassRect, "bypass"));
        if (focusZone == FOCUS_HEADER && remoteMode) {
            rr(c, refX - 4, bypassRect.top - 4, refW + 8, chipH + 8, chipH / 2 + 4, Theme.stroke(withAlpha(th.blue, 0x55), 7f));
        }
        rr(c, refX, chipCy - chipH / 2, refW, chipH, chipH / 2, Theme.paint(bpOn ? th.blueSoft : th.glass));
        rr(c, refX, chipCy - chipH / 2, refW, chipH, chipH / 2, Theme.stroke(focusZone == FOCUS_HEADER && remoteMode ? th.blue : (bpOn ? th.blue : th.glassBorder), bpOn || focusZone == FOCUS_HEADER ? 1.8f : 1.2f));
        float icx = refX + 16f + 14f;
        rr(c, refX + 16f, chipCy - 14f, 28f, 28f, 9f, Theme.paint(bpOn ? th.blue : th.blueSoft));
        Theme.drawIcon(c, "bolt", icx, chipCy, 20f, bpOn ? Color.WHITE : th.blue);
        float lx = refX + 16f + 28f + 10f;
        c.drawText("旁路充电", lx, chipCy + 6.5f, bpLp);
        float sx = lx + labelW + 12f;
        c.drawText(stateTxt, sx, chipCy + 6f, bpSp);
        float tx = sx + stW + 10f;
        rr(c, tx, chipCy - 11f, trackW, 22f, 11f, Theme.paint(bpOn ? th.blue : (th.dark ? 0xFF3A4E73 : 0xFFCBD5E1)));
        c.drawCircle(bpOn ? (tx + trackW - 11f) : (tx + 11f), chipCy, 8f, Theme.paint(Color.WHITE));
    }

    private void drawResRow(Canvas c) {
        TaskbarData.Snapshot s = snap;
        String[] labels = {"CPU 使用率", "GPU 占用", "内存占用", "存储空间", "电池电量", "实时功耗"};
        String[] icons = {"cpu", "gpu", "mem", "disk", "battery", "power"};
        String[] big = new String[6];
        String[] small = new String[6];
        String[] sub = new String[6];
        float[] pct = new float[6];
        int[] warn = new int[6]; // 0 正常 1 偏高 2 电量偏低

        if (s == null) {
            for (int i = 0; i < 6; i++) { big[i] = "—"; small[i] = ""; sub[i] = "采样中…"; }
        } else {
            // CPU
            big[0] = String.valueOf(Math.round(s.cpuPct));
            small[0] = "%";
            sub[0] = s.cores + " 核";
            pct[0] = s.cpuPct / 100f;
            if (s.cpuPct >= 85) warn[0] = 1;
            // GPU
            if (s.gpuPct >= 0) { big[1] = String.valueOf(s.gpuPct); small[1] = "%"; }
            else { big[1] = "—"; small[1] = ""; }
            sub[1] = s.gpuMhz > 0 ? (s.gpuMhz + (s.gpuMaxMhz > 0 ? " / " + s.gpuMaxMhz : "") + " MHz") : "频率不可用";
            pct[1] = s.gpuPct < 0 ? 0f : s.gpuPct / 100f;
            if (s.gpuPct >= 90) warn[1] = 1;
            // 内存
            double usedGb = s.memUsedKb / 1048576d, totalGb = s.memTotalKb / 1048576d, availGb = Math.max(0, totalGb - usedGb);
            if (s.memTotalKb > 0) {
                big[2] = fmtGb(usedGb);
                small[2] = "/ " + fmtGb(totalGb) + " GB";
                sub[2] = "可用 " + fmtGb(availGb) + " GB";
                pct[2] = (float) (usedGb / totalGb);
                if (pct[2] >= 0.85f) warn[2] = 1;
            } else { big[2] = "—"; small[2] = ""; sub[2] = "不可用"; }
            // 存储
            if (s.storageTotal > 0) {
                double u = s.storageUsed / 1073741824d, t = s.storageTotal / 1073741824d, av = Math.max(0, t - u);
                big[3] = fmtGb(u);
                small[3] = "/ " + fmtGb(t) + " GB";
                sub[3] = "可用 " + fmtGb(av) + " GB";
                pct[3] = (float) (u / t);
                if (pct[3] >= 0.85f) warn[3] = 1;
            } else { big[3] = "—"; small[3] = ""; sub[3] = "不可用"; }
            // 电池
            if (s.batteryPct >= 0) {
                big[4] = String.valueOf(s.batteryPct);
                small[4] = "%";
                sub[4] = PowerMonitor.chargeStatusText(s.plugged, s.charging, s.bypass, s.maintStopLevel);
                pct[4] = s.batteryPct / 100f;
                if (s.batteryPct <= 20 && !s.charging && !s.bypass) warn[4] = 2;
            } else { big[4] = "—"; small[4] = ""; sub[4] = "不可用"; }
            // 功耗（接电源显示适配器输入功率，未接电源显示电池放电功率）
            float pw = (s.plugged && s.inputW >= 0f) ? s.inputW : s.batteryW;
            if (pw >= 0f) {
                big[5] = String.format(Locale.US, "%.1f", pw);
                small[5] = "W";
                sub[5] = s.bypass ? "旁路直供" : (s.plugged ? "适配器输入" : "电池放电");
                pct[5] = Math.min(1f, pw / 45f);
            } else { big[5] = "—"; small[5] = ""; sub[5] = "不可用"; }
        }

        for (int i = 0; i < 6; i++) {
            RectF r = resRects[i];
            rr(c, r.left, r.top, r.width(), r.height(), 24, Theme.paint(i == 5 && s != null && s.bypass ? th.blueSoft : th.glass));
            rr(c, r.left, r.top, r.width(), r.height(), 24, Theme.stroke(i == 5 && s != null && s.bypass ? th.blue : th.glassBorder, 1.3f));
            // 图标 + 标题
            rr(c, r.left + 22, r.top + 16, 30, 30, 10, Theme.paint(th.blueSoft));
            drawResIcon(c, icons[i], r.left + 37, r.top + 31, 18, th.blue);
            c.drawText(labels[i], r.left + 60, r.top + 37, Theme.text(17f, th.textSub, false));
            // 大数字 + 小单位
            Paint bp = Theme.text(32f, th.textMain, true);
            float bw = bp.measureText(big[i]);
            c.drawText(big[i], r.left + 22, r.top + 79, bp);
            if (small[i] != null && !small[i].isEmpty()) {
                c.drawText(small[i], r.left + 22 + bw + 6, r.top + 79, Theme.text(17f, th.textSub, false));
            }
            // 进度条 + 右下副标题
            Paint sp = Theme.text(14f, th.textFaint, false);
            String subStr = ellipsize(sub[i], 14f, false, r.width() * 0.48f);
            float subW = sp.measureText(subStr);
            float barX = r.left + 22, barW = r.width() - 44 - subW - 10f;
            if (barW < 36f) barW = 36f;
            float barY = r.top + 88f, barH = 8f;
            rr(c, barX, barY, barW, barH, barH / 2, Theme.paint(th.blueSoft));
            float fp = Math.max(0f, Math.min(1f, pct[i]));
            if (fp > 0.01f) {
                Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
                int c1, c2;
                if (warn[i] == 1) { c1 = 0xFFFFB648; c2 = 0xFFF97316; }
                else if (warn[i] == 2) { c1 = 0xFFF87171; c2 = 0xFFDC2626; }
                else { c1 = 0xFF58A6FF; c2 = th.blue; }
                fill.setShader(new LinearGradient(barX, 0, barX + barW, 0, c1, c2, Shader.TileMode.CLAMP));
                c.save();
                c.clipRect(barX, barY, barX + Math.max(barH, barW * fp), barY + barH);
                rr(c, barX, barY, barW, barH, barH / 2, fill);
                c.restore();
            }
            Paint sp2 = Theme.text(14f, th.textFaint, false);
            sp2.setTextAlign(Paint.Align.RIGHT);
            c.drawText(subStr, r.right - 22, barY + 9f, sp2);
        }
    }

    private void drawSectionHead(Canvas c) {
        List<TaskbarData.TaskItem> ts = tasks();
        int n = ts.size();
        pageCount = Math.max(1, (n + 4) / 5);
        int page = Math.min(pageCount - 1, selIdx / 5);
        pageStart = page * 5;
        float sy = secTop + 22f;
        Paint tp = Theme.text(23f, th.textMain, true);
        c.drawText("运行中任务", cx0, sy, tp);
        float tw = tp.measureText("运行中任务");
        String meta = "共 " + n + " 个 · 仅显示有界面的应用 · 每秒刷新";
        c.drawText(meta, cx0 + tw + 10, sy, Theme.text(16f, th.textFaint, false));
        String rh = n == 0 ? "" : (pageCount > 1 ? ("第 " + (page + 1) + "/" + pageCount + " 页 · ") : "")
                + "选中任务在下方操作：打开 / 投到主屏 / 投到副屏 / 关闭";
        Paint rp = Theme.text(16f, th.textFaint, false);
        rp.setTextAlign(Paint.Align.RIGHT);
        c.drawText(rh, cx0 + cw, sy, rp);
    }

    private void drawTasks(Canvas c) {
        List<TaskbarData.TaskItem> ts = tasks();
        if (ts.isEmpty()) {
            for (int i = 0; i < 5; i++) taskRects[i].setEmpty();
            for (int i = 0; i < 5; i++) { /* 空态占位 */ }
            RectF r = new RectF(cx0, taskTop, cx0 + cw, taskTop + TASK_H);
            rr(c, r.left, r.top, r.width(), r.height(), 26, Theme.paint(th.glass));
            Paint st = Theme.stroke(th.glassBorder, 1.8f);
            st.setPathEffect(new DashPathEffect(new float[]{10f, 8f}, 0));
            rr(c, r.left, r.top, r.width(), r.height(), 26, st);
            Paint p1 = Theme.text(24f, th.textSub, true);
            p1.setTextAlign(Paint.Align.CENTER);
            c.drawText("暂无运行中任务", r.centerX(), r.centerY() - 4, p1);
            Paint p2 = Theme.text(16f, th.textFaint, false);
            p2.setTextAlign(Paint.Align.CENTER);
            c.drawText("打开应用后，运行中的任务会出现在这里", r.centerX(), r.centerY() + 30, p2);
            // 空态时操作条不画，避免误导
            actionBar.setEmpty();
            return;
        }

        for (int i = 0; i < 5; i++) {
            int idx = pageStart + i;
            RectF r = taskRects[i];
            if (idx >= ts.size()) {
                r.setEmpty();
                continue;
            }
            TaskbarData.TaskItem t = ts.get(idx);
            boolean isSel = idx == selIdx;
            boolean focused = isSel && focusZone == FOCUS_TASK && remoteMode;
            boolean selected = isSel && focusZone == FOCUS_ACTION;
            float top = r.top - (focused ? 4f : 0f);
            float rad = 24f;

            if (focused) {
                rr(c, r.left - 4, top - 4, r.width() + 8, r.height() + 8, rad + 4,
                        Theme.stroke(withAlpha(th.blue, 0x44), 9f));
            }
            rr(c, r.left, top, r.width(), r.height(), rad, Theme.paint((focused || selected) ? th.focusBg : th.glass));
            rr(c, r.left, top, r.width(), r.height(), rad,
                    Theme.stroke((focused || selected) ? th.blue : th.glassBorder, focused ? 3.2f : (selected ? 2f : 1.5f)));
            hits.add(new Hit(r, "card:" + idx));

            // 图标
            Bitmap bmp = repo.iconFor(itemFor(t));
            RectF iconRect = new RectF(r.left + 18, top + 18, r.left + 80, top + 80);
            if (bmp != null) Theme.drawBitmapRounded(c, bmp, iconRect, 17f);
            else {
                rr(c, iconRect.left, iconRect.top, iconRect.width(), iconRect.height(), 17f, Theme.paint(th.blueSoft));
            }

            // 右上角：当前前台 + 所在屏徽标
            float rx = r.right - 18f;
            if (t.foreground) {
                Paint fp = Theme.text(13f, th.dark ? 0xFF9CCAFF : th.blueStrong, true);
                fp.setTextAlign(Paint.Align.RIGHT);
                String s = "当前前台";
                c.drawText(s, rx, top + 32f, fp);
                float tw = fp.measureText(s);
                c.drawCircle(rx - tw - 8f, top + 27.5f, 3.2f, Theme.paint(th.blue));
            }
            String scr = t.displayId == 0 ? "平板" : "外接屏";
            Paint scp = Theme.text(13f, 0, true);
            float chipW = scp.measureText(scr) + 20f;
            float chipX = rx - chipW, chipTop = top + 40f;
            int chipBg, chipFg;
            if (t.displayId == 0) {
                chipBg = th.dark ? 0x380D9488 : 0x220D9488;
                chipFg = th.dark ? 0xFF5BD6C8 : 0xFF0D9488;
            } else {
                chipBg = th.blueSoft;
                chipFg = th.dark ? 0xFF9CCAFF : th.blueStrong;
            }
            rr(c, chipX, chipTop, chipW, 24f, 12f, Theme.paint(chipBg));
            Paint scp2 = Theme.text(13f, chipFg, true);
            scp2.setTextAlign(Paint.Align.CENTER);
            c.drawText(scr, chipX + chipW / 2f, chipTop + 17f, scp2);

            // 应用名 + 页面名
            float maxTw = r.width() - 36f;
            c.drawText(ellipsize(t.label, 22f, true, maxTw), r.left + 18, top + 128f, Theme.text(22f, th.textMain, true));
            String page = (t.page == null || t.page.isEmpty()) ? "" : t.page;
            c.drawText(ellipsize(page, 15f, false, maxTw), r.left + 18, top + 156f, Theme.text(15f, th.textSub, false));

            // 分隔线
            c.drawLine(r.left + 18, r.bottom - 52, r.right - 18, r.bottom - 52, Theme.stroke(th.glassBorder, 1.2f));

            // 底部：内存 / CPU
            float base = r.bottom - 18f;
            Paint lf = Theme.text(14f, th.textFaint, false);
            Paint lv = Theme.text(14f, th.textMain, true);
            c.drawText("内存", r.left + 18, base, lf);
            c.drawText(fmtMem(t.rssKb), r.left + 18 + lf.measureText("内存") + 5, base, lv);
            String cpuStr = Math.round(t.cpuPct) + "%";
            float cw2 = lv.measureText(cpuStr);
            Paint cvp = Theme.text(14f, th.textMain, true);
            cvp.setTextAlign(Paint.Align.RIGHT);
            c.drawText(cpuStr, r.right - 18, base, cvp);
            Paint cfp = Theme.text(14f, th.textFaint, false);
            cfp.setTextAlign(Paint.Align.RIGHT);
            c.drawText("CPU", r.right - 18 - cw2 - 5, base, cfp);
        }
    }

    private void drawActionBar(Canvas c) {
        List<TaskbarData.TaskItem> ts = tasks();
        if (ts.isEmpty() || selIdx >= ts.size()) return;
        TaskbarData.TaskItem sel = ts.get(selIdx);
        rr(c, actionBar.left, actionBar.top, actionBar.width(), actionBar.height(), 26, Theme.paint(th.glass));
        rr(c, actionBar.left, actionBar.top, actionBar.width(), actionBar.height(), 26, Theme.stroke(th.glassBorder, 1.3f));

        float cy = actionBar.centerY();
        float lx = actionBar.left + 24f;
        Paint pSub = Theme.text(17f, th.textSub, false);
        Paint pName = Theme.text(17f, th.textMain, true);
        String pre = "对「", post = "」操作";
        float preW = pSub.measureText(pre), postW = pSub.measureText(post);
        String nm = ellipsize(sel.label, 17f, true, 230f);
        float nmW = pName.measureText(nm);
        c.drawText(pre, lx, cy + 6, pSub);
        c.drawText(nm, lx + preW, cy + 6, pName);
        c.drawText(post, lx + preW + nmW, cy + 6, pSub);
        float bx = lx + preW + nmW + postW + 26f;

        String[] btnTxt = {"打开并置前", "投到主屏", "投到副屏", "关闭应用"};
        int dangerCol = th.dark ? 0xFFFF8F93 : 0xFFDC3D43;
        for (int i = 0; i < 4; i++) {
            String tag = null;
            if (i == 1 && sel.displayId == 0) tag = "当前";
            if (i == 2 && sel.displayId != 0) tag = "当前";
            Paint bt = Theme.text(18f, 0, true);
            float btW = bt.measureText(btnTxt[i]);
            float tagW = tag != null ? (Theme.text(12f, 0, true).measureText(tag) + 16f) : 0f;
            float wBtn = 22f + btW + (tag != null ? 8f + tagW : 0f) + 22f;
            float bh = 56f;
            RectF br = new RectF(bx, cy - bh / 2, bx + wBtn, cy + bh / 2);
            actRects[i].set(br);
            bx += wBtn + 12f;

            boolean f = focusZone == FOCUS_ACTION && actIdx == i && remoteMode;
            if (f) {
                int ringCol = i == 3 ? withAlpha(dangerCol, 0x99) : th.blue;
                rr(c, br.left - 4, br.top - 4, br.width() + 8, br.height() + 8, 22, Theme.stroke(ringCol, 3f));
            }
            int txtCol;
            if (i == 0) {
                rr(c, br.left, br.top, br.width(), br.height(), 18, Theme.paint(th.blue));
                txtCol = th.keyFg;
            } else if (i == 3) {
                rr(c, br.left, br.top, br.width(), br.height(), 18, Theme.paint(withAlpha(dangerCol, th.dark ? 0x24 : 0x12)));
                rr(c, br.left, br.top, br.width(), br.height(), 18, Theme.stroke(withAlpha(dangerCol, 0x47), 1.5f));
                txtCol = dangerCol;
            } else {
                rr(c, br.left, br.top, br.width(), br.height(), 18, Theme.paint(th.glassStrong));
                rr(c, br.left, br.top, br.width(), br.height(), 18, Theme.stroke(th.glassBorder, 1.5f));
                txtCol = th.textMain;
            }
            c.drawText(btnTxt[i], br.left + 22f, br.centerY() + 6.5f, Theme.text(18f, txtCol, true));
            if (tag != null) {
                float tagX = br.left + 22f + btW + 8f;
                rr(c, tagX, br.centerY() - 11f, tagW, 22f, 11f, Theme.paint(th.blueSoft));
                Paint tp = Theme.text(12f, th.dark ? 0xFF9CCAFF : th.blueStrong, true);
                tp.setTextAlign(Paint.Align.CENTER);
                c.drawText(tag, tagX + tagW / 2f, br.centerY() + 4.5f, tp);
            }
            hits.add(new Hit(br, "act:" + i));
        }
    }

    private void drawConfirm(Canvas c) {
        c.drawColor(0x660A162C);
        RectF r = confirmCard;
        rr(c, r.left + 6, r.top + 10, r.width(), r.height(), 36, Theme.paint(0x33000000));
        rr(c, r.left, r.top, r.width(), r.height(), 36, Theme.paint(th.dark ? 0xFA182B4C : 0xFAFFFFFF));
        rr(c, r.left, r.top, r.width(), r.height(), 36, Theme.stroke(th.glassBorder, 1.8f));

        float icx = r.centerX(), icy = r.top + 78f;
        c.drawCircle(icx, icy, 37f, Theme.paint(th.dark ? 0x26FF8F93 : 0x14DC3D43));
        int red = 0xFFE5484D;
        Path tri = new Path();
        float ts = 34f;
        tri.moveTo(icx, icy - ts * 0.50f);
        tri.lineTo(icx + ts * 0.57f, icy + ts * 0.46f);
        tri.lineTo(icx - ts * 0.57f, icy + ts * 0.46f);
        tri.close();
        Paint tp = Theme.stroke(red, 3f);
        tp.setStrokeJoin(Paint.Join.ROUND);
        c.drawPath(tri, tp);
        c.drawLine(icx, icy - 8f, icx, icy + 5f, tp);
        c.drawCircle(icx, icy + 13f, 1.9f, Theme.paint(red));

        Paint title = Theme.text(30f, th.textMain, true);
        title.setTextAlign(Paint.Align.CENTER);
        c.drawText("清理全部后台任务？", r.centerX(), r.top + 160f, title);

        int n = tasks().size();
        Paint d1 = Theme.text(18f, th.textSub, false);
        d1.setTextAlign(Paint.Align.CENTER);
        c.drawText("将关闭 " + n + " 个运行中任务，正在播放的任务也会被关闭；", r.centerX(), r.top + 202f, d1);
        c.drawText("桌面本身不受影响。", r.centerX(), r.top + 230f, d1);

        // 按钮
        RectF b0 = confirmBtn0, b1 = confirmBtn1;
        if (confirmIdx == 0) {
            rr(c, b0.left - 4, b0.top - 4, b0.width() + 8, b0.height() + 8, 22, Theme.stroke(withAlpha(th.blue, 0x44), 9f));
        }
        rr(c, b0.left, b0.top, b0.width(), b0.height(), 18, Theme.paint(th.glassStrong));
        rr(c, b0.left, b0.top, b0.width(), b0.height(), 18, Theme.stroke(confirmIdx == 0 ? th.blue : th.glassBorder, confirmIdx == 0 ? 3f : 1.6f));
        Paint b0t = Theme.text(20f, th.textMain, true);
        b0t.setTextAlign(Paint.Align.CENTER);
        c.drawText("取消", b0.centerX(), b0.centerY() + 7f, b0t);

        if (confirmIdx == 1) {
            rr(c, b1.left - 4, b1.top - 4, b1.width() + 8, b1.height() + 8, 22, Theme.stroke(0x59E5484D, 3f));
        }
        rr(c, b1.left, b1.top, b1.width(), b1.height(), 18, Theme.paint(0xFFE5484D));
        Paint b1t = Theme.text(20f, Color.WHITE, true);
        b1t.setTextAlign(Paint.Align.CENTER);
        c.drawText("全部关闭", b1.centerX(), b1.centerY() + 7f, b1t);
    }

    private void drawToast(Canvas c) {
        long now = SystemClock.uptimeMillis();
        if (now >= toastUntil || toastText == null || toastText.isEmpty()) return;
        Paint tp = Theme.text(18f, Color.WHITE, false);
        tp.setTextAlign(Paint.Align.CENTER);
        float tw = tp.measureText(toastText) + 48f;
        float tx = (dw - tw) / 2f, ty = dh - 128f;
        rr(c, tx, ty, tw, 44f, 22f, Theme.paint(0xE6162A4B));
        c.drawText(toastText, dw / 2f, ty + 29f, tp);
    }

    // ==================== 情境提示条 ====================

    private void drawHintBar(Canvas c) {
        List<TaskbarData.TaskItem> ts = tasks();
        List<HItem> items = new ArrayList<>();
        if (confirmOpen) {
            items.add(new HItem("DPAD", "选择"));
            items.add(new HItem("OK", "确认"));
            items.add(new HItem("RBACK", "取消"));
        } else if (ts.isEmpty()) {
            items.add(new HItem("RBACK", "关闭"));
        } else if (focusZone == FOCUS_HEADER) {
            items.add(new HItem("OK", "切换旁路充电"));
            if (!ts.isEmpty()) items.add(new HItem("DOWN", "返回任务"));
            if (!ts.isEmpty()) items.add(new HItem("RMENU", "清理全部"));
            items.add(new HItem("RBACK", "关闭任务栏"));
        } else if (focusZone == FOCUS_ACTION) {
            items.add(new HItem("DPAD", "选择操作"));
            items.add(new HItem("OK", "确认"));
            items.add(new HItem("UP", "返回任务"));
            items.add(new HItem("RBACK", "关闭任务栏"));
        } else {
            items.add(new HItem("DPAD", "选择任务"));
            items.add(new HItem("OK", "打开并置前"));
            items.add(new HItem("UP", "旁路开关"));
            items.add(new HItem("DOWN", "任务操作"));
            items.add(new HItem("RMENU", "清理全部"));
            items.add(new HItem("RBACK", "关闭"));
        }
        drawHintItems(c, items, dw / 2f, dh - 62f);
    }

    private void drawHintItems(Canvas c, List<HItem> items, float cx, float yCenter) {
        if (items == null || items.isEmpty()) return;
        boolean ext = isExternal;
        float ts = ext ? 18f : 15f;
        Paint tp = Theme.text(ts, th.textSub, false);
        float padH = ext ? 24f : 18f;
        float gap = ext ? 24f : 16f;
        float itemGap = ext ? 9f : 7f;
        float h = ext ? 46f : 38f;

        float[] segWidths = new float[items.size()];
        float totalW = padH * 2;
        for (int i = 0; i < items.size(); i++) {
            HItem it = items.get(i);
            float w = keycapWidth(it.cap, ext) + itemGap + tp.measureText(it.text);
            segWidths[i] = w;
            totalW += w + (i > 0 ? gap : 0);
        }
        float x = cx - totalW / 2f, top = yCenter - h / 2f;
        rr(c, x, top, totalW, h, h / 2f, Theme.paint(th.hintBg));
        rr(c, x, top, totalW, h, h / 2f, Theme.stroke(th.glassBorder, 1.2f));

        float cur = x + padH;
        for (int i = 0; i < items.size(); i++) {
            HItem it = items.get(i);
            if (i > 0) cur += gap;
            float kw = keycapWidth(it.cap, ext);
            drawKeycap(c, it.cap, cur, yCenter, kw, ext);
            c.drawText(it.text, cur + kw + itemGap, yCenter + ts * 0.36f, tp);
            cur += segWidths[i];
        }
    }

    private float keycapWidth(String cap, boolean ext) {
        float kh = ext ? 32f : 26f;
        if ("DPAD".equals(cap)) {
            return Theme.text(ext ? 14f : 12f, 0, true).measureText("方向键") + 22f;
        }
        return kh;
    }

    private void drawKeycap(Canvas c, String cap, float x, float cy, float kw, boolean ext) {
        float kh = ext ? 32f : 26f, ky = cy - kh / 2f;
        if ("DPAD".equals(cap)) {
            rr(c, x, ky, kw, kh, kh / 2f, Theme.paint(th.keyBg));
            Paint p = Theme.text(ext ? 14f : 12f, th.keyFg, true);
            p.setTextAlign(Paint.Align.CENTER);
            c.drawText("方向键", x + kw / 2f, cy + (ext ? 5f : 4f), p);
            return;
        }
        c.drawCircle(x + kw / 2f, cy, kh / 2f, Theme.paint(th.keyBg));
        float kcx = x + kw / 2f;
        if ("RMENU".equals(cap) || "RBACK".equals(cap)) {
            Theme.drawIcon(c, "RMENU".equals(cap) ? "menu" : "back", kcx, cy, ext ? 20f : 16f, th.keyFg);
        } else if ("OK".equals(cap)) {
            Paint cp = Theme.text(ext ? 12f : 10.5f, th.keyFg, true);
            cp.setTextAlign(Paint.Align.CENTER);
            c.drawText("OK", kcx, cy + 4f, cp);
        } else {
            // 方向箭头（DOWN / UP / LEFT / RIGHT）
            Paint sp = Theme.stroke(th.keyFg, ext ? 2.6f : 2.2f);
            if ("UP".equals(cap)) drawArrow(c, kcx, cy, 0, sp);
            else if ("DOWN".equals(cap)) drawArrow(c, kcx, cy, 1, sp);
            else if ("LEFT".equals(cap)) drawArrow(c, kcx, cy, 2, sp);
            else drawArrow(c, kcx, cy, 3, sp);
        }
    }

    private void drawArrow(Canvas c, float cx, float cy, int dir, Paint sp) {
        float a = 4.5f;
        if (dir == 0) { // up
            c.drawLine(cx, cy + a, cx, cy - a, sp);
            c.drawLine(cx, cy - a, cx - a * 0.7f, cy - a + a * 0.7f, sp);
            c.drawLine(cx, cy - a, cx + a * 0.7f, cy - a + a * 0.7f, sp);
        } else if (dir == 1) { // down
            c.drawLine(cx, cy - a, cx, cy + a, sp);
            c.drawLine(cx, cy + a, cx - a * 0.7f, cy + a - a * 0.7f, sp);
            c.drawLine(cx, cy + a, cx + a * 0.7f, cy + a - a * 0.7f, sp);
        } else if (dir == 2) { // left
            c.drawLine(cx + a, cy, cx - a, cy, sp);
            c.drawLine(cx - a, cy, cx - a + a * 0.7f, cy - a * 0.7f, sp);
            c.drawLine(cx - a, cy, cx - a + a * 0.7f, cy + a * 0.7f, sp);
        } else { // right
            c.drawLine(cx - a, cy, cx + a, cy, sp);
            c.drawLine(cx + a, cy, cx + a - a * 0.7f, cy - a * 0.7f, sp);
            c.drawLine(cx + a, cy, cx + a - a * 0.7f, cy + a * 0.7f, sp);
        }
    }

    // ==================== 小图标 / 工具 ====================

    private void drawTaskbarGlyph(Canvas c, float x, float y, float size, int color) {
        float u = size / 32f;
        Paint st = Theme.stroke(color, 2.6f * u);
        rr(c, x + 3 * u, y + 4 * u, 26 * u, 22 * u, 5 * u, st);
        Path p = new Path();
        p.moveTo(x + 3 * u, y + 12 * u);
        p.lineTo(x + 29 * u, y + 12 * u);
        c.drawPath(p, st);
        Paint fl = Theme.paint(color);
        c.drawCircle(x + 9 * u, y + 8.2f * u, 1.7f * u, fl);
        c.drawCircle(x + 14.5f * u, y + 8.2f * u, 1.7f * u, fl);
        rr(c, x + 7.5f * u, y + 16.5f * u, 6.5f * u, 5.5f * u, 1.5f * u, fl);
        rr(c, x + 17.5f * u, y + 16.5f * u, 6.5f * u, 5.5f * u, 1.5f * u, fl);
    }

    private void drawResIcon(Canvas c, String kind, float cx, float cy, float size, int color) {
        float u = size / 20f;
        Paint st = Theme.stroke(color, 1.9f * u);
        Paint fl = Theme.paint(color);
        if ("cpu".equals(kind)) {
            float h = 5.5f * u, q = 3.2f * u;
            rr(c, cx - h, cy - h, h * 2, h * 2, 2f * u, st);
            for (int i = -1; i <= 1; i++) {
                c.drawLine(cx + i * q, cy - h - 2.4f * u, cx + i * q, cy - h, st);
                c.drawLine(cx + i * q, cy + h, cx + i * q, cy + h + 2.4f * u, st);
                c.drawLine(cx - h - 2.4f * u, cy + i * q, cx - h, cy + i * q, st);
                c.drawLine(cx + h, cy + i * q, cx + h + 2.4f * u, cy + i * q, st);
            }
            rr(c, cx - 2.2f * u, cy - 2.2f * u, 4.4f * u, 4.4f * u, 1f * u, fl);
        } else if ("gpu".equals(kind)) {
            float h = 6.2f * u;
            rr(c, cx - h, cy - h, h * 2, h * 2, 2.2f * u, st);
            Path tri = new Path();
            tri.moveTo(cx - 1.8f * u, cy - 2.8f * u);
            tri.lineTo(cx + 2.8f * u, cy);
            tri.lineTo(cx - 1.8f * u, cy + 2.8f * u);
            tri.close();
            c.drawPath(tri, fl);
        } else if ("mem".equals(kind)) {
            float w = 6.4f * u, h = 5.2f * u;
            rr(c, cx - w, cy - h, w * 2, h * 2, 1.6f * u, st);
            for (int i = -1; i <= 1; i++) {
                float lx = cx + i * 3.4f * u;
                c.drawLine(lx, cy - h + 2f * u, lx, cy + h - 2f * u, st);
            }
            for (int i = -1; i <= 1; i++) {
                c.drawLine(cx + i * 3.4f * u, cy + h, cx + i * 3.4f * u, cy + h + 2f * u, st);
            }
        } else if ("disk".equals(kind)) {
            float w = 6.2f * u;
            rr(c, cx - w, cy - 6.6f * u, w * 2, 4.4f * u, 2.2f * u, st);
            rr(c, cx - w, cy - 2.2f * u, w * 2, 4.4f * u, 2.2f * u, st);
            rr(c, cx - w, cy + 2.2f * u, w * 2, 4.4f * u, 2.2f * u, st);
            c.drawCircle(cx + 3.6f * u, cy - 4.4f * u, 0.9f * u, fl);
        } else if ("power".equals(kind)) {
            Path bp = new Path();
            bp.moveTo(cx + 1.5f * u, cy - 7.5f * u);
            bp.lineTo(cx - 4.5f * u, cy + 1.2f * u);
            bp.lineTo(cx - 0.5f * u, cy + 1.2f * u);
            bp.lineTo(cx - 1.5f * u, cy + 7.5f * u);
            bp.lineTo(cx + 4.8f * u, cy - 1.5f * u);
            bp.lineTo(cx + 0.8f * u, cy - 1.5f * u);
            bp.close();
            c.drawPath(bp, fl);
        } else { // battery
            float w = 6.6f * u, h = 4.4f * u;
            rr(c, cx - w - 0.8f * u, cy - h, w * 2, h * 2, 1.6f * u, st);
            rr(c, cx + w - 0.8f * u, cy - 1.8f * u, 1.6f * u, 3.6f * u, 0.8f * u, fl);
            rr(c, cx - w + 1.4f * u, cy - h + 1.6f * u, 5.2f * u, h * 2 - 3.2f * u, 0.6f * u, fl);
        }
    }

    private AppRepo.Item itemFor(TaskbarData.TaskItem t) {
        AppRepo.Item it = iconItems.get(t.pkg);
        if (it == null) {
            it = new AppRepo.Item();
            it.pkg = t.pkg;
            it.cls = t.baseCls != null ? t.baseCls : "x";
            it.label = t.label;
            iconItems.put(t.pkg, it);
        }
        return it;
    }

    private static String fmtGb(double gb) {
        if (gb >= 100) return String.format(Locale.US, "%.0f", gb);
        if (gb >= 10) return String.format(Locale.US, "%.0f", gb);
        return String.format(Locale.US, "%.1f", gb);
    }

    private static String fmtMem(long kb) {
        if (kb <= 0) return "—";
        double mb = kb / 1024d;
        if (mb >= 1024d) return String.format(Locale.US, "%.1f GB", mb / 1024d);
        return Math.round(mb) + " MB";
    }

    private String ellipsize(String s, float size, boolean bold, float maxW) {
        if (s == null) return "";
        Paint p = Theme.text(size, 0, bold);
        if (p.measureText(s) <= maxW) return s;
        int n = s.length();
        while (n > 1 && p.measureText(s.substring(0, n) + "…") > maxW) n--;
        return s.substring(0, n) + "…";
    }

    private static int withAlpha(int color, int alpha) {
        return (color & 0x00FFFFFF) | ((alpha & 0xFF) << 24);
    }

    private void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(x, y, x + w, y + h, r, r, p);
    }
}