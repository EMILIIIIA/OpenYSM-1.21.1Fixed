# CHANGELOG

本文件记录本构建相对上游公开源码的全部修改。每条包含：**现象** → **根因** → **改动**。

---

## v2.6.5-1.21.1-fix6

### TaCZ 趴姿与行走

- TaCZ 趴姿沿用模型自带的长发补偿，保留持枪动画已写好的轨道。
- 趴姿借用站姿开火、换弹或近战动画时，只将手臂和手持物轨道叠到趴姿上。
- 旧版持枪行走与普通行走腿部轨道相同、但缺少裙摆轨道时，补齐缺失轨道。

### 宵宫与 xtllxpf

- 旧版宵宫的箭矢贴图归到箭矢模型。已生成的旧缓存也会滤掉人物贴图表里的箭矢图。
- 修正 xtllxpf 两份几何中右手误挂到左前臂的问题。右手物品沿自己的动画骨骼链移动。

### 手持剑和 TaCZ 疾跑

- 三月七的替换剑在挥剑层缺少局部握持位置和角度时，沿用模型自带的静态握持关键帧。原版物品挂点被设为零缩放时直接跳过渲染。
- TaCZ 的普通疾跑与持枪疾跑腿部关键帧完全一致时，只补持枪疾跑缺失的裙摆轨道。纯通用的腿部疾跑剪辑可回退到模型自带的疾跑，持枪上身控制器继续执行。

### 代码评审修复

- **H-01、M-19** 动画队列满时在提交线程执行任务。同一实体保留已有的在途结果，避免反复提交。
- **H-02～H-04、M-03** 模型发送使用 Netty 出站背压和 5 秒单包等待预算。失败停止传输，同步队列拒绝任务时会记录告警。
- **M-01、M-02、M-15、M-16** 模型分块通过独立的有界传输池流式读取。专用服的并发由 `ThreadCount` 控制，所有下载共享 `BandwidthLimit`。
- **M-04、M-05** 模型信息跟随实体生命周期，并沿用玩家 NBT 保存选择。客户端玩家能力的创建按实体身份原子执行。
- **M-06～M-09、M-14** 缓存索引和完整性校验放到后台。断线统一在客户端主线程清理，模型分块分配上限为 128 MiB，服务端缓存使用原子替换，按需加载队列满时延后重试。
- **M-11、M-13、M-17** 登录提醒绑定连接并由客户端 tick 驱动。动画异常时清理延迟缩放列表，纸娃娃退出渲染时恢复渲染状态。
- **M-18** `/ysm model reload` 在后台执行扫描，扫描过程中沿用已发布的模型列表。

## v2.6.5-1.21.1-fix5

**现象**　开光影（Iris）时，玩家的影子仍是原版史蒂夫形状，不是 YSM 模型。

**根因**　光影兼容层 `OculusCompat` 写死查找 modId `oculus`（1.20.x 的 Oculus 时代命名），
但 1.21.1 上光影模组的 modId 是 `iris`。于是 `init()` 从未命中，`IS_LOADED` 恒为 `false`，
`isPBRActive()`（= `IrisApi.isRenderingShadowPass()`）永远返回 `false`，
影子渲染阶段识别不出自己在影子 pass 中，原版本体没有被取消/替换。

**改动**　`OculusCompat.init()` 改成先查 `iris` 再回退 `oculus`。

**结果**　日志实测影子 pass 中 `RenderPlayerEvent.Pre` 命中 263 次且全部取消原版渲染（`shadowPass=true canceled=true`），
影子变为 YSM 模型。

**另注（非模组代码问题）**　左上角纸娃娃（`yes_steve_model:ysm_extra_player`）掉帧是 Gnetum 的 HUD 多帧分摊导致：
`config/gnetum.json` 的 `maxFps=20`、`numberOfPasses=3`，并把该元素排在 pass 3。
将 `mapVanillaElements["yes_steve_model:ysm_extra_player"].enabled.value` 改为 `OFF`（逐元素白名单）即可恢复每帧渲染。

---

## v2.6.5-1.21.1-fix4

- 客户端先登记服务端目录，再按需从磁盘解析自身、附近实体和预览模型，闲置后释放模型、贴图和音频资源。
  磁盘缓存传输继续沿用原协议。**用户实测**同一套约 900 个模型的整合包，客户端内存占用约 9 GB → 4 GB。
- 离开单人世界后清除已加载的自定义模型，并恢复上次单人世界的本地模型目录和模型包信息。
- 已上传贴图重新取得句柄时复用原资源 ID，将回收归属转交给新句柄，避免旧贴图遗留在纹理管理器里。
- ZIP 读取放弃解码失败时的部分结果，完整按 GBK 重试，并对两种编码执行外层目录归一化。
- MoLang 增量反馈独立标记存档写入，在服务端 tick 或玩家退出时保存，继续使用既有的增量同步。
- 序列化旧式模型前跳过缺少底图的投射物或载具，保留玩家主体和有效子模型。
- 在 NeoForge 21.1.265 隔离客户端验证了 925 个目录条目的按需加载，以及原日志中 35 个失败模型的重新建缓存。

---

## fix3 · 玩家：选择的模型在完全退出游戏后被重置为默认

**现象**　选好的模型（含贴图、换装状态），只要完全退出游戏再启动、重进存档，就变回服务端 cfg 里的默认模型。
只退出到标题再进同一个世界时又是好的（同一进程内 capability 缓存还在），所以容易误判成“加载慢”。

**根因**　`ModelInfoCapability` 是纯内存对象（按 UUID 存在 `ModelInfoCapabilityProvider` 的
`ConcurrentHashMap` 里）。provider 上虽然有 `serializeNBT(Entity)` / `deserializeNBT(Entity, CompoundTag)`，
但这两个方法**带 Entity 参数**，NeoForge 的持久化机制只认 `INBTSerializable`（无参 `serializeNBT()`），
因此从来不会被调用 —— 玩家数据里根本没有存过模型选择。

**改动**　用玩家持久化 NBT 存：

- 键：`yes_steve_model:model_info`（模型 id / 贴图 / `mandatory` / `disabled` / molang 变量表）
- 写入：`C2SRequestSwitchModelPacket` 切换成功后立即写；`/ysm model set` 命令同样写；
  `CapabilityEvent.onServerTick` 在 capability `dirty` 时兜底再写一次
- 恢复：`CapabilityEvent.onEntityJoinLevel` 先恢复再发同步包，且**校验模型确实存在于服务端模型列表**
  （存档残留、模型包被删时不会变成无效模型）

molang 变量一起保存，所以换装（`v.roaming.*`）、表情等状态也能跨重启保留。

---

## fix3 · 加载：本地玩家的模型优先解析

**现象**　进世界后要等十几秒才看到自己的模型，期间显示默认模型；实测 926 个模型解析耗时 14.0 秒。

**根因**　`ClientModelManager.modelPhraseExecutor` 是**单线程**，进世界时按服务端下发顺序把
900 多个模型逐个解析，玩家自己用的那个常常排在很后面；缓存只避免下载，解析仍是每次全新进行。

**改动**　新增独立的优先解析线程（`YSM-Model-Parse-Priority`）：

- 自身模型同步包到达时（`S2CSetModelAndTexturePacket.applyOnClient`，判断 `entity == 本地玩家`）
  调用 `ClientModelManager.prioritizeLocalModel(modelId)`
- 该方法校验本地缓存有效后，把该模型交给优先线程立刻解析，走与普通模型相同的
  `parseAndLoadModel → processModelData` 流程
- 新增 `parseClaimed` 集合（ConcurrentHashMap key set）保证同一模型不会被主队列和优先线程重复解析；
  重新握手时与队列一起清空

**结果**　自己的模型通常 1 秒内出现，其余模型继续后台排队解析。

---

## 动画：换装开关、滑翔姿态、表情三者的应用顺序

**现象**　三种互相牵连的症状，最初只在个别模型上出现：

- 二阶堂真红、小黑等模型：点换装/表情开关，变量确实变了（`v.roaming.cloth` 0→1），模型不动
- 修好上一条后：真红换装“闪一下新外观又退回”
- 再修之后：三月七**表情**失效（猫耳、外套正常），或者洛琪希/伊蕾娜鞘翅飞行时**站着不动、扫帚消失**

**根因**　`pre_parallel` 剪辑里混了两类数据，对应用时机的要求相反：

| 数据类型 | 示例 | 要求 |
|---|---|---|
| 旋转 / 位移 | `Root pos = v.roaming.dress*0.3+…` | 必须在 `main` **之前**，否则会盖掉滑翔等状态姿态 |
| 缩放（骨骼可见性） | `Apron scl = v.roaming.apron` | 必须在 `main` **之后**、`parallel` **之前** |

而三月七的表情条件在 `parallel6`（`En/TuShe/WeiXiao scl = v.t8 == N`），所以 `pre_parallel` 的缩放
不能晚于 `parallel`；扫帚骨骼由 `elytra_fly` 缩放，又不能被 `pre_parallel` 覆盖。

**改动**　`AnimationProcessor.tickAnimation` 拆成三段式：

```
main → pre_parallel(仅缩放) → parallel
```

且延后的那一遍只对**本帧还没被其它控制器缩放过**的骨骼生效
（`snapshot.isCurrentlyRunningScaleAnimation == false` 才写）。
这样换装部件（只有 `pre_parallel` 会缩放）开关生效，而扫帚（`elytra_fly` 已缩放）保留动画值。

**结果**　真红/小黑换装、三月七表情+猫耳+外套、洛琪希/伊蕾娜鞘翅姿势与扫帚、亚托莉头发全部正常。

---

## 动画：非有限长度剪辑导致换装“闪一下又退回”

**现象**　换装开关点下去，模型闪现新外观后立刻回到旧外观。

**根因**　部分剪辑长度字段解析成 `Infinity`（数据里就是 `00 00 80 7f`）。这类剪辑绝大多数是
“常驻叠加层”（关键帧集中在 `t=0`，表达换装可见性）。此前兜底成 **1 tick**，导致循环在 1 tick
内反复回卷，变换时有时无：有值时显示新外观，没值时旧外观生效。

**改动**　`YSMClientMapper.mapAnimations`：非有限 / ≤0 的长度兜底改为 **1200 tick（60 秒）**，
让 `t=0` 的关键帧作为常量持续生效。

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
