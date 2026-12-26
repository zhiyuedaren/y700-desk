# 任务栏（Taskbar）UI v0.1（2026-12-25 · 已评审并落地实现）

> 需求：长按房子键呼出一个自建任务栏，列出**运行中任务**并提供「关闭 / 重新投放到主屏或副屏」操作，同时作为**简易系统资源占用可视化入口**；要带情境提示条，支持遥控器（第一版）+ 手柄（二期）。
> 背景：`com.zui.launcher` 已整包禁用，联想 `RecentsActivity` 与手势上滑均不可用；普通 App 也拿不到可控的最近任务界面。
> 落地状态：**2026-12-25 已实现并真机验证通过**（实现细节与实测结论见文末第 6 节）。用户评审追加要求：资源条加入 **GPU 占用**；**当前操控权在哪一屏，任务栏就在哪一屏打开，两屏平等操控**（以 `control_ext` 决定，而非输入焦点屏）。

## 1. 设计稿

| 文件 | 内容 |
|---|---|
| `ui/11_taskbar_light.png` | **任务栏主界面 · 白蓝浅色**（遥控器态：焦点在任务卡「视界 MPV TV」，显示操作条 + 底部遥控器情境提示条）1920×1080 |
| `ui/12_taskbar_dark.png` | 同上的深蓝深色版 |
| `ui/13_taskbar_action_light.png` | 按 ↓ 进入任务操作条：焦点落在「关闭应用」，提示条同步变为操作态（方向键选择操作 / OK 确认 / ↑ 返回任务 / 返回关闭任务栏） |
| `ui/14_taskbar_confirm_light.png` | 按 `≡` 清理全部 → 二次确认弹窗（默认焦点在「取消」） |

**静态浏览页（推荐直接打开）**：`ui/taskbar.html` —— 单文件自包含，按从上到下顺序列出「① 主界面·浅色 ② 主界面·深色 ③ 任务操作聚焦 & 清理确认 ④ 界面构成说明 ⑤ 遥控器键位映射 ⑥ 技术路线与待确认点」，无需交互，浏览器打开即可浏览全部状态。

交互原型：`ui/preview.html` 工具栏新增「任务栏（长按房子键）」模式，可用方向键 / Enter(OK) / Esc(返回) / M(≡) 试玩；URL 参数 `mode=taskbar&theme=light|dark&device=remote&tbIdx=2&tbFocus=task|action&tbActionIdx=0..3&confirm=1` 可直达各状态。

## 2. 界面结构（1920×1080 外屏基准）

- 全屏半透明压暗遮罩（盖在当前桌面或第三方 App 之上），居中大毛玻璃面板（圆角 44px）。
- **顶部**：任务栏图标 + 标题「任务栏」+ 副标题（长按房子键呼出 · 当前屏 · N 个运行中任务）；右侧可交互「⚡ 旁路充电 已开启/未开启」开关胶囊（v0.2 新增，取代原装饰性刷新胶囊）+ `≡ 清理全部` 键位提示胶囊。
- **系统资源条**（6 张卡片，每秒刷新；平板 1520×952 画布自动收窄）：
  1. CPU 使用率（大数字 % + 进度条 + 「8 核」）
  2. GPU 占用（% + 进度条 + 「734 / 1100 MHz」，读 kgsl-3d0 节点）
  3. 内存占用（已用 / 总量 GB + 进度条 + 可用）
  4. 存储空间（已用 / 总量 GB + 进度条 + 可用）
  5. 电池电量（% + 进度条 + 「旁路中 / 充电中 / 插电未充 / 未充电」）
  6. 实时功耗（W 一位小数 + 进度条 + 「适配器输入 / 旁路直供 / 电池放电」；旁路开启时卡片蓝底蓝框高亮）
- **旁路充电开关**：点击顶栏「旁路充电」胶囊或在任务区按 `↑` 聚焦后 `OK` 切换；写 `ZuiBatteryManager.setBypassChargingStatus`（root），以 `dumpsys zuibattery` 反显。桌面设置也提供同名全局开关，主页右上角显示「旁路 已开/未开」与充电状态芯片。
- **运行中任务区**：横向 5 张卡片（超出可左右翻页，与主屏常用区交互一致）。卡片含：
  - 应用图标 + 右上角「● 当前前台」标记 + 所在屏徽标（`外接屏` 蓝色 / `平板` 青绿色）
  - 应用名（22px）+ 当前页面/任务标题
  - 底部：`内存 680 MB` / `CPU 8%`（单任务占用，简易）
  当前选中卡：蓝色 3px 焦点框 + 上浮；焦点移到操作条时该卡保留蓝色细描边（selected）。
- **任务操作条**（对选中任务）：
  - `打开并置前`（主按钮，蓝色实心）
  - `投到主屏`（平板内屏；若任务当前已在主屏则带「当前」小胶囊）
  - `投到副屏`（外接屏；若任务当前已在副屏则带「当前」小胶囊）
  - `关闭应用`（危险色红描边）
- **底部情境提示条**（遥控器版；无设备时不显示）：
  - 焦点在任务卡：`方向键 选择任务` ｜ `OK 打开并置前` ｜ `↑ 旁路开关` ｜ `↓ 任务操作` ｜ `≡ 清理全部` ｜ `返回 关闭`
  - 焦点在旁路胶囊： `OK 切换旁路充电` ｜ `↓ 返回任务` ｜ `返回 关闭任务栏`
  - 焦点在操作条：`方向键 选择操作` ｜ `OK 确认` ｜ `↑ 返回任务` ｜ `返回 关闭任务栏`
  - 确认弹窗：`方向键 选择` ｜ `OK 确认` ｜ `返回 取消`
  - 手柄版（二期）：`A 确认` / `B 返回` / `Start 清理全部`，其余相同。

## 3. 呼出与按键映射（第一版：小米遥控器）

| 操作 | 行为 |
|---|---|
| **长按房子键（≥520ms）** | 在**当前操控权所在屏**（`control_ext=true` → 外接屏，否则平板 0）呼出任务栏；再次长按房子键或按返回关闭 |
| **短按房子键（<520ms 松手）** | 保持原行为：回到当前屏桌面首页 |
| 方向键 ←/→ | 在任务卡之间移动焦点（或操作条按钮之间移动） |
| 方向键 ↓ / ↑ | 焦点在任务卡 ↔ 操作条之间移动 |
| OK | 任务卡上：打开并置前（切到该任务并关闭任务栏）；按钮上：执行操作；弹窗：确认 |
| ≡（MENU 短按） | 清理全部（弹出二次确认，默认焦点「取消」；`≡` 长按仍为切换操控屏） |
| 返回 | 操作条 → 回任务卡；任务卡 → 关闭任务栏；弹窗 → 取消 |

## 4. 技术路线初步分析（已按此落地，最终实现见第 6 节）

1. **触发**：`HomeKeyDaemon` 已独占 grab 房子键（内核 `KEY_HOME=102` 本地消费）。在现有 102/172 分支上加按住计时：<520ms 松手照旧广播 `HOME_RESET`；≥520ms 判定长按，广播/拉起任务栏；松手不重复触发。
2. **浮层**：当前屏可能是第三方 App（B 站 / MPV）全屏，需要盖在最上层。建议 App 内新增透明主题 `TaskbarActivity`（独立 `taskAffinity`、`excludeFromRecents=true`），由守护/广播 `am start --display <focusedDisplayId> --windowingMode 1 -n com.y700.desk/.TaskbarActivity` 拉起；关闭即 `finish()` 回到原 App。当前前台是本 App 桌面时可直接走 DeskView 内部状态（更顺滑）。
3. **运行中任务**：Android 15 普通 App 无法枚举其它任务栈。走 root 侧 `ActivityTaskManager`（反射 `getAllRootTaskInfosOnDisplay` / `getTasks`，`ExtAppLauncher` 已用过同类接口）或解析 `am stack list` / `dumpsys activity activities`：taskId、包名、Activity、所在 displayId、是否前台；过滤本桌面自身与无界面任务，按最近使用排序，约 1 秒节流刷新。
4. **关闭任务**：root `ActivityTaskManager.removeTask(taskId)`；保底 `am force-stop <pkg>`（会关闭同包所有任务）。「清理全部」关闭除桌面外所有可见任务，先弹二次确认（图示 14）。
5. **重新投放**：目标屏 `am start --display <targetDisplayId> --windowingMode 1 -f 0x10000000 -n <pkg>/<activity>`（外屏侧复用 `ExtAppLauncher` 的 `Win+↑` freeform→fullscreen 自愈）；随后移除源屏旧 task，避免同 App 双开。
6. **资源采样**：`/proc/meminfo`（内存）、`/proc/stat` 两次采样差值（CPU%）、`StatFs("/data")`（存储）、`BatteryManager`（电量/温度）；单任务内存/CPU 走 `/proc/<pid>/status`、`/proc/<pid>/stat`（root）。为省电：面板可见时每 ~1s 采样，隐藏即停。
7. **手柄（第二期）**：同一 UI/状态机，仅提示条徽章换手柄样式并补 `Select`/`A/B` 映射。

## 5. 待确认点

1. 任务范围：只列「有界面的用户应用任务」、不列本桌面自身，是否 OK？（是否把后台无界面进程也统计进内存占用，还是现状只展示 4 项系统资源？）
2. 「投到主屏 / 投到副屏」行为：按「目标屏重新打开 + 关闭源屏旧任务」处理，可以吗？（还是保留源屏任务双开？）
3. 「清理全部」是否排除当前前台任务 / 正在播放任务？（当前草稿：除桌面外全部关闭，二次确认里写明。）
4. 资源条 4 项（CPU / 内存 / 存储 / 电量+温度）够不够？需要再加网速 / 刷新率 / GPU 吗？
5. 平板主屏（1520×952 设计画布）是否也要同样任务栏？（草稿暂按外屏 1920×1080 出图；确认后按宽高重排 4 张卡 + 面板边距自适应。）
6. 房子键长按阈值 520ms（与菜单键长按一致）是否合适？

## 6. 已落地实现与真机验证（2026-12-25）

### 6.1 代码结构

| 文件 | 职责 |
|---|---|
| `src/com/y700/desk/TaskbarActivity.java` | 半透明任务栏浮层 Activity（`Theme.Y700Taskbar`、独立 `taskAffinity=com.y700.desk.taskbar`、`singleTask`、`resizeableActivity=false` 走不可缩放豁免避免外屏 52px 标题栏）。处理遥控器按键分发、开/关切换（`onNewIntent`）、操控权切换时 `dismissIfOpen()`；Host 操作：`openTask`（`ActivityManager.moveTaskToFront`）、`moveTaskToDisplay`（目标屏 `am start`/`ExtAppLauncher.launchBlocking`，校验后移除旧任务）、`closeTask`、`closeAllTasks`。 |
| `src/com/y700/desk/TaskbarView.java` | 自绘 UI + 状态机：标题/5 张资源卡/任务卡（5 张横向分页）/操作条/确认弹窗/情境提示条/toast，支持遥控器方向键焦点（任务区↔操作条↔弹窗）与基础触摸。 |
| `src/com/y700/desk/TaskbarData.java` | 后台每 ~1.2s 采集：`am stack list` 解析双屏任务、前台判定、`pidof`+`/proc` RSS/CPU ticks、GPU/kgsl、`/proc/stat`、`/proc/meminfo`、`StatFs`、BatteryManager。 |
| `src/com/y700/desk/TaskbarOps.java` | root `app_process` 反射 `ActivityTaskManager.removeTask(taskId)`，输出 `REMOVE_OK=N`。 |
| `HomeKeyDaemon.java` | 房子键（102/172）改为 520ms 定时：<520ms 松手保持原回主页；≥520ms 调 `openTaskbarOnControlDisplay()` → `am start --display <resolveControlTargetDisplayId()> --windowingMode 1 -f 0x10000000 -n com.y700.desk/.TaskbarActivity`；长按后松手吞掉。 |
| `HomeKeyReceiver.java` | 收到 `HANDOFF_CONTROL` 切换操控屏后调 `TaskbarActivity.dismissIfOpen()` 关闭旧屏任务栏。 |
| `ExtAppLauncher.java` | 新增同步版 `launchBlocking(ctx, pkg, cls, extId)` 供投放外屏复用 freeform 自愈。 |

### 6.2 真机验证清单（全部通过）

- 外屏（display 153，2560×1440）与平板（display 0，3040×1904）均正常全屏渲染：5 资源卡（CPU/GPU/内存/存储/电池均出数）、任务卡、当前前台角标与屏徽标、操作条、底部遥控器提示条、清理全部二次确认弹窗、空态与 toast。
- 遥控器真实链路（`sendevent` 物理节点 /dev/input/event10）：长按房子键在 `control_ext` 对应屏打开任务栏（`control_ext=false` 平板 0 / `true` 外接屏 153）、再次长按关闭；方向键移动焦点、↓ 进操作条、OK 确认；短按 ≡ 注入 `KEYCODE_MENU` 打开清理全部确认弹窗；长按 ≡ 切操控权并关闭旧屏任务栏。
- 操作结果：打开并置前（跨屏任务仍留在原屏并置顶，不搬屏）；投到主屏 / 投到副屏（`am start` 复用已有任务时直接搬屏、新建任务时移除源屏旧任务，无重复任务）；关闭应用（`REMOVED <id>`）；清理全部（一次移除全部非本桌面任务，`REMOVE_OK=5`）。
- 前台判定：仅每屏最顶层用户应用标「当前前台」（`am stack list` 每个任务常各占一个 RootTask，判定需按同屏 RootTask 顺序而非单个 RootTask 内首行）。
- 已知取舍：资源采样与任务操作依赖 root（App 已授权 ZygiskSU）；单任务内存为 `VmRSS` 主进程口径，无主进程存活时显示 `—`；`am stack list` 输出超过 RootExec 32K 缓冲会截断，因此采集拆成多次小 root 命令。