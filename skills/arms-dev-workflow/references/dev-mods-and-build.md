# 开发期 mod 目录、资源生成与 IDE 调试细节

## 一、开发期 mod 目录（仓库根）

| 目录 | 内容 | 挂载点 | 加载范围 |
| --- | --- | --- | --- |
| `mods/` | 双端：Curios、SuperbWarfare | 私有配置 `devMods` → main 的 `runtimeClasspath` | `runClient`、`runServer`、`runGameTestServer`、`runData` |
| `mods-client/` | 客户端专用：DistantHorizons、Iris、Sodium、AutoJS | 私有配置 `devClientMods` → `runClient` 的 `classpathProvider` | 仅 `runClient` |

### 挂载规则与排查

- **jar 不入库**：两目录只提交 `README.md`，`.gitignore` 忽略 `*.jar`。AutoJS 通过 `autojs_version` 由 Gradle 从 Sighs Maven 解析并进入 `devClientMods`。
- **禁止写进 `runtimeOnly`**：本地文件依赖无坐标，进入 `runtimeElements` 后会被下游消费或发布带出；`runtimeClasspath` 不属于任何 variant。
- **判据在 JVM 类路径**：moddev 的 `RunGameTask.exec()` 读取 `classpathProvider`（由 `setupRunInGradle` 填自 `sourceSet.runtimeClasspath`），FML 的 `UserdevLocator` 通过 `DevEnvUtils` 在 `java.class.path` 上扫描 `META-INF/neoforge.mods.toml`。
- **禁止挂 `<run>AdditionalRuntimeClasspath`**：它只写入 `build/moddev/<run>LegacyClasspath.txt`，由 `BootstrapLauncher` 建 MC-BOOTSTRAP 模块层并取代 `java.class.path`，moddev 2.0.141 将其定位为无 `FMLModType` 的普通库（`VersionCapabilities.legacyClasspath()`），不会被当成 mod 扫描。
- **客户端 mod 禁止进 `mods/`**：四个 run 共用 main 的 `runtimeClasspath`。例如 DistantHorizons 在 `ServerAboutToStart` 将服务器强转为 `DedicatedServer`，会导致 `GameTestServer` 以 `ClassCastException` 启动失败。
- **GeckoLib 与 Spark 禁止放 `mods/`**：与 Maven/上游传递的同名模块同时在类路径上会触发 ModLauncher `ResolutionException`（`Modules geckolib and geckolib.neoforge export package …`）。GeckoLib 由 Spark-Core / Machine-Max 的 Maven 依赖提供；Spark 在复合构建时随 Spark-Core 的 `implementation(files(fileTree("mods")))` 传递。
- **IDE 启动差异**：从 IDE 发起的 run 及 `gradlew --offline createClientLaunchScript` 共用 main 的 `runtimeClasspath`，只带 `mods/`；`mods-client/` 的 `classpathProvider` 仅经 `gradlew --offline runClient` 生效。
- **核对最终生效列表**：以 `run/logs/latest.log` 中 `ModDiscoverer` 输出的 Mod List 为准；`build/moddev/*LegacyClasspath.txt` 仅是 MC-BOOTSTRAP 模块层清单。

## 二、构建元数据与资源生成

- `src/main/templates/META-INF/neoforge.mods.toml` 的 `${...}` 占位符由 `generateModMetadata` 任务的 `replaceProperties` 映射替换。
- `src/main/resources`、`build/generated/sources/modMetadata` 与数据生成目录 `src/generated/resources` 一并进入 `sourceSets.main.resources`。
- 新增资源后若 IDEA 未识别，执行 `.\gradlew --offline neoForgeIdeSync` 或 `.\gradlew --offline generateModMetadata`。

## 三、IDE 调试与日志开关

- `.vscode/launch.json` 已配 `Client` / `Data` / `GameTestServer` / `Server` 启动项，依赖 `build/moddev/*RunProgramArgs.txt`。文件缺失时运行 `.\gradlew --offline prepareClientRun` 或 `prepareGameTestServerRun` 等生成。
- 运行工作目录为 `run/`（NeoForge MDK 生成，首次运行拉取 MC 资产）。
- 状态机转移日志：`MechaLogicStateMachine.DEBUG_LOG = false`，调试时可临时设为 `true`。
- 运动参数集中于 `common/control/attr` 下的 `MechaWalkingAttr` 与 `MechaJumpAttr`。
