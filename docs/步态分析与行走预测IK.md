# 步态分析与行走预测 IK

> **适用版本**　除注明提交的源码坐标、§6 的运行入口和录制字段外，本文描述 ARMS-Core `716bb96`。§6 的入口和字段对应 [WALK 轨道采样与落点预测验证](WALK轨道采样与落点预测验证.md) §1–2。§3、§4、§5 的独立调速实验、§6.1、§6.2 和 §7 的历史读数保留各自的测量条件。后续方案见 [WALK 多足步态调度与全身动画合成计划](WALK多足步态调度与全身动画合成计划.md) §3–10。

## 1. 何时分析

服务端装配加载时提取 WALK 各片段的足端轨迹、候选支撑期和自然速度。内容包提供循环动画与支撑碰撞箱即可。作者可继续独立调整动力参数。WALK 移动片段按支撑面相对速率调整播放倍率（§5）。足端规划读取控制器运动，不向驱动器请求与原片配速。

单独读取动画文件时还缺少髋关节接在哪、各段多长、变体缩放、限位和实际支撑几何。同名动画装上普通腿和轮足，结果可以差很多。所有部件和驱动器就绪后先完成分析，再把身体加入物理空间。

- `common/ArmsCore.java#finishBodyBindings` 完成信号与驱动器绑定后触发分析。`common/control/LocomotionAssembly.java#loadWalkCycles` 一次发布不可变结果。直接从同一份已发布素体定义创建的机体共享首次分析结果。存档恢复、独立拼装和成员变更按实际装配重算，避免把素体 ID 当作几何签名。
- `common/ArmsCoreServerEvents.java#onPacksLoaded` 在服务端内容包发布完成时清空共享缓存。已入场身体在物理线程用新动画和现有装配重算。该操作不替换已经建立的身体碰撞形状。
- `common/control/LocomotionAssembly.java#walkCycles` 按片段名返回数据。常规物理步没有分析任务。运行时按实际播放片段取自然速度，动态速度、转向与地形由运行时处理。
- 以上及下文 ARMS 源码坐标相对于 `src/main/java/io/github/sweetzonzi/arms_core/`，单测相对于相同包的 `src/test/java/` 源码树。MM 坐标相对于 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/`。

## 2. 提取方法

`common/control/WalkCycleLoader.java#sample` 处理 `walk`、`run`、`sprint`、`walk_back`、`walk_left`、`walk_right` 及各自带 `combat_` 前缀的片段。每周期均匀采 128 点，第 i 点相位 i/128，不重复末帧。根部件需要可静态采样的循环。各腿单独检查同名同周期片段、静态轨道、有效几何与低位回撤。缺少共享根姿态或没有一条可分析的腿时跳过整段。当前沿用双段腿和可选被动轮轴的绑定规则。一个腿部件的单个支撑命中箱可以包含多个形状。

1. 直接从 Spark 原片取得相关骨骼的局部姿态，不切换播放层、不推进状态机。根质心作为原点，应用根动画旋转，排除世界偏航和位移。MM 的 `common/mech/subsystem/AssemblyIK.java#bindAnimation` 与 `common/mech/subsystem/AssemblyIK.java#composeAnimation` 复用驱动挂点换基、轴序和限位，按正向运动学求末端变换。被动轴取限位内的中性值。
2. 分别求末端位置和支撑高度。末端位置使用腿部 IK 的目标参考点，普通足取足底参考点，轮足取轮心。支撑高度取所有相应盒顶点或球底的最低 Y，轮心需减半径。各脚最低 Y 减同帧全脚最低 Y 得到相对净空 `soleClearance`。`common/control/WalkCycle.java#Sample` 保存末端 XYZ、净空和该脚最低 Y，`common/control/WalkCycle.java#lift` 从起落点之间的净空曲线提取摆动抬升。该参考平面始终有至少一只脚高度为零。`common/control/WalkCycle.java#hasFlightWindow` 另查各脚相对自身周期最低 Y 的抬高量与全脚接触空档。
3. 把末端投影到移动方向得到 s，前、后、左、右依次取 −Z、+Z、−X、+X。`util/control/GaitAnalysis.java#findStances` 收集净空不超过 1 cm、中心差分显示向后回撤、至少有两个样本且首末净回撤为正的所有连续段，首尾相连。慢走时普通右脚在约 29% 至 39% 相位也很低，但正向前摆，单用高度会误判。同一脚多个窗口按触地相位排列。每个 `Stance` 保存候选落地与离地相位、自然速度及相对匀速回撤的均方根误差。
4. 落地和离地相位取候选段首末样本。跨零时离地相位小于落地相位。若连续命中 k 点，经过时间为 (k−1) × 周期 / 128。单脚自然速度为 (s首 − s末) / 经过时间。各脚取最长窗口的自然速度等权平均，乘原周期得到一个完整循环的行程。这个行程与支撑段回撤距离、左右两脚间一步的步长各有不同含义。

支撑候选只描述动画中的低位回撤。真实接触还受垂直起伏、地形、关节跟随和碰撞影响。尤其冲刺时，平地回放的普通足在候选起止处离地约 8.5 和 11 cm。直接把整个候选段硬锁到地面会造成跳变。

## 3. 0.7 倍素体测量

使用普通腿 `regular` 与轮足 `regular_wheel` 的三档 WALK 动画，在隔离 GameTest 中按原周期播放，读取 Spark 的 IK 前基础姿态，按实际支撑形状做 FK。800 点参考采样用前后各 4 点计算速度方向，正式 128 点用前后各 1 点。表中右脚相位来自参考采样，速度为双脚平均，单位 m/s。动画或缩放修改后需重新测量。

| 素体 | 片段 | 右脚候选支撑期 | 800 点速度 | 128 点速度 |
| --- | --- | --- | ---: | ---: |
| 普通腿 | walk | 53.88% → 8.50% | 1.544 | 1.557 |
| 普通腿 | run | 43.75% → 76.75% | 4.883 | 4.899 |
| 普通腿 | sprint | 43.50% → 87.63% | 5.419 | 5.472 |
| 轮足 | walk | 50.13% → 87.13% | 1.926 | 1.945 |
| 轮足 | run | 43.75% → 76.38% | 5.619 | 5.683 |
| 轮足 | sprint | 43.50% → 83.38% | 5.968 | 5.978 |

在相同的 128 个相位逐点比较两套素体、六个片段、双脚，共 3,072 个单脚样本。加载结果与实际播放的末端 XYZ 和净空最大绝对差约 0.000002 m。一次本机测量中，两套素体首次分析分别约 41 ms 和 14 ms，随后各重复创建六次，缓存命中约 1 至 4 μs。计时只包围步态加载，首次包含 JVM 预热。常驻测试 `common/gametest/WalkCycleGameTest.java#walkCyclesReadyBeforePhysicsEntry` 检查入场前数据、同素体共享、重算一致性和播放层。纯算法用例见 `util/control/GaitAnalysisTest.java#joinsAcrossZeroAndMeasuresElapsedIntervals`。

## 4. 行走预测的实验依据和后续边界

以下是独立回放实验。用两套素体的三个前进片段，对照原速、按回撤首末点调速、按最小二乘拟合调速。平地共 18 组、223 个完整候选窗口。按空载速度与自然速度的比值设置播放倍率后，六个组合的平均首末前后漂移从 11.34 cm 降至 0.92 cm，但窗口内前后活动范围仍有 14.24 cm，原速为 21.65 cm。首末对齐不能保证中间不滑。普通腿慢走时，足底几何最大净空约 3.47 cm，末端参考点可抬高约 12.21 cm，两者都不足以直接越过半砖。

摆动期间可先按当前根位置 + 水平速度 × 距下次候选落地的时间 + 落地相位的动画末端偏移预测落点。实验沿直线前进，比较预测与实际回放在落地相位的前后坐标。平地 69 次起摆预测的平均绝对误差为 0.90 cm。楼梯采用 8 级、每级高 0.5 m、踏面深 1 m，六个组合各用四种起始偏移，共 24 次行走、178 个摆动窗口。

| 摆动进度 | 起摆 | 25% | 50% | 75% | 90% |
| --- | ---: | ---: | ---: | ---: | ---: |
| 平均前后误差（cm） | 5.56 | 4.23 | 2.62 | 1.18 | 0.40 |
| 预测踏面与回放不同的次数 | 9 | 7 | 3 | 2 | 2 |

起摆时可先找大致的踏面与必要抬脚量，摆动中逐步修正。临近棱边时几毫米就可能改变所选踏面，落脚前要考虑足底覆盖与选面滞回。急停、折返、转向和跨片段混合需要单独验证。支撑锚点与摆动越障分别见 §7、§8。站姿的高度定义见 [腿部 IK 与骨盆高度](腿部IK与骨盆高度.md) §1。

## 5. 用实速和驱动意图共同规划步频与步幅

服务端 `common/control/presentation/MechaAnimPresenter.java#applyWalkRate` 在姿态机完成选片后、Spark 采样前调速。仅处理 STAND 图中 WALK 的慢走、常跑和冲刺节点。按运动参考根实际播放的原片匹配步态，兼容横移、后退和缺档回退。没有匹配结果时按原速播放。

- `common/control/WalkTrajectory.java#timing` 从支撑面相对实速起算。请求档位、驱动力、响应时间、坡度和墙面法线决定未来可实现的速度。每个时刻都用往后一个原片平均步时的路程除以步时。步时等于原片周期除以触地组数，同组多腿只计一次。折返时按路程累计节奏，落点仍用有方向的位移。位移与相位独立缓存，共用同一条预测轨迹。
- `common/control/WalkCycle.java#playbackRate` 对慢走、常跑、冲刺统一以预测速率与自然速度之比的平方根分配步频和步幅。步幅触限时由步频承担余量。保留主动踏步下限 0.35 倍、播放上限 2 倍和步幅上限 1.5 倍。没有驱动数据时，表现层以平滑实速给出基础倍率。松键后在途脚按制动轨迹收步。
- `common/control/WalkCycleLoader.java` 从原片接触端点推导可放大的步幅。锁定行程按腿、按接触窗独立计算。上一支撑段的伸展不足不再提高下一步全身步频，控制器速度也不接受步态反馈。
- `util/control/GaitAnalysis.java#matchedTravel` 用接触窗两端的回撤距离除以采样间隔数，求出匀速回撤时每个间隔的距离。每段只累计实际回撤和匀速回撤中较小的正行程，乘以该段两端足底在本窗高低范围内的平均下探比例。平底取满值，极小起伏按已有的触地容差归一化。总和与按髋高和横向站距推算的可达弦长取小，得到本窗可锁定行程。原片中停顿或集中回撤较多的腿会获得更长的过渡时间。
- `common/control/WalkStepPlan.java#lockSpan` 用驱动预测轨迹估计接触期间的站位路程，计入偏航带来的内外脚行程差异。锁定相位长度取原片接触长度、调度接触长度和“调度接触长度 × 可锁定行程 ÷ 预计路程”的最小值。路程为零时只用前两项。同组触地的腿可有不同的锁定时间。播放提速会缩短实际秒数，预计路程超过可锁定行程时还会缩短锁定相位。
- `common/control/presentation/MechaAnimPresenter.java#sampleWalk` 用 `common/control/WalkPoseClock.java#finish` 算出的展开相位驱动共享轨道，同周期的各腿独占轨道按腿取时。同步组等权，证据冲突时减小纠偏，躯干和附属件从同一时刻采样。常驻层、观察、闪避和 DRIVE 各自独立计时。
- `common/ArmsCore.java#DATA_WALK_RATE` 是同步到客户端的浮点播放倍率。倍率随 `common/control/presentation/PoseMotionBuffer.java#advance` 的位姿样本交给客户端。服务端有活动取时表时，`network/payload/ArmsAssemblySyncPayload.java#phases` 同时交付共享轨道和每条腿的归一化相位。客户端按对应位姿插值，空表时按倍率播放。协议和验证见 [WALK 多足步态调度与全身动画合成计划](WALK多足步态调度与全身动画合成计划.md) §9.6。
- `common/ArmsCore.java#DATA_MOVE_INTENT` 传递控制器接收的世界水平移动方向。动画通过 `common/ArmsCore.java#getPresentedMotion` 读取与呈现位姿对齐的移动意图和速度。零方向允许保留惯性速度。验证见 [WALK 多足步态调度与全身动画合成计划](WALK多足步态调度与全身动画合成计划.md) §9.5。

**独立调速实验，未启用锁脚。** 按 §4 的 800 点参考支撑窗口复测，两个素体三档平地直行，各约 19 m，略过起步 1.2 s 后共得到 73 个完整窗口。对各侧先求均值，再对六组等权平均。首末前后位置差绝对值从原速的 11.34 cm 降到约 2.25 cm，窗口内前后活动范围从 21.65 cm 降到约 13.78 cm。§4 的 0.92 cm 来自按空载速度固定倍率的独立实验。实速调节会响应加减速，无法消除支撑段内非匀速回撤，锁脚处理见 §7。

`common/gametest/WalkCycleGameTest.java#walkRateFollowsClipWithoutRestarting` 检查同档变速、侧移选片及切换 DRIVE。客户端的同档倍率更新、重置和位姿延迟见 `common/control/presentation/PoseMotionBufferTest.java#rateChangesFollowPresentedPoseAndSurviveDrainWithoutGaitChanges`。

## 6. 调速后的落点预测与录制

`common/control/WalkStepPlan.java#predict` 在预计触地时刻求髋位，在随后的支撑中段附近选择站位。`common/control/WalkTrajectory.java#start` 从实速起算，按物理步积分驱动、制动和坡向力。行进意图按观测到的更新间隔变化，挂点按机身偏航旋转。各腿、预览和录制查询同一条轨迹。支撑前伸与预转受腿长和站距约束。`common/control/FootGaitCoordinator.java#retarget` 结合踏面、当前进度和可达性修正目标。

`common/control/WalkFootprint.java#capture` 复制协调器状态，枚举当前支点、已起摆的在途目标和最多四组后续预测。无有效踏面的预测可缺席。`common/control/LocomotionAssembly.java#debugWalkFootprints` 在同一物理步复用快照。客户端 F3+B 按需请求，服务端录制由 `common/debug/MechaTelemetry.java#footDiagnostic` 写入物理 CSV 的 `support_diag`。时间从取样物理步起算。`foot_` 字段在积分前读取物理脚高度，`foot_post` 行在积分后读取物理脚位置。配对方法见 [WALK 轨道采样与落点预测验证](WALK轨道采样与落点预测验证.md) §2。

| 字段 | 含义 |
| --- | --- |
| `walk_origin` | 积分前参考根的世界 X、Z，单位 m |
| `walk_forecast_100`、`walk_forecast_200`、`walk_forecast_400` | 对应毫秒后的单组预测位移 ΔX、ΔZ，单位 m |
| `walk_pose_<髋挂点名>` | 积分前髋、IK 前、IK 后末端的三组世界 XYZ。未执行 IK 时末组三项可为 NaN |
| `walk_event_<髋挂点名>` | 本腿的步序号、接触状态、触地窗号、裁决原因、原片采样相位、估计剩余支撑秒数。斜杠分隔，后两项无数据为 −1。PENDING 表示目标已到期且仍在等可达条件 |
| `walk_clock` | 当前片段的调度展开相位、共享展开相位、相位一致度、有效组数，斜杠分隔。前两项单位为周。起步和换片按新片段重新定位，一致度范围 [0, 1]，无有效组时为零 |
| `walk_contact_<髋挂点名>` | 本物理步进入候选接触窗的步序号。按装配、调度生命周期、挂点和步序统计。该事件不代表物理碰撞 |
| `walk_lock_<髋挂点名>` | 接触期的水平锁定权重、是否因可达性或踏面退让（1 或 0）、世界锚点 X/Z 和目标 X/Z。`foot_post` 的 `grounded` 表示目标贴地，`locked` 还要求权重为 1 且未退让。物理脚滑移需另从积分后的位置统计 |
| `walk_rate` | WALK 共享轨道的播放倍率，包括混入、提前交接和相位纠偏 |
| `walk_phase` | 该片段归一化步相，范围 [0, 1) |
| `walk_mark_<序号>` | 按到达时间排列的类型、髋挂点名、剩余秒数、世界 X、Y、Z、偏航弧度，以斜杠分隔。`SUPPORT` 为支点，`ACTIVE` 为在途目标，`FORECAST` 为试算落点 |
| `landing_<髋挂点名>` | 该脚首个非支撑标记的秒数、世界 X、世界 Z，以斜杠分隔 |
| `foot_<髋挂点名>` | IK 权重、关节权重、求解状态、基础动画 Y、目标 Y、解算 Y、物理 Y，以斜杠分隔。轮足末端 Y 为轮心高度 |

本步没有对应字段时不沿用上一行。`common/control/MechaCharacter.java#walkPredictionVelocity` 在受支撑、非动态甲板、有移动输入且无跳跃或助推时接受非零实测水平速度，允许反向制动。松键后 `common/control/MechaCharacter.java#prepareLegs` 以实速为起点推演收步时的制动。原地转向也可有预览。传送步不发布落点。

§6.1 与 §6.2 记录按剩余步相外推的直线实验。该算法的快照见 `src/main/java/io/github/sweetzonzi/arms_core/common/control/WalkCycle.java:176 @ 5bbfbb4`，录制入口快照为 `src/main/java/io/github/sweetzonzi/arms_core/common/debug/MechaTelemetry.java:336 @ 946a9bf`。实验用落地相位差乘原周期再除以播放倍率得到余时，在匀速行程上叠加原片落地偏移。表中误差仅用于该方法。

### 6.1 连续半砖回放

沿 §4 的楼梯正向直行，使用 §5 的实速调节和 128 点缓存，分别上行和下行各 24 趟，转折起点每次相差 0.25 m。每个方向取得 150 个完整摆动窗口。下表比较同一批积分后样本在起摆时的预测，参考值是回放到候选落地相位时的物理末端坐标。踏面按水平坐标所在的一格判定，只反映点落在哪边，未计足底面积。

| 方向 | 按瞬时速度外推的平均前后误差 | 按剩余步相预测的平均前后误差 | 两种方法选错踏面次数 |
| --- | ---: | ---: | ---: |
| 上行 | 2.97 cm | 1.51 cm | 5 / 7 |
| 下行 | 0.84 cm | 0.84 cm | 2 / 2 |

上行时，按剩余步相预测的平均误差较小，起摆时选错踏面的次数却较多。到摆动进度 90% 时，上行和下行仍各有 2 次跨过棱边，两组实际落点距棱边都不足 1 cm。锁脚时需按足底覆盖范围选面并设置滞回，不能提前把单点命中高度锁为整步目标。

### 6.2 实际录制核对

普通腿和轮足各慢走上楼一次，在楼梯中间松键 1 s 后继续。以 100 Hz 物理步对照录制和积分后足端轨迹，包含楼梯前后平地，分别得到 23 和 17 个完整摆动窗口。末次预测的平均前后绝对误差分别约 2.1 mm 和 4.4 mm。停步期间没有残留落点，起步重新进入正常播放后恢复。另做两趟慢走下楼停步复起，均顺利完成。该测量未覆盖急转弯、实际碰撞接触时间或踏面高度。

## 7. 支撑、转向和跑步腾空

`common/control/LocomotionAssembly.java#submitFootTargets` 汇总各条腿的世界髋位、静立偏移、动画末端和地形采样入口。`common/control/FootGaitCoordinator.java#advance` 维护 `INACTIVE`、`PLANTED` 和 `SWINGING`，在每步复核支点、推进摆动并提交通过检查的腿组。

- **支撑与起摆**　`PLANTED` 表示接触候选期。`common/control/WalkContact.java#apply` 分别记录世界锚点与当步目标。中段锁定世界 XZ，进出两端平滑交接。每步用真实髋位与链长复核，带足掌的链还要考虑踝点偏移。伸展越界时只在同一踏面内退让。承重区间由运动学估计，不能代替接触力测量。`common/control/WalkScheduler.java#begin` 在采样前按事件组、支撑可达期限和开步方向选腿。`common/control/FootGaitCoordinator.java#commitGroup` 在本步采样后逐脚验证落点。原地转向由 `common/control/FootGaitCoordinator.java#pickAdjustment` 按位置、偏航偏差和转向意图选择。收步保留在途脚的连续性。
- **姿态与几何**　`common/control/LegIk.java#prepareWalkInput` 读取本步动画姿态与足底高度偏移。普通足按最低接触点补偿，轮足采用轮半径。`common/control/LegIk.java#applyWalkState` 在摆动段同样可以提交满权重 IK。判断是否摆腿需结合锁定状态和实际足底高度。
- **腾空**　`common/control/WalkStepPlan.java#swingSpan` 在步行时限制相邻腿的摆动衔接。允许腾空且原片存在全腿离地证据时，水平减速从摆动末段延续到锁定开始，竖直净空可保留至候选接触之后。在 `b853ae6` 中，摆动和接触过渡共用 `strideAdjustment`（`src/main/java/io/github/sweetzonzi/arms_core/common/control/WalkStepPlan.java:339 @ b853ae6`） 缩放原片沿行进方向的分量。地形净空和可达性优先。锁定权重只在服务端使用，不随位姿发送。
- **站高边界**　只有脚已锁定、当前没有行进预测、允许站高评估且关节权重完整时，才进入 `common/control/LegIk.java#evaluate` 的站高检查。解算状态和水平残差合格后才汇总高度信息。

**历史锁脚测量。** 对应实现快照为 `src/main/java/io/github/sweetzonzi/arms_core/common/control/WalkFootLock.java:74 @ 946a9bf`。普通腿和轮足平地慢走 3.6 s 后停步，支撑期内物理足底前后跨度由未锁脚实验的约 13.78 cm 分别收敛至约 **1.77 cm** 与 **0.68 cm**，物理竖直贴地误差分别低于 1.7 cm 与 0.8 cm。这些读数不能代替当前实现的复测。常驻用例见 `common/gametest/WalkCycleGameTest.java#walkLocksStanceFootOnFlatGround`、`common/gametest/WalkCycleGameTest.java#wheelWalkLocksStanceFootOnFlatGround` 和 `common/control/WalkFootLockTest.java#keepsWorldSupportAcrossBlendAndStopEvenWhenClipHasContactGaps`。

## 8. 摆动预测落点、越障抬脚与足底选面滞回

`common/control/FootGaitCoordinator.java#evaluateSwing` 根据摆动进度和选定落点设置水平轨迹，调用 `update`（`src/main/java/io/github/sweetzonzi/arms_core/common/control/WalkSwingPlanner.java:105 @ 716bb96`） 处理目标踏面和越障高度。没有有效地形修正时，协调器用原片净空或程序抬升计算足高，保留摆动 IK。

- **足底覆盖选面**　`common/control/LocomotionAssembly.java#footprintReach` 按支撑几何导出前后半脚采样偏移（轮足 `0.8 r`，盒足 `min(0.10 m, 0.4 × 盒前后长)`）。`GroundProbe#footPatchSurface` 沿当前或预测朝向采样脚心、前缘、后缘三点，经 `common/control/GroundProbe.java#selectPatchSurface` 取多数覆盖面（三点均有效取中位数，平地与均匀斜坡精确等于脚心，孤立边缘不造踏面）。支撑锁脚与摆动落点共用同一套选面。
- **目标修正与末段锁层**　`common/control/FootGaitCoordinator.java#advanceSwing` 在摆动进度 `u < 0.80` 时按预测调整落点。越障踏面高差超过 `0.03 m` 需连续 `3` 个物理步确认，跟进速度以 `3.5 m/s` 为基准按腿长修正。修正时如果落点与预计触地髋位的水平距离已超过最大伸展长度，`common/control/FootGaitCoordinator.java#retarget` 直接检测新落点，通过时仅从当前脚位重排剩余水平轨迹。末段锁定目标踏面层，触地时复核实际地面与可达性。
- **非对称抬脚包络**　以下为链长不超过 1 m 时的基准值。
  - 平地（起落点高差不超过 `0.03 m` 且无中途凸起）无需额外越障修正，保留协调器提供的摆动高度。
  - 上阶采用前凸爬升基线（`smoothstep(0, 0.45, u)`）与跨棱净空拱起（最高 `+0.08 m`，在过立面处 `u ≈ 0.45` 达峰值），先抬高越过立面再压落至上踏面。
  - 下阶采用延迟下降基线（`smoothstep(0.35, 1.0, u)`）加 `0.03 m` 脱离净空，先跨出高阶棱边再平滑下探。
  - 包络与原动画抬脚量取 `max`，末端再叠加 `tipAboveSole` 并受髋部净空（`hipY - 0.14 m`）与链长（`0.999 L`）裁剪。
- **与支撑锁脚的连续交接**　触地时由 `common/control/FootGaitCoordinator.java#plantAt` 接管支点。踏面失效时放弃该支点，已被身体越过且无法达到的目标需从当前足位重规划。

- **沿坡速度**　`common/control/MechaCharacter.java#slopePathScale` 按地形坡度估计路径倍率。`common/control/MechaCharacter.java#updateWalk` 把沿意图速度乘该倍率送入力速曲线。`common/control/presentation/MechaAnimPresenter.java#applyWalkRate` 按经修正的速度调频，`common/control/WalkStepPlan.java#predict` 使用水平速度计算世界 XZ 行程。
- **跨多级摆动包络与腿长归一化**　适用于快跑跨多级台阶或大机体跨越楼梯。
  - `common/control/LegIk.java#samplePredictedWalkSurface` 在预测落点探针处按当前爬升速率偏置参考高程 `predictedGroundY(seconds, L)` 并以链长 `L` 为窗口（同时仍以 `frame.ground` 复核头顶遮挡底面），避免高速爬梯起摆瞬间丢预测。
  - `common/control/WalkSwingPlanner.java#evaluateSoleHeight` 在 `|Δy| > 0.55 L` 时将上阶前凸截止点从 `0.45` 平滑过渡向 `0.85`（下阶起降点从 `0.35` 过渡向 `0.15`），由单级前凸自然退化为沿坡弦线，并叠加当前脚位及脚尖微前探的局部地形 `currentFloorY` 包络（末段 `u > 0.80` 收敛回预测落点），防止中段踢穿中间台阶棱角或前半程顶髋。
  - 抬脚净空、换层限速与髋部净空对腿长大于 `1 m` 的大机体按 `L` 等比例放大（`L <= 1 m` 保持标定基准）。

常驻 GameTest `common/gametest/WalkCycleGameTest.java#walkSwingsOverStairs` 与 `common/gametest/WalkCycleGameTest.java#sprintSwingsOverMultiStepStairs` 分别验证普通腿在 4 级上行 + 4 级下行半砖楼梯（+2.0 m 再回 0.0 m）全程连续慢走与冲刺。检查控制器接地、身体高度连续性、沿坡倍率、支撑锁脚与越障抬脚。算法与尺度归一化的验证分别见 `716bb96` 的 `stepUpLiftsEarlyToClearRiserAndLandsOnUpperTread`（`src/test/java/io/github/sweetzonzi/arms_core/common/control/WalkSwingPlannerTest.java:43 @ 716bb96`） 与 `common/control/WalkPredictionTest.java#uphillStrideIsMeasuredAlongTheSurfaceAndProjectedHorizontallyOnce`。
