package com.y700.desk;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;

/** 配色与纯矢量壁纸/小图标绘制（无图片依赖，2K/4K 自适应）。 */
final class Theme {
    final boolean dark;

    final int blue;
    final int blueStrong;
    final int blueSoft;
    final int blueGlow;
    final int textMain;
    final int textSub;
    final int textFaint;
    final int glass;
    final int glassStrong;
    final int glassBorder;
    final int focusBg;
    final int hintBg;
    final int keyBg;
    final int keyFg;

    Theme(boolean dark) {
        this.dark = dark;
        if (!dark) {
            blue = 0xFF2B6BFF;
            blueStrong = 0xFF1F56E0;
            blueSoft = 0x1F2B6BFF;
            blueGlow = 0x382B6BFF;
            textMain = 0xFF17253F;
            textSub = 0xFF637292;
            textFaint = 0xFF94A2BF;
            glass = 0xB8FFFFFF;
            glassStrong = 0xE6FFFFFF;
            glassBorder = 0x222B6BFF;
            focusBg = 0xEBFFFFFF;
            hintBg = 0xDBFFFFFF;
            keyBg = 0xFF2B6BFF;
            keyFg = 0xFFFFFFFF;
        } else {
            blue = 0xFF5EA2FF;
            blueStrong = 0xFF8EC2FF;
            blueSoft = 0x265EA2FF;
            blueGlow = 0x4D5EA2FF;
            textMain = 0xFFEDF4FF;
            textSub = 0xFF9BB2D6;
            textFaint = 0xFF6F89B2;
            glass = 0x9E162744;
            glassStrong = 0xE0182B4C;
            glassBorder = 0x2E82B4FF;
            focusBg = 0xE0223C6A;
            hintBg = 0xE0111F39;
            keyBg = 0xFF5EA2FF;
            keyFg = 0xFF0B1730;
        }
    }

    static Paint paint(int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        return p;
    }

    static Paint text(float size, int color, boolean bold) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        p.setTextSize(size);
        p.setColor(color);
        p.setTypeface(bold ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
        return p;
    }

    static Paint stroke(int color, float width) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setStyle(Paint.Style.STROKE);
        p.setStrokeWidth(width);
        p.setStrokeCap(Paint.Cap.ROUND);
        p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);
        return p;
    }

    static void rr(Canvas c, float x, float y, float w, float h, float r, Paint p) {
        c.drawRoundRect(x, y, x + w, y + h, r, r, p);
    }

    static void drawWallpaper(Canvas c, int w, int h, boolean dark) {
        Paint bg = new Paint();
        if (!dark) {
            bg.setShader(new LinearGradient(0, 0, w * 0.9f, h, new int[]{0xFFF7FAFF, 0xFFEAF3FF, 0xFFDCEBFF}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bg);
            Paint glow1 = new Paint();
            glow1.setShader(new RadialGradient(w * 0.82f, h * 0.18f, Math.max(w, h) * 0.42f, 0x6B7AB2FF, 0x007AB2FF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, glow1);
            Paint glow2 = new Paint();
            glow2.setShader(new RadialGradient(w * 0.15f, h * 0.85f, Math.max(w, h) * 0.38f, 0x809BCDFF, 0x009BCDFF, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, glow2);
        } else {
            bg.setShader(new LinearGradient(0, 0, w * 0.9f, h, new int[]{0xFF0B1529, 0xFF102342, 0xFF0C1B36}, null, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, bg);
            Paint glow1 = new Paint();
            glow1.setShader(new RadialGradient(w * 0.8f, h * 0.15f, Math.max(w, h) * 0.45f, 0x52387AEB, 0x00387AEB, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, glow1);
            Paint glow2 = new Paint();
            glow2.setShader(new RadialGradient(w * 0.12f, h * 0.9f, Math.max(w, h) * 0.4f, 0x4D2664BE, 0x002664BE, Shader.TileMode.CLAMP));
            c.drawRect(0, 0, w, h, glow2);
        }
        bg.setShader(null);

        Path wave1 = new Path();
        wave1.moveTo(-w * 0.05f, h * 0.76f);
        wave1.cubicTo(w * 0.22f, h * 0.59f, w * 0.41f, h * 0.90f, w * 0.69f, h * 0.71f);
        wave1.cubicTo(w * 0.83f, h * 0.62f, w * 0.94f, h * 0.59f, w * 1.05f, h * 0.63f);
        wave1.lineTo(w * 1.05f, h * 1.02f);
        wave1.lineTo(-w * 0.05f, h * 1.02f);
        wave1.close();
        c.drawPath(wave1, paint(dark ? 0x125EA2FF : 0x0F2B6BFF));

        Path line = new Path();
        line.moveTo(-w * 0.05f, h * 0.80f);
        line.cubicTo(w * 0.25f, h * 0.65f, w * 0.43f, h * 0.95f, w * 0.72f, h * 0.76f);
        line.cubicTo(w * 0.86f, h * 0.67f, w * 0.96f, h * 0.66f, w * 1.05f, h * 0.69f);
        c.drawPath(line, stroke(dark ? 0x2E5EA2FF : 0x242B6BFF, 2f));
    }

    /** 简洁矢量图标（齿轮/四格/显示器/手柄/遥控/WiFi/返回/菜单/搜索/房子/电池） */
    static void drawIcon(Canvas c, String kind, float cx, float cy, float size, int color) {
        float u = size / 50f;
        c.save();
        c.translate(cx - 25f * u, cy - 25f * u);
        c.scale(u, u);
        Paint st = stroke(color, 3.2f);
        Paint fl = paint(color);
        switch (kind) {
            case "settings":
                // 齿圈与 8 个齿牙相接的标准齿轮（内孔留空、齿不悬空）
                st.setStrokeWidth(5f);
                st.setStrokeCap(Paint.Cap.BUTT);
                c.drawCircle(25, 25, 11.5f, st);
                c.drawLine(25, 4, 25, 15, st); c.drawLine(25, 35, 25, 46, st);
                c.drawLine(4, 25, 15, 25, st); c.drawLine(35, 25, 46, 25, st);
                c.drawLine(10.2f, 10.2f, 17.5f, 17.5f, st); c.drawLine(32.5f, 32.5f, 39.8f, 39.8f, st);
                c.drawLine(39.8f, 10.2f, 32.5f, 17.5f, st); c.drawLine(17.5f, 32.5f, 10.2f, 39.8f, st);
                break;
            case "allapps":
                rr(c, 8, 8, 13, 13, 4, fl); rr(c, 29, 8, 13, 13, 4, fl);
                rr(c, 8, 29, 13, 13, 4, fl); rr(c, 29, 29, 13, 13, 4, fl);
                break;
            case "monitor":
                rr(c, 6, 10, 38, 26, 4, st);
                c.drawLine(19, 42, 31, 42, st); c.drawLine(25, 36, 25, 42, st);
                break;
            case "pip":
                rr(c, 5, 11, 40, 28, 4, st);
                rr(c, 27, 24, 13, 10, 2, fl);
                break;
            case "expand":
                c.drawLine(9, 20, 9, 9, st); c.drawLine(9, 9, 20, 9, st); c.drawLine(10, 10, 21, 21, st);
                c.drawLine(30, 41, 41, 41, st); c.drawLine(41, 41, 41, 30, st); c.drawLine(40, 40, 29, 29, st);
                break;
            case "lock":
                rr(c, 12, 23, 26, 20, 4, fl);
                c.drawArc(17, 9, 33, 31, 180, 180, false, st);
                break;
            case "touch":
                c.drawCircle(25, 25, 17, st);
                c.drawCircle(25, 25, 6, fl);
                break;
            case "close":
                c.drawLine(14, 14, 36, 36, st);
                c.drawLine(36, 14, 14, 36, st);
                break;
            case "gamepad":
                Path gp = new Path();
                gp.moveTo(15, 18); gp.lineTo(35, 18);
                gp.cubicTo(44, 18, 47, 26, 44, 36);
                gp.cubicTo(43, 40, 38, 41, 35, 36);
                gp.lineTo(31, 35); gp.lineTo(19, 35); gp.lineTo(15, 36);
                gp.cubicTo(12, 41, 7, 40, 6, 36);
                gp.cubicTo(3, 26, 6, 18, 15, 18); gp.close();
                c.drawPath(gp, st);
                c.drawLine(16, 26, 23, 26, st); c.drawLine(19.5f, 22.5f, 19.5f, 29.5f, st);
                c.drawCircle(32, 24, 1.6f, fl); c.drawCircle(35, 28, 1.6f, fl);
                break;
            case "remote":
                rr(c, 16, 5, 18, 40, 9, st);
                c.drawCircle(25, 15, 4, stroke(color, 2.4f));
                c.drawCircle(20, 26, 2, fl); c.drawCircle(30, 26, 2, fl);
                break;
            case "wifi":
                // Android 角度 0°=正右、90°=正下、270°=正上；225°~315° 才是正向上的 WiFi 扇形
                st.setStrokeWidth(4.4f);
                c.drawArc(4, 15, 46, 57, 225, 90, false, st);
                c.drawArc(11, 22, 39, 50, 225, 90, false, st);
                c.drawCircle(25, 36, 3.2f, fl);
                break;
            case "dock":
                // Dock 标识：上方 3 个小方块 + 底部横栏
                rr(c, 10, 13, 7, 7, 1.8f, fl);
                rr(c, 21.5f, 13, 7, 7, 1.8f, fl);
                rr(c, 33, 13, 7, 7, 1.8f, fl);
                c.drawRoundRect(7, 29, 43, 39, 4.5f, 4.5f, st);
                break;
            case "pin":
                // 小图钉：顶帽 + 梯形钉头 + 钉尖
                st.setStrokeWidth(5f);
                c.drawRoundRect(12, 8, 38, 15, 2.5f, 2.5f, fl);
                Path pb = new Path();
                pb.moveTo(17, 15); pb.lineTo(33, 15); pb.lineTo(36, 26); pb.lineTo(14, 26); pb.close();
                c.drawPath(pb, fl);
                c.drawLine(25, 26, 25, 42, st);
                break;
            case "back":
                st.setStrokeWidth(3.4f);
                Path ba = new Path();
                ba.moveTo(20, 12); ba.lineTo(9, 23); ba.lineTo(20, 34);
                ba.moveTo(9, 23); ba.lineTo(31, 23);
                ba.cubicTo(41, 23, 41, 39, 31, 39); ba.lineTo(27, 39);
                c.drawPath(ba, st);
                break;
            case "menu":
                c.drawLine(10, 14, 40, 14, st); c.drawLine(10, 25, 40, 25, st); c.drawLine(10, 36, 40, 36, st);
                break;
            case "home":
                Path h = new Path();
                h.moveTo(8, 24); h.lineTo(25, 10); h.lineTo(42, 24);
                c.drawPath(h, st);
                rr(c, 13, 23, 24, 17, 2, st);
                break;
            case "search":
                c.drawCircle(21, 21, 12, st); c.drawLine(30, 30, 41, 41, st);
                break;
            case "bolt":
                st.setStrokeWidth(3.2f);
                Path bt = new Path();
                bt.moveTo(28, 5); bt.lineTo(13, 27); bt.lineTo(24, 27);
                bt.lineTo(21, 45); bt.lineTo(37, 22); bt.lineTo(26, 22); bt.close();
                c.drawPath(bt, fl);
                break;
            case "sound":
                Path sp = new Path();
                sp.moveTo(8, 20); sp.lineTo(16, 20); sp.lineTo(26, 11); sp.lineTo(26, 39); sp.lineTo(16, 30); sp.lineTo(8, 30); sp.close();
                c.drawPath(sp, fl);
                c.drawArc(27, 16, 39, 34, -40, 80, false, st);
                c.drawArc(31, 11, 47, 39, -40, 80, false, st);
                break;
            case "mute":
                Path mp = new Path();
                mp.moveTo(8, 20); mp.lineTo(16, 20); mp.lineTo(26, 11); mp.lineTo(26, 39); mp.lineTo(16, 30); mp.lineTo(8, 30); mp.close();
                c.drawPath(mp, fl);
                st.setStrokeWidth(3.8f);
                c.drawLine(32, 19, 45, 32, st);
                c.drawLine(45, 19, 32, 32, st);
                break;
            case "check":
                st.setStrokeWidth(4f);
                Path ck = new Path(); ck.moveTo(12, 26); ck.lineTo(21, 35); ck.lineTo(39, 15);
                c.drawPath(ck, st);
                break;
            default:
                c.drawCircle(25, 25, 12, st);
                break;
        }
        c.restore();
    }

    static void drawBitmapRounded(Canvas c, android.graphics.Bitmap bmp, RectF dst, float radius) {
        if (bmp == null || bmp.isRecycled()) return;
        Path clip = new Path();
        clip.addRoundRect(dst, radius, radius, Path.Direction.CW);
        c.save();
        c.clipPath(clip);
        c.drawBitmap(bmp, null, dst, new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG));
        c.restore();
    }
}
