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

## 7. 首版用户拍板结论与首版真机验证（历史记录，最新交互以 §8 为准）

### 7.1 用户拍板 4 点（已落实到代码）
1. **小窗只看、不控外屏**：小窗不注入触摸；可拖动标题栏换位并记忆位置（`sm_cx_frac`/`sm_cy_frac`），双击视频区或点标题栏「全屏」进入全屏预览；右上「×」直接关闭小窗释放拉流会话。
2. **全屏下操控权给到外屏（方案 A）**：
   - 工具栏收起（`monitor_toolbar=false`）时：平板手指触控（含多指）直接映射注入外屏；物理遥控器/手柄的「返回」「方向」「OK」经 `HomeKeyDaemon` 按 `monitor_full` prefs 定向发到被监视外屏（`monitor_ext_id`）。
   - 工具栏展开（`monitor_toolbar=true`）时：方向键/OK 作用于平板本机工具栏 4 按钮（「缩为小窗 / 外屏返回 / 暂停画面(继续画面) / 退出全屏」），「返回」或 `≡` 收起工具栏。
   - 退出全屏：点右上「退出全屏」或工具栏「退出全屏」，或实体短按房子键（`102`）回平板桌面。
3. **全屏呼出本机工具栏默认键位（先做一版试手感）**：
   - 实体小米遥控器 `≡`（内核 `KEY_COMPOSE=127`）：监视全屏期间，`HomeKeyDaemon` **暂停长按≡切 `control_ext`**，改为短按与长按都在松手时向 display 0 的 `MonitorActivity` 发一次 `KEYCODE_MENU`，呼出/收起本机工具栏（退出监视器自动恢复原长按切控制权逻辑）。
   - 手柄：工具栏收起时按 `Start`/`Select` 或 `≡` 呼出本机工具栏（`MonitorActivity.dispatchKeyEvent` 内处理）。
   - 全屏下 **不修改 `control_ext` 原值**，退出全屏后双屏日常操控归属保持原样。
4. **暂不加「关闭外屏当前 App」按钮**：退出、缩窗、拔线、切小窗均 **不 force-stop、不 removeTask 外屏 App**；外屏当前应用自然留在原屏继续运行（要关 App 可用长按房子键呼出已有任务栏）。

### 7.2 最终实现结构与验证数据
- **独立 root 守护 `MonitorDaemon`**（锁/PID/stamp：`/data/local/tmp/.y700_desk_mon.{lock,pid,stamp}`）：不注册 `ServiceManager` 名、不 grab 输入节点（与 `HomeKeyDaemon` 和老项目进程互不干扰）。App 启动/需要时由 `MonitorBridge` 按 stamp 自动拉起，守护通过广播 `com.y700.desk.HANDOVER`（`setPackage("com.y700.desk")`）把本地 Binder 交给 `MonitorBinderReceiver` → `MonitorClient`（每 3s 重发，支持 `PING_MON_DAEMON` 立即握手）。Binder 接口：10=抓帧（`ScreenCaptureSource.captureOnce` 直抓物理外屏 `HardwareBuffer`）、20=同步多点触控注入（同线程 DOWN/MOVE/UP、`MotionEvent.setDisplayId(extId)`）、21=定向按键注入、22=存活探测。
- **拉流与绘制**：`ExtPreviewSession`（源自老项目同名类精简）在 App 自己进程里用 `Surface.lockHardwareCanvas` 画自己的 `SurfaceView`（严格遵守守护不画 App Surface 红线）。小窗（`SmallMonitorView` 内嵌于 `MainActivity` 的 `FrameLayout` 根容器）与全屏（`MonitorActivity`）**同一时刻只跑一路会话**；两者切换用 `wantSmallOnReturn` 静态标志 + `MainActivity.onResume` 消费后 180ms 自动重开小窗。
- **安全与生命周期**：小窗和全屏会话均保留 `FLAG_SECURE` 检测与深色安全占位遮罩；小窗每秒自检外屏断开自动关闭；`MainActivity.onPause` 暂停拉流；`HomeKeyDaemon` 通过 `y700desk.xml` 的 `monitor_full`/`monitor_toolbar`/`monitor_ext_id` 三个键（`commit()` 同步落盘）路由实体按键；`tickBadges` 右上角遥控角标在工具栏打开时隐藏，工具栏收起且遥控器激活时显示在外屏。
- **真机实测（2026-12-25，HDMI `displayId=153` 2560×1440@120Hz，内置屏 `3040×1904`）**：
  - 入口弹窗新增蓝卡「外接画面回显（平板监视器）」+「小窗预览 / 全屏预览」两按钮，排版与焦点默认项正常。
  - 小窗预览稳定 **30~31 fps（1280×720，抓帧约 3.9ms）**，画面贴合卡片无黑边；全屏 `MonitorActivity` **2560×1440 @ 60.3 fps（抓帧 4.5ms / 绘制 5.8ms）**，画面与外屏物理屏逐像素一致。
  - 从平板全屏画面点外屏「图库」，外屏焦点 App 真实切到 `com.zui.gallery`；工具栏「外屏返回」让外屏图库退回桌面而平板 `MonitorActivity` 保持前台。
  - 实体小米遥控器节点 `sendevent` 端到端验证：短按/长按 `≡` 呼出本机工具栏且 `control_ext` 不变；工具栏内方向右键移动焦点框到「外屏返回」；返回键只收起工具栏；短按房子键关闭 `MonitorActivity` 并回 display 0 平板桌面。全屏点「缩为小窗」自动回主屏并恢复 31fps 悬浮小窗；小窗「×」关闭后主屏与小窗会话干净释放。

---

## 8. v0.2 迭代（2026-12-25 用户第二轮 4 点反馈，已实现并真机验证通过）

### 8.1 用户反馈与最终落地口径
1. **预览小窗：支持无极调整大小，且悬浮于所有 App 之上**
   - **全局悬浮实现（`TYPE_ACCESSIBILITY_OVERLAY`）**：`SYSTEM_ALERT_WINDOW` 被 ZUI 强制重置为 `default`（实测 root 写 `appops set ... allow` 后 3s 被改回 `default`），独立 `app_process` 加 WindowSession 也会报 `Unknown pid`。因此改用本项目已声明的 `DeskA11yService`：开启无障碍服务后由服务上下文获取 `WindowManager`，以 `type=TYPE_ACCESSIBILITY_OVERLAY` 添加根 View `SmallMonitorView`（实测 `appop=CREATE_ACCESSIBILITY_OVERLAY`、`mBaseLayer=311000`，高于普通 App 主窗口与 StatusBar）。
   - 窗口 flags 为 `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL | FLAG_LAYOUT_IN_SCREEN | FLAG_HARDWARE_ACCELERATED`：不抢键盘/遥控焦点、不触发 ZUI 焦点变暗遮罩，窗口外触摸穿透给下层 App（实测压在 Via 浏览器上方时 Via 正常显示与交互，小窗持续 `30 fps` 拉流不因主屏 `MainActivity.onPause` 暂停）。
   - 开启路径：用户开启无障碍服务一次即可；代码内 `DeskA11yService.ensureOverlayService` 在检测到未连接时自动用 root 写 `enabled_accessibility_services`（保留已有服务用 `:` 拼接）与 `accessibility_enabled=1` 并最多等待 5s。
   - **无极连续缩放**：右下角绘制三道斜线缩放把手与 58×58 热区，按住拖动时按源宽高比 `srcH/srcW` 连续计算新宽 `nw` 与新高度 `h = 46s + (w-16s)*srcH/srcW + 40s`，直接 `wm.updateViewLayout` 实时改变窗口尺寸（最小宽 `270*chromeBaseS`≈540px，最大不超过屏幕 88% 及屏幕右下边界；所有按钮和字号随 `chromeScale(w)` 平滑缩放，窄窗自动省略非必要标题后缀防重叠）。拖拽位移全部使用 `getRawX()/getRawY()` 消除窗口自移反馈抖动。
   - **松手后抓帧分辨率对齐**：拖动过程不改抓帧尺寸保证零卡顿，松手（或 `ACTION_CANCEL`）后延迟 120ms 按当前视频区物理像素宽重算抓帧宽 `clamp(videoW, 1280, srcW)`（源宽小于 1280 时用源宽），高度按比例偶数对齐，调一次 `session.setSource` 更新拉流，底部标签同步显示如 `1880×1058`。位置与宽度记忆在 `sm_cx_frac`、`sm_cy_frac`、`sm_w_px`。
   - 头部空白处拖动移位并 clamp 在屏幕内；双击视频区或点「全屏」进全屏；「暂停」「关闭」按钮保留原语义（小窗仍只看、不注入外屏触摸）。

2. **极简全屏：全屏即只有一面扩展屏，主屏当前不存在**
   - `MonitorActivity` 移除底部 4 钮本机工具栏、「本机按钮 / 缩为小窗」胶囊、左上状态胶囊与底部提示条，**全屏只画右上角一个蓝色「退出全屏」胶囊**（连 `FLAG_SECURE` 安全占位遮罩也画在其下方，确保任何画面下都能点退出）。
   - **触屏**：除「退出全屏」按钮外的所有触点（含多指）全部映射注入外屏 `extId`（16:9 上下黑边内触点也 clamp 到画面边缘转发，无触控死角）；`onBackPressed` 也向 `extId` 注入 BACK，不按返回键退出本机全屏。
   - **实体小米遥控器（`HomeKeyDaemon` grab 独占路由，`monitor_full=true` 期间）**：
     - 方向（103/108/105/106）、OK（28）、返回（158）全部由 `resolveKeyTargetDisplayId()` 直接发往 `monitorExtId()`（被监视外屏）。同时全屏期间 `control_ext` 会被同步置为 `true`（使外屏 `MainActivity` 焦点框、提示条与本地按键路由一致指向外屏），所有退出全屏路径再统一写回 `control_ext=false` 交还主屏（详见 §8.4）。
     - 短按 `≡`（<520ms 松手）：`KEYCODE_MENU` 注入 `monitorExtId()` 给外屏前台 App 弹自己的菜单。
     - **长按 `≡`（≥520ms，`MENU_LONG_MS`）**：守护本地计时触发，置 `menuLongFired=true` 并广播 `com.y700.desk.action.MON_FULL_EXIT_SMALL`，松手 UP 一并吞掉（外屏 App 收不到菜单键、不会弹自己的菜单，也不走原来的 `control_ext` 翻转分支）。`HomeKeyReceiver` 收到后执行 `MonitorActivity.exitFullToSmallAndHandControl`：
       1. `control_ext=false` 立即 `.commit()` 落盘 + `ModeController.notifyAllMain()`（输入路由立刻交回平板主屏）；
       2. 清 `monitor_full=false` 并 `MonitorActivity.finish()`；
       3. 拉起平板主屏桌面到前台，并在 260ms 后调 `SmallMonitorView.openOverlay` 重新挂上**全局悬浮小窗**继续观看外屏画面（外屏 App 全程不被杀、不中断）。
     - 短按房子键（安全兜底）退出全屏回 display 0 主屏；长按房子键任务栏在全屏监视时开在 `monitorExtId()`；遥控蓝圆角标在 `remoteActive` 时显示在被控外屏右上角。
   - **手柄与直达 display 0 的按键**：`MonitorActivity.dispatchKeyEvent` 拦截除音量/电源/静音/系统 HOME 外的按键，通过守护 Binder **code 23**（支持指定 `action`、`downTime`、`repeatCount`）原样注入到 `extId`（手柄长按连发方向也能生效）；音量/电源保留系统全局。`MonitorActivity.onResume` 会调用 `SmallMonitorView.closeActive()` 确保全屏画面不叠小窗。

3. **全屏的分辨率和帧率设计（含是否遵守「以物理分辨率为界限」）**
   - **遵守了老版本试验的物理分辨率界限规则**。老仓调研文档《扩展直出与插线帧率-调研测试交接.md》定义的回显规则为：`min(投屏源分辨率, 平板物理屏 16:9 区域 3040×1710)`，源比上限小则按源原生分辨率抓、不放大，按上限缩放时等比且偶数对齐。
   - 当前全屏代码 `MonitorActivity` 调用 `session.setSource(extId, 0, 0, 60)`，`capW/capH` 传 `0,0` → 走守护 `ScreenCaptureSource.defaultCapSize`：以 `d.getMode().getPhysicalWidth()/Height()`（外屏源物理分辨率）为源，等比缩到 `MAX_CAP_W=3040`、`MAX_CAP_H=1710` 以内（代码常量实测即 `3040/1710`），只缩不放、偶数对齐。
   - 因此当前 2560×1440 外屏，全屏抓的就是 **2560×1440 原生分辨率**，帧率目标 **60fps**（`ExtPreviewSession` 按 `1e9/60` 节流循环拉帧，实测约 **60.3fps**，抓帧约 4.5ms、绘制约 5.8ms）；若未来接 4K 外屏，抓帧上限自动锁在 `3040×1710` 内而不会超抓 4K。画面在平板 3040×1904 物理屏上按 16:9 等比居中显示（上下各约 97px 黑边）。

4. **小屏的帧率和分辨率设计**
   - **帧率目标固定 30fps**（实测稳定 `30~31 fps`）：小窗定位是「挂在后台长期边看边用的预览」，30fps 相比 60fps 直接砍掉一半抓帧频率、Binder 硬件缓冲传输和 GPU 绘制开销，显著降低功耗与发热；如需高刷小窗后续可加 30/60 档位开关。
   - **默认/最小抓帧分辨率：720p（1280×720）下限**，且永不超过外屏源物理分辨率：`capW = clamp(当前视频区物理像素宽, 1280, srcW)`（若 `srcW < 1280` 则直接用 `srcW`），`capH` 按源宽高比等比算并取偶数。当前 2560×1440 外屏默认小窗即抓 `1280×720`。
   - **随无极缩放联动**：小窗默认物理宽度约 1112px（视频区约 1080px），默认抓 `1280×720` 由 GPU 微降采样到屏幕，文字清晰且开销低；用户把窗口拉大后松手，抓帧宽度自动升到视频区真实像素宽（例如窗口拉到 1912px 时升到 `1880×1058`），拉得再大也不超过源物理宽 `2560`；窗口缩小时抓帧下限仍保留 `1280` 保证小图清晰，最后由显示端缩放贴合。

### 8.2 v0.2 真机验收记录（2026-12-25）
- **小窗全局悬浮与缩放**：开启无障碍后小窗挂在 `TYPE_ACCESSIBILITY_OVERLAY` 层；在平板上启动 Via 浏览器后截图确认小窗完整压在 Via 页面与搜索框上方且 `30 fps` 不中断；右下角连续拖动放大宽度 `1112→1912`（对应 800px 拖动位移）窗口平滑变大，松手 120ms 后抓帧与标签变为 `1880×1058`；反方向缩到 `632×453` 窗口时标题、全屏、暂停、关闭按钮均无重叠，抓帧回落 `1280×720`。
- **极简全屏与输入路由**：全屏截图只有右上角一颗「退出全屏」胶囊。`sendevent` 模拟实体遥控器两次右键：外屏桌面焦点移动至「夸克网盘」、外屏出现遥控角标，平板 `MonitorActivity` 始终前台；平板触屏点画面中的外屏图库图标，外屏 `mFocusedApp` 变为 `com.zui.gallery`，平板仍停留全屏。
- **长按≡交还主屏留小窗**：`sendevent` 按住 `127` 持续 `0.75s` 后，`y700desk.xml` 中 `monitor_full=false`、`control_ext=false`；平板 display 0 回到 `MainActivity`，`Y700SmallMonitor` 窗口自动重新出现并以 `31 fps` 回显外屏图库，外屏 `com.zui.gallery` 保持运行未被关闭。
- **手柄/直达按键与退出按钮**：全屏下用 `input -d 0 keyevent KEYCODE_BACK`（绕过守护直达 `MonitorActivity.dispatchKeyEvent`）测试，`MonitorActivity` 未退出（BACK 已转发外屏）；点右上角「退出全屏」按钮（坐标按 3040×1904 物理屏映射）后 `MonitorActivity` 关闭、`monitor_full=false`、无残留小窗，回到平板主屏桌面。

### 8.3 v0.2.1 细节修正（2026-12-25 用户第三轮反馈，已真机验证）
1. **小窗去掉暂停按钮**：小窗不暂停、持续拉流，头部右侧只保留 `fps` 数值、蓝色「全屏」胶囊与「关闭 ×」（删除 `pauseRect`/`userPaused`/`applyPauseState`，`fullRect` 右移至 `w-140s..w-52s`、`fpsRight=w-150s` 保持间距）。
2. **全屏下短按小房子回「扩展屏的主屏」而非退回平板**：原实现 `HomeKeyDaemon.onHouseDown` 在 `monitor_full` 时硬编码目标 `displayId=0` 触发 `HOME_RESET` 里的 `MonitorActivity.dismissIfOpen()`，导致退回平板主屏。现改为全屏监视期间 `onHouseDown` 目标屏取 `monitorExtId()`：`am start --display <extId> ... MainActivity` + `HOME_RESET(displayId=extId)` 只把外屏桌面切到外屏前台并复位外屏主屏状态，外屏 `displayId != 0` 因此不会调用 `dismissIfOpen()`。平板 `MonitorActivity` 原实例继续前台全屏、`monitor_full` 保持 `true`、画面实时切到外屏桌面。
   - 真机实测（外屏 displayId=155）：全屏下先在外屏打开图库（外屏 `mFocusedApp=com.zui.gallery`），用 `sendevent /dev/input/event10` 短按房子键（102，0.1s）后：外屏 `mFocusedApp` 变为 `com.y700.desk/.MainActivity`，平板 `mFocusedApp` 仍为同一个 `MonitorActivity`（ActivityRecord 实例未变），prefs `monitor_full=true`；截屏确认全屏画面已显示外屏桌面，仅右上角保留「退出全屏」。

### 8.4 v0.2.2 全屏操控失效修复（2026-12-25 用户第四轮反馈，已真机验证）
- **现象**：全屏后右上角有蓝色遥控器圆图标（看似控制权已在外屏），但方向、OK、返回全部无效，只有长按 `≡` 能退出全屏。
- **根因**：蓝色圆图标由 `HomeKeyDaemon.tickBadges` 按 `monitor_full && remoteActive` 独立绘制，**与 `control_ext` 无关**，因此不代表桌面内部归属。而 v0.2/v0.2.1 原设计「全屏期间不改 `control_ext` 原值」：当进全屏前 `control_ext=false` 时：
  1. 守护把方向/OK/返回 `setDisplayId` 注入到外屏 `monitorExtId()` 的外屏 `MainActivity`；
  2. 但 `MainActivity.dispatchKeyEvent` → `dispatchToControlledTarget` → `resolveTargetInstance` 判断 `Store.controlExt` 为 false，又把动作二次转发给**被 `MonitorActivity` 盖在背后的平板桌面实例**执行；
  3. 同时 `DeskView.isControlledScreen()` 为 false，外屏不画焦点框，反而显示「手柄/遥控正在操控平板 · 长按≡切到外屏桌面」虚线胶囊；
  4. 长按 `≡` 在守护内部直接消费发广播，不经过上述桌面二次路由，所以唯独它有效。
- **修复（代码已落地）**：
  1. `MonitorActivity.commitMonitorState()` 写入 `control_ext=true`（`.commit()` 同步落盘，不调用 `toggleControlExt` 以免 `bringTaskToFront` 强行把外屏第三方 App 切回桌面）并调 `mc.notifyAllMain()`，保证全屏期间守护、`Store.controlExt`、外屏桌面焦点框与提示条完全一致指向外屏；`clearMonitorState()` 统一写 `monitor_full=false` 和 `control_ext=false` 并 `notifyAllMain()`，覆盖右上退出、长按≡、拔线退出等所有路径交还主屏。
  2. `MainActivity.dispatchToControlledTarget` 双保险：`monitor_full=true` 时忽略桌面内 `"handoff"` 翻转（由守护长按≡统一处理）；且 `displayId != Display.DEFAULT_DISPLAY` 的外屏实例收到导航动作时一律本地 `view.handleAction(action)` 执行，绝不按 `control_ext` 跨屏转发。
- **真机验证（初始 `control_ext=false`、外屏 displayId=156 前提）**：
  - 进入全屏后 prefs 变为 `monitor_full=true`、`control_ext=true`；`sendevent` 连按两次右键（106），回显画面里外屏桌面显示「手柄/遥控操控中 / ● 当前操控：外屏桌面」，蓝色焦点框落到外屏 Dock「全部应用」；
  - OK（28）打开外屏抽屉、BACK（158）关闭外屏抽屉，平板 `MonitorActivity` 全程前台不变；
  - 外屏前台切到第三方图库（`com.zui.gallery`）后注入方向/OK/BACK，BACK 将外屏图库退回外屏桌面（焦点框在外屏「夸克网盘」上可见），平板 `MonitorActivity` 与 `monitor_full=true` 保持不变；
  - 长按 `≡`（0.7s）后 `monitor_full=false`、`control_ext=false`，平板回到 `MainActivity` 主屏且 `TYPE_ACCESSIBILITY_OVERLAY`（`mBaseLayer=311000`）悬浮小窗自动重新挂出并以 30fps 拉流（蓝遥控角标回到平板右上角）；关闭小窗后无障碍服务保持正常开启。


## 9. 小窗预览静音（2026-12-26 v0.2.3 已上线）
- 抓帧守护只回传视频帧，外屏 App 声音实际走平板系统 `STREAM_MUSIC` 输出。悬浮小窗标题栏「全屏」与「关闭」之间新增喇叭按钮：点击静音/取消静音媒体流（`AudioManager.adjustStreamVolume(STREAM_MUSIC, ADJUST_MUTE/ADJUST_TOGGLE_MUTE, 0)`，失败回退 root `input keyevent 164`），静音时琥珀色 `mute` 图标、未静音 `sound` 图标，底部保留状态栏文字区域不变。
- 静音状态存 `sm_muted`；若静音是由小窗主动开启的（`weMuted`），手动点 `×` 关闭小窗或点小窗进入全屏时会自动恢复媒体声音并复位 `sm_muted=false`，避免影响用户后续听其他 App。
