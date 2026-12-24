#!/system/bin/sh
# 在设备上以 root 执行：把 Y700 Desk 设为默认桌面并开启联想虚拟键导航（触屏兜底）。
# 用法：adb push tools/set_desk_default.sh /data/local/tmp/ && adb shell "su 0 -c 'sh /data/local/tmp/set_desk_default.sh'"
PKG="com.y700.desk"
appops set "$PKG" GET_INSTALLED_APP allow 2>/dev/null
# 本 ROM 的 cmd role 使用 add-role-holder / clear-role-holders（没有 set-role-holder）
cmd role clear-role-holders --user 0 android.app.role.HOME
cmd role add-role-holder --user 0 android.app.role.HOME "$PKG"
# 开启联想原生虚拟键导航（secure navigation_mode 与 system launcher_navigation_mode 需同时为 0；手势均为 2）
settings put secure navigation_mode 0
settings put system launcher_navigation_mode 0
# 可选：开启全局导航无障碍（用于菜单内一键打开多任务，注意不要在开启后 force-stop 本 App，否则系统会重置）
settings put secure enabled_accessibility_services "$PKG/$PKG.DeskA11yService"
settings put secure accessibility_enabled 1
am start --display 0 -a android.intent.action.MAIN -c android.intent.category.HOME
echo "DONE: role=$(cmd role get-role-holders android.app.role.HOME) nav=$(settings get secure navigation_mode)"
