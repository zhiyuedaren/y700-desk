# 部署与恢复速查（y700-desk）

## 1. 电脑端构建（PowerShell）
```powershell
Set-Location "D:\WORK\Y700\module\y700-desk"
.\build.bat
# 输出含 BUILD_OK 后 APK 位于 out/y700-desk.apk
```
不要用 `cmd //c`（Git Bash 在 `MSYS_NO_PATHCONV=1` 下不会执行 bat）。`build.bat` 会在首次运行时自动生成调试签名 `build/debug.keystore`。

## 2. 安装并设为默认桌面（无 root 依赖 vs 有 root）
- **不用 root 的标准方式（App 内自带按钮）**：打开 `Y700 Desk` → 遥控器 `≡` / 手柄 `Start` → 「默认桌面」→ 弹出系统默认桌面确认框，点确认即可（Android 官方 `RoleManager` 接口，可逆）。
- **用电脑 adb root 一键部署（推荐开发期）**：
  ```bash
  export MSYS_NO_PATHCONV=1
  ADB=/d/dev/tools/android-sdk/platform-tools/adb.exe
  $ADB -s 192.168.124.9:5555 install -r --no-incremental out/y700-desk.apk
  # 先 force-stop（保证权限不被后续重置），再授权与设默认桌面
  $ADB -s 192.168.124.9:5555 shell "am force-stop com.y700.desk"
  $ADB -s 192.168.124.9:5555 push tools/set_desk_default.sh /data/local/tmp/
  $ADB -s 192.168.124.9:5555 shell "su 0 -c 'sh /data/local/tmp/set_desk_default.sh'"
  # 用完清理设备临时脚本
  $ADB -s 192.168.124.9:5555 shell "su 0 -c 'rm -f /data/local/tmp/set_desk_default.sh'"
  ```
  联想会在首次读取应用列表时弹安全中心隐私窗，脚本里 `appops set ... GET_INSTALLED_APP allow` 已提前绕过。

## 3. 一键恢复联想默认桌面（安全兜底，绝不锁死）
- **App 内一键恢复（无需 root）**：桌面按 `≡` / `Start` 打开设置 → 移动到「一键恢复联想默认桌面」→ 连按两次确认。
  - App 有 root 时会静默执行 `cmd role` 切回 `com.zui.launcher` 并恢复镜像前参数；
  - App 无 root 时自动弹出**系统官方默认桌面选择框**，在列表里选「ZUI / 联想桌面」即可（同时自动关闭我们外屏自定义项、切回日用状态）。
- **电脑端脚本兜底（任何时候都能用，只需 adb root）**：
  ```bash
  $ADB -s 192.168.124.9:5555 push tools/restore_lenovo_home.sh /data/local/tmp/
  $ADB -s 192.168.124.9:5555 shell "su 0 -c 'sh /data/local/tmp/restore_lenovo_home.sh'"
  $ADB -s 192.168.124.9:5555 shell "su 0 -c 'rm -f /data/local/tmp/restore_lenovo_home.sh'"
  ```
  该脚本会先整包 `pm enable com.zui.launcher`（解除禁用外屏白条时做的整包 `disable-user`），再把 HOME 默认改回 `com.zui.launcher`、恢复 3 个联想副屏桌面 Activity 组件为 enable，并把手势导航（`navigation_mode=2` / `launcher_navigation_mode=2`）恢复（若参数加 `keep_nav` 则保留当前虚拟键导航）。脚本末尾会打印当前 role holder 供确认。
