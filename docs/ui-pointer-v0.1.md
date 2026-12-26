# Y700 Desk 模拟鼠标交互设计 v0.1（UI 评审稿，代码未动）

> 日期：2026-12-25 ｜ 状态：交互键位已由用户拍板，UI 稿待评审手感；本轮**仅产出设计稿，不改工程代码**。
> 浏览页：`ui/pointer.html`（单文件自包含、纯内联 SVG、离线可浏览）；高清 PNG：`ui/21_pointer_*.png` ~ `ui/26_pointer_*.png`。
> 老版参考源：`y700-extend-cast` 的 `PointerController.java` / `Injector.java`（`mouseHover/mouseClick/mouseScroll`）/ `Mirror.drawPointer` / `AppInputRouter.java`（已废弃 VD 与旧守护耦合，仅吸收交互逻辑）。

## 1. 用户拍板口径（4+1 项）
1. **总切换快捷键：长按「返回 ‹」0.6 秒** 切换「原生遥控 / 模拟鼠标」。
   - 放弃语音键（用户明确后续语音功能另有开发计划，语音键完整留空；语音内核码 `KEY_F5=63` 当前已被 `HomeKeyDaemon` EVIOCGRAB 并忽略，不会弹系统助手）。
   - 放弃复合键，坚持单键原则：所有鼠标功能切换均为单键触发。
   - 短按返回手感保持：按下开始 0.6s 计时，<0.6s 松手即发一次标准 BACK；满 0.6s 触发一次模式切换并置 `backLongFired`，松手吞掉 UP，不补 BACK。
2. **作用范围：按 App（包名）记忆 + 快捷键覆盖**。
   - 持久化 `input_mode_<pkg>`（`native` / `pointer`）。默认全部 `native`（TV 应用天然适合原生；普通触摸 App 用户长按 ‹ 切一次鼠标后永久记住该包名为 `pointer`）。
   - 同一时刻实体遥控器按键只作用于「当前操控屏」（`control_ext` 判定；长按 ≡ 切控制权；`monitor_full` 全屏监视时锁定为外屏）。先定目标屏 → 查该屏前台 App 的 `input_mode_<pkg>` → 走原生分发或鼠标引擎。
   - 因此主屏与外屏可以各自处于不同模式而互不干扰（例如主屏 Via 浏览器鼠标、外屏视界 MPV 原生焦点框）。
3. **滚动操作单键锁定切换（ScrollLock 思想）**：**鼠标模式下短按 `≡`** = 锁定 / 解锁「滚动锁定」态。
   - 鼠标模式下 `≡` 短按不再发 `KEYCODE_MENU`（想弹 App 菜单直接用光标点 App 界面上的 `⋮`）；**原生模式下 `≡` 短按发 App 菜单完全不变**；`≡` 长按 0.52s 切控制权（全屏下退出全屏留小窗）完全不变。
4. **光标风格：白蓝主色系 + 状态变色**，5 秒空闲自动隐藏，保留 7 顶点经典箭头与点击涟漪。

## 2. 鼠标键位映射表
| 实体键 | 原生模式 | 模拟鼠标 · 普通态 | 鼠标 · 滚动锁定态 | 鼠标 · 拖动锁态 |
| --- | --- | --- | --- | --- |
| 方向环（103/108/105/106） | 移动焦点 / 长按连移 | 移动光标（单击步长、按住加速、16ms 插值） | 上下：60Hz 滚轮加速+松手惯性；左右：合成触摸横滑当前卡片行 | 按住触点移动（拖拽 / 滑列表 / 滑块） |
| OK 短按（28） | 确认打开 | 左键点击（hover + down/up，画蓝色涟漪） | 锁定中不点击（防误触） | **放下**（发 UP 结束拖动；若原地未移动过即等于长按菜单） |
| OK 长按（0.45s） | 桌面/图标菜单 | 进入「拖动锁」 | 不进入拖动锁 | — |
| 返回 `‹` 短按（158） | BACK | 正常 BACK | **退出滚动锁定**回普通鼠标态 | **取消拖动**（发 UP/CANCEL）回普通鼠标态 |
| 返回 `‹` 长按（0.6s） | **开启模拟鼠标**（记住当前包名） | **切回原生遥控**（记住当前包名） | 同左，退出鼠标并复位 | 同左，先安全 UP 再切原生 |
| `≡` 短按（127） | 给 App 发 `KEYCODE_MENU` | **进入「滚动锁定」** | **退出「滚动锁定」** | 无动作或忽略（避免拖半截误切） |
| `≡` 长按（0.52s） | 切控制权 / 全屏退小窗 | 完全不变 | 完全不变（先复位滚动锁再切） | 完全不变（先安全 UP 再切） |
| 房子（102） | 短按当前屏主页 / 长按任务栏 | 完全不变（复位鼠标子态，光标不残留于桌面） | 完全不变 | 先安全 UP |
| 音量± / 电源 / 语音 | 系统音量 / 电源 / 语音留空 | 完全不变 | 完全不变 | 完全不变 |

## 3. 光标视觉规范（板 22）
- **普通指针**：电光蓝 `#2B6BFF` 填充 + 浅蓝白高光 `#EAF1FF`；双层描边：外圈白色光晕 + 内圈深墨蓝 `#0B1E4B` 描边（浅色壁纸与深色视频上都高对比）。
- **滚动锁定**：青绿 `#0D9488` 箭头 + 右下角青绿圆牌（白色上下箭头图标），光标旁可带短时状态小气泡「滚动锁定中 · 方向键滚动」。
- **拖动锁**：琥珀橙 `#F59E0B` 箭头 + 右下角橙色圆牌（白色抓手图标）。
- **点击反馈**：箭头尖端 `(x, y)` 为中心扩散双圈蓝色水波纹。
- **5 秒空闲隐藏**：只隐藏光标绘制、不改变模式与坐标；任意方向/OK/滚轮操作立即在原位恢复显示；手指触屏（进入 `touchMode`）立即隐藏光标与提示条，下次遥控/手柄按键唤醒。
- **热区**：箭头最左上尖端 `(x, y)`；光标尺寸按目标屏物理分辨率等比缩放。

## 4. 状态安全与互斥规则
1. 三态严格互斥：进滚动锁先放下拖动；进拖动锁先退出滚动锁。
2. 临时子态（滚动锁、拖动锁）**不跨 App 记忆**：切 App、按房子回主页、切操控屏、退出全屏监视时一律安全结束触点（补 UP）并复位回普通态；下次进入该 App 只恢复「普通鼠标 / 原生」这一记忆模式。
3. 鼠标模式激活的屏幕，自家 `DeskView` **不画 D-pad 蓝焦点框与原生提示条**，避免双焦点视觉打架；鼠标提示条只在非 touchMode 显示。

## 5. 原设计阶段落地设想（已由 §6 实际实现取代，差异以 §6 为准）
1. **`HomeKeyDaemon`（已 EVIOCGRAB 独占小米遥控器节点）**：新增「返回长按 0.6s 计时器」分支；鼠标接管时拦截方向（value 1/0 自己连发计时，或依赖原生 value=2 自行调速）、OK、短按 `≡`；其余键保持现有注入逻辑。手势/手柄非小米遥控来源的按键沿用 `MonitorActivity.dispatchKeyEvent` 或 `MainActivity` 转发进入同一鼠标引擎。
2. **鼠标引擎 `PointerEngine`**：从老仓 `PointerController` 复制精简进 `com.y700.desk` 并加 SHA 来源头注释，去掉老 VD / Bridge / `Mirror` GL 绘制依赖；目标点插值、60Hz 滚轮 tick、横向触摸分段滑动复用老参数（`POINTER_FOLLOW=0.48`、`SCROLL_START/ACC/MAX` 等，真机再按手感微调）。
3. **注入通道（`MonitorDaemon` 扩展 Binder code）**：新增 `SOURCE_MOUSE` 的 hover / click / wheel 注入（显式传目标 `displayId` + `setDisplayId`），拖动与横向横滑直接复用现有 Binder **code 20** 多点触摸注入（无需新建第二套守护，也不碰老 `y700vd`/FIFO）。
4. **光标绘制**：优先用守护内 `SurfaceControl` 纯几何多边形图层画在目标屏 `layerStack` 上（已验证可行，严禁 `drawText`、严禁碰 App Surface `lockHardwareCanvas`）；也可评估在桌面进程内用 `TYPE_ACCESSIBILITY_OVERLAY` 画光标，但**跨第三方 App 和全屏监视统一在守护侧画在外屏**更一致（全屏监视下光标画在外屏物理屏会随抓帧直接回显给平板，无需二次叠画）。
5. **待真机验证点**：注入 `SOURCE_MOUSE` HOVER 是否会触发系统原生 `PointerIcon` 小光标导致**双光标重影**——若会，点击/移动改用 `SOURCE_TOUCHSCREEN`（短点 DOWN/UP）模拟并测试 hover 效果，或研究隐藏系统指针；另外确认鼠标模式下自家 `DeskView` 对注入触摸的点击/滑动/拖拽兼容。


## 6. 已实现与真机验证记录（2026-12-26 v0.1 首版落地）

> 本节为实际交付口径。与 §5 设想相比有两处刻意简化：① 鼠标引擎**直接放进已 grab 遥控节点的 `HomeKeyDaemon` 所在 root `app_process` 进程**，用 `InputManagerGlobal.injectInputEvent` 定向注入，不走 `MonitorDaemon` Binder（抓帧守护未启动时鼠标照样可用）；② 按 App 记忆存 **`/data/user/0/com.y700.desk/files/pointer_apps.txt`**（UTF-8 每行一包名），不用 SharedPreferences（避免 `am force-stop` 后 prefs 内存回写覆盖文件）。

### 6.1 实际代码结构
- **`src/com/y700/desk/PointerEngine.java`（新增，运行在 `HomeKeyDaemon` 进程）**
  - 记忆：启动加载 `pointer_apps.txt` 到内存 Set，切换模式时同步写回文件并持久生效；`pointer_apps.txt` 中只记「原生/鼠标」一级模式，滚动锁/拖动锁不跨 App 记忆。
  - 前台包缓存：独立线程 `y700-ptr-fg` 每 600ms 解析 `dumpsys activity activities` 的各 Display `topResumedActivity` 包名到 `topPkgs`；16ms `frameTick` 更新光标插值、移动加速、滚轮惯性、横滑分段与 `SurfaceControl` 图层位置。
  - 键位（仅接管目标屏前台为鼠标模式的场景）：
    - `‹`(158)：守护拦截按下/连发并自行计时，**≥0.6s 触发一次切换**（`ptr toggle mode ... -> pointer=true/false`），松手 UP 消费不注入；鼠标态 **<0.6s 短按**：普通态注入返回 `BACK`，滚动锁/拖动锁内退出子态（返回 `back_unlock` 或取消拖动收起菜单）。
    - `OK`(28)：鼠标态短按松手 = 左键点击（`SOURCE_MOUSE` `DOWN/UP` + 蓝涟漪）；按住 **≥0.45s 进入拖动锁**（`SOURCE_TOUCHSCREEN` 触点保持 `DOWN`），方向键移动触点，再短按 OK 放下；原地不动再放下会因真实长按事件触发 App 原生长按菜单。
    - `≡`(127)：鼠标态短按 = 切换滚动锁定；**长按 0.52s 切控制权 / 全屏监视退小窗保持原逻辑不变**（触发前先 `PointerEngine.resetTransientExternal` 补 UP 释放触点）。
    - 方向键：普通态点按立即走一步（步长随分辨率缩放），按住满 220ms 后每 55ms 加速连走；滚动锁下 `上/下` 发 `AXIS_VSCROLL` 滚轮（负值向下，复用老项目参数 `SCROLL_START=0.022` 等），`左/右` 在当前光标高度做触摸分段横滑（只滚当前行不滚页面，光标位置不动）；拖动锁下 `上下左右` 移动触点。
  - 目标屏与边界：只作用于 `resolveKeyTargetDisplayId()`（`control_ext` 当前操控屏；`monitor_full=true` 时固定为 `monitorExtId()` 外屏）。手指物理触屏（`/dev/input/event5` `BTN_TOUCH`）或 5 秒无操作立即隐藏光标；触屏同时收鼠标提示条，任意遥控有效键原位唤醒。
  - 光标：`SurfaceControl` 纯几何 `Surface` 软件画布绘制（**严禁 `drawText`**，文字徽标全用 Path/线条画上下箭头与抓手）：蓝 `#2B6BFF` 普通 / 青绿 `#0D9488` 滚动锁 / 琥珀橙 `#F59E0B` 拖动锁，白晕+深墨双描边，右下角小圆牌区分三态。
- **`HomeKeyDaemon.java`（修改）**：接入返回键长按计时与鼠标分流、OK/≡/方向键在鼠标态拦截、`monitor_full` 短按 `≡` 在鼠标态走滚动锁、房子/切操控权/退全屏前统一 `resetTransientExternal`；开放包级 `remoteActive`、`injectKeyTo`、`execAsync`、`resolveKeyTargetDisplayId` 供 `PointerEngine` 复用。
- **桌面端配合**：
  - `PointerUiState.java`（新增）+ `HomeKeyReceiver` 新增 `com.y700.desk.action.POINTER_STATE` 显式组件广播分支：守护仅在 `(disp, modeActive, awake, sub)` 变化或立即态切换时发广播，App 更新 `PointerUiState` 与 `InputTracker.touchMode` 并回调各 `DeskView.onPointerStateChanged`。
  - `InputTracker.noteMotion` 忽略 `deviceId == -1` 或虚拟设备触摸，**防止鼠标拖拽/横滑注入把桌面误判成手指触屏从而关掉鼠标提示条**。
  - `DeskView`：鼠标态 `isPointerDesktopUi()` 为 true 时不画蓝 D-pad 焦点框（`shouldDrawFocus()` 返回 false），横屏主页/竖屏主页/外屏主页/抽屉底部提示条优先画三态鼠标情境提示（普通态「方向移动光标 · OK 点击 · 长按OK 拖动 · 短≡ 滚动锁 · 短‹ 返回 · 长按‹ 切回原生」；滚动锁态与拖动锁态对应文案，遥控图标/文字适配）。
  - `DeskBus.allActivities()` 提供活动实例快照供广播回调遍历。

### 6.2 桌面设置「帮助」项与帮助图页面
- 设置弹窗 `drawSettingsPopup` 在索引 8（「手柄/遥控器当前操控屏」之后、「一键恢复联想默认桌面」之前）新增 **`帮助`** 行（键 `m:8`，action `set:help`，副标题「模拟鼠标与遥控器操作说明 ›」），行高 `rh=52, gap=6`，11 行在横竖屏弹窗内均完整显示不溢出。
- `POP_HELP = 5` 帮助页（`drawHelpPopup` 纯 Canvas 矢量绘制，深浅两套主题均适配，设计基准 1400×800 等比缩放居中）：
  - 左侧：小米蓝牙遥控器机身示意（语音键、方向环 OK 蓝圈、房子键，`‹` 橙圈高亮、`≡` 青绿圈高亮）+ 三色圆点图例 + 底部「语音键后续预留 · 音量±始终调系统音量」。
  - 右侧：顶部蓝横幅「长按 ‹ 返回 0.6 秒 切换「原生遥控 / 模拟鼠标」」+ 2×2 四张模式说明卡（原生遥控 / 模拟鼠标普通态 / 滚动锁定态 / 拖动锁定态，后三张带对应颜色迷你光标图标）+ 底部两条行为补充提示。
  - 底部按钮：`m:0` 返回桌面设置（action `help:settings`，`backFromHelp()` 回设置且焦点落在 `m:8` 帮助行）、`m:1` 关闭帮助（action `help:close`）；方向键移动焦点，遥控非 `touchMode` 下按钮画外圈焦点环（触屏后按规范隐藏焦点环）；按返回键回设置。

### 6.3 真机验证清单（2026-12-26 全部通过）
- **无重影验证**：`SOURCE_MOUSE` hover 注入（`deviceId=-1` + `TOOL_TYPE_MOUSE`）不会触发系统原生 PointerIcon 光标，蓝/青绿/琥珀自绘光标单光标清晰（Via 网页、网易爆米花均截图确认）。
- **按 App 记忆与隔离**：`com.y700.desk` 与 `mark.via` 开启后重启 APK `pointer_apps.txt` 保留；未记忆 App 前台光标自动隐藏；外屏 `com.netease.filmlytv` 单独开启不影响平板；`control_ext` 切换后鼠标立即跟随新目标屏，原屏光标即隐。
- **点按步进与点击**：20 次左短点 + 21 次下短点精确停在 Dock 图标并左键点开 Via；鼠标点击桌面 Dock「桌面设置」成功打开设置弹窗（11 行完整显示）；帮助页 `m:1` 焦点环、返回键回设置聚焦 `m:8` 帮助行均截图确认。
- **滚动锁与滚轮**：短 `≡` 变青绿光标+上下箭头徽标，提示条切换；Via 网页按住下键平滑向下滚，短 `‹` 退出滚动锁（日志 `why=back_unlock`）不触发返回。
- **外屏网易爆米花滚动锁（老参数目标 App）**：横向按住右键 0.65s 只把光标所在「最近观看」电影行横滚到后续影片、纵向位置不动、光标横坐标不漂移；纵向按住下键正常下滚整页露出「电影/电视剧」区。
- **拖动锁**：长按 OK 0.55s 变琥珀光标+抓手徽标进入拖动并保持触点；原地再按 OK 放下后保留弹出的长按菜单、光标回蓝色普通态。
- **全屏监视联动**：`monitor_full=true` 时鼠标目标固定在外屏，外屏鼠标光标随抓帧流实时回显在平板全屏监视画面内（位置与外屏物理截屏一致）；长按 `≡` 退出全屏→交还平板控制权（`control_ext=false`、`monitor_full=false`）并挂回 30fps 悬浮小窗，触点零残留。
- **空闲与触屏**：5 秒无操作光标自动隐藏，再按一次方向键在原位置恢复显示。
- **收尾状态**：测试写入的 `pointer_apps.txt` 记忆已用物理键全部切回原生（文件 0 字节，用户默认全原生，可按 `长按 ‹` 自行开启记忆），测试临时文件已清理；`com.zui.launcher` 维持禁用，无障碍服务开启，主题保持深蓝深色。

### 6.4 真机实拍归档
- `ui/27_pointer_real_main.png`：主屏鼠标普通态（蓝光标、鼠标情境提示条、顶部提示 Toast）
- `ui/28_pointer_real_scroll.png`：主屏滚动锁定态（青绿光标与徽标、滚动锁提示条）
- `ui/29_pointer_real_ext_hz.png`：外屏网易爆米花滚动锁横向滑电影行实拍
- `ui/30_pointer_help_dark.png`：桌面设置 → 帮助 页面深色实拍
- 设计稿 `ui/pointer.html` 对应板 21~26；本轮手柄模拟鼠标按用户要求暂不实现（手柄仍走原生方向/OK 导航）。


### 6.5 v0.1.1 迭代：右上角遥控+鼠标组合图标与首页提示文案优化（2026-12-26 已上线）
- **右上角悬浮角标分形态**（`HomeKeyDaemon` `SurfaceControl` 纯几何绘制，`BadgeLayer.mouseMode` 缓存只在形态切换时重绘位图，250ms `tickBadges` 按当前角标所在 `targetDisp` 调 `PointerEngine.isPointerModeOnDisp(dId)` 判定）：
  - 原生遥控模式：**完全保持原白线遥控器图标不变**。
  - 鼠标模式（目标屏前台包在 `pointer_apps.txt` 中，不受 5 秒光标空闲隐藏影响）：同为 `#2B6BFF` 蓝圆底，内部改为**左后微倾 -12° 的白色实心小遥控器（蓝色 OK 环+圆点与两条菜单横线）+ 右前叠放的白色鼠标箭头（`#2B6BFF` 粗描边隔离）**。全部 Path/几何图形绘制，无 `drawText`/字体。
  - 实拍对比图：`ui/31_pointer_badge_compare.png`。
- **首页/鼠标情境提示文案优化**（`DeskView`）：
  - 首页原生遥控提示条末尾新增 `PLAIN` **「长按返回 切换鼠标模式」**（外屏原生条保持用户既定三项不动）。
  - 鼠标普通态：`[● 模拟鼠标] 方向 移动光标  [OK] 点击  长按OK 拖动  [≡] 滚动锁定  [←] 返回  长按返回 切换鼠标模式`。
  - 滚动锁态：`[● 滚动锁定] 上下 滚页面  左右 滑当前行  [≡] 解锁  [←] 退出锁定  长按返回 切换鼠标模式`。
  - 拖动锁态：`[● 拖动锁定] 方向 拖动  [OK] 放下  原地放下=菜单  [←] 取消拖动  长按返回 切换鼠标模式`。
  - 顺手修复 `drawPointerBottomHint` 原先把 `tracker.activeType == REMOTE` 当 `external` 参数传入导致平板遥控态提示条字号放大到 18px 的问题，现按 `isExternal` 取尺寸（平板 `ts=14`、外屏 `ts=18`）。四态底栏对比图：`ui/32_pointer_bars_v2.png`。
- **前台包记忆准确性修复**：`doTogglePointerMode()` 原调用的 `pollForeground()` 带 400ms 节流，长按 0.6s 定时器触发时会被节流跳过而读到旧包名（曾把桌面长按记忆误写到 `mark.via`）。已改为 `pollForeground(true)` 强制绕过缓存实时解析，且同一 Display 下只取第一条（最顶部）`topResumedActivity`，`pointerPkgs` 改用 `ConcurrentHashMap.newKeySet()` 保证后台解析线程与 `tickBadges` 读取并发安全。

### 6.6 v0.1.2 迭代：默认 TV=原生遥控 / 非 TV=模拟鼠标自动识别（2026-12-26 用户拍板并真机验证）
- **规则变更**：放弃 §5 原设想「默认全原生 + 按包名 opt-in」。恢复老仓 `AppInputRouter` 思路：守护 `PointerEngine` 用 root `pm query-activities -a android.intent.action.MAIN -c android.intent.category.LEANBACK_LAUNCHER --brief` 查询声明了 TV（Leanback）入口的包集合（本机 7 个），启动即查并每 30s 刷新。
  - `defaultPointerFor(pkg)`：`com.y700.desk`（桌面自身）与 `com.android.systemui*` 默认原生遥控（保住桌面、设置弹窗、任务栏 D-pad 焦点与帮助页导航）；其余包属于 Leanback 集合 → 原生遥控，不属于 → 模拟鼠标。
  - 手动长按 `‹` 0.6s 仍可切换当前前台 App：若切到与默认相反的态，写入覆盖集并落盘 `pointer_apps.txt`（`pkg`=强制鼠标，`-pkg`=强制原生）；若切回默认态则直接删除该包覆盖，回归纯自动默认。Toast 会提示「（自动默认）」或「· 已记住本应用偏好」。
  - 右上角遥控/鼠标组合角标、提示条与光标控制统一走 `isPointerPkg` 新判定，无需额外适配。
- **真机验证（2026-12-26）**：守护日志确认 `com.y700.desk pointer=false defPtr=false`、`mark.via pointer=true defPtr=true`（Via 无 TV 入口默认鼠标）、`com.netease.filmlytv pointer=false defPtr=false`（网易爆米花声明 Leanback 入口默认原生遥控且画面无鼠标光标）。帮助页文案同步改为「TV 版默认原生遥控 · 普通应用默认模拟鼠标 · 长按 ‹ 手动切换并记忆」。
