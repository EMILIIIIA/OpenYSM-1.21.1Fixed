# YesSteveModel · 1.21.1 NeoForge 修复版

Minecraft **1.21.1 / NeoForge** 上的 YesSteveModel（YSM）客户端与服务端构建，包含一批针对
1.21.1 移植的**功能性修复**：mixin 生效、车万女仆兼容、模型加载完整性、表情轮盘配置面板，
以及并行动画（parallel layer）导致的头发/表情抖动问题。

**v2.6.5-1.21.1-fix4** 加入客户端模型按需加载。一位用户在包含约 900 个 YSM 模型的整合包中实测，
客户端内存占用从约 **9 GB 降到 4 GB**。实际占用取决于整合包、模型和场景。

| 项 | 版本 |
|---|---|
| Minecraft | 1.21.1 |
| NeoForge | 21.1.265+（loader 4.0.45 已验证） |
| 模组版本 | 2.6.5 |
| 修复版标签 | `v2.6.5-1.21.1-fix6` |
| modId | `yes_steve_model` |
| 构建 JDK | 21 |

> 与原版 YSM **互斥**：两者 modId 相同，`mods` 目录里只能留一个。

---

## 安装

1. 删除/移出原来的 `ysm-*.jar`（原版 2.6.5 或其他 YSM 构建）
2. 把 `ysm-2.6.5-NeoForge+mc1.21.1-client.jar` 放进客户端 `mods/`
3. 服务端放 `ysm-2.6.5-NeoForge+mc1.21.1-server.jar`
4. 客户端按需加载沿用现有 YSM 同步协议，可单独更新客户端。模型导入和 MoLang 存档修复由运行新版的内置或独立服务端处理

模型数据目录仍然是 `config/yes_steve_model`，可直接沿用原版已下载/已放置的模型包。

---

## 这一版修了什么

完整记录见 [CHANGELOG.md](CHANGELOG.md)。

### fix6 · 动画、模型兼容和同步稳定性

- 修复宵宫的默认贴图和 `xtllxpf` 的右手挂点，保留三月七挥剑时的握持姿势。
- 补齐部分模型的 TaCZ 步行、疾跑裙摆轨道和趴姿长发轨道。趴姿借用站姿动作时保留身体姿态。
- 缓存校验和模型重载移到后台。服务端使用分块读取、Netty 出站背压和有限发送等待。
- 专用服务端的所有模型下载共享 `BandwidthLimit`（默认 5 Mbps），`ThreadCount` 控制并发下载数。

### fix5 · 光影下的模型影子

- 开光影时影子是原版史蒂夫形状：光影兼容层查找 modId `oculus`，1.21.1 上光影 modId 是 `iris`，
  导致 `isRenderingShadowPass()` 永远为 false。现已改为先查 `iris` 再回退 `oculus`。

### fix4 · 按需加载和稳定性

- 进服先登记模型目录。当前模型、附近玩家正在使用的模型和模型选择器里的预览，从磁盘缓存按需解析。
- 客户端配置 `config/yes_steve_model-client.toml` 可调整 `ModelLoadDistance`（默认 **64 格**）
  和 `ModelIdleUnloadSeconds`（默认 **60 秒**）。闲置模型释放后，再次使用时会从磁盘重新加载。
- 从单人世界退出时释放已加载的自定义模型，保留本地目录，供之后在未安装 YSM 的服务器中使用。
- 修复贴图句柄重新取得时的回收竞态。GBK 编码的 ZIP 会完整读取，支持模型包外层目录。
- 换装、表情等 MoLang 变量的增量更新会写入玩家存档，并在重新进入时恢复。
- 缺贴图的旧式投射物或载具子模型会被跳过，保留主体和有效子模型。

隔离的 NeoForge 21.1.265 客户端使用 925 个目录条目测试了缓存命中和补下载、模型加载距离、预览和闲置回收。
历史日志中缓存生成失败的 35 个模型均通过重新建缓存验证。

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
- 玩家选择的模型 ID、贴图和换装变量保存到玩家数据（`yes_steve_model:model_info`）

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

## 代码审查

对自有代码（`com.elfmcys.yesstevemodel` / `rip.ysm` / `com.ysm`，711 个文件约 4.9 万行，
不含随附的 Opus/zstd/Ogg 第三方源码）做了一轮静态审查，问题清单见
[docs/code-review.csv](docs/code-review.csv)（46 项：高 4 / 中 22 / 低 17 / 提示 3）。

---

## 已知问题

- 极少数老格式模型（`format <= 15`）的 `parallel` 剪辑本身数据畸形（0 骨骼 / 长度为 `Infinity`），
  会在日志里留下解析告警，但已不会影响其它骨骼
- 模型选择界面的预览每次切换模型都会重建实例，动画从 0 开始，观感上像"跳帧"
- 首次进服仍会按现有协议下载缺失的模型缓存并写入磁盘。模型的内存解析由实际使用触发，
  已有磁盘缓存可按模型哈希复用。同步耗时取决于缓存命中率和服务端带宽配置。
- 与原版差异：本构建是纯 Java 实现（原版用 `ysm-core` 原生库），缺少官方那两个 mixin
  （`NetworkRegistryMixin`、`AbstractSliderButtonAccessor`），因此**没有** MODERN 轮盘设置面板；
  详见 [CHANGELOG.md](CHANGELOG.md)

---

## 许可与致谢

本项目基于 YesSteveModel 2.6.5 的公开源码修改，遵循其原始许可。
模型资源（`src/main/resources/assets/yes_steve_model/builtin`）版权归各模型作者所有。
