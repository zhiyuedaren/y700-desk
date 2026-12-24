# 前置研究成果与借鉴索引（y700-extend-cast → y700-desk）

> 本文是两个项目之间的**产研成果单一事实源索引（SSOT）**。
> - **本地相对路径**：在标准目录布局 `D:\WORK\Y700\module\y700-extend-cast`（老）与 `D:\WORK\Y700\module\y700-desk`（新）下，从本仓库根目录以 `../y700-extend-cast/...` 直接定位文件（Markdown 编辑器/IDE 可点击跳转）。
> - **远程永久链接（permalink）**：固定引用老仓库 commit **`42b639870ccd9ae21a6e4fea302156ada256db04`**（2026-12-24 已加入对 `y700-desk` 反向链接的版本），保证行号锚点 `#Lxx` 永远准确；部分条目同时附 **`main` 分支最新版链接**，方便查看后续演进。
> - 老仓库完整克隆地址：SSH `git@github.com:zhiyuedaren/y700-extend-cast.git`；HTTPS `https://github.com/zhiyuedaren/y700-extend-cast.git`（Private，需有权限的账号或已配置的 SSH key）。

---

## 1. 抓帧回显与预览会话（已在 2K 外接屏实测 60fps + 50 轮防崩压测通过）

| 成果 / 文件 | 本地路径（相对 / 绝对） | 远程链接（永久版 + main 版） | 内容摘要与**为什么借鉴** | 在新项目的使用方式 |
|---|---|---|---|---|
| **`ScreenCaptureSource.java`**（守护侧抓帧源） | `../y700-extend-cast/probe/src/com/y700/probe/ScreenCaptureSource.java`<br>`D:\WORK\Y700\module\y700-extend-cast\probe\src\com\y700\probe\ScreenCaptureSource.java` | [永久版（全文件）](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ScreenCaptureSource.java)<br>· `defaultCapSize`：[L100](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ScreenCaptureSource.java#L100)<br>· `captureOnce`：[L151](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ScreenCaptureSource.java#L151)<br>[main 最新版](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/probe/src/com/y700/probe/ScreenCaptureSource.java) | 封装 `ServiceManager.getService("SurfaceFlingerAIDL")` → `transact(7)` 拿 display token → `android.window.ScreenCapture.captureDisplay` 返回 `HardwareBuffer`。缓存反射 Method、token 与 `DisplayCaptureArgs`；异常自动刷新 token 重试一次；`defaultCapSize` 按 `min(源分辨率, 3040×1710)` 等比不放大；`containsSecureLayers()` 识别 `FLAG_SECURE` 安全内容。**为什么借鉴**：普通 App 无权限抓别的屏，root 守护这条路实测抓 2K 只需 ~4ms、稳定 60fps，且检测防截屏内容避免黑屏误判卡死。 | 直接精简复制到本项目的守护包。用于 v0.3「外屏监视器」回显模式；v0.1/v0.2 桌面本身原生渲染时**不需要每帧调用它**。 |
| **`ExtPreviewClient.java`**（App 侧拉帧客户端） | `../y700-extend-cast/probe/src/com/y700/probe/ExtPreviewClient.java` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ExtPreviewClient.java) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/probe/src/com/y700/probe/ExtPreviewClient.java) | 封装 Binder 拉帧 Parcel 协议（`y700vd` code 10）与守护 Binder 死亡后的 `VdBridge` 重连逻辑。**为什么借鉴**：UI 层不需要手写 `Parcel.obtain()`、事务码、`HardwareBuffer.CREATOR` 反序列化与 Binder 死亡重试，直接用高层接口拉一帧。 | 精简复制；注意老版重连逻辑依赖 `VdBridge.binder`（老项目 Binder 交接缓存），移植时保留或简化成直接 `ServiceManager.getService("y700vd")` 获取。 |
| **`ExtPreviewSession.java`**（可复用预览会话） | `../y700-extend-cast/probe/src/com/y700/probe/ExtPreviewSession.java` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ExtPreviewSession.java)<br>· `setSource`：[L69](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ExtPreviewSession.java#L69)<br>· `start/stop`：[L100-L106](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ExtPreviewSession.java#L100-L106)<br>· `mapToExt`：[L312](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/ExtPreviewSession.java#L312)<br>[main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/probe/src/com/y700/probe/ExtPreviewSession.java) | 挂在任意 `SurfaceView` 上的预览会话：`surfaceLock` 内置空 Surface 阻断绘制后再 join 工作线程（严格生命周期纪律）；**绝对 deadline 节流**修掉 Android timer slack 导致的 49fps 漂移；`mapToExt` 把 letterbox 坐标精确映射到外屏。实测 60.0fps（cap ~4ms / 绘制 ~0.4ms）。**为什么借鉴**：避免了早期版本 49fps 漂移和 Surface 销毁竞态黑屏/闪退，也验证了「App 自己画自己 Surface 就不会崩守护」。 | 精简复制（包名改为 `com.y700.desk...`），挂在「外屏监视器」模式的预览 `SurfaceView` 上；桌面网格本身不用它。 |
| **守护 Binder 拉帧接口**（`Injector.java` `case 10`） | `../y700-extend-cast/probe/src/com/y700/probe/Injector.java` | [永久版 L2156](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L2156) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/probe/src/com/y700/probe/Injector.java) | `y700vd` Binder `onTransact` 的 `code 10`：入参 `(int displayId, int capW, int capH)`，同步 `captureOnce` 后回传错误串、`ColorSpace` 名称、`secure` 标志、耗时 `long` 和 `HardwareBuffer`（`writeParcelable`）；`code 11` 为兼容空操作。**为什么借鉴**：这是已验证跨进程传 `HardwareBuffer` 不拷像素的稳定协议。 | 若本项目自带精简守护，沿用 `code 10` 协议格式可让 `ExtPreviewClient` 无缝工作；若老守护也在运行，可复用同一个 `y700vd` 服务（Binder 服务系统级共享，但触摸 FIFO 需注意包路径）。 |
| **`CapPreviewActivity.java`**（回显+压测调试宿主参考） | `../y700-extend-cast/probe/src/com/y700/probe/CapPreviewActivity.java` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/CapPreviewActivity.java) | 薄调试 Activity：动态枚举外接屏 displayId、严格顶部 16:9 `SurfaceView`、底部黑区遥测文字（不遮视频）、触摸映射后经 FIFO `mt` 注入回 `disp=<extId>`。**为什么借鉴**：它是未来「外屏监视器」界面最小可工作的交互样板，也是当初 50 轮压测的执行入口。 | 参考其交互结构，融入本项目的「外屏监视器」页面（不照搬调试文字 HUD 到正式产品）。 |

### 为什么不沿用老架构的「虚拟屏 VD + Mirror 镜像上电视」
- 详见 [老项目 `Mirror.java`](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Mirror.java) 与 [4K60 崩帧根因调研](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E6%89%A9%E5%B1%95%E7%9B%B4%E5%87%BA%E4%B8%8E%E6%8F%92%E7%BA%BF%E5%B8%A7%E7%8E%87-%E8%B0%83%E7%A0%94%E6%B5%8B%E8%AF%95%E4%BA%A4%E6%8E%A5.md)。
- **结论**：VD 需要 SurfaceFlinger 同时合成主屏 + 外接屏 + VD 三块屏，且 App 画面要经 GL 二次放大搬运；而 App 直接在物理外接屏原生渲染时，外接屏直接显示 App 自己的图层，SF 负担最低（原生直出 SF composite 仅 ~3.6ms，稳定 59~60fps）。所以本项目**坚定走物理屏原生直出**，不复制 `Mirror.java`、`TvPresentation`、VD 创建（`y700vd` 创建分支）、`VdGuard` 等旧链路代码（VD 只留作无 HDMI 无线投送等未来独立特性的备选参考）。

---

## 2. 跨屏启动、全屏铺满与任务管理（守护侧命令）

全部位于老仓库守护 [ `Injector.java` 永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java)（文件较大，约 2500+ 行，下面给了精确行号锚点）：

| 能力 / FIFO 命令 | 代码位置（本地 `../y700-extend-cast/probe/src/com/y700/probe/Injector.java`） | 远程永久链接 | 为什么借鉴 / 关键细节 | 在新项目的用法 |
|---|---|---|---|---|
| **外接屏投放 `ext_cast`（关旧开新 + 自动铺满 + 结果落盘）** | `extCastLaunch` L2501；FIFO 分发 L1218 | [L1218](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L1218) · [L2501-L2560](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L2501) | 命令格式 `ext_cast <token> <displayId> <pkg> <cls> <prevPkg> <mw> <mh>`（宽高校验以源码 L1218 附近入参读取为准）。先按包移除旧任务（不强杀进程），再 `am start --display <d> --windowingMode 1`，针对 ZUI PC 模式落成 freeform 小窗执行 `am task resize <taskId> 0 0 <mw> <mh>`（最多 3 次）并复查 `bounds` 是否铺满，结果写 `files/ext_launch.txt`（`1/0` 状态 + bounds）。**为什么借鉴**：实测 B 站 HD、夸克等在 ZUI PC 模式默认开小窗，`--windowingMode 1` 经常无效，必须 resize + 复查。 | 点外接屏桌面图标或平板选 App 投屏时调用（可精简封装成守护 Binder 接口或本项目独立 FIFO 命令，避免和旧 FIFO 字符串协议过度耦合）。 |
| **回外屏桌面 `ext_home` + 防画中画小窗** | `extHome` L2415 | [L2415](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L2415) | 启动 ZUI 扩展桌面并带 `suppressPipForHome`（画中画抑制），防止播放器退到后台变成小窗挂在屏幕上。**为什么借鉴**：老项目踩过「按 Home 后视频变成小窗留在角落」的坑。 | 在本项目中，当外接屏 HOME 已换成我们自己的桌面时，`ext_home` 可以直接拉起我们自己的副屏桌面组件（不再需要拉 ZUI 的 `SecondaryDisplayLauncher`），PiP 抑制逻辑仍然保留借鉴。 |
| **只清外屏任务 `ext_clean` / `vd_close`** | `extCleanTasks` L2449；FIFO 分发 L1221；`closeVdApp` L1867 | [L2449](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L2449) · [L1867](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L1867) | 仅对指定 `displayId` 上匹配的任务调 `ActivityTaskManager.removeTask`，**绝不 `force-stop` 整包**——所以外接屏关掉 B 站/夸克不会把平板主屏上同包 App 的进程一起杀掉（不碰用户数据）。**为什么借鉴**：用户明确要求关闭投放不杀整个 App。 | 直接借鉴 `removeTask` 过滤 displayId 的逻辑用于关闭外屏 App、Back 退投放。 |
| **外屏任务快照查询 `vd_tasks` / `writeTasksSnapshot`** | L1807 | [L1807](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L1807) | 通过 `getAllRootTaskInfosOnDisplay(displayId)` 查询某块屏上真实运行任务，写入 `files/tasks.txt`（格式含 taskId、包名/类名等；老项目已用它在 S2 中检测「App 在外屏被按 Back 退光 → 自动回 S1」，日志实测 `ext top became zui launcher -> S1` 生效）。**为什么借鉴**：无需额外权限就能可靠判断外接屏前台 App 是否已退出或回到桌面。 | 用于判断外屏 App 是否被用户从外部关掉，以便平板「外屏监视器」自动退回桌面/列表。 |
| **跨屏迁移 `tmove` 与 display 参数化** | `Injector.java` 内 `taskMove`（FIFO `tmove <taskId> <displayId>`） | [Injector.java 全文](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java) | 把已有 task 移到目标 display 上。**经验**：能正常 `setLaunchDisplayId` 启动优于先乱拉再 `tmove`；`tmove` 在 ZUI 容器里可能落到 ZUI 桌面任务下层不可见。 | 优先用显式 `setLaunchDisplayId` + 独立 taskAffinity 直接在外屏建新实例；`tmove` 仅作兜底参考。 |

---

## 3. 触摸、鼠标与按键注入（跨 displayId 精准送达）

| 能力 | 位置与永久链接 | 为什么借鉴 | 在新项目的注意事项 |
|---|---|---|---|
| **注入目标 `injDisplay()`** | [Injector.java L48](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L48) | `injDisp > 0 ? injDisp : displayId`：所有注入统一经 `injDisplay()` 取目标屏，触摸、鼠标、按键都会打到该屏。实测平板触摸 `(300,500)` 映射成外屏坐标后 `inj` 耗时 0~2ms 送达 `disp=139`。 | **不要用全局静态变量跨会话残留**：进入外屏遥控时设置目标为 ext id；退出页面、FIFO 断开（见下一条）必须复位。更优设计：把目标 displayId 作为注入函数参数传入，天然无全局状态。 |
| **FIFO 断开安全兜底** | [Injector.java L1144 附近（`fifo closed`）](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/Injector.java#L1144) | 老项目已在 `fifo closed` 分支加 `injDisp = -1` 与 `resetAudioBoost`：App 崩溃/被强杀/FIFO 断开时，注入目标自动复位回主屏，不会继续误打外屏。**为什么借鉴**：这是防「幻影触摸」的安全底线。 | 本项目守护设计里同样加「客户端断开/超时自动复位注入目标到 `DEFAULT_DISPLAY`」的安全机制。 |
| **触摸协议 `mt/mm/mc`、鼠标点击、按键 `key`** | `Injector.java`（FIFO 协议格式同时整理在老仓库 [README §2.1 FIFO 协议](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L68-L192)，永久链接行号区间对应 L68 起） | 支持多指 `mt`（按下/移动/抬起带 pointerId）、触控板鼠标点击与拖动、按键注入。默认触控画像 `tprof 2`（同步注入在无焦点窗口可能阻塞 5 秒，需用智能/异步方式，见老 README 坑位清单）。**为什么借鉴**：已经实测在 2K 显示器上点按、滑动、打开视频均命中。 | 在「外屏监视器」模式直接复用坐标映射 + `mt` 注入；自带桌面导航栏（Home/Back/Recents）也可通过按键注入实现，不依赖系统手势。 |
| **触控板光标 `PointerController.java`** | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/src/com/y700/probe/PointerController.java) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/probe/src/com/y700/probe/PointerController.java) | 老项目触控板光标浮层与鼠标事件封装。**注意**：实测外屏点击已生效，但系统 `DefaultMouseDisplayId` 当时为 0（光标默认显示在主屏）。 | 后期做触控板模式时参考其手势灵敏度处理；光标默认屏归属如需显示在外屏，结合系统鼠标指针策略实测（别假设注入 displayId 会顺带移动系统光标）。 |

---

## 4. 守护进程部署、单实例互斥与构建链

| 资产 | 本地相对路径 | 远程永久链接 | 为什么必须借鉴 / 继承的坑 |
|---|---|---|---|
| `module/y700ext/service.sh` | `../y700-extend-cast/module/y700ext/service.sh` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/module/y700ext/service.sh) | root 守护由 KernelSU `service.sh` 在开机后拉起，并自动授予 `GET_INSTALLED_APP`、`SYSTEM_ALERT_WINDOW` appops。内含 **「1 秒检测不到 `app_process` 就拉起」+ 原子 `mkdir` 互斥锁 `/data/local/tmp/y700inj_start.lock`**，以及插线 `DP-1` 状态监听（现已改为只亮屏 `input keyevent 224`，**不自动拉起 App 抢屏**）。**为什么借鉴**：今天实测 `deploy.sh` 重启守护的空隙里，驻留内存的旧版无锁 `service.sh` 循环会与部署脚本并发拉起 **2 个守护**，导致一次触摸注入两次！修成互斥锁后复验稳定单守护。新仓库若部署守护，必须继承互斥锁 + 清理驻留旧循环的方法（用 `/proc/<pid>/cmdline` 精确匹配，且同时杀掉循环的子 shell 防孤儿重启）。 |
| `tools/deploy_daemon.sh` 与 `tools/deploy.sh` | `../y700-extend-cast/tools/deploy_daemon.sh`<br>`../y700-extend-cast/tools/deploy.sh` | [deploy_daemon 永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/tools/deploy_daemon.sh) · [deploy.sh 永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/tools/deploy.sh) | 演示如何正确推送模块 APK/脚本、杀掉旧 `app_process` 守护（用 `pidof app_process` 而不是多层转义的 `ps -A \| awk`，多层引号嵌套在 Git Bash → adb → su 下极易转义失败）、通过同一把 `mkdir` 锁重启守护。`deploy.sh` 还会把新 APK 同步到 `module/y700ext/app/Y700Probe.apk`。**新项目直接复制其骨架并改包名/守护类名即可**。 |
| `probe/build.bat` + 无 Gradle 构建说明 | `../y700-extend-cast/probe/build.bat` | [build.bat 永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/probe/build.bat) · [README §4 构建与部署 L252-L288](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L252-L288) | 无 Gradle 纯 javac 手写构建：源码目录、`R.java` 生成（aapt2）、`javac -encoding UTF-8`、`d8` 打 dex、`zipalign`、`apksigner` 签名；构建成功打印 `BUILD_OK`。本项目 v0.1 沿用同结构可保持几秒构建，便于 AI 快速迭代。 |

---

## 5. 调研结论与产品设计资产（为什么借鉴它们）

| 文档（本地相对路径） | GitHub 永久链接 / main 链接 | 核心结论与对新项目的指导意义 |
|---|---|---|
| `../y700-extend-cast/docs/扩展直出与插线帧率-调研测试交接.md` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E6%89%A9%E5%B1%95%E7%9B%B4%E5%87%BA%E4%B8%8E%E6%8F%92%E7%BA%BF%E5%B8%A7%E7%8E%87-%E8%B0%83%E7%A0%94%E6%B5%8B%E8%AF%95%E4%BA%A4%E6%8E%A5.md) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/docs/%E6%89%A9%E5%B1%95%E7%9B%B4%E5%87%BA%E4%B8%8E%E6%8F%92%E7%BA%BF%E5%B8%A7%E7%8E%87-%E8%B0%83%E7%A0%94%E6%B5%8B%E8%AF%95%E4%BA%A4%E6%8E%A5.md)（含 §11 Pull 模型收编说明） | ① 插线 4K60 崩帧根因闭环；② 方案 B（App 直接全屏跑物理外接屏 + 抓帧回显平板）实测参数（抓帧 4~6ms、延迟快态 p50 ~39ms）；③ §11 记录 Pull 模型收编与 50 轮压测结果。**指导新项目**：明确什么场景用原生直出、什么场景才开抓帧回显，不要混为一谈。 |
| `../y700-extend-cast/docs/双屏投送设计-v1.md` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E5%8F%8C%E5%B1%8F%E6%8A%95%E9%80%81%E8%AE%BE%E8%AE%A1-v1.md) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/docs/%E5%8F%8C%E5%B1%8F%E6%8A%95%E9%80%81%E8%AE%BE%E8%AE%A1-v1.md) | S1（已连接空闲）/ S2（投放中）状态语义、ZUI 双屏桌面结构调研（`NormalLauncher` + `SecondaryDisplayLauncher`，Dock 共享 `container=-101`、工作区 `-100` 独立）、L0→L3 取代 ZUI 桌面路线思考。**注意本项目用户最新决策已超越该稿的 L0**：用户现在直接选择做独立默认桌面 App 替代联想桌面（相当于直接奔 L1+ 的正统路线），但 S1/S2 的交互分工和「外屏监视器」交互仍可借鉴。 |
| `../y700-extend-cast/README-交接.md` §9（[L383 起](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L383)，Taskbar 结论 [L411](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L411)）与 §7（[坑位清单](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md#L356)） | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/README-%E4%BA%A4%E6%8E%A5.md) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/README-%E4%BA%A4%E6%8E%A5.md) | **Taskbar 10 类实测无效方法清单**（`policy_control` 两种、5 个 WMS 接口、App/守护两种透明覆盖窗 hide、`statusbar` toggleTaskbar、`csdk` disallow/putSettingsValue、Settings 各键、桌面 SharedPreferences XML 改值重启桌面、`persist.zuk.shownavbar` 属性、`TestInformationProvider`）——以后**不要再花时间重试这些路径**。新项目结论是用替代默认 HOME 的方式让 ZUI 桌面不当值，从源头消除 `Taskbar_dp`。§7 还有输入法、PiP、overlay、同步注入 5 秒阻塞等 14+ 条通用坑。 |
| `../y700-extend-cast/docs/息屏挂机调研-交接.md` | [永久版](https://github.com/zhiyuedaren/y700-extend-cast/blob/42b639870ccd9ae21a6e4fea302156ada256db04/docs/%E6%81%AF%E5%B1%8F%E6%8C%82%E6%9C%BA%E8%B0%83%E7%A0%94-%E4%BA%A4%E6%8E%A5.md) · [main](https://github.com/zhiyuedaren/y700-extend-cast/blob/main/docs/%E6%81%AF%E5%B1%8F%E6%8C%82%E6%9C%BA%E8%B0%83%E7%A0%94-%E4%BA%A4%E6%8E%A5.md) | 息屏挂机（内屏灭、外屏继续播）ZUI 厂商策略与纯 App 软件假息屏对比。**仅作后备参考**：如果未来新桌面要支持「插着显示器看片时平板内屏熄灭省电」，优先用纯 App 窗口亮度/遮挡层方案，避免重蹈系统 HangUp 插线闪黑坑。当前 v0.1~v0.3 暂不实现。 |

---

## 6. 2026-12-24 在本机 ZUXOS 实测到的系统底层事实（替换桌面必读）

以下结论来自对真机 `192.168.124.9:5555` 的**纯只读检查**（未改系统设置），未来接手者换 ROM/系统升级后可用括号内只读命令复核：

1. **当前 HOME Role 与主屏桌面**
   - `cmd role get-role-holders android.app.role.HOME` → `com.zui.launcher`。
   - `pm resolve-activity -a android.intent.action.MAIN -c android.intent.category.HOME` → 默认项 `com.zui.launcher/.drawer.NormalLauncher`（`isDefault=true`）。
2. **外接屏桌面走 `SECONDARY_HOME`，本机有 3 个候选且未指定默认**
   - `pm query-activities -a android.intent.action.MAIN -c android.intent.category.SECONDARY_HOME` 实测返回 3 个（均 `isDefault=true` 同优先级并列，故 `pm resolve-activity` 落到 `com.zui.resolver.ResolverActivity` 选择器）：
     1. `com.zui.desktoplauncher/.workmode.WorkLauncher`（包 `com.zui.desktoplauncher`）
     2. `com.zui.desktoplauncher/.secondarydisplay.SecondaryDisplayLauncher`（包 `com.zui.desktoplauncher`）
     3. `com.zui.launcher/.secondarydisplay.SecondaryDisplayLauncher`（包 `com.zui.launcher`）
   - 因此**只把 `android.app.role.HOME` 设为我的新 App，不等于外接屏 HOME 会换成新 App**：外接屏 HOME 还受 `SECONDARY_HOME` 默认解析和联想 `ov_desktop_service` 调度影响。
3. **外接屏白条 Dock 与状态栏的属主（`dumpsys window windows` 的 `package=` / `mOwnerUid` 实测）**
   - `Taskbar_dp`（外屏底部白色 Dock）：`package=com.zui.launcher`，`mOwnerUid=10075`，与主屏 `Taskbar` 同进程（pid 764）。
   - `StatusBar141`（外屏顶部状态栏）和主屏 `StatusBar`：`package=com.android.systemui`，`mOwnerUid=10175`。属于系统 SystemUI 窗口，换桌面不会让它消失（高度约 52px）。
4. **导航方式**
   - `settings get secure navigation_mode` → **`2`（全面屏手势导航）**（0=三键，1=两键，2=手势）。ZUI 手势依赖联想桌面进程的 Quickstep `TouchInteractionService`。设为默认桌面第一优先级就是验证该手势在自家桌面下是否还能用。
5. **ZUI PC 模式与多窗口特性**
   - 外接屏任务默认可能开成 `mode=freeform` 小窗（如实测 Via 浏览器 `mark.via`、相册 `com.zui.gallery` 任务 bounds 为 freeform），单屏手机 App（如夸克）锁竖屏时由系统窗口内 letterbox（左右留黑边）。
   - ZUI `ZuiDesktop` 日志中存在拦截/管理部分应用在外屏启动的行为，遇到启动落点异常先看 `logcat | grep -i -E "ZuiDesktop|ActivityTaskManager"`。
