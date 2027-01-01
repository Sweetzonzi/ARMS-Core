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
| 玩家宿主 | `mixin/PlayerHostMixin.java#PlayerHostMixin` 实现运行期绑定。玩家和无人壳共用身体附件与伤害账本，玩家初值使用全局核心通道。 |

### 1.2 伤害路由与生命值落地

| 阶段 | 实现 |
| --- | --- |
| 宿主代理识别 | `common/entity/ArmsEntity.java#ArmsEntity` 直接实现 `BallisticsFramework` 的 `BFHitResolver`，不实现 `BFHurtTarget`。带几何的 incoming 原始 `hurt` 由协议的 `BFHurtInterceptor` 按情况 3 交给代理解析；没有源位置、无法构造复检射线的原版伤害留给壳自己处理。 |
| 几何复检 | `ArmsEntity#resolveHit` 只在服务端且核心绑定于自身时转给 `common/ArmsCore.java#resolveHitFor`。后者用 `RayQueryContext` 对只读物理快照发射 `hitPoint + delta` 射线，只接受属于本装配体、未移除且命中箱激活的 SubPart，并把命中箱写入 `MMDamageExtensions.HIT_BOX`；已摧毁但未移除的残骸仍可命中并继续推进摧毁倒计时，未激活的命中箱不命中，结果带修正命中点与法线。无可用核心、射线无效或只命中其他几何时返回 `null`。 |
| 零件结算 | 协议把第一趟伤害交给命中的 `SubPart#hurt`，由 Machine-Max 的装甲、耐久、子系统、`SubPartDamageEvent` 和冲击结算处理。协议外伤害经 `SubPart#createContextFromVanilla` 补出与来源一致的入射方向（爆炸径向、投射物飞行方向、活体视线、其余来源位置径向），使物理冲量同时生效。每个零件的 `postTick` 在本 tick 的 `LevelTickEvent.Post`（NORMAL）结算，然后调用 `IPartAssembly#onPartDamage(AbstractPart, List<SubPartHitDamage>)`。 |
| 汇总与投递 | `ArmsCore#onPartDamage` 把每条 `vehicleDamage` 与按命中箱和当前耐久算出的残余穿深入账，并记录本批第一条命中的协议上下文。本仓库 `ArmsCoreServerEvents#onPostTick` 的 `EventPriority.LOW` 晚于零件结算，调用 `ArmsCore#deliverPendingDamage` 将本 tick 同一核心的全部零件伤害求和后只投递一次；来源、命中几何、扩展与回调沿用第一条命中。投递走 `BFDamageApi.deliverTo(shell, ctx)`，因此壳的原版护甲、附魔、伤害事件、无敌帧、死亡与致命伤注销核心流程照常生效，且不会再次路由回零件。 |

玩家宿主与 `ArmsEntity` 共用这套宿主代理接线：两边的 `resolveHit` 都委托 `common/ArmsCore.java#resolveHitFor`，零件伤害都汇总进同一份账本，再按各自的宿主实体投递。区别只在未承载可用核心时：玩家没有机体，返回原版直通目标以保留人类形态的受击语义；壳没有这种状态。壳与玩家穿戴的 `BFArmorMaterial` 护甲由 `BFDamageApi.deliverTo` 的承载者护甲层处理，没有协议护甲时投递数值只由汇总后的 `vehicleDamage` 决定。投递一次后即清空，不重试；核心被移除或摧毁时清空未投递项。

### 1.3 宿主是显式能力，不是所有生物的状态

`common/IArmsHost.java#IArmsHost` 定义绑定、机体交接、位姿、速度和冲刺。玩家和无人壳实现此接口，普通生物没有默认机体。运行期的控制权由绑定关系决定，附件只决定重载时需要恢复哪台机体。

### 1.4 特性载体按实体类型选择

`ArmsEntity` 用 NeoForge 的 `IEntityWithComplexSpawn`（`ArmsEntity#writeSpawnData` / `readSpawnData`）在实体生成数据中传递客户端初值。玩家宿主和独立机体用 `ArmsCoreCreatePayload` 传递初值。三类机体共用 `ArmsAssemblySyncPayload` 逐 tick 广播增量。实体机体附带壳的网络 ID，未跟踪该壳的客户端直接丢弃。实体范围投递属于兴趣管理阶段。

## 二、客户端同步

### 2.1 单一创建载体与镜像所有权

对 `ArmsEntity` 拥有的核心，实体生成包是唯一创建边界：

1. 服务端在 `common/entity/ArmsEntity.java#spawn` 建立机体，绑定壳并登记到维度，再把实体加入世界。
2. `common/entity/ArmsEntity.java#writeSpawnData` 在每次开始追踪时取得当前机体数据和同步初值。生成包包含协议版本、机体身份、身体 NBT 和非默认同步字段，位置与偏航必传。若机体等待入场，则用宿主的脚底和偏航补齐初值。
3. 客户端 `common/entity/ArmsEntity.java#readSpawnData` 暂存身体 NBT，将生成初值交给 `network/payload/ArmsAssemblySyncPayload.java#Pending`。`common/entity/ArmsEntity.java#ensureClientMirror` 等待部件定义就绪后解码 `ArmsBodyData`，用 `ArmsCore.newClientInstance` 建立只读镜像，写入实体字段并登记到 `MechaCoreRegistry` 的实体镜像表。镜像不参加本地玩家绑定、输入采集、`sendAllTo` 或全局创建/移除包。镜像入世之前不绘制原版替代模型。
4. 部件定义未就绪时，`ArmsEntity#queueClientDelta` 按字段暂存核心与子件末值。镜像物化后一次性应用，首次呈现只恢复持续状态。后续动作按批次播放。若物化失败，壳保持惰性并拒收增量。

### 2.2 增量、位姿与子系统

| 内容 | 机制 |
| --- | --- |
| 机体与子件增量 | `common/ArmsCoreServerEvents.java#syncToClients` 在服务端主线程将壳 ID、装配体 UUID、子件、核心字段和动作放入一个 `ArmsAssemblySyncPayload`。客户端 `network/payload/ArmsAssemblySyncPayload.java#handle` 按实体网络 ID 寻址，核对核心 UUID 与子件归属。只有实体生成数据能创建镜像。 |
| 位姿心跳 | 每个同步拍给核心和全部子件各提供一个样本。完整位姿包含核心的 `DATA_POS` 和 `DATA_YAW` 及各子件的位置和旋转。静止时整组复用上一份权威样本，每 20 tick 完整校正。实体开始跟踪及播放复位时强制发送完整位姿。`MechaPoseDelayTick` 同时推进玩家核心与实体镜像。 |
| 客户端摆放与渲染 | `common/entity/ArmsEntity.java#applyClientPresentation` 把实体脚底、偏航和速度对齐到镜像呈现区间的右端；`client/ArmsEntityRenderer.java#ArmsEntityRenderer` 在渲染期按插值位置绘制。`client/ArmsBodyRenderer.java#renderBodyParts` 是从原玩家渲染器抽出的共用部件绘制，玩家与壳走同一套 SubPart 呈现位姿。 |
| 子系统同步 | `ArmsCore#tickBody` 统一经 `SubsystemController#flushSync` 向所在维度广播增量 `SubsystemSyncPayload`；客户端镜像物化完成后发 `ArmsEntityMirrorReadyPayload`，服务端收到后经 `SubsystemController#pushAllTo` 向该玩家补发子系统全量值，避免早期批次在镜像尚未物化时丢失。当前不做实体范围投递，同维度未追踪该实体的客户端可能对未知子部件记录错误日志，留待网络专项优化处理。 |
| 核心进表与清理 | `MechaCoreRegistry#addServer` 与 `removeServer` 跳过实体机体的维度创建包和退场包。`MechaCoreRegistry#addClientEntityMirror` 登记的镜像在壳离开世界时注销。协议版本见 `network/ARMSNetwork.java#PROTOCOL_VERSION`。 |

## 三、持久化

### 3.1 根与落盘格式

**玩家和无人壳共用 `common/entity/ArmsEntities.java#ARMS_BODY`。** NeoForge 将 `arms_core:arms_body` 保存到实体的 `neoforge:attachments`。附件类型是 `ArmsBodyData`。运行核心由宿主字段持有，宿主没有机体时不创建附件。

`common/part/ArmsBodyData.java#DISK_CODEC` 沿用身体字段布局，按安装序写入部件列表。各成员的 `kind` 指定身体或普通部件的解码器，读取数据时无需世界和内容定义。恢复时校验实际定义、变体、核心身份和连接。原版实体负责位置、旋转与生命值。客户端镜像不写入附件。

### 3.2 保存范围

| 内容 | 处理 |
| --- | --- |
| 装配体身份与组成 | `ArmsBodyData` 自身含 `assembly_id`、名称、核心件 UUID、素体引用、成员 DTO 与连接；`ArmsCore#saveBody` 写入自身 `assemblyId`，构造与恢复入口只接受与数据一致的 UUID，`ArmsCore#applyBodySnapshot` 拒绝换 UUID。 |
| 部件与子零件状态 | `ArmsBodyData` 复用已有 DTO：部件身份/外观/耐久/做旧，连接，子零件 `PosRotVelVel`、连接点数据、子系统已实现的 `saveData`。读取时 `ArmsBodyAssembly#restore` 以 `FULL_STATE` 重建结构。 |
| 恢复初值 | 壳入世时 `ArmsCore#initializePlacementState` 用实体脚底位置加 `HALF_TOTAL` 得探针中心、实体偏航与种子；清控制器与全部 SubPart 的线/角速度（同时写物理刚体与同步容器），逻辑变量取构造默认值。第一版不恢复保存前速度、输入、动画瞬时状态或控制器刚体/求解器缓存。 |
| 核心级逻辑变量与壳生命值 | `MechaControl` 自己的能量、模式、逻辑状态变量不在 `ArmsBodyData` 自动覆盖范围，第一版醒来取默认值；壳的真实生命值在其他原版 NBT 字段中随实体保存。 |
| 瞬时数据与镜像 | 不保存输入、离散事件、呈现缓冲、客户端镜像、Bullet 对象和求解器状态；这些在重启后重建。 |

### 3.3 主线程稳定采样与读档

- **写盘。** `common/part/ArmsBodyData.java#forDisk` 在服务端主线程从绑定核心采集当前成员、连接及子系统数据。存盘前发生的换件、做旧、库存变化和改名都会写入本次存档。未完成恢复的附件保留输入标签，避免重复解码改变四元数或丢弃未知字段。逐刻同步只处理运行状态。
- **读档。** `common/IArmsHost.java#restoreArmsBody` 等待部件定义与物理世界就绪，按附件的安装序构造机体并申请入场。服务端直接从附件取得机体身份。没有附件的宿主没有待恢复的机体。
- **玩家交接。** `common/IArmsHost.java#releaseArmsBody` 在离线或跨维度时先采集独立数据，再注销运行实例。登录和目标维度入场使用同一装配体 UUID 重建。死亡时按物品保留规则交接，末地返回使用 NeoForge 的附件复制。显式解除绑定清除附件。
- **卸载与死亡。** 区块卸载保存后，`onRemovedFromLevel` 解绑并注销运行期物理核心；重载时从同一 NBT 重建。显式 `/arms remove` 会注销核心并移除壳。致命伤害在 `die` 时立即注销核心，死亡动画结束后壳按原版移除，重载不会复活。客户端实体离开时只释放自己的只读镜像。
- **无人时的激活语义。** 服务端仅在实体所在区块加载且机体进入物理空间后推进模拟。

## 四、操作入口与同步通道

- `/arms entity spawn [frame]`：在命令源位置生成并绑定一台无人壳；默认素体取 `ArmsCore.DEFAULT_FRAME_ID`。`/arms move`、`stop`、`jump`、`event` 等既有服务端输入仍可驱动该核心。`/arms control` 拒绝把实体拥有的核心改绑给玩家；`/arms remove` 对无人核一并移除其壳。
- `/arms spawn` 为玩家创建机体。玩家登录补发跳过实体拥有的核心。
- 当 `ArmsCore` 由 `ArmsEntity` 拥有时，`ArmsCore#tickBody` 在首个活动刻登记所有子零件。实体生成数据与镜像就绪回执负责同步初值。

## 五、验收与验证

| 车道 | 内容 |
| --- | --- |
| 纯逻辑测试 | `ArmsBodyDataTest` 检查缺少内容定义时的有序读写与成员身份。`ARMSNetworkCodecTest` 检查增量及镜像就绪包。 |
| 服务端 GameTest | `common/gametest/ArmsEntityGameTest.java#shellOwnsCorePersistsAndDies` 验证同刻修改、入场前写盘、追踪初值、身份与安装序、生命值及死亡清理。`common/gametest/ArmsEntityGameTest.java#playerBodySurvivesLogoutAndRebind` 验证玩家自动保存、离线和重连。`common/gametest/ArmsEntityGameTest.java#playerBodyFollowsWorldAndClone` 验证跨维度、末地返回和死亡重生。`common/gametest/ArmsEntityGameTest.java#entityRestoresFromAttachmentOnly` 验证无附件的壳、直接挂载附件、入场前的生成位姿和恢复顺序。`common/gametest/ArmsEntityGameTest.java#entitySpawnQueuesOnlyMatchingDeltas` 验证生成协议版本与增量入队的身份校验。 |
| 运行中的隔离客户端 | 使用独立游戏目录启动开发客户端，验证模型绘制、名称/生命条、生成数据建镜像、位姿增量同步到实体位置与呈现缓冲，以及核心注销时镜像清理。 |

## 六、已确认的玩法语义与后续

1. **存档即停步。** 服务器重启后，机体保持休眠直到所在区块加载；不承诺无人离线期间继续模拟。未来真需要常驻激活时再采用维度级存储、区块票据和独立恢复策略。
2. **读档为布置式恢复。** 身份、组成与已有 DTO 状态保留，位置与朝向按壳 NBT 复位；速度清零、输入为空、核心逻辑变量默认，醒来后从静止收敛稳定。不把高速飞行或翻倒瞬间当作第一版的续接目标。
3. **原版死亡语义。** 真实生命值、致命伤永久销毁核心与壳，不提供读档复活或自动重置；测试靶重置是独立的后续玩法模式。
4. **玩家调试入口。** `/arms spawn` 绑定玩家，`/arms entity spawn` 生成无人壳。
5. **伤害先落零件。** 命中零件后壳扣的是零件结算汇总后的同一笔量；零件装甲未击穿时不会凭原版实体生命值绕过 SubPart 结算。没有命中几何的伤害不伪造零件命中。
