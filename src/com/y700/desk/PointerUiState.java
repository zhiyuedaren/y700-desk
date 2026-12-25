package com.y700.desk;

/**
 * 桌面进程侧接收 HomeKeyDaemon POINTER_STATE 广播后的最新鼠标模式状态。
 * 只在模式/子态/遥控唤醒发生变化时由广播更新（不跟随 60Hz 光标坐标刷新）。
 */
final class PointerUiState {
    static volatile int dispId = -1;      // 当前鼠标归属屏 displayId
    static volatile boolean modeActive = false; // 该屏前台 App 是否处于模拟鼠标模式
    static volatile boolean awake = false;      // 遥控器活跃（非触屏隐藏态）
    static volatile int sub = 0;                // 0 普通 / 1 滚动锁定 / 2 拖动锁

    private PointerUiState() { }
}
