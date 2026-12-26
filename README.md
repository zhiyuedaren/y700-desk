# y700-desk — Y700 专属桌面

联想拯救者 Y700 四代（TB322FC，Android 15 / ZUXOS，KernelSU root）专属的桌面 App（计划包名 `com.y700.desk`），目标是替代系统默认桌面（HOME / SECONDARY_HOME），在一个干净、可控的环境里实现「主屏桌面 + 外接屏原生桌面 + 外接 App 直出与平板触控回显」。

> **更新注记（2026-12-26）**：外接屏桌面已拆为独立组件 `ExtHomeActivity`（`singleTask` + 独立 affinity，避免切镜像时 ZUI `forceRemoveAllTasks` 循环补拉 Home 触发 Watchdog）；「外接显示器」弹窗精简为「扩展模式 / 镜像模式」两态 + 外屏画面回显 + 声音/分辨率（去掉方位），扩展↔镜像连续切换与声音双向切换已真机验证无重启。避免在镜像模式（`pc_mode=0`）下热插拔 USB-C 线（高通 HWC 厂商扩展 `qtiSetLayerType` 底层崩溃风险）。详见 `AGENTS.md` 第 20 条。
>
> **当前状态（2026-12-25）**：**v0.1 骨架桌面 App 已落地并真机验证**（包名 `com.y700.desk`，无 Gradle 手写 `build.bat`，构建输出 `BUILD_OK`）。已在本机设为默认桌面（HOME），日常与小米蓝牙语音遥控器全链路实测通过；插线进入状态 `2` 扩展模式已实测：外屏作为 `SECONDARY_HOME` 原生渲染我们的扩展桌面，并由前台焦点窗口通过 `WindowInsetsController.hide(navigationBars())` 收起联想底部 `Taskbar_dp` 白条（`isVisible=false`）；扩展↔镜像切换已实测安全通过（外屏桌面组件 `ExtHomeActivity`）。详细构建/部署/恢复命令见 [`tools/README.md`](tools/README.md)。
>
> 工程结构：单 Activity `MainActivity`（在 display 0 渲染日常桌面并自适应横屏/竖屏，在非 0 显示器渲染横屏扩展桌面），自绘 `DeskView`（深浅双主题、应用抽屉、设置弹窗、应用长按菜单、常用/Dock 互斥与首页拖拽换位、三态与有线投屏直控弹窗），同进程 `DeskBus` 按「当前操控屏」转发按键，`ModeController` 管三态状态机/热插拔/默认桌面，`DeskA11yService` 提供零 root 多任务全局动作。偏好持久化于 `SharedPreferences("y700desk")`：`favs`/`favs_user_set`（常用）、`dock`/`dock_user_set`（Dock 应用）——两者严格互斥（`AppRepo.placeApp` 原子写两份 CSV）；外接屏扩展桌面自 2026-12-25 起使用**独立的 `extscr_favs`/`extscr_dock`/`extscr_favs_user_set`/`extscr_dock_user_set`**（默认常用为空、独立默认 Dock、上限同为 7，与外屏 Dock 显隐开关 `ext_dock` 隔离），主屏与外屏各自维护常用/Dock 长按菜单、拖拽互换与抽屉角标；**外屏不提供任何桌面设置入口**（Dock 尾区仅「分隔线 + 全部应用」，MENU/Start 不打开设置），一切配置只在平板主屏完成。

## 1. 两个项目的关系（密不可分，必读）

本项目不是从零开始，而是 [`y700-extend-cast`](https://github.com/zhiyuedaren/y700-extend-cast)（Y700 扩展投送）的**姊妹项目与后续桌面主线**：

| | `y700-extend-cast`（老项目 / 产研底座） | `y700-desk`（本仓库 / 后续桌面主线） |
|---|---|---|
| **核心定位** | 投送技术验证与底层能力底座：虚拟屏镜像、物理屏直出、抓帧回显、跨屏触摸注入、ZUI 系统调研（**现已仅作只读源码参考，不再在平板运行**） | 替代默认桌面的独立桌面 App：简单桌面起步 → 接管外接屏桌面 → 外屏直出与平板触控联动 |
| **包名** | `com.y700.probe` | `com.y700.desk`（计划） |
| **本地目录** | `D:\WORK\Y700\module\y700-extend-cast`（相对本仓库 `../y700-extend-cast`） | `D:\WORK\Y700\module\y700-desk`（本仓库根目录） |
| **远程仓库** | https://github.com/zhiyuedaren/y700-extend-cast （SSH：`git@github.com:zhiyuedaren/y700-extend-cast.git`） | https://github.com/zhiyuedaren/y700-desk （SSH：`git@github.com:zhiyuedaren/y700-desk.git`） |
| **产物关系** | 保留全部已验证底层类、守护实现、调研文档与踩坑结论，持续作为**单一事实源**被引用 | 只复制/精简经过压测验证的最小代码内核（标明来源 commit），**不背旧 `MainActivity` 历史包袱**，独立编译、独立安装、独立演进 |

**为什么必须保持两个项目强关联**：
1. 老项目已经花费大量真机调试成本验证了「拉取式抓帧回显（60fps、App 崩溃不连累守护）」「跨屏触摸/按键注入（0~2ms）」「关旧开新+全屏 resize 兜底」「守护防双开互斥锁」等关键能力，直接继承可以避免重走弯路。
2. 老项目也用真机实测证伪了多条看似可行的路（VD 镜像投 4K60 崩帧、跨进程 `lockHardwareCanvas` 画崩守护、用 `policy_control`/WMS 接口隐藏联想白条 `Taskbar_dp` 等 10 类方法无效），这些结论是**新项目架构选型的红线**，不能重复踩坑。
3. 新桌面如果要接管外接屏，需要同时理解 `HOME` 与 `SECONDARY_HOME` 双类别、ZUI 双桌面包（`com.zui.launcher` 与 `com.zui.desktoplauncher`）以及手势 Quickstep 依赖，这些都已在老项目真机上做过基础探测。

## 2. 新来者（人或 AI）阅读顺序

1. **`AGENTS.md`** — 项目操作手册：硬约束、跨项目协作契约、工具链与真机纪律、绝对不能重踩的坑。
2. **`docs/upstream-research.md`** — **前置研究成果与借鉴索引**：逐项列出老项目可复用的类、函数、守护协议与调研文档的本地路径 + GitHub 永久链接（精确到行号）+ 借鉴原因。
3. **`docs/roadmap.md`** — **演进路线与桌面接管设计**：从 v0.1 简单桌面开始的分阶段计划、`HOME`/`SECONDARY_HOME` 接管原理、全面屏手势风险与一键恢复 ZUI 契约。
4. **`docs/decisions/0001-desktop-as-default-launcher.md`** — **架构决策记录（ADR）**：记录为什么从老项目拆出独立默认桌面、为什么否决继续打补丁/强藏 ZUI Dock/回到 VD 镜像/全套重写等替代方案。
5. **`docs/ui-design-v0.1.md`** 与 **`ui/preview.html`** — **UI 设计规范与可交互原型**（日常桌面/全部应用抽屉/扩展模式，白蓝浅色与深蓝深色双主题；手柄与遥控器全键位支持、情境式 ABXY 提示条；HTML 原型可用键盘或真手柄直接试玩）。

## 2.1 当前仓库文件结构

```
y700-desk/
├── .gitignore                                  # 忽略构建产物、tmp 临时文件与 IDE 配置
├── README.md                                   # 项目定位、双项目关系、文档导航
├── AGENTS.md                                   # 给后续 AI 的强制操作手册（硬约束、跨仓契约、工具链与坑位红线）
├── docs/
│   ├── upstream-research.md                    # 前置研究成果索引（老仓库本地路径 + GitHub 固定 commit 永久链接 + 借鉴原因）
│   ├── roadmap.md                              # v0.1~v0.3 分阶段演进计划与恢复联想默认桌面契约
│       ├── ui-design-v0.1.md                       # UI v0.1.2 设计规范（尺寸 token、配色、手柄/小米遥控器键位与操控转移规则）
│       ├── ui-monitor-v0.1.md                      # 外屏画面回显设计与真机验证记录（§8 最新：全局悬浮小窗/无极缩放/极简全屏）
│       ├── ui-pointer-v0.1.md                      # 模拟鼠标交互设计与真机验证（§6.6：TV版默认原生、普通App默认鼠标、长按‹切换记忆；设置→帮助含帮助图）
│       ├── ui-taskbar-v0.1.md                      # 任务栏监控与旁路充电开关（6资源卡含实时功耗、顶栏旁路充电开关胶囊）
│   └── decisions/
│       └── 0001-desktop-as-default-launcher.md # 架构决策记录：为什么另起独立默认桌面仓库
├── build.bat                                   # 无 Gradle 手写构建脚本（JDK17 + build-tools 35.0.0，成功输出 BUILD_OK）
├── app/
│   ├── AndroidManifest.xml                     # HOME（MainActivity）/ SECONDARY_HOME（ExtHomeActivity）/ 无障碍服务声明
│   └── res/                                    # 图标、字符串与无障碍服务配置 XML
├── src/com/y700/desk/                          # 纯 Java 源码（MainActivity / DeskView / ModeController / AppRepo / Theme / Store / InputTracker / RootExec / DeskBus / DeskA11yService）
├── tools/                                      # 一键设为默认桌面 / 恢复联想桌面脚本及说明
└── ui/                                         # UI v0.1.2 设计稿与可交互 HTML 原型（UI 已定稿，用户确认开始写骨架）
    ├── preview.html                            # 可交互原型（支持键盘与真手柄试玩）
    ├── render_mockups.py                       # 调用本机 Chrome/Edge 生成设计稿 PNG 的辅助脚本
    └── 01_*.png ~ 10_*.png                     # 设计稿高清 PNG（含双屏操控转移对比 09、10）
```
> **当前阶段**：UI v0.1.2 已获用户确认；v0.1 骨架 App 已开发并真机安装验证，正处于「边用边修」日用迭代阶段。

### 2.2 2026-12-26 电源与鼠标默认模式更新

- **模拟鼠标默认规则**：按 App 声明的 TV（Leanback）入口自动识别——TV 版默认原生遥控，普通应用默认模拟鼠标（桌面自身/系统界面例外默认原生）。长按 `‹` 返回键 0.6 秒仍可临时切换并记忆该 App 偏好，切回默认态自动清除记忆。设置 → 帮助 内有图文说明。
- **旁路充电（全局直供，电池不充电）**：桌面设置第 10 行「旁路充电」与任务栏（长按房子键呼出）右上角「旁路充电」胶囊均可开关并反显真实状态（需 root）；主页右上角状态行实时显示「旁路 已开/未开」与「充电中/插电未充/未充电」。
- **任务栏功耗提示**：任务栏资源卡扩为 6 张，新增「实时功耗」卡（接电源显示适配器输入功率 W，用电池显示电池放电功率 W），电池卡副标题直接显示旁路/充电状态。
- **小窗预览静音**：外屏悬浮预览小窗标题栏新增喇叭按钮可一键静音媒体流；若静音是由小窗开启的，手动关闭小窗或进入全屏时会自动恢复声音。
- 实拍归档：`ui/33_home_power_bypass_status.png`、`ui/34_taskbar_power_bypass.png`、`ui/35_small_monitor_mute.png`、`ui/36_settings_bypass_row.png`。

## 3. 与老项目快速直达链接

> **2026-12-26 状态更新**：老投送 `com.y700.probe`（含 KSU 模块 `y700ext`、常驻 `Injector` 与 `service.sh` 循环）已从平板**彻底卸载清理**，不再与新桌面共存，防止旧守护抓遥控器节点、热插注入唤醒键及音效循环干扰本桌面。电脑本地 `../y700-extend-cast` 仓库仅保留作只读源码与调研参考；平板端只运行 `com.y700.desk` 自己的 `HomeKeyDaemon` 与 `MonitorDaemon`（跨 SF 重启图层安全与熔断规则见 `AGENTS.md` §4.5 第 21 条）。

- 老仓库主页：https://github.com/zhiyuedaren/y700-extend-cast
- 老仓库总交接说明：[README-交接.md](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md)（本地：`../y700-extend-cast/README-交接.md`）
- 老仓库 AI 操作手册：[AGENTS.md](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/AGENTS.md)（本地：`../y700-extend-cast/AGENTS.md`）
- 插线帧率根因与直出调研：[docs/扩展直出与插线帧率-调研测试交接.md](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E6%89%A9%E5%B1%95%E7%9B%B4%E5%87%BA%E4%B8%8E%E6%8F%92%E7%BA%BF%E5%B8%A7%E7%8E%87-%E8%B0%83%E7%A0%94%E6%B5%8B%E8%AF%95%E4%BA%A4%E6%8E%A5.md)
- 双屏投送设计（S1/S2 语义）：[docs/双屏投送设计-v1.md](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E5%8F%8C%E5%B1%8F%E6%8A%95%E9%80%81%E8%AE%BE%E8%AE%A1-v1.md)
