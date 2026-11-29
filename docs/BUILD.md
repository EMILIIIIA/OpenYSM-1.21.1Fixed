# 构建说明

## 环境

| 项 | 版本 |
|---|---|
| JDK | Temurin 21 (`JAVA_HOME` 指向 JDK 21) |
| Gradle | 9.2.1（用仓库自带 wrapper） |
| NeoGradle | `net.neoforged.gradle.userdev 7.1.27` |
| Minecraft | 1.21.1 + NeoForge 21.1.265 |

## 步骤

```powershell
# 1. 同步编译期依赖（libs/*.jar，不入库）
pwsh -File scripts/sync-libs.ps1 -ModsDir "D:\...\versions\1.21.1-NeoForge_21.1.265\mods"

# 2. 编译并打包
$env:JAVA_HOME = "C:\Program Files\Eclipse Adoptium\jdk-21.0.12.101-hotspot"
.\gradlew.bat clientjar serverjar --console=plain
```

产物：

- `build/libs/ysm-2.6.5-NeoForge+mc1.21.1-client.jar`（客户端，也可当服务端用）
- `build/libs/ysm-2.6.5-NeoForge+mc1.21.1-server.jar`（服务端，含 commons-codec）

> 不要用 `jarJar`：在 Java 21 上会报 `Cannot expand ZIP`，用 `clientjar` / `serverjar`。

## 网络

NeoGradle 需要访问 `piston-meta.mojang.com` 拉版本清单。若直连被墙，给 Gradle 的 JVM 加代理：

```powershell
$env:JAVA_TOOL_OPTIONS = "-Dhttps.proxyHost=127.0.0.1 -Dhttps.proxyPort=7897 -Dhttp.proxyHost=127.0.0.1 -Dhttp.proxyPort=7897"
```

## 本项目相对上游（melon-444/OpenYSM-1.21.1Port）的改动

见 `git log`。主要分五块：

1. **Mixin 真正生效**：`neoforge.mods.toml` 补 `[[mixins]]`、`yes_steve_model.mixins.json` 重写（否则所有 mixin 都没加载）
2. **车万女仆兼容**：能力注册到 `EntityMaid`、模型/贴图按钮恢复发包、渲染器补 `LivingEntityRendererAccessor`
3. **崩溃修复**：`LivingMovementAnimationPredicate` 不再把 `EntityMaid` 强转 `Player`；`GeoReplacedEntityRenderer` 的名字牌/旋转访问加 `instanceof` 保护
4. **模型加载**：老版 `.ysm`（crypto 1/2）与 `.zip` 支持（GBK、外层目录、`models/` 前缀）、缺 `sha256` 兜底、`ysm.json` 段容错、启动扫描去重（3 次 → 1 次）
5. **轮盘 UI / 动画层**：配置复选框自绘、`main` 并行动画优先于 `arrow` 同名动画（换装开关生效）、动画长度 `Infinity/NaN` 兜底
