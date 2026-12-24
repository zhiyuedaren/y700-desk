# ADR 0001：另起独立桌面仓库 `y700-desk` 并作为默认桌面演进

- 日期：2026-12-24
- 状态：已采纳（用户拍板）
- 关联仓库：`y700-extend-cast`（https://github.com/zhiyuedaren/y700-extend-cast ，本地 `../y700-extend-cast`）

## 背景

`y700-extend-cast` 已完成大量底层攻关：
- 证明了插线 4K60 掉帧根因是「虚拟屏 VD 二次合成 + 30Hz 档期/合成泵撑爆 SurfaceFlinger 单线程」，物理屏原生直出可稳定 60fps；
- 打通了 root 守护 `captureDisplay` 拉取式抓帧回显（2K 60fps，`HardwareBuffer` 跨 Binder 传句柄，50 轮强杀/抖动压测守护零重启）；
- 打通了跨屏触摸/按键注入（延迟 0~2ms）与 `ext_cast` 跨屏启动（关旧开新、`am task resize` 全屏兜底、防画中画小窗）；
- 实测排除了 10 类隐藏联想外接白条 Dock（`Taskbar_dp`）的接口/设置方案。

但在老项目内继续演进遇到了明显的维护阻力：
- 旧 `MainActivity` 代码体量庞大（3000+ 行），混合了虚拟屏 VD 创建、Mirror GL 镜像、电视 Presentation 叠加、电视悬浮 Dock、息屏挂机、输入法兼容与直出控制台 `extMode` 等多套状态，补丁式叠加风险越来越高。
- 外接屏桌面若继续沿用联想 `SecondaryDisplayLauncher`，白色 `Taskbar_dp` 在非播放态无法通过公开/系统接口彻底隐藏（10 类方法已实测无效），App 的全屏感始终受制于联想桌面的沉浸规则。

## 决策

1. **新建独立仓库 `y700-desk`**（本地 `D:\WORK\Y700\module\y700-desk`，包名规划 `com.y700.desk`），从零开始写一个干净的新桌面 App，用户在系统设置中（或由 root 工具辅助）将其配置为默认桌面 App。
2. **两个项目长期强关联、产研共享**：
   - 老仓库 `y700-extend-cast` 作为投送与底层能力的产研底座保留，不推翻重写；
   - 新仓库 `README.md` / `AGENTS.md` / `docs/upstream-research.md` 记录指向老仓库本地路径与 GitHub 永久链接，以及每一项成果的借鉴原因；老仓库 `AGENTS.md` / `README-交接.md` 也反向链接到新仓库（已在 commit `42b639870ccd9ae21a6e4fea302156ada256db04` 落实并推送）；
   - 代码上**精简复制最小可运行内核并标注来源 commit**，保持 `y700-desk` 单独克隆即可独立构建运行，不引入跨仓库源码引用或 git submodule。
3. **从简单桌面开始规划**（v0.1 简单桌面 + 默认 HOME → v0.2 外接屏原生桌面 → v0.3 跨屏直出与外屏触控监视器），详见 `docs/roadmap.md`。

## 已考虑并否决/暂缓的替代方案

- **继续在 `MainActivity` 里扩 `extMode` 或修修补补**：短期快，但历史包袱持续累积，且无法根治默认 HOME 落点、桌面手势和 ZUI Dock 控制权问题。否决。
- **继续用系统接口藏 ZUI `Taskbar_dp` 而保留联想桌面**：10 类方案真机实测全部无效，继续盲试成本高。否决（详见 `../upstream-research.md` §5 清单，后人不要再试）。
- **回到虚拟屏 VD + 镜像投外接屏**：虽然 VD 内天然无 ZUI Dock，但重新引入二次合成开销与 4K60 崩帧风险。仅保留给未来无 HDMI 的无线投送场景评估，不作为有线外屏主路线。
- **新仓库完全从零手写抓帧/注入而不参考老代码**：浪费数月真机验证成果、极易重踩 `lockHardwareCanvas` 崩守护、timer slack 49fps、`singleTask` 串屏等坑。否决——采用「复制压测过的最小内核 + 文档互链溯源」。

## 后果与风险控制

- 正面：桌面代码结构干净、UI 与默认 HOME 行为完全可控；外接屏空闲桌面原生直出无白条风险、零回显延迟；老项目资产可复用。
- 风险与控制：
  - 替换默认 HOME 可能影响 ZUI 全面屏手势（当前 `navigation_mode=2`）→ v0.1 第一项验收就是手势测试，备有三键导航切换或自绘底栏兜底。
  - 默认桌面被改坏导致难以回到原桌面 → 必须内置 App 内恢复入口 + 独立 `tools` 恢复脚本（不依赖 App 自身也能用 adb/su 执行恢复），并记录所有原值。
  - 新老守护同时运行导致触摸重复注入 → 严格守护互斥锁与切换检查（`AGENTS.md` §1 第 3 条）。
