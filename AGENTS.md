# y700-desk · 项目操作手册（给所有后续编码 Agent / 开发者）

> **开工前硬性要求**：你是第一次进入本仓库的话，**先读完本文件**，再按任务需要查阅 `docs/upstream-research.md` 中链接到的 `y700-extend-cast` 源码与调研文档。**禁止在没有查老项目既有结论的情况下，重造已经踩过坑或被验证失败的方案。**

## 0. 项目身份与姊妹仓库（两个项目，前期密不可分）

- 本仓库：**`y700-desk`**，Y700 专属桌面 App（计划包名 `com.y700.desk`），目标是作为系统默认桌面（`HOME` + 外接屏 `SECONDARY_HOME`）替代联想 ZUI 桌面，从简单桌面开始干净演进。
- 前置姊妹项目：**`y700-extend-cast`**（Y700 扩展投送），包名 `com.y700.probe`，是本项目**核心投送、抓帧回显、跨屏注入、跨屏启动、守护进程和 ZUI 系统调研的唯一产研底座**。
- **物理位置约定**：
  - 本仓库：`D:\WORK\Y700\module\y700-desk`（远端 SSH `git@github.com:zhiyuedaren/y700-desk.git`，HTTPS https://github.com/zhiyuedaren/y700-desk ）
  - 姊妹仓库（兄弟目录）：`D:\WORK\Y700\module\y700-extend-cast`（相对本仓库路径 `../y700-extend-cast`；远端 SSH `git@github.com:zhiyuedaren/y700-extend-cast.git`，HTTPS https://github.com/zhiyuedaren/y700-extend-cast ）
  - 如果未来换机器导致 `../y700-extend-cast` 不存在：先按上面的 SSH 地址把 `y700-extend-cast` 克隆到同级目录（保持兄弟目录结构，相对链接才不会失效），再开始相关工作。

## 1. 跨项目协作规则（必须遵守）

1. **文档与结论共享（单一事实源）**：架构选型理由、ZUI 系统行为结论、性能瓶颈根因，以老仓库调研文档与本仓库 `docs/upstream-research.md` 互链引用为准；引用具体代码时优先带 commit SHA 的 GitHub 永久链接，避免文件移动后死链。
2. **代码独立持有（不搞跨仓源码依赖，不用 git submodule）**：需要复用老项目的核心类（抓帧、拉帧会话、坐标映射等）时，**复制精简进本仓库 `com.y700.desk` 包结构**，去掉与本桌面无关的逻辑（旧 VD 创建、镜像 Presentation、输入法备份恢复、音频增强等），并在文件头注释写明：
   `// 源自 y700-extend-cast @ <commit SHA>：<相对路径>（改动说明）`
   这样做是为了让 `y700-desk` 单独 clone 就能完整构建、安装、运行，不受老仓库工作区脏改动影响。
3. **守护互斥，绝不双守护并存**：
   - 老项目的 root 守护通过写死路径的 FIFO `/data/user/0/com.y700.probe/files/inj.fifo` 通信，并用全局 `injDisp` 决定触摸发往哪块屏。
   - 本项目的守护（未来实现时）计划放在独立类包/独立入口，**必须自带 `mkdir` 原子互斥锁**（继承老项目 `service.sh` 经验），并在部署/启动时检测旧守护 `Injector` 是否还在运行；两套守护同时存活会导致一次触摸被注入两次或 `injDisp` 互相覆盖。部署新守护前用明确脚本停掉旧守护（或切换开关），并在操作后确认 `pidof app_process` 只有 1 个。
4. **双向同步索引**：如果老仓库的 `Injector` 协议、抓帧 Binder 接口（`y700vd` code 10）或调研结论发生变更，同步检查本仓库 `docs/upstream-research.md` 的映射表是否需要更新（行号锚点只保证到固定 commit，文字说明中的结论需保持最新）。

## 2. 用户已确认的硬约束与产品方向（不要反复重问）

1. **产品形态**：做一个全新的 Y700 默认桌面 App，逐步替代联想默认桌面，在可控环境迭代，不再往旧 `MainActivity` 和 ZUI 桌面上打补丁。当前阶段**从简单桌面开始**（v0.1 最小可用桌面），详见 `docs/roadmap.md`。
2. **阶段路线（已拍板）**：
   - v0.1 简单桌面 + 设为默认 HOME（含一键设为默认与一键恢复联想桌面兜底）；
   - v0.2 接管外接屏桌面（`SECONDARY_HOME`），桌面原生渲染在外接屏上，验证 ZUI 白条 `Taskbar_dp` 随联想桌面退场而消失；
   - v0.3 双屏联动：点图标直接在外接屏全屏打开 App；平板侧需要遥控显示器上的 App 时，再启用抓帧回显 + 触摸注入的「外屏监视器」模式。
3. **主屏显示参数绝不改动**：平板内置屏固定 `3040×1904`（禁止 `wm size` / `wm density`）。**横竖屏桌面适配**：横屏设计画布 `1520×952`、竖屏 `1080×(1080*viewH/viewW)`（横纵缩放一致、零黑边不变形），外屏固定 `1920×1080` 不管竖屏；**外屏隐藏 ZUI 白条 `Taskbar_dp` 的已验证正解（2026-12-24 插线实测）**：仅让我们的 Activity 成为 `SECONDARY_HOME` 顶层**还不够**（`com.zui.launcher` 进程仍会挂 `ty=NAVIGATION_BAR_PANEL` 的 `Taskbar_dp` 白条，含虚拟键和 Dock，高 161px）。必须由**当前外屏前台焦点窗口**调用 `WindowInsetsController.hide(statusBars() | navigationBars())` 主动请求隐藏导航栏——在系统 `zui_taskbar_immersive_switch=1` 下 ZUI 随即把 `Taskbar_dp` 置为 `isVisible=false`（我们的悬浮 Dock 不再被挡）。实现位置 `MainActivity.applyImmersive()`：仅当 `currentDisplayId() != Display.DEFAULT_DISPLAY` 时附加隐藏 `navigationBars()`，并在 `onWindowFocusChanged(hasFocus=true)` 里重新调用以防从其他 App 切回残留；主屏仍只 hide `statusBars()` 不动手势导航（`navigation_mode=2`）。之前老项目失败是因为用非焦点的 2×2 透明悬浮窗去请求，WMS 不采纳；**切勿**走 `policy_control`/`pm disable`/悬浮窗 hide 等 10 条已验证无效老路。竖屏首页走 `drawTabletPortrait`（4 列常用纵向像素滚动 `touchAxis=4`）、抽屉 `drawerCols()/drawerRowStride()/drawerGridTop()/drawerViewH()` 参数化（竖屏 4 列双行顶栏），弹窗宽均 `min(orig, designW()-48)`。旋转后 `MainActivity.onConfigurationChanged` 调 `view.resetToHome()` 复位滚动。
4. **Dock 与常用互斥与拖拽（2026-12-24 用户拍板）**：同一个 App 只能出现在 Dock 或首页常用其中一个（`AppRepo` 用 `dock` CSV + `dock_user_set` 持久化 Dock，默认 Dock 也会过滤已在常用中的应用；所有变更通过 `placeApp/removeFromDock/removeFromFav` 一次 `persistBoth` 写两份列表）。`K_ALLAPPS` 是独立点击类型（`dock_all`），`K_SETTINGS` 是「桌面设置」固定入口（`dock_settings`，打开我们自己的 `openSettings()` 而非系统设置），不要再用固定 `dock:4` 表示全部应用。Dock 尾区固定为「分隔竖线 + 全部应用 + 桌面设置」三个固定元素（空 Dock n=0 也完整保留分隔竖线与两个固定位）。横屏首页常用区标题在 y=339、`FAV_GRID_TOP=360`（比原 324 整体下移 36 靠近 Dock，仍避开底部提示条），竖屏常用布局走 `drawTabletPortrait` 不受影响。菜单「固定到常用」插入 `favs` 第 0 位（靠前，不要 append 到末尾）。抽屉右上角徽标区分两区：在常用=蓝底 `pin` 小图钉，在 Dock=青绿底（`#0D9488`）`dock` 横栏小图标（互斥不会同时出现）。抽屉长按菜单按 `inFav/inDock` 给出「固定到 Dock / 移出常用」或「固定到常用 / 移出 Dock」。首页触控「长按出菜单、继续拖动则收菜单转拖拽」：松手保留菜单（`holdMenuActive`），移动 >24 设计像素清菜单进入 `dragging`，松手按 `dockDropZone/favDropZone` 与最近 `lastHits` 槽位 `handleDrop`；手柄/遥控 `long_ok` 仍直接弹菜单。
4. **不改系统默认输入法**：保留用户的微信 / ZUI 自带输入法，不做自绘键盘、不在投送/桌面运行时切换默认 IME（`settings get secure default_input_method` 验收时应保持不变）。
5. **安全内容与手动漫入**：不强行破坏 `FLAG_SECURE`；桌面/控制栏切换提供一键恢复联想默认桌面的能力，任何涉及 `HOME` 默认项、`pm disable`、`navigation_mode` 的修改都必须记录原值并可逆恢复。
6. **UI 与输入设备硬约束（2026-12-24 UI v0.1.1 用户已拍板，详见 `docs/ui-design-v0.1.md`）**：
   - 色调：用户偏好白 + 蓝（浅色白蓝清透 `#2B6BFF` 主色，深色午夜海军蓝 `#5EA2FF`），深浅两套都提供；不再沿用老项目的青玉绿 `#4ADEA8`。
   - 日常桌面形态：一屏主桌面（常用应用每列 2 个，超出 5 列支持**横向连续像素滑动 + 惯性 fling**，按 `idx = col*2 + row` 排列、D-pad 左右自动 `ensureFavColVisible` 跟进滚动，**只保留「常用」、不画「常用/最近使用」切换胶囊**，多列时右侧画页点；底部 Dock 保留）+ 一键一层全应用抽屉（6行×8列紧凑网格 48 个 + 分类 + 搜索，图标 68px、文字 15f，`ROW_STRIDE=126`、`GRID_TOP=114`；**已被固定到首页常用的图标右上角画蓝色圆底白色 `pin` 小图钉角标**，置顶集合从 `getFavsCached()` 一次构建 HashSet 判断，不要在循环里反复调 `repo.isFavorite` 导致每帧解析 CSV）。抽屉启动应用走 `activateHit` 的 `K_DRAWER` 分支（触屏点按与遥控 OK 共用，不能漏）。右上角状态行统一中心线 `cy=28.5`、电量文字右对齐与电池图标对齐、`Theme.drawIcon("wifi")` 为 225°~315° 正向上扇形（旧 `-45°` 是向右错误角度）。
   - **手柄 + 小米遥控器双支持，全 App 界面（含弹窗/设置）都必须支持方向键焦点导航**。
   - **情境式键位提示条**：只在检测到手柄或遥控器接入、且当前处于控制器模式（非 `touchMode`）时显示，两者都无绝不显示；**一旦手指触屏立即进入 `touchMode` 并同时隐藏提示条、焦点框（搜索框内也不显示键位提示）**，直到下一次手柄/遥控器有效按键再恢复。提示徽章随当前输入设备变（手柄画 `A/B/X/Y`，小米遥控器画 OK 圆钮/返回弯箭头/三横线/小房子图标，**遥控器模式下不显示手柄字母**）；两者同时接入时跟随最近一次按键的设备。
   - 小米遥控器键位：方向环移动焦点、OK=确认/打开、长按 OK=弹出该图标菜单（投到外屏/详情/固定）、返回(BACK)=逐级返回、房子(HOME)=回主屏顶层、三横线(MENU)=桌面设置（抽屉内=切分类）；**音量±保留系统音量不拦截、电源键和语音键不劫持**。
   - 扩展模式外屏：**默认显示底部悬浮 Dock**，桌面设置里提供开关可隐藏（关掉且无手柄遥控时即纯壁纸骨架）；桌面状态机预留 `0` 日用 / `1` 插线镜像 / `2` 插线扩展三态切换入口。
   - **双屏操控归属（controlTarget，v0.1.2 用户要求）**：扩展模式下手柄/遥控的方向键只作用于「当前操控屏」（`tablet` 或 `ext`）。当前操控屏画焦点框 + 提示条（带「● 当前操控：xx」徽章和切换快捷键提示）；非操控屏**不画焦点框**，显示虚线「待接管胶囊」提示按哪个键切过来。切换快捷键默认候选：手柄 `Select`（`BUTTON_SELECT=109`）或 LB+RB、遥控器**长按 ≡ 菜单键**（不要用双击 HOME，系统会拦截）；均做成可配置设置项。拔线/退出扩展时若操控在外屏必须自动退回平板；手指触屏直接操作所在屏且不抢手柄/遥控归属，但触屏期间同样收起提示条与待接管胶囊（按任意手柄/遥控有效键恢复）；无手柄/遥控接入时两种提示都不显示。抽屉触屏滚动为像素级跟手 + `OverScroller` 松手惯性（`postOnAnimation` 跟 vsync，禁止退回整行跳变），并支持右往左横滑返回（与纵向滚动按位移方向提前锁定分流）。
     - **2026-12-24 控制权路由修复实测**：`MainActivity.resolveTargetInstance` 改为以「外接屏在线 + `DeskBus.activityOn(extId)` 实例存在 + `control_ext=true`」为准，**不再硬卡 `mc.state()==ST_EXTEND`**（本 App 已是 `SECONDARY_HOME`，外屏桌面会被系统直接拉起而此时 `output_state` 常为 `0`，旧逻辑导致切了 `control_ext` 方向键仍全发回平板）。`toggleControlExt` 切到外屏时：实例已存在则 `moveTaskToFront` 提到外屏前台并重新 `applyImmersive()`；实例不存在则置 `output_state=ST_EXTEND` 并拉起外屏桌面。**外屏 Dock 当前阶段与主屏 `repo.dock` 同步**（`drawExtDock`：完整 `repo.dock` + 分隔竖线 + 全部应用 + 桌面设置，key 统一 `dock:i`；禁止再写 `extDockFive` 混装 `favs`，`K_DOCK` 解析统一用 `substring(indexOf(':')+1)`），后续再按用户要求拆独立外屏 Dock 配置。

## 3. 工具链与真机环境（继承自 y700-extend-cast，已验证可用）

- **构建工具链**（统一在 `D:\dev\tools`，不要往项目里拷贝工具）：
  - JDK 17：`D:\dev\tools\jdk17`（`JAVA_HOME`）
  - Android SDK：`D:\dev\tools\android-sdk`（`ANDROID_HOME` / `ANDROID_SDK_ROOT`），`build-tools` 用 `35.0.0`
  - adb：`D:\dev\tools\android-sdk\platform-tools\adb.exe`
  - 老项目是无 Gradle 手写 `build.bat` + `javac` + `aapt2` + `d8` + `apksigner` 模式（参考 [老项目 build.bat 永久链接](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/build.bat) 与 [README §4](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L252-L288)）。本项目 v0.1 也倾向采用无 Gradle 轻量构建，保持几秒出包、零外部依赖；如后续引入 Gradle 需与用户确认。
- **真机连接**：平板 Wi-Fi adb `192.168.124.9:5555`（IP 可能变，先 `adb connect` + `adb devices` 确认；**严禁使用模拟器或错误设备**）。外接显示器 displayId 每次插拔/重启都可能变（今天实测出现过 137 / 139 / 141），**代码和测试脚本一律动态枚举获取，绝不写死**。
- **Git Bash / Windows 命令坑（历史踩坑，务必记住）**：
  1. `export MSYS_NO_PATHCONV=1` 时 `cmd //c ...` **不会执行 bat**（只打开空 cmd 窗口）。在 PowerShell 工具里构建最稳：用 `Start-Process -FilePath ".\probe\build.bat" -Wait -PassThru -RedirectStandardOutput ... -RedirectStandardError ...` 检查 `$p.ExitCode -eq 0` **且** stdout 含 `BUILD_OK`。不要用 `| tail` 管道掩盖编译失败。
  2. Windows 版 `adb.exe push` 读不到 Git Bash 的 `/tmp/xxx.sh`；要 push 的临时脚本放到仓库 `tmp/` 下，push 后**务必 `rm` 清理设备端 `/data/local/tmp/` 临时脚本**。
  3. 截图命令（PowerShell 重定向会损坏 PNG）：
     `cmd /c "D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 exec-out screencap -p > tmp_xxx.png"`；
     多屏指定物理 displayId 抓屏（root 下）：`screencap -p -d <physicalDisplayId> /data/local/tmp/x.png`（物理 id 从 `dumpsys display` 查，同样不要写死）。截完先看文件大小 ≥10KB，图片超 4MB 时用 Pillow 缩成 JPG 再看图。
  4. 通过 `su 0 -c '... nohup sh ... &'` 直接后台启动的脚本，在 `su` 退出时会被进程组清理杀掉；需要常驻的循环脚本必须用 `setsid ... </dev/null >/dev/null 2>&1 &` 脱离会话。
  5. `toybox flock` 参数与 GNU 不完全一致（不支持 `-w`），跨进程互斥优先用**原子 `mkdir` 锁**（`mkdir /data/local/tmp/xxx.lock 2>/dev/null`）。

## 4. 绝对不能重踩的坑（老项目实测结论摘要）

详细出处与行号链接全部在 **`docs/upstream-research.md`**，这里只列红线：

1. **不要做 VD 镜像二次搬运来投外接屏**：4K60 下 VD 二次合成把 SurfaceFlinger 单线程预算撑爆（3 屏串行 + `present` 等 vblank 10~15ms），导致 VD 掉档、预览出现 200ms~3s 卡顿空档。**第三方 App 要直接跑在物理外接屏 displayId 上（原生直出）**。
2. **守护进程绝不持有 App 的 Surface 去 `lockHardwareCanvas` 画屏**：跨进程 Surface 失效触发 Skia `SkiaVulkanPipeline` 原生 SIGABRT，`try/catch` 拦不住，会把整个 root 守护打死（触摸、抓帧、系统命令全失效）。正确姿势是已验证的**拉取式（Pull）模型**：守护只调 `ScreenCapture.captureDisplay` 返回 `HardwareBuffer`，App 在自己进程里画自己的 `SurfaceView`（50 轮强杀/`kill -9`/Surface 抖动虐机压测 0 新 tombstone）。
3. **跨屏启动 Activity 的 launchMode / taskAffinity 陷阱**：`singleTask` 且与主屏 Activity 相同 `taskAffinity` 时，`--display <extId>` 会把旧任务从原屏拉回来或塞进 ZUI 桌面任务下层（2026-12-24 实测 `ClockProbeActivity` 因此卡在 `INITIALIZING`）。跨屏 Activity 必须配**独立 `taskAffinity`**（或明确空串）+ 合适 `launchMode`（`singleTop` 或标准）+ 显式 `ActivityOptions.setLaunchDisplayId` / `--display`，并用 `am task resize` + `bounds` 复查兜底 ZUI freeform 小窗。
4. **不要用 `policy_control` / WMS 接口 / CSDK / 透明窗 hide 去藏 ZUI 白条 `Taskbar_dp`**：10 类方法均已真机实测无效（完整清单见 `docs/upstream-research.md` 与下方索引链接）。正确路线是**替代外接屏 HOME，让 `com.zui.launcher` 不在外接屏当桌面从而不画 `Taskbar_dp`**（v0.2 实测验证）。
5. **默认 HOME 与手势 Quickstep 陷阱**：平板当前为全面屏手势导航（`navigation_mode=2`），ZUI 手势上滑依赖联想桌面进程里的 Quickstep `TouchInteractionService`。把非 Quickstep 的本 App 设为默认 HOME 后，手势可能失效——v0.1 第一天必须实测并备好「切三键导航（恢复原值 `2`）或自带底栏 Home/Back/Recents」方案 + `restore_zui_home` 恢复脚本。
6. **不猜测注入目标与生命周期**：注入触摸/鼠标/按键统一走守护 `injDisplay()` 目标；进入外屏会话才设置外接屏 id，退出控制台、FIFO 断开、App 异常退出时必须复位（老项目已在 FIFO `fifo closed` 分支加 `injDisp = -1` 兜底）。
7. **状态栏归属区分**：外接屏顶部 `StatusBar141` 属 `com.android.systemui`（换桌面不会消失，高约 52px）；底部白色 Dock `Taskbar_dp` 属 `com.zui.launcher`（替代外接 HOME 后预期消失，待 v0.2 实测）。

## 4.5 本机实测铁律补充（2026-12-24 骨架 v0.1 验证得出，后续开发必看）

1. **构建方式**：PowerShell 工具里 `Start-Process -FilePath ".\build.bat" -Wait -PassThru -NoNewWindow -RedirectStandardOutput out_build_stdout.log -RedirectStandardError out_build_stderr.log` 并检查 `$out -match 'BUILD_OK'`（不要把日志文件留在 git 跟踪区，跑完删掉）。APK 在 `out/y700-desk.apk`。
2. **本机 `cmd role` 命令名不是 `set-role-holder`**：本机实测只支持 `get-role-holders` / `add-role-holder` / `remove-role-holder` / `clear-role-holders`。切换 HOME 用：
   `cmd role clear-role-holders --user 0 android.app.role.HOME; cmd role add-role-holder --user 0 android.app.role.HOME <pkg>`（设为 ZUI 时 `<pkg>` 为 `com.zui.launcher`）。
3. **本机 root 方案是 ZygiskSU（`zygisksu` 模块 + `.allowlist` USK 二进制库）**：**未授权 App 的进程挂载命名空间里根本不存在 `/system/bin/su`**（连 `ls` 都 ENOENT，`RootExec` 直接 IOException），所以 App 自己无法靠调 `su` 弹窗请求权限——必须由用户在 KernelSU 管理器（`me.weishu.kernelsu`）给 `com.y700.desk` 打开 root 开关授权后，`/system/bin/su` 才会挂进它的命名空间。
   - **因此核心桌面功能一律设计成无 root 也可用**：默认 HOME 切换走 `RoleManager.createRequestRoleIntent`；多任务走无障碍 `GLOBAL_ACTION_RECENTS`；恢复联想桌面无 root 时自动弹系统官方桌面选择框兜底（`restoreLenovoHome` 已内置双路径）。
   - root 功能（切外屏物理分辨率 `service call SurfaceFlinger 1035 i32 <modeId> i64 <physId>`、写 `Settings.System` 镜像键 `zui_dp_display_pc_mode`/`projection_mode_last_value`、禁用联想副屏桌面组件）只在用户授予 App root 后生效。
4. **ZUI 隐私弹窗与悬浮窗限制**：`queryIntentActivities` 首次触发「正在尝试读取应用列表」安全中心弹窗（说重启后生效），root 执行 `appops set com.y700.desk GET_INSTALLED_APP allow` 后 force-stop 重启生效。`SYSTEM_ALERT_WINDOW` 用 `appops set ... allow` 也会被 ZUI 改回 `default`——**不要在本项目做悬浮窗 HUD / 悬浮球方案**。
5. **手势与虚拟键导航真相**：手势上滑监听属于 `com.zui.launcher` 的 `[Gesture Monitor] swipe-up`（Quickstep），把默认 HOME 换成 `com.y700.desk` 后手指上滑失效（多任务硬件键 `APP_SWITCH=187` 仍能打开联想 `RecentsActivity`）。**联想原生「虚拟键导航」可用且与自定义默认桌面完美兼容**（实测底部 `≡ ○ ‹` 三键返回/主页/多任务全部正常）：开启需同时写 `settings put secure navigation_mode 0` 和 `settings put system launcher_navigation_mode 0`；恢复手势是两个都写 `2`。ZUI 导航设置页 Activity 是 `com.android.settings/.Settings$NavigationSettingsActivity`（页面内选项叫「手势导航 / 虚拟键导航」）。用户原始配置是手势（两项均为 `2`）、息屏超时 `screen_off_timeout=60000`。
6. **无障碍服务纪律**：必须在 `install` 和 `am force-stop` **之后**再写 `enabled_accessibility_services` 和 `accessibility_enabled=1`（先开无障碍再 force-stop 会被系统清空重置）。服务声明必须 `android:exported="true"` + `android:permission="android.permission.BIND_ACCESSIBILITY_SERVICE"`。开启后 `GLOBAL_ACTION_RECENTS` 零 root 直开联想最近任务（小米遥控器路径：设置里 `≡ → 下 → OK`）。
7. **小米蓝牙语音遥控器实测键码**：设备名 `小米蓝牙语音遥控器 Keyboard`（`isExternal()=true`、`KEYBOARD_TYPE_NON_ALPHABETIC`、`src=0x101`，内核节点如 `/dev/input/event10` 需动态查 `getevent -pl`）。它的 OK 键内核码是 `KEY_ENTER(28)`（映射 Android `ENTER`，不是 353！），`KEY_COMPOSE(127)` 映射 `MENU`（**自 2026-12-25 起已由 `HomeKeyDaemon` grab 独占路由：短按松手才注入标准 `KEYCODE_MENU`、长按 520ms 切控制权不透传，详见第 12 条**），返回 `KEY_BACK(158)`，实体房子键实为 `KEY_HOME(102)`（172 为 `KEY_HOMEPAGE`，102 由守护本地消费回该屏主页不直接进系统）。用 root `sendevent <节点>` 可模拟真实物理遥控器按键测试（虚拟 `input keyevent` 的 `device.isVirtual()` 为 true 会被输入追踪忽略）。
   - **安卓 `SOURCE_*` 陷阱**：`SOURCE_JOYSTICK = 0x1000010`、`SOURCE_GAMEPAD = 0x401` 是复合常量，禁止写 `(src & SOURCE_GAMEPAD) != 0` 判断手柄（会误判其他来源），必须 `(src & InputDevice.SOURCE_GAMEPAD) == InputDevice.SOURCE_GAMEPAD`。
8. **代码易踩坑备忘**：内层匿名类里 `toast(s)` 不写类名前缀会无限递归调用自身 `toast` 导致 `StackOverflowError`（必须写 `DeskView.this.toast(s)`）；自定义 `handleAction(String action)` 参数名避免叫 `act` 遮蔽成员 `Activity act`；弹窗 `lastHits` 必须在 `onDraw` 末尾同步更新供几何焦点移动和触摸命中共用。
9. **`com.zui.launcher` 已被用户拍板整包禁用（2026-12-24 实测后确认）**：为彻底解决外屏打开第三方 App（如 B 站非沉浸页）时 `Taskbar_dp` 白条重现的问题，用户现场确认临时禁用效果后决定**长期执行 `pm disable-user --user 0 com.zui.launcher`**。
   - **实测效果**：禁用后 `Taskbar_dp`（外屏白条）与主屏 `Taskbar` 两个窗口同时消失，`com.zui.launcher` 进程退出，外屏 B 站等第三方 App 完整铺满显示无遮挡，主屏本 App 桌面正常运行，`com.zui.desktoplauncher` 未被拉起。
   - **已知代价（用户已接受）**：主屏手势 Quickstep `TouchInteractionService` 与联想 `RecentsActivity` 同属该包一并不可用（手势上滑/返回及最近任务不可用，日常靠本桌面触控 + 手柄/遥控器）。
   - **严禁后续 Agent 擅自 `pm enable com.zui.launcher` 或执行恢复脚本把包加回来**（否则白条立刻重现）。若用户主动要求恢复联想桌面：恢复脚本 `tools/restore_lenovo_home.sh` 与 `ModeController.restoreLenovoHome` root 分支均已先 `pm enable com.zui.launcher` 再改 `cmd role`（实测 `pm enable` 瞬间系统会把 HOME role 自动还给联想桌面，所以恢复联想时必须放在 `pm enable` 之后设 role；反过来若要恢复本 App，也必须确保 role holder 回到 `com.y700.desk`）。
10. **`DeskView` 严禁 `setFocusable(true)`（否则遥控器按键时屏幕灰蒙蒙变暗）与状态栏隐藏**：ZUI 在可聚焦的根 View（`focusable=true`）因遥控器/手柄按键退出系统 touchMode 拿到 View 焦点时，会给窗口内容叠加一层约 0.25 的黑纱（像素统一变暗约 12%，看起来就像提示条带了灰遮罩；触屏后退出焦点态又恢复亮度）。因提示条恰好也在非 touchMode 才显示，极易误判为提示条画了遮罩。本桌面的手柄/遥控导航由 `MainActivity.dispatchKeyEvent` + 自绘 `focusKey` 实现，完全不依赖 Android View 焦点，因此 **`DeskView` 必须 `setFocusable(false)`**（顺带避免了系统 View 焦点抢占导致方向键焦点偶发卡住）。排查对照方法：同 Activity 换普通 TextView 不暗、`setFocusable(false)` 的 DeskView 在空绘制/壁纸/完整绘制下均不暗。另外 Android 15 下隐藏顶部状态栏必须用 `WindowInsetsController.hide(WindowInsets.Type.statusBars())` + `BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE`，旧 `setSystemUiVisibility` 标志藏不住会造成右上角系统图标与桌面图标重叠。

11. **外屏桌面整体下移 52px / 未吃满全屏的根因与修复（2026-12-24 真机定位）**：ZUI 扩展模式下外屏 `DefaultTaskDisplayArea` 默认 `windowingMode=freeform`（`inPcmode=2`）。旧 `ModeController.launchSecondaryDesk` 的 Java 分支使用 `FLAG_ACTIVITY_MULTIPLE_TASK` + `ActivityOptions.setLaunchBounds(new Rect(0,0,w,h))`——**非空 launchBounds 会直接把任务推导成 `WINDOWING_MODE_FREEFORM`**，窗口被安装 `captionBar`/`DecorCaptionView`（顶部 52px 标题栏、居中 `•••`、下方圆角内容框），表现为 `mBounds=Rect(0,52,W,H+52)`、桌面整体下移 52px。后续即使 `am task resize` 或 `am start --windowingMode 1` 切回 `fullscreen`，已 attach 的标题栏占位也可能残留，**必须销毁异常任务进程并以 `--windowingMode 1` 全新创建全屏任务**才能彻底干净铺满。修复规则：
    - `launchSecondaryDesk` 有 root 时统一走 `/system/bin/am start --display <extId> --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity`（在后台 `io` 线程执行，**禁止 `setLaunchBounds` 与 `MULTIPLE_TASK`**）；无 root 的 Java 兜底也去掉 `setLaunchBounds`。
    - 自检自愈：`MainActivity` 在外屏回到前台时（`onResume`/`onWindowFocusChanged(true)`/`scheduleExtFsCheck`）调用 `mc.ensureExtDesktopFullscreenAsync()`，用公开 `WindowMetrics.getCurrentWindowMetrics().getBounds()` 对比 `getMaximumWindowMetrics().getBounds()`（SDK stub jar 隐藏了 `TaskInfo.windowingMode`/`WindowConfiguration`，不要直接引用），延迟 900ms 二次确认仍非全屏且有窗口焦点时，root 执行「`am force-stop com.y700.desk` → `--windowingMode 1` 分别拉起 display 0 与 extId 桌面」干净重建（带 8s 节流）。
    - **严禁后台/第三方 App 前台时触发重建**：`isTaskVisibleForFsCheck()` 要求 `resumedForFs && hasWindowFocus()`，`onPause` 立即移除检查回调，确保用户在外屏看 B 站等第三方 App 时绝不强切桌面。本机 `am task` 子命令仅支持 `resize`（`remove`/`set-windowing-mode` 均 unknown command）。

12. **遥控器输入路由守护 `HomeKeyDaemon`（房子键回主页 + 菜单长短按 + 定向按键 + 操控权顶层小图标，2026-12-25 真机验证通过）**：
    - **按键本质**：小米蓝牙语音遥控器实体房子键内核码 **`KEY_HOME(102)`**（`Generic.kl` 映射 `MOVE_HOME` → `KEYCODE_MOVE_HOME(122)`，**不是系统 HOME**），菜单键内核码 **`KEY_COMPOSE(127)`**，OK=`28`，返回=`158`，方向=`103/108/105/106`，音量=`115/114`。ZUI 原生 HOME 只投 display 0，且实体菜单键 127 一旦透传进第三方 TV App 必触发其内置菜单功能（长按也无法拦截）。
    - **已验证死路（勿重试）**：① ZUI 屏蔽第三方无障碍 `FLAG_REQUEST_FILTER_KEY_EVENTS`（capabilities 恒为 33 无 0x8）；② 不要全局 `svc bluetooth disable/enable` 改键位（断连手柄耳机且 BLE 遥控休眠后需实体键唤醒）；③ 独立 uid=0 `app_process` 未注册为系统 `ProcessRecord`，用 WindowManager / `createWindowContext` / `WindowManagerGlobal.addView` 加悬浮 View 必抛 **`IllegalStateException: Unknown pid=<pid> uid=0`**——**在独立 app_process 加悬浮 UI 只能走 `SurfaceControl` 图层，绝不能走 WindowSession**。
    - **grab 与节点管理**：守护源码 `src/com/y700/desk/HomeKeyDaemon.java`（打进 APK `classes.dex`，由 `HomeKeyMonitor` 用 `CLASSPATH=<apk> setsid nohup app_process` 拉起，按 `sourceDir.lastModified()` stamp 随 APK 升级自动换新旧守护，带 `mkdir` 原子锁 `/data/local/tmp/.y700_desk_home_mon.lock`，与老项目 `Injector` 守护安全共存）。对 sysfs name 含「遥控/remote」的节点用 **两参 `Os.ioctlInt(fd, 0x40044590)`（`EVIOCGRAB`）独占**（内核 evdev 不读第 3 参数，本机无三参 `ioctl` 签名也能 grab 成功）。**关键纪律**：grab 是节点级独占（不能只锁 127），守护一旦 grab 失败或读异常退出必须 `Os.close(fd)`（内核自动释放独占）且绝不继续只读旁路该节点，否则要么遥控器被吞死、要么双触发。只读监听触摸屏节点（如 `event5` 名字含 `TouchScreen`）`BTN_TOUCH(330) value==1` 感知手指触屏。删除 lock 目录或进程退出（fd close）即释放全部 grab 恢复系统原生输入。
    - **按键分流规则（用户已拍板）**：
      - 房子键 102/172：350ms 去重，本地消费不注入 → 读 **`dumpsys input` 的 `FocusedDisplayId`**（**严禁 `dumpsys accessibility` 的 `Top focused display Id`，ZUI 多屏下恒为 0**；`grep -m1 FocusedDisplayId` 不能 `head -25` 截断）→ `am start --display <id> --windowingMode 1 -f 0x10000000 -n com.y700.desk/.MainActivity` + 广播 `com.y700.desk.action.HOME_RESET` 调 `MainActivity.bringHomeOnThisDisplay()`。
      - 菜单键 127：`value=1` 起 520ms 定时器（`value=2` 重复键忽略）；**520ms 内 `value=0` 松手=短按**：补发标准 `KEYCODE_MENU`（DOWN+UP）注入当前 `control_ext` 目标屏前台（B 站弹 B 站菜单、桌面弹桌面菜单）；**>=520ms 定时器触发=长按**：置 `menuLongFired=true`，广播 `com.y700.desk.action.HANDOFF_CONTROL`（800ms 节流）→ `HomeKeyReceiver` 调 `ModeController.get(context).toggleControlExt(null)`，松手 UP 直接吞掉，**TV App 全程收不到任何菜单键绝不弹自己的菜单**（`MainActivity` 原有 520ms 长按定时器不会重复触发，因为长按不透传进系统）。
      - 方向/OK/返回（103/108/105/106→DPAD、28→ENTER、158→BACK）及内核 `value=2` 连发（转 `ACTION_DOWN, repeatCount=1`）：注入时 `KeyEvent.setDisplayId(resolveControlTargetDisplayId())`（按 `y700desk.xml` 的 `control_ext` + 当前非 0 外屏 `DisplayManager.getDisplays()` 动态解析），同时带真实遥控器的 Android `deviceId`（`InputTracker` 要求 `!d.isVirtual()` 才认作遥控器退出 touchMode 画焦点框/提示条）。音量±/电源/静音不 `setDisplayId` 走系统默认全局路由，绝不劫持。
    - **注入与 `app_process` 三大坑（本轮实测）**：① 必须先 `Looper.prepareMainLooper()`；② `ActivityThread.systemMain()`（用于拿 `sysCtx` 取 `DisplayManager`）**必须在主线程调**（子线程未 `Looper.prepare()` 调它会报 `Can't create handler inside thread ... has not called Looper.prepare()`，放定时线程里必须给该线程 `prepare()` 或提前在主线程初始化好）；③ 旧类 `android.hardware.input.InputManager.getInstance()` 在无 Application 的 app_process 里抛 `NullPointerException`，**正解是 `android.hardware.input.InputManagerGlobal.getInstance()` + `injectInputEvent(InputEvent, int)`（mode `0`=ASYNC）**，`deviceId` 用反射调 `InputManagerGlobal.getInputDeviceIds()/getInputDevice(int)` 查，不要强转旧 `InputManager` 类。
    - **操控权悬浮图标（`SurfaceControl` 纯几何图层）**：`SurfaceControl.Builder` 设 `setBufferSize(112,112)`、`setFormat(PixelFormat.RGBA_8888)`、`setOpaque(false)` + `new Surface(sc)`（反射构造器）→ `s.lockCanvas(null)` 软件画布（**禁用 `lockHardwareCanvas`**）先 `drawColor(0, PorterDuff.Mode.CLEAR)` 清透明底再画**不透明蓝圆 `0xFF2B6BFF` + 白线几何遥控器**（**严禁 `drawText` / 设 Typeface**，裸 app_process 未初始化字体系统必触发 Skia `src == nullptr && gDefaultTypeface == nullptr` 断言崩溃）→ Transaction 设 `setLayerStack`（从 `DisplayManagerGlobal.getInstance().getDisplayInfo(dispId).layerStack` 反射取真实值）+ `setPosition(dispW - BADGE_PX - 56, 96)` + `setLayer(2000000)` + `show()`。显隐状态机：`remoteActive` 初始 false，收到遥控器任意有效键置 true，触摸屏 `BTN_TOUCH=1` 或 App 切回 touchMode 后置 false（两屏都不显示）；`remoteActive && control_ext && extId>0` 显示在外屏右上角，否则显示在平板屏右上角。图层不抢焦点不吃触摸、天然最上层压第三方 App，守护进程被杀由 SurfaceFlinger 自动回收零残留。
    - **`sendevent` 端到端自测**：守护 grab 物理节点后，用 root `sendevent /dev/input/event10 1 <code> 1; sendevent /dev/input/event10 0 0 0; sleep <s>; sendevent /dev/input/event10 1 <code> 0; sendevent /dev/input/event10 0 0 0` 写入的内核事件**直达 grab 者（守护）而不进 InputReader**，完美模拟实体遥控器按键走完整守护链路（已在物理在线节点验证方向键焦点框、短按弹桌面菜单、长按切 `control_ext`、图标跨屏跳转与触屏隐藏全部通过）。普通 `input keyevent` 注入是虚拟设备事件，绕过 grab 且被 `InputTracker` 忽略，不可用于验证物理遥控器路由。`am start` 在外屏拉第三方 App 必须加 `--windowingMode 1`，否则 ZUI PC 模式默认建 freeform 小窗。

13. **插外屏时内置屏周期闪屏/细横纹暗块（2026-12-25 未最终定根因，暂观察中，用户决定先搁置）**：
    - **完整排查档案与复发 SOP**：见 **`docs/external-display-flicker.md`**（含已排除清单、ZUI `RefreshRateSelector` 双逻辑/`getLauncherOnLocked=0` 线索、任务亲和性跨屏迁移线索、下次照抄级步骤）。可复用只读采集与分析工具在 **`tools/flicker/`**（`collect_still.ps1` 静态期快照、`scan_dark_peaks.py` 本地 4K 暗块扫描/内置 Iris mTLS 拉片）。
    - **当前状态**：用户将系统刷新率档位切到「极致」且外屏稳定在线后，30 秒静止观察「没闪」（主屏稳在 144Hz、内核 0 跳变）；但「极致」实测只改 `peak_refresh_rate=144`，`min_refresh_rate` 仍 60、`getAutoRefreshLocked` 仍 1。临时改过的其他设置均已恢复原值。
    - **防重踩纪律**：① 截屏/screencap 抓不到此类物理瞬态闪，必须用相机拍（Iris）；② 严禁在未做跨外设对照、未核对人为拔插/锁屏时间前归因「线材/屏幕硬件坏」或擅自 `pm enable com.zui.launcher`；③ 平静期 0 跳变不能当作某开关生效的证据；④ Iris 拉片段默认 `wait=false` 切历史缓存，禁止在设备上用 `MediaMetadataRetriever` seek 4K。

14. **外屏打开第三方 App 全屏不稳定的最终正解：联想官方快捷键 `Win+↑` 注入（2026-12-25 验证闭环，代码 `ExtAppLauncher.java`）**：
    - **根因**：ZUI PC 扩展模式 `inPcmode=2` 下 `DefaultTaskDisplayArea` 的 `override-mode=FREEFORM`，manifest 未声明 `resizeableActivity=false` 的普通可缩放 App（Via、视界 mpv 等）默认落入 freeform（顶部 52px 白底 `captionBar` 标题栏带 `•••`，整体内容下移 52px）；B 站等不可缩放 App 豁免直接全屏。52px 白条是 freeform 标题栏，**不是状态栏也不是已禁用的 ZUI 桌面白条**。
    - **正解（已实现）**：`ExtAppLauncher.launchAsync` → root `app_process` 执行 `main`：① 温和 `am start --display <extId> --windowingMode 1 -f 0x10020000 -n <comp>`（**不 force-stop、不 removeTask**，不打扰播放中任务）；② ATM `getAllRootTaskInfosOnDisplay(extId)` 轮询该包 `mWindowingMode`，若已是 fullscreen 直接收工（`tries=0` 不打扰 B 站）；③ 若落入 freeform 则通过 `InputManagerGlobal.getInstance().injectInputEvent` 向目标 `extId`（反射 `KeyEvent.setDisplayId`）注入 **`KEYCODE_META_LEFT(117) down`（带 `metaState=META_META_ON|META_META_LEFT_ON`）→ `KEYCODE_DPAD_UP(19) down/up` → `117 up`**（source 设 `InputDevice.SOURCE_KEYBOARD`，deviceId 选 `!isVirtual() && supportsSource(SOURCE_KEYBOARD)`），最多尝试 2 次。实测 Via 从 freeform 桌面点图标 `FS_OK=1 tries=1` 铺满 `2560×1440`，对已全屏窗口幂等再按仍全屏；配套 `Win+↓`（117 + 20）是切回小窗快捷键。
    - **为什么快捷键有效而裸调接口无效**：`PhoneWindowManager.interceptSystemKeysAndShortcuts`（用 **`D:\dev\tools\android-sdk\build-tools\35.0.0\dexdump.exe -d` 官方反汇编**查 `services.jar`，禁止用自写 dex 宽度解析器推指令，极易因指令宽度错位得出错误分支结论）中，keyCode `19/20/21/22` 配合 `isMetaPressed() && !isCtrlPressed()`（或联想内部功能码 `800~804`）调 `StatusBarManagerInternal.moveFocusedTaskToFullscreen(getTargetDisplayIdForKeyEvent(event))` → SystemUI `CommandQueue` → `WMShell$15` 内部 `ovToggleFocusedTask$1`（actionType=2 `enterFullscreen`），由 SystemUI 自己当 `TaskOrganizer` handler 走联想自定义 `transits 1106/1108` 重排 Surface 图层。
    - **已证伪死路（勿重试）**：① `am start --windowingMode 1` 对已有 freeform Task 无效，`removeTask+force-stop` 重建受 recents `non_fullscreen_bounds` 记忆影响仍可能落 freeform；② 外部进程 `IWindowOrganizerController.applyTransaction`（WCT `setWindowingMode`+`setBounds`）只改 WMS 字段，SystemUI `WindowManagerShell` 忽略外部 transition（`No transition roots so abort`），SF 图层不动；③ `OneModeManager.sendMsgRouteCallback("com.android.SystemUI", 0, ov)` 返回 `true` 但只是状态广播通知不执行切窗；④ 外部裸调 `IStatusBar.moveFocusedTaskToFullscreen(int)` 返回成功但 Via 仍 freeform（未触发 PC 全屏路径）；⑤ shell 命令 `input keyevent 117 19` 是先后单独按下松开两个键而非组合键，无效；⑥ 模拟点击 `•••` 菜单左图标受浮窗热区/坐标漂移影响不稳定（仅作无 root 外最后兜底思路，未采用）。
    - **无 root 兜底**：`ExtAppLauncher.launchFallback` 用 `ActivityOptions.setLaunchDisplayId(extId)` 无 bounds 普通启动（无 root 无法注入系统全局快捷键到指定 display）。

## 5. 进度汇报与 Git 纪律

- 遵循老仓库《进度汇报制度》：连续工作超过 10 分钟发一条 ≤3 行简短进度；阶段节点（定位完 → 改完 → 构建完 → 验证完）顺手报；同一错误连续失败 2 次或卡在权限/环境问题上，停下来如实汇报现象、已尝试内容和所需协助，不闷头重试。
- 每个阶段完成后：`git add <本任务改动的文件>` → `git commit` → `git pull --rebase`（有本地其他改动时加 `--autostash`）→ `git push`（SSH 已配好 443 端口可用）。只 add 本任务相关源码/文档，`tmp/`、`out/` 等已在 `.gitignore`。
- 改动了行为、协议或默认桌面切换方式时，同步更新 `README.md`、本文件与 `docs/` 对应文档；涉及老仓库共享底层结论变化时，同步检查老仓库 `README-交接.md` / `AGENTS.md` 是否需要补注。
