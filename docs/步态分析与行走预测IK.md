# 步态分析与行走预测 IK

## 1. 何时分析

服务端装配加载时提取 WALK 各片段的足端轨迹、候选支撑期和自然速度。内容包提供循环动画与支撑碰撞箱即可。作者可继续独立调整动力参数。WALK 移动片段按支撑面相对速率调整播放倍率（§5）。地面驱动和 IK 权重沿用原有控制逻辑。

单独读取动画文件时还缺少髋关节接在哪、各段多长、变体缩放、限位和实际支撑几何。同名动画装上普通腿和轮足，结果可以差很多。计算时机选在所有部件和驱动器就绪之后、身体加入物理空间之前。

- `common/ArmsCore.java#finishBodyBindings` 完成信号与驱动器绑定后触发分析。`common/control/LocomotionAssembly.java#loadWalkCycles` 一次发布不可变结果。直接从同一份已发布素体定义创建的机体共享首次分析结果。存档恢复、独立拼装和成员变更按实际装配重算，避免把素体 ID 当作几何签名。
- `common/ArmsCoreServerEvents.java#onPacksLoaded` 在服务端内容包发布完成时清空共享缓存。已入场身体在物理线程用新动画和现有装配重算。该操作不替换已经建立的身体碰撞形状。
- `common/control/LocomotionAssembly.java#walkCycles` 按片段名返回数据。常规物理步没有分析任务。运行时按实际播放片段取自然速度，动态速度、转向与地形由运行时处理。
- 以上及下文 ARMS 源码坐标相对于 `src/main/java/io/github/sweetzonzi/arms_core/`，单测相对于相同包的 `src/test/java/` 源码树。MM 坐标相对于 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/`。

## 2. 提取方法

`common/control/WalkCycleLoader.java#sample` 处理 `walk`、`run`、`sprint`、`walk_back`、`walk_left`、`walk_right`。每周期均匀采 128 点，第 i 点相位 i/128，不重复末帧。根和参与驱动的腿部件需要有同名、同周期的循环。跳过缺片、相关轨道含动态表达式、几何无效或无法识别回撤的片段。当前沿用双段腿和可选被动轮轴的绑定规则。一个腿部件的单个支撑命中箱可以包含多个形状。

1. 直接从 Spark 原片取得相关骨骼的局部姿态，不切换播放层、不推进状态机。根质心作为原点，应用根动画旋转，排除世界偏航和位移。MM 的 `common/mech/subsystem/AssemblyIK.java#bindAnimation` 与 `common/mech/subsystem/AssemblyIK.java#composeAnimation` 复用驱动挂点换基、轴序和限位，按正向运动学求末端变换。被动轴取限位内的中性值。
2. 分别求末端位置和支撑高度。末端位置使用腿部 IK 的目标参考点，普通足取足底参考点，轮足取轮心。支撑高度取所有相应盒顶点或球底的最低 Y，轮心需减半径。各脚最低 Y 减同帧全脚最低 Y 得到相对净空 `soleClearance`。净空仅在加载时用于筛选支撑期，轨迹样本只保存末端 XYZ。该参考平面始终有至少一只脚高度为零，无法独立判定双脚腾空。
3. 把末端投影到移动方向得到 s，前、后、左、右依次取 −Z、+Z、−X、+X。`util/control/GaitAnalysis.java#findStance` 选择净空不超过 1 cm、中心差分显示向后回撤的最长连续段，首尾相连。慢走时普通右脚在约 29% 至 39% 相位也很低，但正向前摆，单用高度会误判。侧移可能出现多个短段，当前每脚每循环仅保留一段。单脚结果 `Stance` 保存候选落地相位、离地相位和单脚自然速度。回撤距离仅参与计算。
4. 落地和离地相位取候选段首末样本。跨零时离地相位小于落地相位。若连续命中 k 点，经过时间为 (k−1) × 周期 / 128。单脚自然速度为 (s首 − s末) / 经过时间。各脚等权平均得到片段自然速度，乘原周期得到同一脚两次落地之间的完整行程。这个行程与支撑段回撤距离、左右两脚间一步的步长各有不同含义。

支撑候选只描述动画中的低位回撤。真实接触还受垂直起伏、地形、关节跟随和碰撞影响。尤其冲刺时，平地回放的普通足在候选起止处离地约 8.5 和 11 cm。直接把整个候选段硬锁到地面会造成跳变。

## 3. 0.7 倍素体测量

基于本次工作区的三档动画和两套 WALK 素体，在隔离 GameTest 中按原周期播放，读取 Spark 的 IK 前基础姿态，按实际支撑形状做 FK。800 点参考采样用前后各 4 点计算速度方向，正式 128 点用前后各 1 点。表中右脚相位来自参考采样，速度为双脚平均，单位 m/s。动画或缩放修改后需重新测量。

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

起摆时可先找大致的踏面与必要抬脚量，摆动中逐步修正。临近棱边时几毫米就可能改变所选踏面，落脚前要考虑足底覆盖与选面滞回。急停、折返、转向和跨片段混合需要单独验证。后续行走 IK 可在支撑时保留世界落点，摆动时按足底几何避让立面，仍通过动画混合和关节驱动追踪目标。站姿的高度定义见 [腿部 IK 与骨盆高度](腿部IK与骨盆高度.md) §1。

## 5. 按实速调节步频

服务端 `common/control/presentation/MechaAnimPresenter.java#applyWalkRate` 在姿态机完成选片后、Spark 采样前调速。仅处理 STAND 图中 WALK 的慢走、常跑和冲刺节点。按运动参考根实际播放的原片匹配步态，兼容横移、后退和缺档回退。没有匹配结果时按原速播放。

- `common/control/presentation/MechaMotionInputs.java#updateServerInputs` 使用扣除支撑面速度后的水平速率，复用 0.05 s 的指数平滑。移动平台平移、楼梯竖直升降都不计入步频。
- `common/control/WalkCycle.java#playbackRate` 计算平滑速率除以片段自然速度。暂限 0.35 至 2 倍，顶墙时保留踏步，防止常跑横移共用慢走片段时步频过高。限幅区间外允许滑步。对角移动用水平速率模长，方向选择仍走四向规则。
- 整机当前节点各实例共用倍率。Spark-Core 1.0.1054 的 `AnimInstance.setSpeed` 保留已播放时间。正常循环每步推进倍率除以物理频率的秒数，混入混出期间 Spark 单独推进权重。常驻层、观察、闪避和 DRIVE 各自保持原有时序。
- `common/ArmsCore.java#DATA_WALK_RATE` 是同步到客户端的浮点播放倍率。倍率随 `common/control/presentation/PoseMotionBuffer.java#advance` 的位姿样本交给客户端。客户端不重算步态。只同步倍率，不保证中途加入时两端步相完全对齐。

按 §4 的 800 点参考支撑窗口复测，两个素体三档平地直行，各约 19 m，略过起步 1.2 s 后共得到 73 个完整窗口。对各侧先求均值，再对六组等权平均。首末前后位置差绝对值从原速的 11.34 cm 降到约 2.25 cm，窗口内前后活动范围从 21.65 cm 降到约 13.78 cm。§4 的 0.92 cm 来自按空载速度固定倍率的独立实验。实速调节会响应加减速，无法消除支撑段内非匀速回撤，后续仍需锁脚。

`common/gametest/WalkCycleGameTest.java#walkRateFollowsClipWithoutRestarting` 检查同档变速、侧移选片及切换 DRIVE。客户端的同档倍率更新、重置和位姿延迟见 `common/control/presentation/PoseMotionBufferTest.java#rateChangesFollowPresentedPoseAndSurviveDrainWithoutGaitChanges`。

## 6. 调速后的落点预测与录制

`common/control/WalkCycle.java#predictLanding` 只在摆动段预测下一次候选落地的水平坐标。取当前步相到下次落地的正向相位差 Δφ，以当前倍率估计剩余时间 Δφ × 原周期 / 倍率。倍率跟随实速时，根剩余行程约为 Δφ × 整周期行程，沿当前相对速度方向前进。倍率触及上下限时，用相对速度乘剩余时间。加上落地样本绕控制器偏航旋转后的水平偏移，即得相对根质心的落点。假设短时间内朝向和行进方向保持不变。

服务端录制期间，`common/debug/MechaTelemetry.java#walkDiagnostic` 把结果写入物理 CSV 的 `support_diag`。取样时 Spark 已推进动画，刚体还在物理积分前，故先按当前速度外推一步根位置，剩余时间也从积分前算起。录制关闭时不计算预测。结果不参与关节求解、选面或控制器施力。

| 字段 | 含义 |
| --- | --- |
| `walk_rate` | 已进入正常播放的 WALK 片段倍率 |
| `walk_phase` | 该片段归一化步相，范围 [0, 1) |
| `landing_<髋挂点名>` | 从本行至候选落地的秒数、世界 X、世界 Z，以斜杠分隔 |

没有对应字段即该步没有可用预测，不应沿用上一行。支撑段、切片混入、传送、离地、起跳、移动甲板、松键和反向制动期间不外推落点。运动门控见 `common/control/MechaCharacter.java#walkPredictionVelocity`。跨零步相、偏航和倍率限幅的单测见 `common/control/WalkCycleTest.java#handlesWrappedSwingAndRateLimits`。

### 6.1 连续半砖回放

沿 §4 的楼梯正向直行，使用 §5 的实速调节和 128 点缓存，分别上行和下行各 24 趟，转折起点每次相差 0.25 m。每个方向取得 150 个完整摆动窗口。下表比较同一批积分后样本在起摆时的预测，参考值是回放到候选落地相位时的物理末端坐标。踏面按水平坐标所在的一格判定，只反映点落在哪边，未计足底面积。

| 方向 | 按瞬时速度外推的平均前后误差 | 按剩余步相预测的平均前后误差 | 两种方法选错踏面次数 |
| --- | ---: | ---: | ---: |
| 上行 | 2.97 cm | 1.51 cm | 5 / 7 |
| 下行 | 0.84 cm | 0.84 cm | 2 / 2 |

上行时，按剩余步相预测的平均误差较小，起摆时选错踏面的次数却较多。到摆动进度 90% 时，上行和下行仍各有 2 次跨过棱边，两组实际落点距棱边都不足 1 cm。后续锁脚时应按足底覆盖范围选面并设置滞回，不能提前把单点命中高度锁为整步目标。

### 6.2 实际录制核对

普通腿和轮足各慢走上楼一次，在楼梯中间松键 1 s 后继续。以 100 Hz 物理步对照录制和积分后足端轨迹，包含楼梯前后平地，分别得到 23 和 17 个完整摆动窗口。末次预测的平均前后绝对误差分别约 2.1 mm 和 4.4 mm。停步期间没有残留落点，起步重新进入正常播放后恢复。另做两趟慢走下楼停步复起，均顺利完成。该测量未覆盖急转弯、实际碰撞接触时间或踏面高度。

## 7. 平地与斜坡支撑锁脚

在 WALK 站立移动（`CREEP` / `JOG` / `SPRINT`）且当前播放片段处于稳定 `WORK` 状态时，`common/control/WalkFootLock.java#update` 在每只脚的候选支撑期内锚定世界地面落点，消除实速调频后仍残留的支撑期前后滑步。

- **相位门控与防抖锁存**：`util/control/GaitAnalysis.java#progress` 计算归一化步相在候选支撑期内的进度 `[0, 1]`。仅在脚底最低点接近地面（`min(animSoleY - groundY, animSoleY - surfaceY) <= 0.06 m`）且目标处于链长可达范围（`<= 0.999 L`）内时建立世界锚点 `(lockX, lockGroundY, lockZ)`，避免冲刺候选段起止处凌空硬锁。同一支撑期内一旦触发解锁，锁存 `releasedInStance` 直到进入摆动期，防止边界反复重锁。
- **倾斜脚掌几何补偿**：无踝关节的刚体小腿在落地和蹬离时以脚跟或脚尖触地，足底中心高于最低角点。`common/control/LegIk.java#submitTarget` 每步从当前基础动画姿态的 `SupportShape.lowestY` 计算 `tipAboveSole`，目标末端高度取 `lockGroundY + tipAboveSole`（轮足恒等于轮半径，静止平脚为零），既防止脚尖穿地，也避免强压足心导致提前超行程。
- **平滑进出与安全释放**：锁脚淡入时长 `0.04 s`，解锁/离地淡出时长 `0.07 s`；淡出期间继续向旧世界锚点插值，由 Spark 权重平滑交还给摆动动画。进度达 `0.95`、抬脚超过 `0.08 m`、髋至目标超过 `0.999 L`、水平偏离基础动画超过 `0.45 L`、机体偏航转角超过 `60°`、锁点地面突变超过 `0.05 m` 或切换片段时解锁。闪避、起跳、离地、失能、动态甲板和 HOVER 立即释放定位。
- **与骨盆高度的边界**：当前阶段行走锁脚不向 `common/control/LegHeight.java` 报站高偏移，骨盆高度继续由中央控制器与 `StepProfile` 负责。摆动期预测落点抬脚避障与足底覆盖选面滞回留待下一阶段接入。

常驻 GameTest `common/gametest/WalkCycleGameTest.java#walkLocksStanceFootOnFlatGround` 与 `wheelWalkLocksStanceFootOnFlatGround` 验证普通腿和轮足在平地慢走 3.6 s 后停步回正：双脚交替形成完整满权重锁脚窗口，支撑期内物理足底前后跨度由未锁脚的约 13.78 cm 分别收敛至约 **1.77 cm**（普通腿）与 **0.68 cm**（轮足），物理竖直贴地误差分别低于 1.7 cm 与 0.8 cm，停步后平滑恢复双脚站立贴地。纯算法与边界用例见 `common/control/WalkFootLockTest.java`。

## 8. 摆动预测落点、越障抬脚与足底选面滞回

在 WALK 站立行走摆动期内，`common/control/WalkSwingPlanner.java#update` 结合 `common/control/WalkCycle.java#predictLanding`、`common/control/GroundProbe.java#footPatchSurface` 与 `util/control/GaitAnalysis.java#swingProgress` 动态规划越障抬脚高度，并与 §7 的支撑锁脚无缝衔接。

- **足底覆盖选面**：`common/control/LocomotionAssembly.java#footprintReach` 按支撑几何导出前后半脚采样偏移（轮足 `0.8 r`，盒足 `min(0.10 m, 0.4 × 盒前后长)`）。`GroundProbe#footPatchSurface` 沿机体朝向采样脚心、前缘、后缘三点，经 `GroundProbe#selectPatchSurface` 取多数覆盖面（三点均有效取中位数，平地与均匀斜坡精确等于脚心，孤立边缘不造踏面）。支撑锁脚与摆动落点共用同一套选面。
- **动态重预测、多步滞回与末段锁层**：摆动前中段（进度 `u < 0.80`）每步按 `MechaCharacter#walkPredictionVelocity` 预测下一次落点踏面；新候选踏面与当前踏面差超过 `0.03 m` 时需连续 `3` 步确认，并通过 `3.5 m/s` 竖直速率限幅平滑跟进。进入末段定标（`u >= 0.80`）后锁定目标踏面高度不再跨棱换层，平稳引导脚掌压落到目标踏面。
- **非对称抬脚包络与增量叠加**：以刚离开的踏面高度 `startY`、平滑目标踏面 `endY` 与脚位至落点中点探得障碍 `obstacleY` 计算脚底包络：
  - 平地（`|endY - startY| <= 0.03 m` 且无高于端点的中间障碍）不干预，权重保持 0，原样保留平地摆腿动画；
  - 上阶采用前凸爬升基线（`smoothstep(0, 0.45, u)`）与跨棱净空拱起（最高 `+0.08 m`，在过立面处 `u ≈ 0.45` 达峰值），先抬高越过立面再压落至上踏面；
  - 下阶采用延迟下降基线（`smoothstep(0.35, 1.0, u)`）加 `0.03 m` 脱离净空，先跨出高阶棱边再平滑下探；
  - 包络与原动画抬脚量取 `max`，末端再叠加 `tipAboveSole` 并受髋部净空（`hipY - 0.14 m`）与链长（`0.999 L`）裁剪。
- **与支撑锁脚的连续交接**：支撑锁脚退出转入摆动越障时，水平锚点按 `0.05 s` 平滑归还给摆动动画，竖直高度从刚离开的 `lockGroundY` 连续起升；摆动末段压落至目标踏面后，由 `WalkFootLock` 原地接手世界锁脚。水平避棱微调与行走骨盆高度联动暂不启用，骨盆高度继续由 `StepProfile` 负责。

- **沿坡 3D 速度折算与步频对齐**：`common/control/MechaCharacter.java#slopePathScale` 按行进方向的地形坡度（来自 `StepProfile` 的 `stepDownhill` 与支撑面法线 `groundNormal`，坡度绝对值封顶 `1.25`）导出 3D 弧长倍率 `pathScale = √(1 + grade²)`（即 `1 / cos θ`）。`MechaCharacter#updateWalk` 把沿意图速度乘 `pathScale` 送入力-速曲线，使 45° 楼梯上的 3D 沿坡线速度与平地一致、水平投影自然约取 `cos 45° ≈ 0.707` 倍；`MechaAnimPresenter#applyWalkRate` 同步用 `groundSpeed × pathScale` 求播放倍率，而 `WalkCycle#predictLanding` 将剩余水平行程除以 `pathScale`，保证步频、3D 行程与支撑锁脚伸展量一致，平地（`pathScale = 1`）零改动。
- **跨多级摆动包络与腿长归一化**：奔跑跨多级台阶或大机体跨越 0.5 m 楼梯时，单步爬升量 `|Δy|` 可能大于单级半砖：
  - `LegIk#submitTarget` 在预测落点探针处按当前爬升速率偏置参考高程 `predictedGroundY(seconds, L)` 并以链长 `L` 为窗口（同时仍以 `frame.ground` 复核头顶遮挡底面），避免高速爬梯起摆瞬间丢预测；
  - `WalkSwingPlanner#evaluateSoleHeight` 在 `|Δy| > 0.55 L` 时将上阶前凸截止点从 `0.45` 平滑过渡向 `0.85`（下阶起降点从 `0.35` 过渡向 `0.15`），由单级前凸自然退化为沿坡弦线，并叠加当前脚位及脚尖微前探的局部地形 `currentFloorY` 包络（末段 `u > 0.80` 收敛回预测落点），防止中段踢穿中间台阶棱角或前半程顶髋；
  - 抬脚净空、换层限速与髋部净空对腿长大于 `1 m` 的大机体按 `L` 等比例放大（`L <= 1 m` 保持标定基准）。

常驻 GameTest `common/gametest/WalkCycleGameTest.java#walkSwingsOverStairs` 与 `#sprintSwingsOverMultiStepStairs` 分别验证普通腿在 4 级上行 + 4 级下行半砖楼梯（+2.0 m 再回 0.0 m）全程连续慢走与冲刺：无离地与身体突跳，沿坡 3D 倍率自动生效，踏面支撑锁脚与摆动越障抬脚持续工作且不干扰 `StepProfile`。纯算法、尺度归一化与滞回单测见 `common/control/WalkSwingPlannerTest.java` 与 `common/control/WalkCycleTest.java`。
