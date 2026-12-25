# 外屏画面回显（平板监视器）UI / 交互设计 v0.1（评审稿，未动工程代码）

- 日期：2026-12-25
- 需求定位：把已验证的 **Pull 拉取式抓帧回显**模块接入 `y700-desk`（新 desk 独立闭环；老项目 `y700-extend-cast` 仅作源码与结论参考，后续不再运行，**完全不迁就老进程、老 `y700vd` 服务名、老包名或老 FIFO**）。
- 回显来源：**昨天实验成功的物理外接屏直抓 + Pull 回显模块**，即 `ScreenCaptureSource.captureOnce` + Binder `code 10` + `ExtPreviewClient` + `ExtPreviewSession`（App 自己进程 `Surface.lockHardwareCanvas()` 画到自己的 `SurfaceView`）。
- 明确**不用**：
  - `Mirror.java` / 受信任虚拟屏（`createVd`、Binder code 1）那套 VD 二次合成镜像方案；
  - `CapPreview.java` 守护侧跨进程画 App Surface 的旧模型（会把 root 守护带崩 SIGABRT）。
- 浏览版设计稿：`ui/monitor.html`（单文件自包含 HTML，含全部 6 个画板 + 规格对照 + 键位触控 + 技术路线 + 待确认点）。
- 静态 PNG（均为 1520×952 横屏平板设计画布）：
  - `ui/15_monitor_entry_light.png`：入口弹窗改造（浅色、遥控焦点态）
  - `ui/16_monitor_small_light.png`：小窗预览（浅色、触屏态无焦点框/键帽条）
  - `ui/17_monitor_full_touch.png`：全屏预览 · 触屏直控态
  - `ui/18_monitor_full_remote_dark.png`：全屏预览 · 遥控器本机工具栏态（深色 `#5EA2FF`）
  - `ui/19_monitor_secure.png`：`FLAG_SECURE` 受保护画面占位
  - `ui/20_monitor_unplugged.png`：未连接入口置灰 / 预览中途拔线自动兜底

---

## 1. 入口设计：放进首页右上角「外接显示器」点击结果里

- 现状：首页右上角「外接显示器」卡片（`K_HERO`，hit key `"hero"`，`ex = 1520 - 48 - 344 = 1128`、`ey = 104`、`344×132`）在 `DeskView` 普通点击分支里设置 `popup = POP_MODE`，打开「输出模式与显示参数」弹窗（`drawModePopup`）。
- 改造（最小侵入）：保持点击卡片 → `popup = POP_MODE` 不变，只改 `drawModePopup` 的布局与 `handleModePopup` 的命中类型：
  - 弹窗宽度仍 `min(1120, dw - 48)`（横屏 1120），高度由 `670` 改为 **`716`**（横屏上下各留 `118px`，不遮底栏）；弹窗标题改为「外接显示器」（若希望保留原标题「输出模式与显示参数」也只是文案一行）。
  - **顶部新增高亮区块「外屏画面回显（平板监视器）」**（内偏移 `left=40, top=108, w=1040, h=172`）：
    - 左侧：图标 + 标题 + 说明「把外接屏实时画面抓回平板显示，外屏 App 原生运行不变」+ 两枚胶囊标签 `Pull 拉帧回显 · ≤60fps`、`原生直出不受影响`。
    - 右侧两个动作按钮（建议新增点击类型 `K_MONITOR_SMALL` / `K_MONITOR_FULL`，或 `m:small` / `m:full` 区分于原有 `m:0..2` 模式切换键）：
      - **小窗预览**（白底蓝框次级按钮）：「首页悬浮边看边用」
      - **全屏预览**（`#2B6BFF` 实心主按钮）：「全屏回显 · 触屏直控」
  - 下方保留原有三块不动：输出模式三卡（日用 / 镜像 / 扩展）、有线投屏直控（声音 / 方位 / 分辨率）、底部入口行（默认桌面 / 更多设置 / 关闭）。
  - **未连接外屏时**：顶部两个回显按钮置灰并标注「连接外屏后可用」，副标题变为「未连接外接显示器」，原有 `m:1`/`m:2` 点击仍会 toast 外屏未连接。新增按钮进弹窗 `lastHits` 与焦点体系，保证遥控器方向键/OK 可直达。
  - 小窗预览运行期间，若再次打开本弹窗，可在顶部区块按钮文案上做状态提示（如「小窗预览中 · 点按回到小窗 / 放大全屏」）；小窗开启期间右上角卡片副文案显示绿点「小窗预览中 · 点击管理」。

## 2. 小窗预览（首页悬浮、边用边看）

- 默认位置与尺寸：右侧悬浮，外框 `556×390` 左右（图中 `left=916, top=238`，右缘 `1472` 与「外接显示器」卡片右缘对齐），圆角 24、白玻璃底、蓝色细描边与深投影。
- 结构：
  - **头部 46px**：左侧拖动把手 + 绿色呼吸圆点 +「外接屏 · 实时预览」；右侧 `59.8 fps` + 蓝色胶囊按钮「⤢ 全屏」+ 方形图标钮「暂停 / 继续」+「✕ 关闭小窗」。
  - **视频区**：宽 `540`、高 `304`（16:9），内嵌直角 `SurfaceView`（四周 8px 白边遮边，规避部分机型 `SurfaceView` 圆角裁切失效问题），设 `setZOrderMediaOverlay(true)` 保证在桌面 `DeskView` 之上绘制。
  - **底部说明栏 40px**：左 `ⓘ 小窗仅预览 · 双击画面或点「全屏」进入触屏操控`，右 `1280×720` 实际回显分辨率。
- 交互规则：
  - **小窗只做回显，不注入触摸**：点画面、拖动小窗只作用于本机窗口，避免小画面误触外屏。
  - **双击画面**或点击头部「全屏」→ 进入全屏预览。
  - 按住头部空白处（或把手）拖动换位置，松手记忆在 `Store`（仅存比例坐标，横竖屏旋转时按当前画布边界 clamp 并复位偏移）。
  - 头部「暂停」：调用 `session.setPaused(true)` 仅停平板抓帧 worker，**外屏 App 继续正常播放**；再点恢复。
  - 头部「✕」：彻底停止小窗抓帧会话并移除悬浮容器，外屏应用不关闭。
  - 小窗显示时不加全屏遮罩、不抢 `DeskView` 触控；下层未遮挡的常用应用、Dock、分类胶囊照常可用。小窗头部三个按钮同时作为普通 `Hit` 加入 `lastHits`，支持遥控/手柄方向键聚焦 + OK 触发。
  - 触屏操作期间遵循硬规范：无焦点框、不显示遥控器/手柄键帽提示条；下次手柄/遥控按键恢复提示条。

## 3. 全屏预览（手指直控外接屏）

- 承载方式建议：独立全屏 `MonitorActivity`，**只跑在平板 `display 0`**（用主屏 `Context` 启动或显式 `ActivityOptions.setLaunchDisplayId(0)`），`taskAffinity="com.y700.desk.monitor"`、`excludeFromRecents="true"`、`launchMode="singleTask"`、纯黑背景、隐藏系统状态栏（复用 `MainActivity.applyImmersive` 的 `WindowInsetsController` 方式）并加 `FLAG_KEEP_SCREEN_ON`（本机系统息屏超时为 60s，不加这个看外屏一分钟会自动灭屏；退出时清除 flag，不改系统超时设置）。
- 画面几何：16:9 外屏画面在 `1520×952` 画布上按宽撑满为 `1520×855` 垂直居中（`top≈48.5`），**上下各留约 48.5px 黑边**（letterbox），黑边与本机浮钮区域**绝不向外屏注入触摸**。
- 全屏触屏直控态（默认进入，见 `17`）：
  - 画面左上小胶囊：绿点「外屏实时画面 2560×1440 · 59.8 fps」（半透明深底，非触控注入区，点按无操作或双击切换显隐，建议点击切换状态胶囊显隐，保持简单：仅作状态显示，触控忽略）。
  - 画面右上「本机按钮」胶囊：标注「本机按钮」+「缩为小窗」+ 蓝底「退出全屏」。
  - 底部黑边内一行触控说明（**无键帽徽章**）：`☝ 手指点按 / 滑动直接操控外屏 | 上下黑边与右上角本机按钮不传给外屏 | 短按房子键回平板桌面`。
  - 触点映射：复用 `ExtPreviewSession.mapToExt` + `insidePicture`；`targetExtId` 每次动态枚举（当前 HDMI 为 displayId=153 等，绝不写死）。
- 全屏遥控 / 手柄态（见 `18`，非 `touchMode` 时）：
  - 工具栏收起时：方向键 / OK 默认发给外屏 App（看外屏 B 站可直接上下选集、OK 暂停）。
  - 短按 `≡`（或手柄指定键，见待确认 3）呼出底部本机工具栏（4 个按钮，各带副标题）：
    1. **缩为小窗**（保留画面继续看）
    2. **外屏返回**（向目标 `extDisplayId` 定向注入 `KEYCODE_BACK`）
    3. **暂停画面**（外屏继续正常播放，仅停本机拉流）
    4. **退出全屏**（停止抓帧回平板桌面，焦点默认落此项或「缩为小窗」）
  - 工具栏展开时显示蓝色焦点框与对应输入设备的键帽提示条（遥控器只画 OK / ≡ / 方向 / 弯箭头，不画 ABXY；手柄画 ABXY）。手指一触屏立即切回 `touchMode` 隐藏工具栏焦点与键帽（工具栏可设为触屏后也保留可点按钮或自动收起，建议触屏时收起本机工具栏，统一走右上角常驻小胶囊，更简洁）。

## 4. 边界状态

- **`FLAG_SECURE` 保护内容（见 `19`）**：`ExtPreviewSession.secure == true` 时，在 `SurfaceView` 上方盖不透明深色层，画锁图标 +「外屏正在显示受保护内容」+ 原因说明，明确「不破解系统安全限制、切回普通画面自动恢复、外屏声音与播放不受影响」。右上角本机按钮始终可用，不会把用户困住。
- **拔线 / 未连接（见 `20`）**：
  - `ModeController` 已有的 `DisplayManager.DisplayListener` 检测到 `extDisplayId < 0` 时，立即停止抓帧会话（先锁内置空 Surface 再 join worker）、发 `ACTION_CANCEL` 清理未完成触点、关闭小窗并 `finish` 全屏 `MonitorActivity` 回平板桌面，弹 Toast「外接显示器已断开，已停止抓帧并退出全屏预览」。
  - 弹窗入口在未连接时置灰（见第 1 节）。

## 5. 触控与输入路由细则

- **多指 `MotionEvent` 构造要点**（来自老项目实测结论，直接搬进新 desk 的守护触摸方法）：
  - `deviceId = -1`：**必须保留**，否则 Via 等 WebView 把来源当外接鼠标而忽略拖拽 MOVE；
  - `source = InputDevice.SOURCE_TOUCHSCREEN`；
  - 反射 `ev.setDisplayId(targetDisplayId)`，让系统直接把事件派发到对应外接屏窗口；
  - 使用 `InputManagerGlobal.getInstance().injectInputEvent(ev, mode)`（与 `HomeKeyDaemon` 一致，不用已废弃的 `InputManager.getInstance()`）；
  - 采用已验证的 `tprof=2`（A2 画像）策略：MOVE 异步注入（mode 1）+ `eventTime` 取当前注入时刻，避免同步注入阻塞最多 5s 以及管线积压导致「触摸事件太旧」不跟手。
- **同一手势锁定同一目标屏**：`ACTION_DOWN` 时记录本次手势的 `targetExtId`，后续 MOVE / UP / CANCEL 固定发给它；手势未结束时若拔线或 displayId 改变，先向旧屏补发 `ACTION_CANCEL` 再停止/切换会话。
- **目标坐标宽高**：`mapToExt` 的 `extW/extH` 取目标 display 的逻辑尺寸（`Display.getRealSize` / `DisplayInfo`，当前 2560×1440 与抓帧像素一致；若日后外屏开了非 1:1 缩放再按逻辑尺寸换算）。
- **遥控器与 `HomeKeyDaemon` 的关系**：
  - `HomeKeyDaemon` 目前 grab 物理遥控器节点并 `inject` 到 `resolveControlTargetDisplayId()`（按 `control_ext`）。全屏监视器在平板 `display 0` 上，若工具栏收起时希望方向/OK 一定发给被观看的 `extDisplayId`，可在 `HomeKeyDaemon` 里读一个小开关（如 `SharedPreferences` 的 `monitor_full_active`）把方向/OK 的 `setDisplayId` 指向当前预览的 `extDisplayId`；或者由 `MonitorActivity` 与守护约定一个本地广播同步目标屏 id（推荐后者，避免频繁读 prefs 文件）。这一点在确认第 2、3 个交互问题后落地。
  - **房子键短按联动**：`HomeKeyDaemon` 短按房子已广播 `com.y700.desk.action.HOME_RESET` 并拉起 `MainActivity`；在 `HomeKeyReceiver` 处理 `HOME_RESET` 处增加 `MonitorActivity.finishIfOpen()`（与 `TaskbarActivity.dismissIfOpen()` 完全同款写法），保证按房子回平板桌面时全屏预览关闭、抓帧停止。
  - **菜单键长按切 `control_ext`**：预览全屏打开时若用户长按 `≡`（守护 520ms 长按目前会直接切 `control_ext`），建议全屏预览期间临时禁用长按 `≡` 切操控权或改为只开关本机工具栏，避免看着外屏时全局 `control_ext` 被翻转而影响其它屏（具体可在实现时与 `control_ext` 开关逻辑一起核对）。

## 6. 技术架构：新 desk 独立闭环（不跑老进程、不依赖老包）

### 6.1 复用源码清单（复制精简进 `com.y700.desk`，去掉 `Bridge`/FIFO/老包依赖）

按 AGENTS §1 规则，文件头注明出处（老仓库固定 SHA `42b639870ccd9ae21a6e4fea302156ada256db04`）：

1. `ScreenCaptureSource.java`（源自 `probe/.../ScreenCaptureSource.java`）：root 侧 `SurfaceFlingerAIDL`（`transact(7)` 拿物理屏 token）+ `ScreenCapture.captureDisplay` 反射抓帧，token/args 缓存与异常自动重建一次，返回 `HardwareBuffer + ColorSpace + secure + capMs`，默认尺寸 `min(源, 3040×1710)` 偶数对齐。
2. `ExtPreviewSession.java`（源自 `probe/.../ExtPreviewSession.java`）：App 侧 `SurfaceHolder.Callback2` 管理、`HandlerThread` 拉帧循环、`lockHardwareCanvas` 本进程绘制、绝对 deadline 节流防 49fps 漂移、`surfaceLock` 先置 null 再 `join(2000)` 防泄漏、worker 内绘制（主线程不碰 Surface）、`secure` 回调与 `mapToExt/insidePicture`。
   - 原文件里直接依赖 `ExtPreviewClient`（抓帧客户端）与 `Bridge.sendAsync`（FIFO 触摸）：复制时把这两个依赖抽象为极简接口（如 `FrameSource` 回调 + `TouchSink` 回调），由我们自己的新客户端实现，**不引入 `Bridge` / FIFO**。
3. `ExtPreviewClient` 的 Parcel 读写格式：沿用其 `data.writeInterfaceToken(...)` → 参数顺序，在自家 Binder 中保持 `code 10` 及相同 reply 布局（`writeNoException` 后依次 `err, csName, secure, capMs, writeInt(hasHb)` + `HardwareBuffer.writeToParcel`），即可原封不动复用 `ExtPreviewClient.next()` 的解析代码（只需把接口 token 字符串改成我们自己的，比如 `"y700desk_mon"`，或者 `enforceInterface` 保持一致自定义字符串即可）。

### 6.2 新 root 守护 `MonitorDaemon`（自研，但抓帧与触摸核心代码源自已验证模块）

- 启动方式：仿照本仓库现有 `HomeKeyMonitor` —— 把 `MonitorDaemon` 编译进 APK 的 `classes.dex`，App 在开启回显时（或常驻）通过 root `su 0 -c "CLASSPATH=<sourceDir> setsid nohup app_process /system/bin com.y700.desk.MonitorDaemon ... &"` 拉起；用 `/data/local/tmp/.y700_desk_mon.lock` **原子 `mkdir` 锁**防多实例；按 APK `sourceDir.lastModified()` stamp 升级自动替换旧进程。
- 职责单一：**只提供抓帧与触摸/按键注入 Binder**，不 grab 遥控器输入节点（遥控器继续由现有 `HomeKeyDaemon` 独占负责，两者互不冲突）。
- Binder 形态与交接：
  - 在守护进程里 `new Binder()` 匿名子类重写 `onTransact`，**不调用 `ServiceManager.addService`**（因此根本没有「与老 `y700vd` 服务名冲突」或 SELinux `getService` 权限问题，也完全不依赖老进程在不在）。
  - 交接方式沿用已验证的广播 `Bundle.putBinder`：守护拿到系统 `Context` 后 `sendBroadcast`：action = `"com.y700.desk.HANDOVER"`，`setPackage("com.y700.desk")`，`extras.putBinder("binder", localBinder)`；App 侧新增一个 `MonitorBinderReceiver`（参照 `VdReceiver.java`：`getBundleExtra("b").getBinder("binder")`）收到后调用 `ExtPreviewClient.attach(binder)` 唤醒等待中的抓帧 worker。若守护退出，Binder `linkToDeath` 触发 App 重连或下次开启时重新拉起守护。
- Binder `code` 定义：
  - `10`：抓一帧 `getFrame(displayId, capW, capH)`（同步，App 在自己的 worker 线程调用，内部 `clearCallingIdentity` 到 root 执行 `captureOnce`）；
  - `20`（oneway）：触摸注入 `injectTouch(targetDisplayId, action, actionIndex, downTime, n, xs[], ys[], ids[])`（多指 `MotionEvent` 构造 + `setDisplayId(targetDisplayId)` + `deviceId=-1` + `InputManagerGlobal.injectInputEvent`）；
  - `21`：按键注入到指定屏 `injectKey(targetDisplayId, keyCode)`（给「外屏返回」等按钮使用）。
- 不需要时如何关停：小窗与全屏都关闭后，App 发一个 `transact 99`（或守护内 5 分钟无 `code 10` 拉帧自动退出）释放守护进程；通常让它常驻空闲（0 拉帧请求时线程挂起在 Binder 池，CPU≈0）体验更好，随 APK 升级自动换血。

### 6.3 小窗与全屏在 App 侧的结构与切换

- `MainActivity` 启动时根布局由直接 `setContentView(view)` 改为 `FrameLayout root`：先 `root.addView(view)`（原 `DeskView` 全屏），小窗开启时再 `root.addView(smallMonitorContainer)`；`onResume/onPause` 同时通知小窗会话 `setPaused` / `resume`（后台不抓帧）。
- 小窗 `smallMonitorContainer` 内放标题栏 View + `SurfaceView` + 底部说明栏（普通 View 叠加在 `setZOrderMediaOverlay(true)` 的 `SurfaceView` 上方是 Android 标准可行做法）。
- 小窗与全屏切换：**同一时刻只存在一路抓帧会话**（避免两路 60fps 拉帧/绘制翻倍开销与 GPU 抢占）。小窗 → 全屏：停并 `release` 小窗会话 → 隐藏小窗容器 → 启动 `MonitorActivity`（其内部新建 `ExtPreviewSession` 绑自己的全屏 `SurfaceView`）；全屏「缩为小窗」：`finish` 全屏页并在 `MainActivity` 重新挂起小窗会话。每次切换耗时在百毫秒级（`SurfaceView` 创建即出帧）。

## 7. 待确认点（用户拍板后即可进入编码）

1. **小窗是否完全只看？** 当前设计小窗不注入触摸（双击画面或点「全屏」进全屏触屏），位置可拖动记忆。是否认可，还是希望小窗内也能直接点外屏？
2. **全屏下物理「返回」键优先给谁？**
   - 方案 A（稿内默认）：工具栏收起时「返回」定向发给外屏 App（方便退出外屏视频全屏等）；工具栏展开时「返回」收起工具栏；退出监视器用「退出全屏」按钮或短按房子键。
   - 方案 B：「返回」优先退出全屏回小窗/桌面（退出监视器直观，但看外屏视频时不能直接用返回键退出视频全屏，要走工具栏「外屏返回」）。
3. **全屏手柄呼出本机工具栏用哪个键？** 若手柄方向/A 默认发给外屏，工具栏快捷键建议用 `Start`（`Select` 现承担切换平板/外屏操控权，全屏内容易混淆）。另外全屏预览期间是否禁用「长按 ≡ 切 `control_ext`」避免干扰？
4. **全屏工具栏要不要加「关闭外屏当前 App」？** 当前刻意不加（退出/拔线都不关外屏 App；要关可用长按房子键呼出已有任务栏关闭）。如需直达，可加第 5 个按钮并带二次确认。
