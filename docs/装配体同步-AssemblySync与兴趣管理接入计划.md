# ARMS-Core 装配体同步 · AssemblySync 与兴趣管理接入计划

**状态**　进行中。2026-12-20。调研基准为 ARMS-Core `ee36eff` 与 Machine-Max（MM）`e30df0ba6`。两仓联合切换，本文规定 ARMS 的交接点。协议和兴趣算法见同级仓库 `../Machine-Max/docs/plan/进行中/网络同步-装配体合包与分级跟踪实施方案.md` 第 3、4 节。本文的 `common/`、`client/`、`network/` 均从 `src/main/java/io/github/sweetzonzi/arms_core/` 起算。

**已落地的范围**　`network/ARMSNetwork.java#PROTOCOL_VERSION` 使用 `arms_core:15`。`network/payload/ArmsAssemblySyncPayload.java#handle` 接收独立、玩家和实体机体的核心状态、动作与子件。每个运行中的机体每 tick 广播一包，公共段采用 MM `sync:34.0.0`。核心或子件运动、复位、开始跟踪时发整组位姿，静止期间每 20 tick 完整校正一次。兴趣管理、创建与退场、子系统合包和播放时钟属于后续工作。

**连接点和部件**　`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/network/payload/assembly/AssemblySync.java#collectMember` 按所属子件采集连接点。做旧随各部件自己的根子件走，制造状态只适用于普通部件。`network/payload/ArmsAssemblySyncPayload.java#Pending` 在定义就绪前按子件、连接点序号和字段 ID 合并末值，做旧和制造状态分别保留最近一次有值的更新。`common/gametest/RegularFrameGameTest.java#assemblySyncIncludesMixedPartsAndPendingChanges` 验证静止期增量、延迟应用和机体专属部件的类型边界。

**合包实测**　`arms_core:12`。独立机体、玩家绑定机体和 `ArmsEntity` 在同一维度各使用一台 `regular_wheel`。以一名模拟玩家接收连续 50 tick 的实际下行包，三者各收到 50 个机体包，每包的 13 个子件均属于对应机体且无重复或遗漏。共 150 包经游戏客户端方向编解码往返一致，收到 MM 车辆包 0 个。这个用例验证发包和编码，不覆盖真实客户端的模型播放。

**位姿复用实测**　按约 20 TPS 采样三台刚完成入场的 `regular_wheel`，独立、玩家和实体宿主各 50 tick，每台有 11 个包使用 `REPEAT_POSE`。150 包均用游戏客户端方向编解码核对，没有收到 MM 车辆包。按同一拍的权威字段还原完整位姿格式，以 256 B 为阈值逐包 zlib 压缩并补上长度，三台合计从 50.53 降至 45.49 KiB/s，节省 10.0%。该样本含入场后的身体运动，持续运动的关节会要求全组发送完整位姿。

## 1. 联合切换边界

`common/part/ArmsFrame.java#ArmsFrame` 定义素体的静态装配结构。`AssemblySync` 表示一次运行时同步的公共数据。

**依赖方向只有 ARMS → MM。** ARMS 在 `network/ARMSNetwork.java#register` 自行注册 `ArmsAssemblySyncPayload`，网络 ID 为 `arms_core:arms_assembly_sync`。MM 的车辆使用 `machine_max:vehicle_assembly_sync`。两种包按实际装配体互斥。每条连接对每具机体每个游戏 tick 最多应用一次机体同步。玩家绑定、独立机体和实体机体共用机体包。即使机体挂载 MM 的武器和子系统，全部子件与核心也只进机体包。乘车时机体和车辆各有独立身份。

### 1.1 复用公共段，独立注册与解码

- **数据。** MM 提供 `AssemblySync` 和公共 `StreamCodec`，处理流号、结构版本、采样 tick、成员、子系统、连接器及通用事件。这个值本身没有网络 ID。机体包的编解码器直接读写一次公共段，再处理 ARMS 私有的核心、绑定、身体结构和动作。包内没有 MM 车辆包，也无需公共的宿主类型登记表。
- **发送。** 在 `common/MechaCoreRegistry.java#addServer` 登记机体时，ARMS 将该实例的构包函数绑定到 MM 调度器。函数按照公共段、获准字段和同 tick 冻结的核心数据返回一个 `CustomPacketPayload`。接收者、分片、预算和实际投递由 MM 统一处理。缺失绑定即报接入错误。MM 不需要引用 ARMS 的类型或探测 ARMS 是否存在。
- **接收。** 机体包进入 ARMS 的处理器，建流时由 ARMS 创建机体。MM 验证公共段和流归属，ARMS 验证机体绑定与私有字段，主线程一次提交。流号与包类型绑定，车辆包不能写入机体流。MM 的公共 `READY` 上行按连接和代次定位订阅，机体实例、实体跟踪与壳的核对由 ARMS 负责。
- **版本。** 机体私有字段只影响 ARMS 的协议版本。共享字段布局变化需更新 MM 同步协议并核对 ARMS 的 MM 依赖约束。两仓联调须覆盖 MM 独立运行、混装及版本不符。

### 1.2 联合切换时退出的入口

`network/ARMSNetwork.java#register` 已由 `ArmsAssemblySyncPayload` 承担全部机体的连续同步。`ArmsCoreCreatePayload`、`ArmsCoreRemovePayload`、`ArmsEntityMirrorReadyPayload` 在统一生命周期阶段退出注册、发送与接收。创建与退场分别由机体包的 `BEGIN`、`END` 表示，就绪由 MM 共用的 `READY` 上行表示。驾驶输入 `MechaInputPayload` 继续上行。

## 2. 服务端采样与宿主段

| 当前来源 | 交接责任 |
| --- | --- |
| `common/MechaCoreRegistry.java#addServer`、`common/MechaCoreRegistry.java#sendAllTo`、`common/MechaCoreRegistry.java#syncBody` | 仅登记实际宿主、身份和组成版本。登录或换维交给 MM 兴趣管理器重算，按接收者准备开始包 |
| `common/ArmsCore.java#tickBody` | 跑动画、部件与子系统生命周期，组成就绪后登记真实子件及版本。子系统取值归入当前机体同步包。不得遍历同维玩家推送初值 |
| `common/ArmsCoreServerEvents.java#onPostTick`、`common/ArmsCoreServerEvents.java#syncToClients` | 在 `LevelTick.Post / LOW` 按顺序运行身体、权威写回、核心采样、遥测与伤害投递。MM 在 `LOWEST` 统一收尾。收尾检查宿主与版本，拒绝把结算期间失效的机体写入连续更新包 |
| `common/control/MotionChannel.java#drain`、`network/SyncedDataCodec.java#writeMotionBatch` | 主线程每轮只取一次持续状态和有序事件，同一批事件供多个有效观察者复用。重用值表和事件编码，不能嵌套另一份核心包头 |
| `common/ArmsCore.java#deliverPendingDamage`、`common/entity/ArmsEntity.java#updateServerCheckpoint` | 权威结算与检查点独立于接收人数。零观察者同样写回位置、维护冲刺与传送作用域、推进位置固定期限、消费动作、投递伤害和更新检查点 |

**机体宿主段。** 开始包提供核心 UUID 对应的装配体身份、宿主种类、必要的实体绑定和身体结构。连续更新包复用已绑定的流号、版本和游戏 tick。宿主段包含位置、速度、yaw、头部、姿态、步态、垂直状态、能量、移动模式、可用模式、确认腾空、动作事件和动作重置位，字段定义见 `common/ArmsCore.java#DATA_AIR_CONFIRMED` 与 `common/ArmsCoreServerEvents.java#readLogicState`。按观察者授权选字段。核心身份与动作批次各只编码一次。

`common/ArmsCore.java#withPoseHeartbeat` 的逐 tick 呈现需求由整包提交保证。全组位置与旋转不变时，`REPEAT_POSE` 明确复用上一组姿态，本轮在同一包中交付任何速度归零、头部、动作和子系统变化。核心、炮塔、四肢或车轮中任何一个参与位姿播放的成员发生位姿变化，都不能用全组重复。`common/ArmsCoreServerEvents.java#applyPoseToHost` 的权威写回在无包可发时也要执行。

## 3. 建流和兴趣管理

每个服务端 Level 使用 MM 唯一的 `AssemblyInterestManager`。ROI 是观察者周围、视点视锥与弹道沿途一类空间兴趣区域。玩家本人、乘车、有效持锁与交战是直接关系。ARMS 提交绑定、真实实体跟踪、实际观察源和操作权变化，管理器对同一连接和机体合并它们。传感器接触可以只给标记。获准持锁可给目标点。两者均不能自行授予内部数据或控制权。

**匿名接触随观察源投递。** 当 ARMS 机体的设备仅发现匿名目标，接触条目随该机体包发送。若观察者使用 MM 车辆的座位，条目随车辆包发送。只有接触资格的目标没有自己的装配体流，不暴露目标的载荷类型、真实 UUID 或内部状态。设备有权取得的持锁点也走观察段。目标本身的可见姿态由其所属模组按独立的可见资格提供。

| 宿主 | 建立关系 | 就绪与结束 |
| --- | --- | --- |
| 玩家或独立核心 | 本人强制完整。其他观察者按实际关系和视点判定。`BEGIN` 含必要身体定义与绑定。玩家绑定检查本次玩家实体，独立核心不虚构实体 | 资源完成后准备一个未激活实例。核对本次绑定和成员，发送 `READY`。只有 `BASELINE` 提交后才启用。解绑或退订只释放该连接的本地引用 |
| `ArmsEntity` | 服务端确认玩家正在跟踪对应壳。原版生成数据仅携带必要的壳与核心关联，`BEGIN` 是身体结构的唯一来源。壳、定义和开始包可以任意顺序到达 | 三者匹配才建立一次镜像。`READY` 需匹配连接、世界、流代次、版本、核心和实际壳。壳退跟踪即清理镜像和待建记录。单独获准的接触、目标点或远景不得创建第二具可交互身体 |

- **确认与基线。** 先分配流代次，再发 `BEGIN`。等待就绪期间不发依赖成员的增量。每轮出队前重验资格。收到有效确认后以当前 tick 一份 `BASELINE` 覆盖所有应有值，包括恢复默认值的字段。该 tick 不另发连续更新包。准备失败终止该次建立并记录诊断。结构换代和换维使迟到确认失效。
- **客户端接线。** `common/MechaCoreRegistry.java#queueClientSnapshot` 和 `common/entity/ArmsEntity.java#ensureClientMirror` 的资源等待交给流代次管理。`common/MechaCoreRegistry.java#queuePendingSync` 和 `common/entity/ArmsEntity.java#queueClientDelta` 的独立核心增量队列退出。不得让等待中的旧核心覆盖同 UUID 的新实例。
- **网络与存档分离。** `common/entity/ArmsEntity.java#writeSpawnData` 与 `common/entity/ArmsEntity.java#readSpawnData` 同步收窄，更新 `common/entity/ArmsEntitySnapshot.java#SPAWN_DATA_VERSION`。磁盘检查点的 `common/entity/ArmsEntitySnapshot.java#SCHEMA_VERSION`、`common/entity/ArmsEntitySnapshot.java#toDiskTag` 和 `common/entity/ArmsEntitySnapshot.java#fromDiskTag` 按存档格式维护，网络去重不能损害重载能力。

## 4. 客户端只推进一次

1. MM 校验流号、结构版本、成员、字段和段长，ARMS 检查核心类型、宿主实例、动作序号与复位语义。任一失败都不能部分写入核心或子件。收包不能让 `common/ArmsCore.java#onSyncedDataUpdated` 的批量回调先单独发布核心位姿。
2. 主线程一次写入全机字段并提交一组样本。MM 在 `ClientTick.Pre / HIGHEST` 统一推进，ARMS 在同一游标解释 `common/ArmsCore.java#receiveMotion` 和 `common/control/presentation/PoseMotionBuffer.java#advance`。独立监听 `client/MechaPoseDelayTick.java#onClientTickPre` 退出。`client/ClientHostPoseEvents.java#applySyncedPose` 只消费结果。暂停时不推进，实体更新不能多推进一拍。
3. 起跳按权威冲量成功判定，自然跌落没有主动起跳。动作按服务端顺序随姿态播放一次。资源就绪、首次跟踪和跨代重建只恢复当前持续状态。稳定订阅期间切档不得吞掉本轮动作。`common/control/MechaControl.java#presentLogicState` 必须能从当前合法持续状态恢复，不能依赖重复播放历史动作。

## 5. 联合验收

以下是目标判据，本计划不宣称已完成联机验收。

| 场景 | 检查 |
| --- | --- |
| 注册和编解码 | `ARMSNetworkCodecTest` 覆盖机体包公共段和私有段往返、头部单独变化、位置重复伴随动作、非法长度和类型不匹配。机体内的 MM 零件只出现一次，车辆包、独立核心包与逐件状态包对该机体发送数均为零 |
| 双观察者 | 一人近距，一人只持有接触。完整订阅稳定 20 Hz 时每具机体每秒同步 20 次。动作只取一次，各获准接收者各收到一次。旁观者不能借精确点得到身体或库存 |
| 动作时序 | `PoseMotionBufferTest` 覆盖同轮起跳与着地、短暂助推、自然跌落、复位、缓冲跳样、暂停、持续状态恢复。逐 tick 比较核心、根、其他子件、镜像与动作的呈现游标 |
| 生命周期 | `BodyPartGameTest`、`RegularFrameGameTest`、`ArmsEntityGameTest` 覆盖身体变更、壳与开始包乱序、未就绪离开、迟到确认、壳 ID 复用、读档和重复绑定。未知 ID 应用、泄漏和重复创建均为零 |
| 无观察者 | `PlayerHostDamageGameTest` 对照相同输入下的位置写回、受击、死亡、检查点和存档。最后一个人退订不能触发 `common/ArmsCore.java#disposeBody` |
| 机娘乘车 | 同一玩家对本体和车辆各有一条订阅。切镜只撤销对应视点，切座只改变相应权限，瞄准千米目标不触发整维广播。客户端同时只有一条推进链 |

联调在 ARMS-Core 仓库使用 `.\gradlew --offline -ParmsUseUpstreamSources=true test` 与 `.\gradlew --offline -ParmsUseUpstreamSources=true runGameTestServer`。随后核对两端依赖版本、双客户端联机与不匹配版本拒绝。
