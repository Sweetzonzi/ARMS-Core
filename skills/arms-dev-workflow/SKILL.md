---
name: arms-dev-workflow
description: ARMS-Core 构建、复合源码联调、Maven Local 发布、三条测试车道（JUnit/measurementTest/GameTest）、开发期 mods 目录挂载、技能联接建立及 Git 局部撤销纪律的操作手册。适用于联调 Machine-Max/Spark-Core/BallisticsFramework、排查类路径或 GameTest 失败、生成资源/结构模板及安全回滚未提交改动。
---

# ARMS-Core 开发、联调与测试运行手册

## 一、离线构建与复合源码联调

依赖已全部缓存于本机 Gradle 缓存，**所有 Gradle 命令默认带 `--offline`**（联网解析会耗时十余分钟）。仅在升级 `neo_version` / `minecraft_version`、新增依赖或改了版本号时去掉 `--offline`；缺缓存时 Gradle 会明确报错，不会静默漏解析。

### 默认二进制 vs 上游源码模式

| 依赖 | 源码目录 | 默认二进制坐标 |
| --- | --- | --- |
| Spark-Core | `../Spark-Core` | `io.github.solarmoonqaq:spark-core-neoforge` |
| BallisticsFramework | `../BallisticsFramework` | `io.github.sweetzonzi:ballistics_framework-1.21.1-neoforge` |
| Machine-Max | `../Machine-Max` | `io.github.sweetzonzi.machine_max:MachineMax-1.21.1` |

`settings.gradle#includeUpstreamBuild` 引入同级工程，`repositories.gradle#useGlobalDependencySubstitutionRules` 根据 `-ParmsUseUpstreamSources=true` 启用源码依赖替换。可通过 `spark_core_dir` / `ballistics_framework_dir` / `machine_max_dir` 覆盖目录。

```powershell
# 上游源码联调（要求三个同级目录全部存在，缺一即报错，不静默回退）
.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check
.\gradlew --offline -ParmsUseUpstreamSources=true runClient
.\gradlew --offline -ParmsUseUpstreamSources=true runGameTestServer
```

- **版本纪律**：仅在用户明确要求时调整 `../Machine-Max/gradle.properties#mod_version` 或 `./gradle.properties#machine_max_version`。
- **更新本地 MM 制品**：核对两侧版本号一致后，在 ARMS-Core 根执行：
  ```powershell
  .\gradlew --offline :Machine-Max:publishToMavenLocal
  .\gradlew --offline check
  ```
  涉及客户端启动时再跑 `.\gradlew --offline runClient` 验证加载的是 Maven Local JAR。已对外发布版本不得用不同内容覆盖同一坐标；Maven Local 为多工作树共享，避免并发写入同一坐标。
- **并发提示**：源码模式下复合构建可能占用上游 `build/` 下的 JAR 并带入上游开发期依赖，并行联调时错开构建或使用独立工作树。

## 二、三条测试车道

| 车道 | 命令 | 覆盖与耗时 |
| --- | --- | --- |
| JUnit 回归 | `.\gradlew --offline test` | `src/test/java/` 纯逻辑与力学（排除 `@Tag("measurement")`），12–60 s |
| 标定测量 | `.\gradlew --offline measurementTest` | 真 `PhysicsSpace` 越障/步进/地面驱动测量（`RigidBodyControllerMeasurementTest`、`GroundDriveRefactorMeasurementTest`），分钟级 |
| GameTest | `.\gradlew --offline runGameTestServer` | 真 `ServerLevel` + 真物理线程 + 真服务端 tick，覆盖 `common/gametest/` 各批次集成用例；跑完自动退出，退出码 = 失败的必要用例数 |

### GameTest 关键约束

- **测不了位移与速度**：测试网格落在随机原点（±1.5e7），float32 量化步长约 1 格，详见 `docs/GameTest车道指南.md`。
- **类声明与批次**：放 `src/main/java/**/gametest/`，标 `@GameTestHolder(ARMS.MOD_ID)` + `@PrefixGameTestTemplate(false)` + `@GameTest(template = "empty_platform", batch = ...)`。**批次名必须独占**，避免撞上 `../BallisticsFramework` 占用的 `defaultBatch`。
- **不进发布包**：`build.gradle` 在 `tasks.withType(Jar)` 中排除 `io/github/sweetzonzi/arms_core/common/gametest/**`（GameTestServer 读 `build/classes`）。
- **结构模板必须事先生成**：`GameTestRunner` 在 `createStructuresForBatch`（早于 `@BeforeBatch`）读取 `src/main/resources/data/arms_core/structure/empty_platform.nbt`。修改场地几何后运行 `.\gradlew --offline generateGameTestStructure`（源码在 `src/test/java/**/tools/GenerateGameTestStructure.java`）。
- **测试类不得放 `mixin` 包**：`arms_core.mixins.json` 声明 `io.github.sweetzonzi.arms_core.mixin.*` 为 Mixin 独占包，直接引用会抛 `IllegalClassLoadError`。

## 三、开发期 mod 目录、资源生成与 IDE 调试

开发期 `mods/` 与 `mods-client/` 挂载原理、`LegacyClasspath` 陷阱、GeckoLib/Spark 撞包排查、资源元数据生成及 VS Code 调试项配置见 [开发期 mod 与构建细节](references/dev-mods-and-build.md)。

## 四、本地技能目录联接

Git 只跟踪 `skills/`，本地 `.agents/skills` 通过目录联接暴露（已忽略）。核对已有联接用 `Get-Item -Force .agents/skills`，缺失时在仓库根重建：

```powershell
New-Item -ItemType Directory -Path .agents -Force | Out-Null
if (-not (Test-Path -LiteralPath .agents/skills)) {
    New-Item -ItemType Junction -Path .agents/skills -Target (Resolve-Path -LiteralPath skills).Path
}
```

## 五、Git 局部撤销纪律

- **拿不准能否安全回滚就先提交**：未提交改动在 `git checkout` / `git restore` / `git stash drop` 面前无保护。
- **`git checkout -- <文件>` / `git restore <文件>` 仅用于放弃整个文件的全部未提交改动**，执行前先跑 `git diff --stat <文件>` 逐项核对。
- **禁止用文件级回滚撤销文件内的局部改动**（例如同文件里混有正式重构与临时探针代码）：逐处编辑删除临时代码。
- 撤销后必须复跑 `.\gradlew --offline test` 并用 `git status --short` 核对文件清单。
- 临时诊断代码与探针测试在本轮结束前清理，或在同文件已有正式改动时先提交正式改动再加入。
