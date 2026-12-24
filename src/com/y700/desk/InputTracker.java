package com.y700.desk;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.Handler;
import android.os.Looper;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.MotionEvent;

import java.util.List;

/** 手柄/遥控器连接检测、最近活跃输入设备追踪（决定提示条是否显示及画字母还是遥控图标）。 */
final class InputTracker implements InputManager.InputDeviceListener {
    static final int NONE = 0, GAMEPAD = 1, REMOTE = 2;
    static InputTracker sInst;

    final Context app;
    final InputManager im;
    final Handler main = new Handler(Looper.getMainLooper());
    private Runnable listenerCb;

    volatile boolean hasGamepad = false;
    volatile boolean hasRemote = false;
    volatile int activeType = NONE;
    volatile boolean touchMode = true; // 触屏后不画焦点框，直到下一次方向键/手柄输入

    private InputTracker(Context c) {
        app = c.getApplicationContext();
        im = (InputManager) app.getSystemService(Context.INPUT_SERVICE);
    }

    static synchronized InputTracker get(Context c) {
        if (sInst == null) sInst = new InputTracker(c);
        return sInst;
    }

    void start(Runnable onChange) {
        listenerCb = onChange;
        try { im.registerInputDeviceListener(this, main); } catch (Throwable ignored) { }
        recompute();
    }

    void recompute() {
        boolean gp = false, rm = false;
        try {
            int[] ids = im.getInputDeviceIds();
            for (int id : ids) {
                InputDevice d = im.getInputDevice(id);
                if (d == null || d.isVirtual()) continue;
                int src = d.getSources();
                // 注意 SOURCE_GAMEPAD / SOURCE_JOYSTICK 是复合常量，必须整组掩码匹配，不能按位与单个标志位
                if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD
                        || ((src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK && d.getMotionRange(MotionEvent.AXIS_X) != null)) {
                    gp = true;
                } else if ((src & InputDevice.SOURCE_KEYBOARD) != 0) {
                    // 只认外接键盘类设备（内置 gpio-keys / pmic 电源键小板 isExternal=false，天然排除）
                    // 外接全尺寸字母键盘不算遥控器；非字母键盘（小米遥控 KeyboardType=1）或名字含遥控/remote 算遥控器
                    if (d.isExternal()) {
                        String nm = d.getName() != null ? d.getName().toLowerCase() : "";
                        if (nm.contains("remote") || nm.contains("遥控") || d.getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC) {
                            rm = true;
                        }
                    }
                }
            }
        } catch (Throwable ignored) { }
        android.util.Log.i("Y700Input", "state hasGamepad=" + gp + " hasRemote=" + rm);
        if (gp != hasGamepad || rm != hasRemote) {
            hasGamepad = gp;
            hasRemote = rm;
            if (activeType == NONE) activeType = gp ? GAMEPAD : (rm ? REMOTE : NONE);
            fire();
        } else {
            hasGamepad = gp;
            hasRemote = rm;
            if (activeType == NONE && (gp || rm)) activeType = gp ? GAMEPAD : REMOTE;
        }
    }

    private boolean keyboardCountIsSmall(InputDevice d) {
        try {
            // 遥控器只具备少量按键（数字键数量为 0 或极少），完整物理键盘一般报出大量按键
            return d.getKeyCharacterMap() != null && d.getKeyCharacterMap().getKeyboardType() != InputDevice.KEYBOARD_TYPE_ALPHABETIC;
        } catch (Throwable ignored) { return false; }
    }

    boolean hasAny() { return hasGamepad || hasRemote; }

    void noteKey(KeyEvent ev) {
        if (ev == null) return;
        int kc = ev.getKeyCode();
        if (kc == KeyEvent.KEYCODE_VOLUME_UP || kc == KeyEvent.KEYCODE_VOLUME_DOWN || kc == KeyEvent.KEYCODE_POWER) return;
        InputDevice d = ev.getDevice();
        boolean fromGamepad = false;
        if (d == null || d.isVirtual()) return;
        int src = d.getSources();
        if ((src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD) fromGamepad = true;
        // 部分手柄按键码段 96~110 只由游戏手柄产生，且非鼠标/键盘来源时辅助判定
        if (!fromGamepad && (src & InputDevice.SOURCE_GAMEPAD) != 0 && (kc >= KeyEvent.KEYCODE_BUTTON_A && kc <= KeyEvent.KEYCODE_BUTTON_SELECT)) fromGamepad = true;
        if (!d.isExternal() && !fromGamepad) {
            // 内置按键小板触发不当作遥控器接入
            return;
        }
        int prevType = activeType;
        boolean prevAny = hasAny();
        if (fromGamepad) {
            hasGamepad = true;
            activeType = GAMEPAD;
        } else {
            hasRemote = true;
            activeType = REMOTE;
        }
        if (kc == KeyEvent.KEYCODE_MENU || kc == KeyEvent.KEYCODE_BUTTON_Y || kc == KeyEvent.KEYCODE_BUTTON_X
                || kc == KeyEvent.KEYCODE_DPAD_UP || kc == KeyEvent.KEYCODE_DPAD_DOWN
                || kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_DPAD_RIGHT
                || kc == KeyEvent.KEYCODE_DPAD_CENTER || kc == KeyEvent.KEYCODE_ENTER
                || (kc >= KeyEvent.KEYCODE_BUTTON_A && kc <= KeyEvent.KEYCODE_BUTTON_SELECT)) {
            touchMode = false;
        }
        if (prevType != activeType || prevAny != hasAny()) fire();
    }

    void noteMotion(MotionEvent ev) {
        if (ev == null) return;
        if (ev.getSource() == InputDevice.SOURCE_TOUCHSCREEN) {
            if (!touchMode) { touchMode = true; fire(); }
            return;
        }
        InputDevice d = ev.getDevice();
        boolean gpDev = d != null && !d.isVirtual()
                && (d.getSources() & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD;
        int src = ev.getSource();
        boolean isStick = (src & InputDevice.SOURCE_JOYSTICK) == InputDevice.SOURCE_JOYSTICK;
        if (gpDev && isStick) {
            touchMode = false;
            hasGamepad = true;
            if (activeType != GAMEPAD) { activeType = GAMEPAD; fire(); }
        }
    }

    private void fire() {
        final Runnable cb = listenerCb;
        if (cb != null) main.post(new Runnable() { @Override public void run() { try { cb.run(); } catch (Throwable ignored) {} } });
    }

    @Override public void onInputDeviceAdded(int deviceId) { main.postDelayed(new Runnable() { @Override public void run() { recompute(); } }, 350); }
    @Override public void onInputDeviceRemoved(int deviceId) { main.postDelayed(new Runnable() { @Override public void run() { recompute(); } }, 350); }
    @Override public void onInputDeviceChanged(int deviceId) { main.postDelayed(new Runnable() { @Override public void run() { recompute(); } }, 350); }
}
