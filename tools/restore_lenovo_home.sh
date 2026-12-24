#!/system/bin/sh
# 在设备上以 root 执行：一键恢复联想 ZUI 默认桌面与手势导航（不依赖 App 内 root）。
# 用法：adb push tools/restore_lenovo_home.sh /data/local/tmp/ && adb shell "su 0 -c 'sh /data/local/tmp/restore_lenovo_home.sh'"
# 参数 $1 传 keep_nav 时保留当前导航方式（默认恢复为用户原始的手势导航 =2）
PKG="com.y700.desk"
# 若 com.zui.launcher 曾被整包 disable-user（为彻底消除 Taskbar_dp 白条），必须先整包解禁
pm enable com.zui.launcher 2>/dev/null
cmd role clear-role-holders --user 0 android.app.role.HOME
cmd role add-role-holder --user 0 android.app.role.HOME com.zui.launcher
# 恢复联想可能涉及的副屏桌面组件为启用态
pm enable com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher 2>/dev/null
pm enable com.zui.desktoplauncher/.secondarydisplay.SecondaryDisplayLauncher 2>/dev/null
pm enable com.zui.desktoplauncher/.workmode.WorkLauncher 2>/dev/null

if [ "$1" != "keep_nav" ]; then
  settings put secure navigation_mode 2
  settings put system launcher_navigation_mode 2
fi

# 若本 App 曾被 root 改过镜像键，脚本可显式传第二参数恢复扩展键值：
# 例：sh restore_lenovo_home.sh "" <orig_pc> <orig_last>

am start --display 0 -n com.zui.launcher/.drawer.NormalLauncher -a android.intent.action.MAIN -c android.intent.category.HOME
echo "DONE: role=$(cmd role get-role-holders android.app.role.HOME) nav=$(settings get secure navigation_mode)"
