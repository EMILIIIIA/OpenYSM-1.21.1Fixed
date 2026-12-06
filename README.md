# YesSteveModel · 1.21.1 NeoForge 修复版

Minecraft **1.21.1 / NeoForge** 上的 YesSteveModel（YSM）客户端与服务端构建，包含一批针对
1.21.1 移植的**功能性修复**：mixin 生效、车万女仆兼容、模型加载完整性、表情轮盘配置面板，
以及并行动画（parallel layer）导致的头发/表情抖动问题。

| 项 | 版本 |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.265+（loader 4.0.45 已验证） |
| 模组版本 | 2.6.5 |
| modId | `yes_steve_model` |
| 构建 JDK | 21 |

> 与原版 YSM **互斥**：两者 modId 相同，`mods` 目录里只能留一个。

---

## 安装

1. 删除/移出原来的 `ysm-*.jar`（原版 2.6.5 或其他 YSM 构建）
2. 把 `ysm-2.6.5-NeoForge+mc1.21.1-client.jar` 放进客户端 `mods/`
3. 服务端放 `ysm-2.6.5-NeoForge+mc1.21.1-server.jar`
4. **客户端与服务端必须用同一版本**，否则握手会失败、模型无法同步

模型数据目录仍然是 `config/yes_steve_model`，可直接沿用原版已下载/已放置的模型包。

---

## 这一版修了什么

完整逐条记录（现象 → 根因 → 改动）见 [CHANGELOG.md](CHANGELOG.md)，这里只列结论：

### 会崩游戏的问题

- 进入存档即崩溃：渲染器强转 `LivingEntityRendererAccessor` 失败
- 换模型后每帧崩溃：把 `EntityMaid` 强转 `Player`
- 以上两处都改成了安全判定，并补齐了缺失的接口实现

### 功能不生效的问题

- **所有 mixin 从未加载**：`neoforge.mods.toml` 缺少 `[[mixins]]` 配置（13 个 mixin 全部空转）
- **车万女仆 GUI 的"YSM 模型/贴图"按钮点不动**：能力注册在 `EntityType.PLAYER` 上，且发包代码被注释
- **表情轮盘里"外套/猫耳/表情"开关点了没反应**：勾选框在 1.21.1 需要 sprites 才会绘制，
  移植时被注释掉；同时并行动画被同名剪辑覆盖（见下）

### 模型加载

- 支持老版容器（crypto 1/2/3）、`.zip` 模型包（GBK 条目名、外层多余目录、`models/` 前缀）
- 缺失 `sha256`/`name` 的模型不再被静默丢弃
- `ysm.json` 段解析失败不再让整只模型作废
- 启动时模型扫描由 **3 遍降为 1 遍**（模型数 836 → 925，失败 93 → 4）
- **自己正在使用的模型优先解析**：进世界时约 900 个模型按服务端顺序排队解析（单线程约 14 秒），
  现在自身模型会插队到独立线程立刻解析，通常 1 秒内可见，其余模型后台继续
- **选择的模型会持久化**：模型 id / 贴图 / 换装变量存进玩家数据（`yes_steve_model:model_info`），
  完全退出游戏再重进不会退回默认模型

### 动画

- **并行动画被同名剪辑覆盖**：合并动画文件时 `arrow` 等同名 `parallel0..7` 会盖掉 `main` 的版本，
  导致换装/换脸开关作用不到玩家骨骼
- **并行层加法叠加导致抖动**：自动创建的并行 slot（老格式模型没有 controller 数据）改为**覆盖式**应用，
  修复亚托莉、香子兰等模型头发/呆毛高频抽搐（数据驱动的控制器仍保留官方加法语义）
- **换装开关 / 滑翔姿态 / 表情三者顺序冲突**：`pre_parallel` 剪辑里既有“前置姿态偏移”又有
  “换装可见性缩放”，对应用时机要求相反。现按 `main → pre_parallel(仅缩放) → parallel` 三段应用，
  且延后的缩放只对“本帧未被其它控制器缩放过”的骨骼生效。
  修复：真红/小黑换装无效、换装闪回、三月七表情失效、鞘翅飞行站姿、扫帚消失
- 非有限 / ≤0 的动画长度兜底为 **1200 tick**（原先 1 tick 会让常驻叠加层反复回卷，表现为开关闪回）

---

## 从源码构建

见 [docs/BUILD.md](docs/BUILD.md)。简述：

```powershell
pwsh -File scripts/sync-libs.ps1 -ModsDir "D:\...\versions\1.21.1-NeoForge_21.1.265\mods"
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot"
.\gradlew.bat clientjar serverjar --console=plain
```

产物在 `build/libs/`。不要用 `jarJar`（Java 21 上会失败）。

---

## 已知问题

- 极少数老格式模型（`format <= 15`）的 `parallel` 剪辑本身数据畸形（0 骨骼 / 长度为 `Infinity`），
  会在日志里留下解析告警，但已不会影响其它骨骼
- 模型选择界面的预览每次切换模型都会重建实例，动画从 0 开始，观感上像"跳帧"
- 首次进服客户端需要下载整份模型缓存（本机实测约 772 MB，客户端落盘约 3 GB）。
  服务端 `config/yes_steve_model-server.toml` 的 `BandwidthLimit` 默认只有 5（Mbps，且全局共享），
  首次下发约需 20 分钟以上；建议调到 50~100。缓存按模型哈希命中，正常情况下只需下载一次
- 与原版差异：本构建是纯 Java 实现（原版用 `ysm-core` 原生库），缺少官方那两个 mixin
  （`NetworkRegistryMixin`、`AbstractSliderButtonAccessor`），因此**没有** MODERN 轮盘设置面板；
  详见 [CHANGELOG.md](CHANGELOG.md)

---

## 许可与致谢

本项目基于 YesSteveModel 2.6.5 的公开源码修改，遵循其原始许可。
模型资源（`src/main/resources/assets/yes_steve_model/builtin`）版权归各模型作者所有。
