package com.y700.desk;

/**
 * 外接屏桌面专用 Activity：继承 MainActivity 全部桌面绘制、按键路由、沉浸与多屏 DeskBus 逻辑，
 * 在 Manifest 中独立声明 launchMode="singleTask" 与 taskAffinity="com.y700.desk.ext"（不与主屏共用 affinity）。
 *
 * 为什么独立组件而不直接改主屏 MainActivity 的 launchMode：
 * 1. ZUI OVDesktopController.exitExternalDisplayDesktopMode 在 forceRemoveAllTasks 删外屏任务时，
 *    会因 ActivityRecord.destroyed 同步触发 resumeHomeActivity -> startHomeOnTaskDisplayArea。
 * 2. RootWindowContainer.canStartHomeOnDisplayArea 中 MotoDisplayPolicy.notCheckMultipleInstanceForHome()
 *    恒为 false，随后 launchMode==2(singleTask) 或 3(singleInstance) 在非主屏一律返回 false；
 *    startHomeOnTaskDisplayArea 因此在启动前直接 return，不拉起任何 Home Activity。
 * 3. 原先外屏共用 MainActivity（launchMode=4 singleInstancePerTask）允许通过该检查，导致边删任务边新建独立 Home 任务，
 *    android.display 线程持 WindowManagerGlobalLock 长循环直至 Watchdog 软重启。
 * 4. 外屏桌面改由本 App 通过 am start --display <extId> -n com.y700.desk/.ExtHomeActivity 显式拉起；
 *    主屏 MainActivity 保持 singleInstancePerTask + 原 taskAffinity 不变，双屏桌面共存行为完全不受影响。
 */
public class ExtHomeActivity extends MainActivity {
}
