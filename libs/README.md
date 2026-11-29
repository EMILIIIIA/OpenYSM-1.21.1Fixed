# libs/

编译期依赖（`compileOnly`）放在这个目录，**不入库**（总共约 209 MB）。

这些 jar 全部来自本地 `mods` 目录里已安装的同名 mod，`scripts/sync-libs.ps1` 会从
`<versions>/mods` 里按文件名把它们复制过来。

需要的文件清单见 `scripts/sync-libs.ps1` 里的 `$required` 数组；缺任何一个都会导致
`gradlew classes` 编译失败。

> 说明：为什么不直接提交进仓库？
> 1) 209 MB 会让 clone 变慢，且这些 jar 的版权属于各自作者；
> 2) 文件名/版本随本地 modpack 变动，硬编码进仓库反而更难维护。
