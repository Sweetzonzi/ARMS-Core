# ArmsEntity：无人承载实体的客户端同步与持久化（实现说明）

> 状态：已按选定的 A 方案落地。`ArmsEntity` 是只做无人承载的专用宿主实体，注册 id 为
> `arms_core:arms_entity`。本阶段不含玩家接管、远程驾驶、释放或跨维度携带核心。

## 一、边界与宿主

### 1.1 核心与壳的职责

| 项 | 实现 |
| --- | --- |
| 身份 | 实体保存稳定 `coreId`（`UUID`）；它与壳自己的原版实体 UUID 分开，装配完成、读档、重启后都不更换。`common/entity/ArmsEntity.java#getCoreId` |
| 绑定 | `ArmsEntity` 直接实现 `common/IArmsHost.java#IArmsHost`；服务端字段指向活核心，客户端字段指向只读镜像。`setControlledArmsCore` 保持双向唯一绑定，解绑清输入、位置摄入作用域与冲刺旗标。 |
| 不建默认物理体 | `ArmsEntity#shouldCreateDefaultPhysicsBody` 返回 `false`；自身 `noPhysics = true`、`setNoGravity(true)`，`move` 忽略所有位移，绑定后的 `lerpTo` 清插值步数。真实接触由 `ArmsCore` 的控制器与 SubPart 刚体承担。 |
| 位置与朝向回写 | 核心主线程采样经 `ArmsEntity#applyPose` 写成 `实体脚底 = 探针中心 − MechaBodyPreset.HALF_TOTAL`，同时写身体偏航与头部目标偏航；`applyVelocity` 把 m/s 换算成每 tick 位移镜像。快照、存档与渲染都以这份回写为准。 |
| 生命值与受击 | 真正原版 `LivingEntity` 生命值，默认与最大生命值均为 500，便于累计伤害测试。带命中几何的 incoming 伤害先由零件装甲结算，再汇总投递回壳的原版 `hurt`；无源位置伤害（虚空、饥饿等）没有可复检几何，仍直接走壳的原版流程。死亡、掉落禁用与移除规则见下文。 |
| 玩家宿主 | `mixin/PlayerHostMixin.java#PlayerHostMixin` 与玩家路径保持原职责，用全局核心通道，不参与本实体的 NBT 持久化。带命中几何的 incoming 伤害同样先由零件装甲结算，再经共享账本投递回玩家自己的原版 `hurt`。 |

### 1.2 伤害路由与生命值落地

| 阶段 | 实现 |
| --- | --- |
| 宿主代理识别 | `common/entity/ArmsEntity.java#ArmsEntity` 直接实现 `BallisticsFramework` 的 `BFHitResolver`，不实现 `BFHurtTarget`。带几何的 incoming 原始 `hurt` 由协议的 `BFHurtInterceptor` 按情况 3 交给代理解析；没有源位置、无法构造复检射线的原版伤害留给壳自己处理。 |
| 几何复检 | `ArmsEntity#resolveHit` 只在服务端且核心绑定于自身时转给 `common/ArmsCore.java#resolveHitFor`。后者用 `RayQueryContext` 对只读物理快照发射 `hitPoint + delta` 射线，只接受属于本装配体、未移除且命中箱激活的 SubPart，并把命中箱写入 `MMDamageExtensions.HIT_BOX`；已摧毁但未移除的残骸仍可命中并继续推进摧毁倒计时，未激活的命中箱不命中，结果带修正命中点与法线。无可用核心、射线无效或只命中其他几何时返回 `null`。 |
| 零件结算 | 协议把第一趟伤害交给命中的 `SubPart#hurt`，由 Machine-Max 的装甲、耐久、子系统、`SubPartDamageEvent` 和冲击结算处理。协议外伤害经 `SubPart#createContextFromVanilla` 补出与来源一致的入射方向（爆炸径向、投射物飞行方向、活体视线、其余来源位置径向），使物理冲量同时生效。每个零件的 `postTick` 在本 tick 的 `LevelTickEvent.Post`（NORMAL）结算，然后调用 `IPartAssembly#onPartDamage(AbstractPart, List<SubPartHitDamage>)`。 |
| 汇总与投递 | `ArmsCore#onPartDamage` 把每条 `vehicleDamage` 与按命中箱和当前耐久算出的残余穿深入账，并记录本批第一条命中的协议上下文。本仓库 `ArmsCoreServerEvents#onPostTick` 的 `EventPriority.LOW` 晚于零件结算，调用 `ArmsCore#deliverPendingDamage` 将本 tick 同一核心的全部零件伤害求和后只投递一次；来源、命中几何、扩展与回调沿用第一条命中。投递走 `BFDamageApi.deliverTo(shell, ctx)`，因此壳的原版护甲、附魔、伤害事件、无敌帧、死亡与致命伤注销核心流程照常生效，且不会再次路由回零件。 |

玩家宿主与 `ArmsEntity` 共用这套宿主代理接线：两边的 `resolveHit` 都委托 `common/ArmsCore.java#resolveHitFor`，零件伤害都汇总进同一份账本，再按各自的宿主实体投递。区别只在未承载可用核心时：玩家没有机体，返回原版直通目标以保留人类形态的受击语义；壳没有这种状态。壳与玩家穿戴的 `BFArmorMaterial` 护甲由 `BFDamageApi.deliverTo` 的承载者护甲层处理，没有协议护甲时投递数值只由汇总后的 `vehicleDamage` 决定。投递一次后即清空，不重试；核心被移除或摧毁时清空未投递项。

### 1.3 宿主是显式能力，不是所有生物的状态

`common/IArmsHost.java#IArmsHost` 只规定宿主实体必须是 `LivingEntity`，并给出绑定、位姿、速度、冲刺的落地口。只有准备放入机体的实体类才实现它：当前是玩家（经玩家 Mixin）和 `ArmsEntity`。普通生物不获得宿主字段、无人策略、默认物理体改写或存档字段。未来的专用宿主自行实现接口与生命周期。接口定义“谁承载这台机体”，不提出“谁有权驾驶”；无人阶段没有玩家上行，服务端脚本、命令或 AI 继续经核心的快照/事件入口驱动。

### 1.4 特性载体按实体类型选择

`ArmsEntity` 用 NeoForge 的 `IEntityWithComplexSpawn`（`ArmsEntity#writeSpawnData` / `readSpawnData`）把完整客户端初值放在自己的生成数据里；后续增量用专用的 `ArmsEntitySyncPayload` 按实体网络 id 寻址，与玩家宿主一样经维度广播发送，未追踪该实体的客户端按 id 查不到壳即丢弃。玩家宿主仍走原 `ArmsCoreCreatePayload` / `MechaCoreSyncPayload` 路径。核心切换、远程接管和附件复制均不属于本阶段；实体范围投递留待网络专项优化。

## 二、客户端同步

### 2.1 单一创建载体与镜像所有权

对 `ArmsEntity` 拥有的核心，实体生成包是唯一创建边界：

1. 服务端在 `common/entity/ArmsEntity.java#spawn` 先建立 `ArmsBodyData` 的完整初值快照与 `ArmsCore`，绑定壳后再把实体加入世界。
2. 生成数据包含生成数据版本、`coreId`、带 `schema_version` 的身体 NBT，以及原版 `SynchedEntityData` 的非默认初值（强制包含位置与偏航）。同步字段列表由 `common/network/SyncedDataCodec.java#writeValues` 与 `SyncedDataCodec#readValues` 编解码，实体增量与玩家宿主增量共用同一格式；同一份 `ArmsCoreSnapshot` 的磁盘投影则是 `ArmsEntitySnapshot#toDiskTag`。
3. 客户端 `ArmsEntity#readSpawnData` 只暂存数据；在 `ArmsEntity#ensureClientMirror` 中等待部件定义就绪后解码 `ArmsBodyData`，用 `ArmsCore.newClientInstance` 建立只读镜像，写入实体字段并登记到 `MechaCoreRegistry` 的实体镜像表。镜像不参加本地玩家绑定、输入采集、`sendAllTo` 或全局创建/移除包。镜像入世之前不绘制原版替代模型。
4. 部件定义未就绪时，`ArmsEntity#queueClientDelta` 把针对该实体的增量并入待物化初值，事件也暂存；这不会创建核心。定义就绪物化后一次性应用，过后增量直接应用。若物化失败，壳保持惰性，增量不再接收。

### 2.2 增量、位姿与子系统

| 内容 | 机制 |
| --- | --- |
| 核心同步字段增量 | `common/ArmsCoreServerEvents.java#syncToClients` 在服务端主线程稳定采样后，对 `ArmsEntity` 宿主构造 `ArmsEntitySyncPayload(entityId, coreId, dirty, events, reset)`，随维度广播发送。客户端 `ArmsEntitySyncPayload#handle` 先按实体网络 id 找到本地追踪中的壳，再核对该壳镜像的 `coreId`；实体或匹配镜像不存在时不解码成新核心。 |
| 位姿心跳 | 每个同步拍仍至少携带 `DATA_POS` 与 `DATA_YAW`；客户端镜像按原 `PoseDelayBuffer` 节奏推进，`MechaPoseDelayTick` 同时推进玩家核心与实体镜像。 |
| 客户端摆放与渲染 | `common/entity/ArmsEntity.java#applyClientPresentation` 把实体脚底、偏航和速度对齐到镜像呈现区间的右端；`client/ArmsEntityRenderer.java#ArmsEntityRenderer` 在渲染期按插值位置绘制。`client/ArmsBodyRenderer.java#renderBodyParts` 是从原玩家渲染器抽出的共用部件绘制，玩家与壳走同一套 SubPart 呈现位姿。 |
| 子系统同步 | `ArmsCore#tickBody` 统一经 `SubsystemController#flushSync` 向所在维度广播增量 `SubsystemSyncPayload`；客户端镜像物化完成后发 `ArmsEntityMirrorReadyPayload`，服务端收到后经 `SubsystemController#pushAllTo` 向该玩家补发子系统全量值，避免早期批次在镜像尚未物化时丢失。当前不做实体范围投递，同维度未追踪该实体的客户端可能对未知子部件记录错误日志，留待网络专项优化处理。 |
| 核心进表与清理 | `MechaCoreRegistry#addServer` 不为实体拥有的核心向维度广播创建包；`removeServer` 对这类核心不发维度移除包，而由实体自身的移除让客户端收掉壳；`MechaCoreRegistry#addClientEntityMirror` 的镜像生命周期由实体移除/注销关闭。协议版本为 `arms_core:11`。 |

## 三、持久化

### 3.1 根与落盘格式

**存档根是 `ArmsEntity` 的实体 NBT。** 选择直接写实体 NBT，不注册 `AttachmentType<ArmsCore>`：后者要求 `ArmsCore` 长期支持一种尚未装配的半成品形态，并把惰性构造拆散到所有核心方法；实体 NBT 把“未入世数据”留在实体自身，入世时构造真正的 `ArmsCore`，不制造占位核心。实体附件与玩家附件仍是未来玩家持久化可评估的路线，不参与本阶段。

`ArmsEntity#addAdditionalSaveData` 写入 `ArmsCoreId` 与 `ArmsCoreSnapshot`；后者包含 `schema_version`、`assembly_id` 和 `body`。`body` 复用服务端 `ArmsBodyData.codec(false)`。实体自身的 `Pos`、`Rotation`、`Health` 等由原版保存。客户端镜像永不落盘。

### 3.2 检查点包含什么

| 内容 | 处理 |
| --- | --- |
| 装配体身份与组成 | `ArmsBodyData` 自身含 `assembly_id`、名称、核心件 UUID、素体引用、成员 DTO 与连接；`ArmsCore#saveBody` 写入自身 `assemblyId`，构造与恢复入口只接受与数据一致的 UUID，`ArmsCore#applyBodySnapshot` 拒绝换 UUID。 |
| 部件与子零件状态 | `ArmsBodyData` 复用已有 DTO：部件身份/外观/耐久/做旧，连接，子零件 `PosRotVelVel`、连接点数据、子系统已实现的 `saveData`。读取时 `ArmsBodyAssembly#restore` 以 `FULL_STATE` 重建结构。 |
| 恢复初值 | 壳入世时 `ArmsCore#initializePlacementState` 用实体脚底位置加 `HALF_TOTAL` 得探针中心、实体偏航与种子；清控制器与全部 SubPart 的线/角速度（同时写物理刚体与同步容器），逻辑变量取构造默认值。第一版不恢复保存前速度、输入、动画瞬时状态或控制器刚体/求解器缓存。 |
| 核心级逻辑变量与壳生命值 | `MechaControl` 自己的能量、模式、逻辑状态变量不在 `ArmsBodyData` 自动覆盖范围，第一版醒来取默认值；壳的真实生命值在其他原版 NBT 字段中随实体保存。 |
| 瞬时数据与镜像 | 不保存输入、离散事件、呈现缓冲、客户端镜像、Bullet 对象和求解器状态；这些在重启后重建。 |

### 3.3 主线程稳定采样与读档

- **采样时机。** `ArmsCoreServerEvents#syncToClients` 每 tick 先完成服务端同步字段与宿主位姿写入，再调用 `ArmsEntity#updateServerCheckpoint` 捕获不可变快照。`addAdditionalSaveData` 只写这份主线程缓存，不遍历物理线程对象；一次捕获失败保留上一份完整快照。新生成实体在加入世界前已建立初值检查点。
- **解码不启动运行。** `ArmsEntity#readAdditionalSaveData` 只校验版本、身份并暂存原始快照。核心、Bullet 刚体与注册表项在 `ArmsEntity#onAddedToLevel` / `ensureServerRuntime` 中，等实体进入服务端世界且 `SparkLevel.getPhysicsLevelOrNull(level)` 可用后才重建。认证是在主线程完成的；尚未就绪的物理级别不会触发半成品核心。
- **重建同一台机体。** 解码 `ArmsBodyData` 并核对装配体 UUID 后，通过 `ArmsCore(Level, ArmsBodyData)` 构造运行核心，以保存的部件位姿恢复约束，按上表的静止初值布放，登记一次、进入物理空间。运行时对象和 Java 零件对象都是新的，但 `coreId`、成员/零件 UUID、保存的组成/状态与 `coreId` 对应的档案连续。失败时记录原因并让壳保持惰性（不退回默认机体、不生成新 UUID），同时保留原始快照供再次保存。
- **卸载与死亡。** 区块卸载保存后，`onRemovedFromLevel` 解绑并注销运行期物理核心；重载时从同一 NBT 重建。显式 `/arms remove` 会注销核心并移除壳。致命伤害在 `die` 时立即注销核心，死亡动画结束后壳按原版移除，重载不会复活。客户端实体离开时只释放自己的只读镜像。
- **无人时的激活语义。** 激活只在实体所载入的服务端区块中被 tick/进入物理空间后发生；无人在线的已卸载机体不自行模拟。若将来要求全服常驻，应改为维度级中心存档与主动区块票据，不能只把 NBT 留在实体上。

## 四、操作入口与保持不变的路径

- 新增 `/arms entity spawn [frame]`：在命令源位置生成并绑定一台无人壳；默认素体取 `ArmsCore.DEFAULT_FRAME_ID`。`/arms move`、`stop`、`jump`、`event` 等既有服务端输入仍可驱动该核心。`/arms control` 拒绝把实体拥有的核心改绑给玩家；`/arms remove` 对无人核一并移除其壳。
- `/arms spawn` 仍是原有的玩家宿主调试路径；`PlayerHostMixin`、`ClientHostPoseEvents`、`MechaPlayerRenderer` 的玩家绑定与镜头路径保留。普通生物不具备宿主行为；玩家登录补发 `sendAllTo` 跳过实体拥有的核心。
- 当 `ArmsCore` 由 `ArmsEntity` 拥有时，`ArmsCore#tickBody` 不再向维度广播创建包或直接给全部玩家补子系统快照；它仍在首次 tick 把全部 SubPart 加入 `ObjectManager`，使主线程位姿刷新、子系统收尾与客户端呈现照常运行。

## 五、验收与验证

| 车道 | 内容 |
| --- | --- |
| 纯逻辑测试 | `ArmsBodyDataTest` 固定 `assembly_id` 必填与核对；`ArmsEntitySnapshotTest` 固定磁盘版本、身份、原始数据不被外部改写及拒绝非法版本；`ARMSNetworkCodecTest` 固定实体范围增量、生成初值与镜像就绪包的线上字段。 |
| GameTest（服务端真物理与实体生命周期） | `ArmsEntityGameTest` 覆盖：真实生命值受击、绑定与非默认物理体关闭、带几何的 incoming 伤害经 `BFHitResolver` 命中真实 `ChestHitBox` 并先扣 SubPart 耐久再等额投递壳生命值、NBT 保存后以同 UUID 重建核心（旧核心销毁、新核心入世、成员 UUID 与生命值保留）、致命伤立即注销核心并最终清壳、`/arms entity spawn` 入口、自建地板上的无人壳由服务端输入驱动前进并回写实体位置。 |
| 运行中的隔离客户端 | 使用独立游戏目录启动开发客户端，验证模型绘制、名称/生命条、生成数据建镜像、位姿增量同步到实体位置与呈现缓冲，以及核心注销时镜像清理。 |

## 六、已确认的玩法语义与后续

1. **存档即停步。** 服务器重启后，机体保持休眠直到所在区块加载；不承诺无人离线期间继续模拟。未来真需要常驻激活时再采用维度级存储、区块票据和独立恢复策略。
2. **读档为布置式恢复。** 身份、组成与已有 DTO 状态保留，位置与朝向按壳 NBT 复位；速度清零、输入为空、核心逻辑变量默认，醒来后从静止收敛稳定。不把高速飞行或翻倒瞬间当作第一版的续接目标。
3. **原版死亡语义。** 真实生命值、致命伤永久销毁核心与壳，不提供读档复活或自动重置；测试靶重置是独立的后续玩法模式。
4. **旧玩家调试路径不变。** 无人入口为单独子命令，不改变 `/arms spawn` 的绑定与相机行为。
5. **伤害先落零件。** 命中零件后壳扣的是零件结算汇总后的同一笔量；零件装甲未击穿时不会凭原版实体生命值绕过 SubPart 结算。没有命中几何的伤害不伪造零件命中。
