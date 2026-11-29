# CHANGELOG

本文件记录本构建相对上游公开源码的全部修改。每条包含：**现象** → **根因** → **改动**。

---

## 动画：并行层加法叠加导致头发抖动

**现象**　亚托莉、香子兰等模型在第三人称下头发/呆毛以 tick 频率高频抽搐；官方 YSM 正常。
关闭整个 `parallel` 层后消失，关闭 `pre_parallel` 无影响。

**根因**　老格式模型（`format <= 15`）没有 `animation_controllers` 数据，`ParallelProcessor`
按动画名自动创建 `player.parallel_0..7` 八个 slot，且**全部以 `deprecatedMode = true`（加法）应用**。
这些剪辑是烘焙好的头发物理动画，8 层每秒全部累加到同一批骨骼上，表现为抖动。
官方模型（如 format 26）自带 controller 数据，能决定哪条剪辑何时叠加，所以不抖。

**改动**　`CompositeAnimationController#isDeprecatedMode()`：只有**数据驱动**（`initialized == true`）
的控制器保留加法语义；自动创建的并行 slot 改为覆盖式应用。

**结果**　抽搐消失，换装/换脸开关仍然生效；带 controller 数据的模型行为不变。

---

## 动画：并行动画被同名剪辑覆盖

**现象**　三月七的"外套/猫耳/表情"开关点了模型没变化（变量确实写入成功）。

**根因**　客户端把所有动画文件合并成一张表（main、arm、tlm、extra、tac、carryon、arrow 依次 `putAll`），
`arrow` 文件里也有一套 `parallel0..7`，排在最后把 `main` 的版本覆盖了。
玩家模型的并行层因此一直在播放"箭头模型"的剪辑，作用不到玩家骨骼。

**改动**　`ModelAssemblyFactory#buildPlayerModelBundle`：合并后用 `main` 的
`parallelN` / `pre_parallelN` 覆盖回去。

---

## 动画：长度非法导致 NaN 骨架变换

**现象**　部分老模型姿态异常。

**根因**　`format <= 15` 的部分剪辑长度字段解析出 `Infinity` / `NaN` / `0`，
循环播放时每帧插值结果都是 NaN。

**改动**　`YSMClientMapper#mapAnimations`：长度非有限或 ≤ 0 时兜底为 1 tick。

---

## 界面：表情轮盘配置面板的勾选框不可见

**现象**　轮盘右侧"服装 / 无 / 外套"等选项点上去像没反应。

**根因**　`ConfigCheckBox` 继承 `StateSwitchingButton`，1.21.1 里该控件必须设置 `WidgetSprites`
才会绘制，而移植时把 `initTextureValues(...)` 注释掉了，`renderWidget` 直接 return。
点击其实一直有效（molang 变量确实写入），但界面上没有任何反馈。

**改动**　`ConfigCheckBox` 自绘方框/勾选/hover 高亮，不再依赖 sprites。

---

## 模型加载：老格式与 zip 支持、扫描去重

**现象**　同模型包在 YSM 里能识别 900+ 个模型，本构建只有 500+；启动阶段明显变慢。

**根因**（多条并存）

1. crypto 1/2 的老容器被送进 crypto 3 的解密路径 → `File hash mismatch`
2. `.zip` 模型包完全没有扫描分支
3. 缺 `sha256` 的模型被 `processAndCacheModel` 静默丢弃
4. `ysm.json` 段解析越界时整只模型作废
5. 老目录结构（`models/`、`animations/`、`textures/` 前缀）不被识别
6. 启动阶段模型扫描被触发 **3 次**（客户端 setup 两次 + 服务器启动一次）

**改动**

- `ServerModelManager`：按 crypto 版本分流解析；新增 `.zip` 分支（UTF-8/GBK 条目名、
  剥掉外层统一目录、根层级特征判定）；`normalizeModel` 补 `sha256` 与 `name`；
  `ensureLoaded()` / `reloadPacks()` 让启动扫描只做一次
- `YSMBinaryDeserializer`：`ysm.json` 段改为 `tryParseYSMJson()`，失败仅告警
- `YSMFolderDeserializer`：`readLegacyResource()` 兜底 `models/`、`animations/`、`textures/` 前缀
- `ModelCommand`：`/ysm reload` 显式 `reloadPacks()` 保证仍然强制重扫

**结果**　模型数 836 → 925（`.ysm` 683 → 771，`.zip` 153 → 154），失败 93 → 4，
启动扫描次数 3 → 1。

---

## Mixin 从未加载

**现象**　所有 mixin 相关行为都不生效。

**根因**　`META-INF/neoforge.mods.toml` 缺少 `[[mixins]] config="yes_steve_model.mixins.json"`，
13 个 mixin 一个都没应用（`debug.log` 里搜不到 `Mixing ... from yes_steve_model.mixins.json`）。

**改动**

- `neoforge.mods.toml` 增加 `[[mixins]]`
- `yes_steve_model.mixins.json`：`required=false`、`compatibilityLevel=JAVA_21`、
  `injectors.defaultRequire=0`；移除 3 个从未移植的类
  （`ScreenAccessor` / `ConnectionAccessor` / `ServerCommonPacketListenerImplAccessor`）
  与无用的 `RenderSystemAccessor`、`BufferBuilderMixin`
- `BufferSourceMixin`：按 1.21.1 的 `SequencedMap<RenderType, ByteBufferBuilder>` 重写 `@Shadow`
- `MixinTweaker` / `SkyHookHelper`：改为纯反射，不再依赖 accessor mixin

---

## 车万女仆兼容

**现象**　女仆 GUI 里的"YSM 模型"按钮点不动。

**根因**

1. 能力注册在 `EntityType.PLAYER` 上，而 provider 只对 `EntityMaid` 返回实例 → 服务端永远拿不到
2. 模型/贴图按钮的 C2S 发包被注释掉（沿用了 TLM 1.16 的 `NetworkHandler.CHANNEL`）

**改动**

- `MaidCapabilityEvent` → `MaidCapabilityProvider.register(event)`，注册到 `EntityMaid.TYPE`
- `TouhouMaidModelButton` / `TouhouMaidTextureButton`：恢复 `PacketDistributor.sendToServer(new YsmMaidModelPackage(...))`
- `MaidClientTickEvent`：给主人自己的女仆设置 `extraRenderFlag`
- `MaidScreenEvent`：仅依赖 `TouhouMaidCompat.isLoaded()`

---

## 崩溃修复

**现象 1**　进入存档立即崩溃。
**根因**　`GeoReplacedEntityRenderer` 把 `MaidEntityRenderer` 强转 `LivingEntityRendererAccessor`。
**改动**　`instanceof` 保护 + `MaidEntityRenderer` 实现 `IGeoEntityRenderer<EntityMaid>`
与 `LivingEntityRendererAccessor`。

**现象 2**　切换模型后每帧崩溃。
**根因**　`LivingMovementAnimationPredicate` 把 `EntityMaid` 强转 `Player`。
**改动**　全部改用 `LivingEntity`，CarryOn 判定包在 `instanceof Player` 内。

---

## 构建与工程

- 用 `clientjar` / `serverjar` 代替 `jarJar`（Java 21 上 `jarJar` 报 `Cannot expand ZIP`）
- `libs/*.jar`（约 209 MB 编译期依赖）不入库，改由 `scripts/sync-libs.ps1` 从本地 `mods` 同步
- `docs/BUILD.md`（构建步骤、NeoGradle 代理设置）、`docs/PUSH.md`（低速网络下的推送与截断重试）
