# y700-desk 演进路线与默认桌面接管设计

> 状态：规划基线（2026-12-24，尚未写代码）。
> 总原则：**从简单桌面开始，每一步在真机验证可进可退，绝不用「先把老项目补丁挪过来」代替干净设计。**

---

## 1. 两个核心架构判断（新项目的立身之本）

### 1.1 桌面原生渲染优先，抓帧回显只在「外屏监视器」模式开启
- 当外接屏上显示的是**我们自己的桌面 Activity** 时，它直接画在显示器物理像素上：
  - 原生分辨率（如 2K `2560×1440` 或 4K `3840×2160`）、0ms 屏幕内延迟、文字在显示器上的物理大小就是系统正常字号；
  - 不启动 `captureDisplay`、不占抓帧带宽、不增加 SurfaceFlinger 额外合成压力。
  - 这也绕开了老项目里「2K 显示器 213dpi 桌面整屏压进平板 17.6cm 屏幕导致预览字只有约 1/3 物理大小」的观感问题。
- 只有当你想**在平板屏幕上看到外接屏正在播放的第三方 App 画面并用手触控它**时，才进入「外屏监视器」模式，启用从 `y700-extend-cast` 继承的 `ExtPreviewSession` 抓帧回显 + `mt` 触摸注入。
- 详见老项目 4K60 根因调研（链接见 `docs/upstream-research.md` §5）。

### 1.2 默认桌面分两层：主屏 `HOME` 与外接屏 `SECONDARY_HOME`
根据 2026-12-24 真机只读探测（详见 `docs/upstream-research.md` §6）：
- 主屏默认桌面由 `android.app.role.HOME` / `MAIN + category.HOME` 决定，当前属于 `com.zui.launcher`（`NormalLauncher`）。
- 外接屏 HOME 由 `MAIN + category.SECONDARY_HOME` 决定，本机有 3 个联想候选（2 个在 `com.zui.desktoplauncher`，1 个在 `com.zui.launcher`），且 ZUI 还有自己的桌面调度服务（`ov_desktop_service`）。
- 因此「设为默认桌面」要分场景处理，并且**所有改变都必须有对应的恢复动作**。

---

## 2. v0.1 简单桌面 + 设为默认 HOME（第一步）

### 目标
平板主屏默认桌面换成本项目最简桌面，验证「作为日常 HOME 可用、可进系统设置、可一键无损退回联想桌面」。

### 最小功能范围（严格限制，不提前加复杂特性）
1. **一个干净的桌面页面**（纯 Java + Android View，无外部库依赖）：
   - 深色石墨背景（可换纯色壁纸色）+ 应用网格：显示本机所有带 `ACTION_MAIN` / `CATEGORY_LAUNCHER` 的可启动 App 图标与名称，按名称排序，支持上下滑动翻页；
   - 点击图标在本屏（display 0）正常启动 App。
2. **底部固定 Dock 栏（极简三/四个入口）**：
   - **系统设置**（`android.settings.SETTINGS`：必须有！否则蓝牙/Wi-Fi/系统默认桌面设置找不到入口）；
   - **外屏控制/扩展入口占位**（v0.1 可以先只是状态页或空页，显示当前检测到的外接屏 displayId 和分辨率）；
   - **恢复联想默认桌面**（弹二次确认后执行恢复，见下方契约）。
3. **Manifest 声明**：
   - 主桌面 Activity：`action.MAIN` + `category.HOME` + `category.DEFAULT`（单 Activity 承接 `singleTask` 即可，主屏只有一个实例）；
   - 可同时预留声明 `category.SECONDARY_HOME` 的副屏入口，但 v0.1 先验证主屏默认 HOME 行为，不急于强占外屏。
4. **构建与工具链**：
   - 新建极简 `build.bat`（参考老仓库无 Gradle 模式），输出 APK 打印 `BUILD_OK`；
   - 应用图标、名称（如「Y700 Desk」）配齐。

### 默认桌面切换与「一键恢复 ZUI」契约（工具脚本 + App 内入口双保险）
未来落地脚本（放 `tools/` 下）必须满足「先备份、再修改、打印原值、随时可逆」：
- **设为默认前记录**：备份 `settings get secure navigation_mode`（当前实测为 `2`）、当前 `cmd role get-role-holders android.app.role.HOME`（当前为 `com.zui.launcher`），以及 `dumpsys package` 中 preferred-activities 的 HOME 相关记录到设备本地备份文件（或 `/data/local/tmp/y700_desk_backup/`）。
- **设置主屏默认 HOME 可用 root 命令**（落地时先验证在 ZUI 上生效的组合）：
  - `cmd role set-role-holder --user 0 android.app.role.HOME com.y700.desk`
  - 或 `pm set-home-activity --user 0 com.y700.desk/<主桌面Activity全限定类名>`（若命令参数顺序在该 ROM 有差异，以 `pm help` 实测输出为准）
  - 必要时清理旧默认：`pm clear-package-preferred-activities com.zui.launcher`（慎用，会清该包其他默认项；优先用 role + preferred 精确设置）。
- **恢复联想桌面（`restore_zui_home`）必须执行的动作集合**：
  1. `cmd role set-role-holder --user 0 android.app.role.HOME com.zui.launcher`（或恢复备份的原 holder）；
  2. `pm enable` 所有曾被我们 `pm disable` 过的联想组件（逐个列明组件全名，见 §3）；
  3. 如果曾改过 `navigation_mode`，恢复备份的原值（本机备份原值为 `2`）；
  4. `am start -a android.intent.action.MAIN -c android.intent.category.HOME` 拉回桌面确认落地到 `com.zui.launcher`；
  5. 检查没有遗留 `Taskbar_dp` 异常或黑屏。

### v0.1 真机验收清单（逐条打勾后才进 v0.2）
- [ ] 构建 `BUILD_OK` 并安装 `com.y700.desk` 到平板 `192.168.124.9:5555`，老项目 `com.y700.probe` 不受影响、可正常安装保留（或按用户要求停用对比，不互相覆盖数据）。
- [ ] 设为默认桌面后按 Home 回到 `com.y700.desk` 桌面；滑动翻页、点图标打开 App 正常。
- [ ] 点「设置」进入系统设置，能正常返回桌面。
- [ ] **全面屏手势专项测试**：在默认 HOME 为本 App 时，测试底部上滑回桌面、上滑停顿进最近任务：
  - 若手势正常 → 无需改 `navigation_mode`（最佳）；
  - 若手势失效/卡顿 → 方案 A：切换三键导航（`settings put secure navigation_mode 0`，保留恢复为 `2` 的记录）；方案 B：桌面底部常驻自绘导航条（Home / Back / 多任务三个按钮，借助 root 按键注入或系统无障碍触发）。
- [ ] 运行一键恢复（或点 App 内恢复按钮）后，系统默认桌面 100% 回到 `com.zui.launcher`，主屏参数 `wm size` 仍 `3040×1904`、默认输入法未变、墓碑数无新增。

---

## 3. v0.2 接管外接屏桌面：原生副屏桌面与消除 `Taskbar_dp`

### 目标
插上 HDMI / USB-C 显示器后，**外接屏空闲时显示我们自己的桌面**（原生直接画在外接屏上），平板主屏仍跑主屏桌面；验证联想白色 Dock `Taskbar_dp` 是否随联想副屏桌面退场而彻底消失。

### 实现要点
1. **独立副屏桌面 Activity**：
   - 独立类名（如 `SecondaryDeskActivity`），`launchMode="singleTask"` 或 `singleTop` 时**必须配独立的 `android:taskAffinity`（或 `""`）**，严禁与主桌面共用默认 taskAffinity 导致任务串屏（老项目今天刚在 `ClockProbeActivity` 踩过此坑）；
   - Manifest 声明 `MAIN` + `SECONDARY_HOME` + `DEFAULT`。
2. **让外接屏 HOME 落到本 App 的两层手段（按顺序试）**：
   - **第一层（温和优先）**：给 `SECONDARY_HOME` 设置默认首选解析到我们的副屏桌面组件（root 下 `pm set-preferred-activity` / 写入 preferred activity 或 `pm` 对应命令；实测确认参数）。然后杀掉/退出当前外屏桌面或重新插拔显示器，观察 141 上启动的是否是我们的桌面，以及 `ov_desktop_service` 是否尊重该设置。
   - **第二层（兜底，精准可逆）**：如果联想调度绕过默认解析、强行拉起联想组件，则用 root 精准 `pm disable` 以下 **Activity 组件**（只禁 Activity，不禁整个包，主屏 `NormalLauncher` 完全不受影响）：
     - `com.zui.desktoplauncher/.workmode.WorkLauncher`（注意：若该组件同时承担某种 PC 模式入口，先观察禁用后外屏与主屏影响，必要时改为只禁第 2、3 两个 `SecondaryDisplayLauncher` 组件并实测）
     - `com.zui.desktoplauncher/.secondarydisplay.SecondaryDisplayLauncher`
     - `com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher`
     - 执行前先把这 3 个组件原始 enabled 状态记入备份文件；`restore_zui_home` 对原状态非 `enabled` 的组件恢复 `pm enable`（若用户原本有手动禁用则按原值恢复，不要无脑全开）。
3. **观察白条与顶部栏**：
   - 联想桌面不再在外接屏当 HOME 后，检查 `dumpsys window windows` 中 `package=com.zui.launcher` 的 `Taskbar_dp` 是否已消失或不可见；
   - 顶部 `StatusBar141` 属 SystemUI，预期仍在（高约 52px）：检查我们自己的副屏桌面是铺满 `0,0..W,H`（状态栏浮在最上）还是系统为 HOME 自动避让状态栏区域（留出 Insets）。**不要把 52px 偏移硬编码**，以 `WindowInsets` / 实测 bounds 为准。

### v0.2 验收清单
- [ ] 插线后外接屏在 3~5 秒内自动显示我们的副屏桌面（不需要在平板手动点按钮拉起）。
- [ ] 外接屏截图验证画面清晰无拉伸、无 `Taskbar_dp` 白条（若白条仍在，记录其新窗口属主并停下分析，不回到 10 类已证伪接口重试）。
- [ ] 平板主屏 HOME 与日常操作完全正常；按平板 Home 不会把外接屏桌面也关掉或抢走外屏任务。
- [ ] 拔线后外接屏任务干净消失，重新插线 displayId 变化后桌面仍能正确落在新外接屏上（全程动态 displayId，无写死）。
- [ ] 运行恢复脚本后联想 `SECONDARY_HOME` 候选全部恢复，外接屏重新显示联想原生桌面和联想 Dock。

---

## 4. v0.3 双屏联动：跨屏投放 + 「外屏监视器」触控模式

### 目标
把 `y700-extend-cast` 已验证的跨屏直出、回显和触控注入自然融入桌面，实现「桌面选 App → 显示器全屏播 → 平板当触控屏」的完整闭环。

1. **点图标去哪块屏（双屏启动策略）**：
   - 主屏桌面点图标：默认在本屏启动；提供简单切换模式（如顶部开关「本机 / 投到显示器」或长按图标菜单「在显示器打开」）让同一图标可投到外接屏 `displayId`。
   - 副屏桌面（直接在外接屏上）点图标：直接在外接屏本屏全屏打开该 App。
   - 跨屏启动复用老项目验证过的链路：root 守护执行带 `ActivityOptions.setLaunchDisplayId` 或 `am start --display <extId>`，检查任务落点 displayId 与 `bounds`，freeform 小窗则 `am task resize` 拉满并复查；同时带 PiP 抑制（防止 App 退后台缩成小窗）。
2. **外屏当前状态感知**：
   - 复用 `vd_tasks` / `getAllRootTaskInfosOnDisplay(displayId)` 思路查询外屏前台任务：
     - 若外屏前台是第三方 App → 外接屏正在跑应用；
     - 若前台变成我们自己的副屏桌面（或无第三方任务）→ 回到空闲桌面态。
3. **「外屏监视器」页面（平板遥控外屏 App）**：
   - 平板桌面或控制栏点击「外屏画面 / 遥控」进入全屏预览页：
     - 画面：`ExtPreviewSession` 拉帧（尺寸按 `min(源分辨率, 3040×1710)` 自动算，帧率目标 60fps）；
     - 底部窄控制栏：返回、主页、直接触控/触控板切换、关闭投放（`removeTask` 关该 display 上的 App，不 force-stop）、退出监视器；
     - 触摸经 `mapToExt` 映射后由守护注入到该外接屏 `displayId`（`injDisplay` 指向 ext id，退出页面或断开立即复位到主屏）；
     - 遇到 `secure=true`（`FLAG_SECURE`）显示「该内容受保护不支持预览」提示，不把黑屏当死机。
   - 按平板 Back：先关闭外屏投放 App 回外屏桌面（或先退出监视器回平板桌面——具体交互在 v0.3 开工前与用户再确认一次，保持语义直观）。

---

## 5. 后续可选阶段（先不做，仅记录方向）

- **自己的外接屏悬浮 Dock / 最近任务切换**：如果我们自己的副屏桌面稳定了，且用户需要在不摸平板的情况下切换外屏 App，再做可自动隐藏的本家 Dock（显隐完全由我们控制，不存在 ZUI 白条那种黑盒）。
- **息屏挂机 / 内屏省电**：参考老仓库 `docs/息屏挂机调研-交接.md` 的软件假息屏结论，在看片时降低内屏功耗（默认不启用）。
- **自研桌面小部件与桌面编辑**：图标位置自定义、Dock 固定、文件夹等（在 v0.1 网格跑稳、用户确认日常手感后再规划）。
