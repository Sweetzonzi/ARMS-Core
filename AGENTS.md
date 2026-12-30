# ARMS-Core — AGENTS.md

Minecraft NeoForge 1.21.1 模组（`mod_id: arms_core`，包 `io.github.sweetzonzi.arms_core`，Java 21 / Gradle 8.8），Machine-Max 的附属模组，提供机娘角色运动控制器（`MechaControl` / `MechaCharacter`）。具体版本号见 `gradle.properties`。

## 常用命令（一律带 `--offline`）

本地缓存已完备，**所有 Gradle 命令默认带 `--offline`**（联网依赖解析耗时十余分钟；仅升级版本或新增依赖时去掉）。

```powershell
.\gradlew --offline test                   # JUnit 纯逻辑回归（排除 @Tag("measurement")）
.\gradlew --offline measurementTest        # 真 PhysicsSpace 越障/地面驱动标定测量（慢）
.\gradlew --offline runGameTestServer      # 真服务端 GameTest（自动退出，退出码=失败数）
.\gradlew --offline generateGameTestStructure  # 改了场地几何后重建 empty_platform.nbt
.\gradlew --offline build                  # 构建产物（build/libs/，已排除 gametest/**）
.\gradlew --offline runClient              # 客户端运行（物理线程与控制器调试）
.\gradlew --offline runData                # 数据生成（src/generated/resources/）
pwsh -NoProfile -File tools/check_doc_refs.ps1 # 校验 AGENTS.md 与 docs/ 引用坐标
```

- **版本与源码联调**：日常并行开发默认使用固定版本二进制依赖；修改涉及 Machine-Max 与 ARMS-Core 的代码或内容时，加 `-ParmsUseUpstreamSources=true` 联调（如 `.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check`）。**仅在用户明确要求时调整版本号**；未对外发布版本获用户允许时可按原版本号覆盖发布到本机 Maven Local（已发布版本严禁同坐标覆盖）。联调步骤、开发期 `mods/` & `mods-client/` 挂载细节与 GameTest 规则见 [arms-dev-workflow](skills/arms-dev-workflow/SKILL.md)。

## 硬红线与关键约定

- **线程隔离**：主线程写 `volatile` 输入与 `SynchedEntityData`，物理线程在 `PhysicsLevelTickEvent.Pre`（`prePhysicsTick`）读取；逻辑输出经 `MechaControl.LogicStateSnapshot` 不可变发布回主线程，严禁跨线程直接读写物理状态。
- **双端权威**：服务端是唯一权威端；客户端不运行 `MechaCharacter` 与 `MechaLogicStateMachine`，仅运行空壳 `MechaControl`（`hasBody() == false`）推进表现层动画与呈现位姿。
- **Mixin 约束**：`arms_core.mixins.json` 声明 `io.github.sweetzonzi.arms_core.mixin.*` 为 Mixin 独占包，**不得放入测试类或被外部直接引用的类**。调用 Mixin 注入成员必须强转为接口（`((IArmsHost) player).applyPose(...)` 或 `common/ArmsCore.java#bindHostOf`）。网络包处理可能分收包线程与服务端主线程两遍进入 `@WrapMethod`，状态只在执行方法体那一遍持有。
- **Bedrock 动画符号**：Bedrock 动画 JSON 为导出文件值——手写或代码生成 JSON 时，相对于 Blockbench 右手系须对 `rotation` 的 X/Y 与 `position` 的 X 取反（Spark-Core 的 `OBoneAnimation` 读入时取反还原）。完整四段链路与实例见 [代码架构与约定参考](docs/代码架构与约定参考.md)。
- **GameTest 边界**：测试网格位于随机原点（±1.5e7，float32 步长约 1 格），**GameTest 无法测量位移与速度**（这类验证走 `measurementTest`）；批次名必须独占（避开 `BallisticsFramework` 的 `defaultBatch`）；结构模板 `empty_platform.nbt` 须事先存在。
- **代码风格**：UTF-8 编码；主/测试源码集均启用 Lombok（`@NotNull`/`@Nullable` 标在字段上以透传至生成的 getter）；动画播放走 `MechaPlayAnimAction`，不直接构造引擎 `PlayAnimAction`；新增逻辑状态机节点同步更新 `MechaLogicStateMachine` 的 `children`，新增表现层姿态节点同步更新 `MechaAnimPreset`。
- **Git 局部撤销禁令**：严禁对混有其它未提交改动的文件执行 `git checkout -- <文件>` / `git restore <文件>`；仅局部删除临时代码时逐处编辑，拿不准先临时提交存档，撤销后复跑 `test` 并核对 `git status --short`。
- **文档与代码注释红线**：代码注释/Javadoc 必须结论自足、只写约束不写实验读数、**严禁出现 `docs/` 路径或 `§` 节号**（指代码用 `{@link 类#成员}`）；`docs/` 与 `AGENTS.md` 禁止以旧版本为基线的差分残留，且所有外部坐标须用 `路径#符号`（活引用）或 `路径:行 @ 提交`（历史快照）。编辑文档或注释后必须按 [arms-doc-audit](skills/arms-doc-audit/SKILL.md) 审查并跑通 `tools/check_doc_refs.ps1`。

## 核心入口速查

源码位于 `src/main/java/io/github/sweetzonzi/arms_core/`：

- 入口与注册：`ARMS.java`、`common/MechaCoreRegistry.java`、`common/ArmsCoreServerEvents.java`、`network/ARMSNetwork.java`
- 机甲与控制核心：`common/ArmsCore.java`、`common/control/MechaControl.java`、`common/control/MechaCharacter.java`、`common/control/state/MechaLogicStateMachine.java`
- 宿主与输入摄入：`common/IArmsHost.java`、`mixin/PlayerHostMixin.java`、`common/HostPositionIntake.java`、`common/MechaInputHandler.java`
- 客户端与表现：`client/ARMSClient.java`、`client/MechaPlayerRenderer.java`、`common/control/presentation/MechaAnimPresenter.java`、`common/control/presentation/MechaMolangContext.java`

## 技能与按需阅读索引

| 场景 | 目标文档 / 技能 |
| --- | --- |
| 编辑文档、Javadoc 或注释后自检 | [arms-doc-audit](skills/arms-doc-audit/SKILL.md) |
| 复合源码联调、发布 Maven Local、排查 `mods/` 冲突、GameTest / Git 撤销 | [arms-dev-workflow](skills/arms-dev-workflow/SKILL.md) |
| YSM 人物 Blockbench 工程适配为机娘模型 | [arms-ysm-adaptation](skills/arms-ysm-adaptation/SKILL.md) |
| 修改逻辑状态机、表现图或双端动作同步 | [状态机包指南](src/main/java/io/github/sweetzonzi/arms_core/common/control/state/AGENTS.md) |
| 查完整类职责表、线程/运动机制、Bedrock 动画符号链、单元测试清单 | [docs/代码架构与约定参考.md](docs/代码架构与约定参考.md) |
| 检索全部设计方案与调研文档 | [docs/文档索引.md](docs/文档索引.md) |
| 查开发期 `mods/` / `mods-client/` 挂载原理与资源生成 | [skills/arms-dev-workflow/references/dev-mods-and-build.md](skills/arms-dev-workflow/references/dev-mods-and-build.md) |
