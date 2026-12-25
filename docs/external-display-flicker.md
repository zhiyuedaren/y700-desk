# Y700 插外屏后内置屏周期闪屏/阴影排查档案（未结题，观察中）

> **当前状态（截至 2026-12-25 13:00 左右记录）**：根因**未最终定案**，用户决定先放下该问题回到业务开发。
> 记录时点最新状态：系统「屏幕刷新率」档位由用户手动从「智能」切到了「**极致**」（`peak_refresh_rate=144.0`，`min_refresh_rate=60.0`），外屏线保持连接稳定时，**30 秒完全静止观察「没有闪，稳如老狗」**（内核 0 次刷新率切换、0 次 DP 掉线、0 次图层列表增删）。
> 本文目的：完整保留排查思路、已排除的坑、已抓到的硬证据、工具用法和下次复发时的照抄级 SOP，避免后人/后续 Agent 重走弯路。

---

## 1. 现象与已知边界（用户实测确认的硬事实）

1. **触发条件**：平板插入外接显示设备才出现，**拔掉外屏线后 100% 不闪，内屏一切正常**（「不插线平板很正常，插线才是唯一引发闪屏的原因」）。
2. **跨信号源复现**：不只有小米显示器（Mi Monitor，2560×1440@120Hz，DP-1）会闪，**平板接电视也会闪**；而**同一台小米显示器连接电脑一直正常、电视本身也一直正常**。
   - 结论：外接显示器/电视本身硬件故障的概率极低，问题在**平板这一侧在「外屏在线」条件下的行为**。
3. **与前台 App 无关**：在我们的桌面 `com.y700.desk/.MainActivity` 上会出现，打开 B 站（`tv.danmaku.bilibilihd`）看视频时也会出现。不插线时跑同一个桌面完全不闪。
4. **主观视觉形态**：
   - 一种像「某个应用/窗口要弹出来、然后又瞬间被关闭」的阴影/画面闪现，很快（一瞬）。
   - 用真实相机（手机 4K 原片）拍到的是：**主屏内容位置完全不变，局部一大片区域（从屏幕边缘延伸到约 70%~80% 宽度，边缘整齐笔直，像一道竖线分界）突然蒙上带密集细横纹的偏暗区，持续 1~几帧（约 33~150ms）即恢复正常**。
5. **常规截屏/录屏抓不到**：
   - `screencap` 连抓 132 帧原始像素 `maxDiff=0`；`screenrecord` 采样间隔约 165ms 且走软件合成快照，抓不到面板物理模式切换的毫秒级瞬态。**排查此类问题必须用相机拍物理屏幕（本项目用 Iris 灵眸）**。

---

## 2. 排查思路演进与踩过的弯路（重要复盘，避免重走）

按时间顺序记录我们走过的判断、反转与教训：

1. **排除常规窗口叠加与背光跳变**
   - `SurfaceFlinger --list` 20 秒图层名零增删；20ms 高频采样 `/sys/class/backlight/panel0-backlight/brightness` 20 秒恒定 `1537`（`actual_brightness` 恒为 0）。排除「背光亮度设置跳变」和普通新窗口叠加。
2. **第一次锁刷新率测试（`settings put system min_refresh_rate 120.0`）**
   - 锁后 25 秒 `dmesg` 无 `fps change`；15 秒采样确认该值未被 Scene 改回。但用户反馈「还在闪烁」「我有 Scene 会冲突吗」。随后把 `min_refresh_rate` 恢复了原值 `60.0`。
   - **注意**：当时没有用手机相机在锁 120 期间做同步验证，无法区分锁 120 期间用户看到的残余闪现是「窗口迁移闪现」还是观察发生在后续恢复 60 之后。因此**不要把「锁 120 一定有效」或「锁 120 完全无效」当作已证死结论**，下次复现需严格同步相机验证。
3. **引入 Iris 灵眸（关键工具突破）**
   - 用户手机（小米 14 Pro，`com.zhiyuedaren.iris`）作为局域网 mTLS HTTPS 摄像头，把后置摄像头对准平板内屏。
   - 首次在 4K·30 预录片段中用 PC `cv2` 逐帧扫描，抓到了上述「局部细横纹暗块」的实证三帧对比图（内容不动、局部密横纹变暗一瞬恢复），证明**闪的是物理面板发光瞬态，不是软件截图能反映的图层变化**。
4. **弯路一：误把「外屏物理链路自发闪断重连」当根因（已被用户反证推翻）**
   - 当时在内核 `dmesg` 看到 `DP-1 [status=disconnected]` / `link training #2 failed`，并看到 `114810~114850` 有 0.1s 间隔的密集 `120→60→120→60→120` 跳变，就下了「外接线/接口在自发闪断重连」的结论。
   - **反证与复盘**：用户指出显示器连电脑没问题、接电视也闪。回头精确对齐时间发现：
     - 内核时间 `114798.26` 的 `disconnected`（对应墙上约 `12:26:38`）到 `114850.43` 重新连上，期间 **`12:26:54` 起用户在按电源键反复锁屏/亮屏（6 次 `intercept_power` + `screen_toggled`）**——这是**人为折腾复现**产生的日志，不是无人操作时自发闪断！
     - 内核 `114810~114850` 的高频跳变（换算墙上约 `12:26:55 ~ 12:27:36`）也正好落在这段「外屏断开重插 + 按电源锁屏亮屏」窗口内；而外屏从 `114850.43` 稳定连上后，很长一段时间内核里一次刷新率跳变都没有（这就是后来用户说「闪得不频繁了」的真实原因——外屏没再被拔动）。
   - **教训**：内核 HPD `disconnected` 和 `intercept_power`/`screen_toggled` 日志，**必须先与用户是否手动拔线/按电源对齐**，绝不能直接当成自发硬件故障。
5. **弯路二：拿「平静期 0 跳变」验证关闭 `video_mode_main_switch`（假阳性，已撤回并恢复原值）**
   - SystemUI 有精确的 3 秒定时器日志 `VIDEOMODE: getFullVideoModeSettings videoMode = 1 videoModePrevent = 1`，对应 `global video_mode_main_switch=1`。
   - 我们临时把它设为 `0` 后观察 25 秒 `dmesg` 为 0 跳变——**但核查发现内核最后一次 `fps change` 早在 6 分钟前（`114850.56`）就已经停了**！25 秒 0 跳变只是因为本来就处于平静期，不能归功于关开关。
   - **已恢复原值 `video_mode_main_switch 1`**。以后验证任何开关必须保证「开时有异常 → 关后同步测不到异常」。
6. **排除 Scene / uperf 调度嫌疑（用户同意卸载前先查证，结论：不用卸载）**
   - `/data/adb/modules/uperf/` 目录里存在 **`disable` 文件**（Magisk 禁用标记），`mount` 里没有任何 `uperf` 挂载替换，`ps` 无 uperf 进程，未生效。
   - `scene_systemless/service.sh` 是**空模板**（只有注释），`mount` 里无 Scene 挂载；后台唯一相关进程是 `/data/adb/service.d/scene_log.sh`（PID 2087），文件头注明**只读采样器**，每 10 秒只读记录 CPU/温度/电量 CSV，不写刷新率。Scene App 进程也未运行。
   - 注：后台有 `ads_monitor`（来自 `GGAT_10007` 模块）在跑，未深入排查但未见其与显示 mode 相关。
7. **系统设置「智能 → 极致」对照（当前所处的状态）**
   - 系统原生「屏幕刷新率」设置页有：**智能**（最高 165Hz，智能调整）/ **极致**（最高 165Hz）/ **普通**（最高 60Hz），实测点击「极致」会弹窗提示「极致模式下默认关闭手写笔，可开启全局手写笔」（用户手动确认切换）。
   - **实测发现「极致」并不锁死刷新率**：切后 `peak_refresh_rate` 从 `120.0` 变为 `144.0`，但 **`min_refresh_rate` 仍为 `60.0`**，SurfaceFlinger `getAutoRefreshLocked` **仍为 `1`**（ZUI 自动刷新率投票仍开），静止页面主屏 `DisplayDeviceInfo` 一度仍在 `modeId 5 (60Hz)`。
   - 但随后（外屏插稳不动后）在主屏桌面做 30 秒静止采样：主屏 `DisplayDeviceInfo` 稳定 `modeId=3, fps=144.00002`，内核 0 跳变、图层 0 增删，**用户确认「没有闪，稳如老狗」**。
   - **当前仍未分清**：这次稳定主要是因为「极致档让主屏没往 60 压」，还是因为「外屏线这次一直插稳没掉线、且没有按电源锁屏」。两者需下次复发时用单变量实验区分。

---

## 3. 已排除 / 不能当作根因的清单（速查表）

| 嫌疑对象 | 结论 | 证据 |
| --- | --- | --- |
| 平板内屏屏幕硬件损坏 | 排除 | 拔掉外屏线 100% 不闪；桌面、B 站多场景表现一致 |
| 显示器或电视机本身故障 | 排除 | 显示器连电脑正常、电视本身正常，接本平板都闪 |
| Scene 调度 / 锁帧冲突 | 排除（无需卸载） | `scene_systemless/service.sh` 为空、`scene_log.sh` 只读 CSV、无挂载、无调度守护进程 |
| uperf 调度模块 | 排除（未启用） | 目录含 `disable` 标记、`mount` 无挂载、`ps` 无进程 |
| 背光亮度跳变 | 排除 | 20ms 采样 20s `brightness` 恒定 `1537` |
| `HomeKeyDaemon` 每 250ms 刷新 SurfaceControl 小图标 | 排除 | 曾临时 `kill -9` 停掉守护做对照，用户确认仍闪 |
| 设置 `min_refresh_rate=120` 后 settings 被改回 | 排除（采样期内未变） | 15 次每秒读取均为 `120.0`（但锁 120 期间用户仍肉眼见过闪） |
| 关闭 `video_mode_main_switch` 治闪 | **未证实**（不采信） | 关闭时本已处于 6 分钟无跳变的平静期；已恢复原值 `1` |

---

## 4. 已抓到的关键系统行为与未证死假设

### 4.1 硬事实：主屏内屏曾被两套刷新率逻辑同时拉扯（日志+内核证据）

1. **跳的是平板内屏，不是外屏**：
   - 内核 `dmesg` 跳变日志同时出现：
     - `[NVT-ts] nvt_panel_notifier_callback 3796: Received fps change old fps:120 new fps:60`（内屏触控驱动收到帧率变更通知）
     - `[drm:dsi_display_set_mode] mdp_transfer_time=0, hactive=1904, vactive=3040, fps=60`（内屏 1904×3040 面板切 mode）
   - 外屏在 `dumpsys display` 中一直是稳定的 `mode 1159` / `120.00 Hz`（`Follower` 端没被切）。
2. **ZUI 定制 SurfaceFlinger `RefreshRateSelector` 日志暴露了内部双逻辑与关键状态位**（logcat `-v` 可见）：
   ```
   V RefreshRateSelector: getRankedFrameRatesLocked: 1 layers
   V RefreshRateSelector: ZuiAutoRefresh: getZuiRankedFrameRatesLocked: 1 layers
   V RefreshRateSelector: (rankZuiFrameRates) Default (60.00 Hz) scored 0.95
   V RefreshRateSelector: (rankZuiFrameRates) Default (90.00 Hz) scored 0.42
   V SurfaceFlinger: RefreshRateSelector getAutoRefreshLocked = 1
   V SurfaceFlinger: RefreshRateSelector getLauncherOnLocked = 0
   V SurfaceFlinger: RefreshRateSelector getWidenRangeOnLocked = 0
   V RefreshRateSelector: close - choose 120.00 Hz
   ...
   V RefreshRateSelector: Follower display
   V SurfaceFlinger: RefreshRateSelector getAutoRefreshLocked = 0
   V RefreshRateSelector: close - choose 120.00 Hz
   ```
   - **冲突点**：`ZuiAutoRefresh` 内容投票把 `Default (60.00 Hz)` 打成 0.95 高分（想选 60Hz），而外屏在线激活的 `Follower display`（跟随外屏 120Hz）倾向 120Hz。
   - **两层配置不一致的直接证据**：`dumpsys display` 里主屏曾同时出现 `mBaseDisplayInfo ... mode 1 renderFrameRate 120`（SF 侧）与 `mOverrideDisplayInfo ... mode 5 renderFrameRate 60`（DMS 窗口策略 override 侧 60Hz）。一旦两边交替把各自的 mode 下发到内核，就出现 `120→60`（双发间隔 1~24ms）→ 0.1s 后 `60→120` → 隔 3~4 秒再一组的连切。
3. **`getLauncherOnLocked = 0` 的联想场景适配假说（值得后续重点验证）**：
   - ZUI `RefreshRateSelector` 明确打印 `getLauncherOnLocked`（字面：联想桌面 Launcher 是否在前台/锁定）。
   - 我们机器上 `com.zui.launcher` 已被用户拍板 **`pm disable-user` 长期禁用**，默认 HOME 是 `com.y700.desk`（第三方桌面），所以该标志为 `0`。
   - **合理推测**：联想工程师可能只对「联想自家桌面在前台」做了固定高刷/免降帧保护；在「第三方桌面接管 HOME + 禁用联想桌面 + 外接 120Hz 屏」组合下，主屏被当成普通第三方 App 走内容投票降 60Hz，与 `Follower display` 拉 120Hz 互相拉扯。
   - **红线提醒**：验证时**严禁擅自 `pm enable com.zui.launcher`**（会让 `Taskbar_dp` 白条立刻回归，违背用户拍板约束）。如未来想验证原生桌面效应，必须先征得用户明确同意并在受控条件下恢复，测完立即还原。

### 4.2 另一类闪的来源假说：桌面任务跨屏迁移（对应「像窗口弹出又秒退」）

- 从 `dumpsys activity activities` 看到：主屏和外屏各有我们的 `MainActivity`，且 **`taskAffinity` 相同**（均为 `A=10305:com.y700.desk.home`），外层还嵌套不同 rootTaskId 的父 Task（如主屏 `t1296` 在 root `t1295` 内，外屏 `t1313` 在 root `t1312` 内）。
- events 日志里在外屏状态变化窗口抓到过：
  - `wm_set_resumed_activity: [0, com.y700.desk/.MainActivity, moveTaskToFront findTaskToMoveToFront]`
  - `wm_task_moved: [...]` 以及间隔 **3ms** 的 `wm_on_top_resumed_lost_called` → `wm_on_top_resumed_gained_called`。
- 我们的代码里 `clockTick`（15s）只 `invalidate()` 刷时钟、`moveTaskToFront`（`ModeController.bringTaskToFront`）只在用户手动切控制权 `toggleControlExt` 时调用，**App 自己没有后台循环拉任务**。日志里的重排是外屏连接拓扑变化时系统（或 HOME 路由）搬动任务所致。
- **改进候选（未来若确认可做）**：给 `MainActivity` 主屏实例和外屏实例区分 `taskAffinity`（或在 manifest/启动参数上隔离跨屏复用），并评估外屏短暂掉线时是否延缓任务回迁。未在本次实施。

### 4.3 观察到但未证实致闪的后台周期信号（仅作记录）

- `VIDEOMODE: getFullVideoModeSettings videoMode = 1 videoModePrevent = 1`：精确每 **3.000s** 一次（对应 `global video_mode_main_switch=1`、`video_mode_prevent_message=1`）。
- SystemUI（PID 21320）`am_wtf ContrastColorUtil background can not be translucent: #e5fafafa`：同样每 **3.000s** 一次（SystemUI 某半透明浅色卡片背景重绘），并伴随 `notification_enqueue ... tag=_project_`（投屏前台服务通知每 3s 更新一次）与 `MotoDesktopLog`（`com.motorola.mobiledesktop` 联想/摩托 PC 模式桌面服务监控通知）。
- 在 30 秒「稳如老狗」采样期内，这两个 3s 信号**照样每 3 秒在跑但没闪**——所以它们大概率只是伴随现象，不要把它当成头号根因。
- `SurfaceFlinger: isStylusTargetLayer notifyTargetLayerDisconnect in` 每 0.25s 一次（约 4Hz），属常规打印。

---

## 5. 下次复发时的照抄级排查 SOP

### Step 0：保护现场 + 肉眼第一判据（最重要，别急着拔线/按电源）

1. **千万不要立刻拔线、锁屏或乱改设置**——一拔线就把现场破坏了。让用户保持不动，记录当前大概时间（精确到秒）。
2. **打开开发者选项自带的帧率显示看左上角绿色数字**（无 root 也能开）：
   ```powershell
   D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 shell settings put system show_refresh_rate 1
   ```
   请用户回忆/观察：闪的那一瞬间，**左上角绿色数字有没有跟着跳变（比如 144 突然变成 60 再跳回）**？
   - 数字跳 → 强烈指向物理刷新率切换；
   - 数字完全不动仍闪 → 指向**窗口内部透明度/背景重绘、VRR 帧间隔抖动、或图层属性改动**（注意图层属性改了但名字没变时，`SurfaceFlinger --list` 是完全看不出来的！）。

### Step 1：跑一键 30 秒静态期采集脚本（只读，不改任何设置）

在仓库根目录（PowerShell）执行：
```powershell
powershell -ExecutionPolicy Bypass -File tools/flicker/collect_still.ps1 -Duration 30
# 若平板 IP 变了加 -Device <IP:端口>
```
脚本会把采样前后的刷新率设置、`DP-1 status`、30s 图层哈希/modeId 采样、`dmesg`、`logcat -v epoch` 存到 `tmp/flicker_<时间戳>/` 并自动打印「静态期摘要」（内核物理跳变次数、DP 掉线次数、图层增删次数、主屏 mode 集合）。

同时人工核对一下 `dumpsys display` 里主屏两层 mode 是否不一致：
```powershell
D:\dev\tools\android-sdk\platform-tools\adb.exe -s 192.168.124.9:5555 shell "dumpsys display | grep -E 'mBaseDisplayInfo=|mOverrideDisplayInfo=' | grep '内置屏幕'" | findstr /C:"mode "
```
（若输出太长，直接看每行里 `mode X` 和 `renderFrameRate` 字段：`mBaseDisplayInfo` 的 mode 和 `mOverrideDisplayInfo` 的 mode 若一个是 60 一个是 120/144，就是 DMS 与 SF 在打架的直接证据。）

### Step 2：按摘要结果分流

- **情况 A：摘要 `Received fps change` 次数 > 0，且跳变间隔呈 0.1s 连切 / 周期性发作**
  - 确认物理刷新率切换存在。做单变量对照（每次只改一个，写明原值）：
    1. 先记录原 `min_refresh_rate` / `peak_refresh_rate`（如 60 / 144）：
       `settings put system min_refresh_rate 144.0`（把下限提到跟 peak 一致，让 60Hz 根本不在候选里）。观察 2 分钟 + 相机/Iris 验证是否不闪。
    2. 测完若无效或用户觉得卡/费电，恢复原值：`settings put system min_refresh_rate 60.0`。
    3. 对比系统「屏幕刷新率」设置页「智能 / 极致 / 普通」三档切换后的表现（每档切完等 10 秒再测，避免把切档过渡期的跳动算进去）。
    4. 查 `getLauncherOnLocked` 与当前前台 App 的关系（回到桌面 vs 打开 B 站时各打印的是什么值）。
- **情况 B：`Received fps change` = 0、DP 事件 = 0、图层增删 = 0，但用户肉眼明明看到了闪**
  - 可排除「刷新率跳档」「外屏掉线」「新窗口图层弹出」三大方向！
  - 剩下两类方向：
    1. **已有图层的属性/内容瞬变**（某 View 改了 alpha/背景色/位移，图层名字不变，哈希抓不到）：用下方 Iris 4K 片段抓出暗块帧精确时刻，再用「节奏指纹匹配」找 logcat 里对应的窗口绘制/属性更新事件；或用更高频的 `dumpsys SurfaceFlinger`（抓图层 `alpha` / `position` / `buffer` 字段 diff）。
    2. **面板固定 mode 内的 VRR 实际帧间隔抖动或局部调光脉冲**：内核不一定会打 `fps change`（因为 modeId 没换，只是 LTPO 帧时长变了），可结合 `dmesg` 其它 dsi/drm 日志与 Iris 波形亮度分析。
- **情况 C：图层列表哈希采样有增删（`layer-list changes > 0`）**
  - 在 `collect_still.ps1` 输出的 `dmesg`/`logcat` 里查该时刻的 `Layer` 创建销毁、`WindowManager` add/remove 记录，找到弹出的窗口属于哪个包/组件，一目了然。
- **情况 D：出现了非人为的 `DP-1 disconnected` / `link training failed`（HPD 次数 > 0 且用户确认全程没碰线没锁屏）**
  - 只有这时才回到「物理链路/显示器握手」方向排查：换直连线、去扩展坞、检查显示器 OSD 的 `DP Deep Sleep / 深度睡眠` 选项、检查扩展坞供电。

### Step 3：用 Iris 灵眸留证 + 本地 4K 逐帧分析（抓 16~33ms 级瞬态）

前提：手机开着 Iris App 且开启「开放内网」（监听 `8443`，本机已配对过证书，保存在 `C:\Users\zhiyuedaren\.iris`，内有 `cert.pem`/`key.pem`/`ca.pem`/`config.json`）。PC 需安装 Python 依赖：
```powershell
pip install numpy opencv-python-headless -i https://pypi.tuna.tsinghua.edu.cn/simple
```

用我们整理好的工具（`tools/flicker/scan_dark_peaks.py`，**内置独立 mTLS 客户端，无需去拉 Iris 源码**）：
```powershell
# 直接拉过去 30 秒历史缓存（默认 --wait=false 秒切已落盘分片，几秒内返回）
python tools/flicker/scan_dark_peaks.py --from-iris --host 192.168.124.12 --offset -30 --duration 30 --out-dir tmp/flicker_case1

# 或者扫描已经下载到电脑上的任意 MP4 视频
python tools/flicker/scan_dark_peaks.py --mp4 D:\Download\VID_xxx.mp4 --out-dir tmp/flicker_case1
```
输出结果：
- 打印全部「局部孤立暗块尖峰」的时刻序列和**相邻间隔序列（节奏指纹）**；
- 在 `--out-dir` 下导出最强 10 个峰值的**三帧对比图**（上=前3帧、中=异常帧、下=后3帧，一眼能确认是不是那种细横纹暗块）和 `peaks_summary.json`。

**Iris 实战踩坑提醒（务必遵守）**：
1. **默认 `wait=false` 切历史缓存**：本次实测 `wait=true` 在请求临近实时时刻时偶发卡住 60 秒以上无返回；环形缓存保留最近 120 秒（用 `GET https://<ip>:8443/v1/info` 查 `buffer.from/to` 区间，如需 openssl 注意 Git 自带 `openssl.exe` 在 `C:\Program Files\Git\usr\bin`）。
2. **永远不要在平板/手机上用 `MediaMetadataRetriever` 随机 seek 4K 片段做抽帧**：必触发 native 内存暴涨进程被系统 `Killed`。拉回 PC 后用 `cv2.VideoCapture` 顺序读帧最稳（约 20~40 秒扫完 1000 帧）。
3. **节奏指纹匹配优先于绝对时钟换算**：手机和 PC/平板是三台设备，墙上时钟和单调时钟都有偏差。用「暗块出现的时间间隔序列」去匹配 `dmesg` 的 `Received fps change` 时间间隔序列或 logcat 某事件的间隔序列——固定时间偏移在做差时全部抵消，零误差！
   - 若一定要对齐绝对时间：用平板 `date +%s.%N` 和 `cat /proc/uptime` 同读算出 `CLOCK_MONOTONIC` 与 Unix epoch 的偏移，logcat 一律加 `-v epoch` 输出 Unix 秒时间戳，不要用字符串 HH:MM:SS 手工心算（PowerShell 正则比较时间字符串也容易出错，用 epoch 浮点数比较最稳）。
4. **PowerShell 远程 shell 引号陷阱**：`adb shell 'su 0 -c "... $var ..."'` 中的 `$var` 容易被 PowerShell 提前展开为空，复杂循环一律本地写 `.sh`、转 LF 换行（CRLF 会导致 `/system/bin/sh` 报 `'1\r' : illegal file descriptor`）后 push 执行，用完 `rm` 清理设备 `/data/local/tmp/` 临时脚本（`collect_still.ps1` 已按此规范封装）。

---

## 6. 涉及的原值备份与恢复命令速查

| 设置项 | 用户原始/本次常用值 | 恢复命令 |
| --- | --- | --- |
| `min_refresh_rate`（`system`） | `60.0` | `settings put system min_refresh_rate 60.0` |
| `peak_refresh_rate`（`system`） | 原「智能」档为 `120.0`；本次切「极致」后用户机器当前为 `144.0` | 恢复原「智能」：`settings put system peak_refresh_rate 120.0`（或在设置页手动选回「智能」） |
| `video_mode_main_switch`（`global`） | `1` | `settings put global video_mode_main_switch 1`（排查中已恢复） |
| `show_refresh_rate`（`system` 开发者选项显示刷新频率） | 用户本次手动开启为 `1` | 关闭用 `settings put system show_refresh_rate 0` |
| 屏幕超时 `screen_off_timeout` | 原值/当前值 `1800000`（30 分钟；更早期曾记录 60000，以当前读取为准） | 不改动 |
| 主屏分辨率 / 密度 | 物理 `3040×1904`，**严禁改动** | 禁止 `wm size` / `wm density`（如异常用 `wm size reset` / `wm density reset`） |
| `com.zui.launcher` 包状态 | `pm disable-user` 禁用中（用户拍板） | **严禁 `pm enable`**（除非用户明确要求恢复联想桌面并走完整恢复脚本） |

---

## 7. 本次归档的工具文件

- `tools/flicker/collect_still.ps1`：Windows 一键只读采集 30s（可传 `-Duration`）静态期快照并输出摘要。自动处理脚本 LF 换行、设备临时文件清理，结果落在 `tmp/flicker_<时间戳>/`（`tmp/` 已在 `.gitignore`）。
- `tools/flicker/still_monitor.sh`：被上述脚本推送到平板 root 执行的只读采样循环（每 0.25s 记图层列表 md5，每 1s 记 `DisplayDeviceInfo` 的 `modeId` 和 `renderFrameRate`）。
- `tools/flicker/scan_dark_peaks.py`：PC 端 4K 视频孤立局部暗块扫描 + Iris 历史片段拉取工具（内置 mTLS 客户端，证书默认读 `~/.iris`），输出节奏间隔序列与三帧对比图。
