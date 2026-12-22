# 腿部 IK 与骨盆高度

WALK 静止站立时，普通腿与轮腿可以独立贴地并协调骨盆高度；WALK 站立行走时，各腿在候选支撑期内启用世界坐标锁脚与平地/斜坡贴地，在摆动期内基于预测落点与足底覆盖滞回执行上下阶抬脚越障（均不参与骨盆高度调整，详见 [步态分析与行走预测 IK](步态分析与行走预测IK.md) §7–§8）。DRIVE 使用轮心贴地，行驶时持续工作。服务器在物理线程每步给每条腿至多一个位置目标，求解后的关节姿态由驱动器追踪。客户端显示同步后的刚体运动。每只脚一个固定参考点，不求踝关节旋转。

行走片段的加载期分析、候选支撑期与楼梯预测实验见 [步态分析与行走预测 IK](步态分析与行走预测IK.md) §1–4。

## 1. 高度与职责

| 记号 | 含义 |
| --- | --- |
| G | 中央控制器的 `smoothGroundY`，提供连续的承重参考。各脚下的实际踏面可以不同。 |
| H₀ | 按当前模式的基础动画计算的自然站高。基础姿态用正向运动学（FK）得到，排除腿部 IK 修正。 |
| R₀ | 自然根高度 G + H₀。 |
| R | 本步采样时物理参考根质心的实际世界 Y。骨盆指这个根，髋枢轴允许有安装偏移。 |
| A、T、S | 同一末端点在基础动画、地形目标、IK 解算姿态下的世界位置。三者共用同一步父刚体变换。 |
| H | 限速后的承重站高指令。根约束的竖直下限为 G + H，失去支撑时下限失效。 |

单位为米和秒。中央控制器负责接地、换层、悬挂、牵引和起跳。单脚探地只能给出位移建议，不能授予承重或爬墙许可。逻辑探针底部 `controllerBottomY` 和中央命中的 `groundY` 都不代替单脚踏面。见 `common/control/MechaCharacter.java#prePhysicsTick` 和 `common/control/MechaControl.java#updateRootConstraint`。

## 2. 装配与姿态

`common/control/LocomotionAssembly.java#bindSupport` 使用部件的具名支撑定义。运动参考根直接连接大腿，髋和膝有驱动，末端位于小腿或被动轮轴。普通腿取绑定姿态最低盒的底面中心，球形与轮形支撑取球心或轮心。一个命中箱含多个盒时只绑定一项定位任务。环路、链方向不兼容、同一部件有多个候选落点或驱动失效时，跳过受影响的任务。基础动画支撑几何计算与轮胎动力资格各自独立。

双段腿以局部 X 轴为屈膝轴。WALK 在髋的局部前后方指定膝盖弯曲侧，方向由膝限位决定，避免直腿向上收缩时卡在伸直姿态。DRIVE 由屈膝动画提供初始姿态，允许数值求解器复用历史修正。非标准关节轴与多节腿需要另行定义弯曲方向、末端及行程判据。

物理步的顺序由 `common/ArmsCore.java#prePhysicsTick` 决定。

1. 动画混合前，`common/control/ArmAim.java#requestPose` 和 `common/control/MechaControl.java#prepareLegs` 声明本步需要完整采样的链。此时只确定采样范围，每条链都可以独立决定是否提供 IK 目标。
2. 混合后，Machine-Max 1.0.4 的 `common/mech/subsystem/AssemblyIK.java#sample` 采样关节并更新基础 FK，返回 Spark 的 `SkeletonInstance`。无有效路径时返回空。装配路径及顺序稳定时复用同一份骨架。当前节点索引从链的 `binding()` 获取，不能跨步缓存。
3. `common/control/ArmAim.java#submitTarget` 与 `common/control/LegIk.java#submitTarget` 直接向该实例提交目标。腿读取基础姿态末端变换以及髋、膝权重，计算世界 A，探地确定 T，再将位置转回父质心系。
4. 宿主调用一次 `animation/skeleton/SkeletonInstance.kt#solve`，让所有目标在同一份基础动画上求解。`common/control/LegIk.java#evaluate` 从结果姿态读取 S、膝角和求解状态。实际脚底位置包含弹性、碰撞和跟随滞后，只用于诊断。
5. `common/mech/subsystem/SubsystemController.java#applyAnimationTargets` 把坐标交给关节驱动器。`common/control/LocomotionAssembly.java#supportOffsetY` 直接读取本步 Spark 基础姿态，防止贴地屈伸反馈到 H₀。中央探地结束后才决定是否采纳建议，根约束每步只写一次。
6. 物理步退出时在 finally 中调用 `common/mech/subsystem/AssemblyIK.java#finish`，释放完整采样请求。基础和求解姿态属于 Spark，宿主在本步使用期间不得改写基础姿态，也不保留跨步矩阵引用。独立采样、跳过求解与驱动提交的回归见 `common/gametest/RegularFrameGameTest.java#checkPosePhases`。

## 3. 地形采样与权重

`common/control/GroundProbe.java#footSurface` 沿 A 的水平位置探测带接触响应的静态地形。相对 G 的查询窗口由模式步高和链长中较小者确定。首个地形面的法线、范围或悬空板底面检查不通过时放弃该点。无命中时释放该腿。DRIVE 用 `common/control/GroundProbe.java#wheelSurface` 沿水平车头方向取轮心及前后 0.8 倍半径处的三个样本。半径 r、水平距离 s、踏面 Y 对应轮心候选 `Y + sqrt(r² − s²)`。取有效样本中的最大值，轮心目标按站高限速过渡，过渡期间跳过高度建议。

WALK 站立、无移动输入且水平速度低于 0.10 m/s 时进入贴地，退出速度为 0.20 m/s。开始移动时淡出，反向切换从当前权重继续，完整行程用时 0.20 s。跳跃、失能、传送、骑乘、HOVER、动态甲板或失去支撑会释放定位。姿态准备依据最近一次接地结果，承重许可取本步中央判定。离地当步禁止高度建议。

**按腿判定满权重。** `common/control/LegIk.java#blend` 在端点显式钳到 0 或 1。位置任务权重 w 与必要驱动关节的动画 IK 权重都达到 1 才允许该腿参与，独立于其他腿。被动轮轴不计。Spark-Core 1.0.1054 对位置任务追踪 `Q = A + w × (T − A)`。淡入期间 S 可能已到达 Q，却与 T 相距很远。两个无符号误差分别对应 S 到 Q、S 到 T 的距离，见 `animation/skeleton/ik/IKSolveContext.kt#prepare` 和 `animation/skeleton/ik/IKSolveContext.kt#measure`。

## 4. 从位移建议到站高

腿部输出竖直差 `deltaY = T.y − S.y` 和行程状态。控制器用实际 R 换算边界，不能把差值累加到上一条站高指令。以链长 L 为尺度，水平误差超过 0.02 L 或求解冲突时拒绝该样本。迭代耗尽或停滞本身不能判定行程耗尽。

| 连续两步的证据 | 高度处理 |
| --- | --- |
| deltaY < −0.005 L，髋至足端距离达到 0.999 L 或膝距伸直小于 3° | 根的上界为 R + deltaY，允许降低骨盆。 |
| deltaY > +0.005 L，膝距屈曲限位小于 2° | 根的下界为 R + deltaY，允许抬高骨盆。 |
| 差值回到死区 | 保持同一落点已测得的边界。 |

例如根高 1.20，脚还差 0.20 才能够到地，得到上界 1.00。根下降 0.03 后余差为 −0.17，上界同为 1.00。到达时差值归零，保持上界可避免反复起身。踏面、髋相对根高度或水平伸距分量变化超过 0.01 L 时重新测量。权重不足、丢地、任务失效或模式切换释放该腿记录。见 `common/control/LegHeight.java#observe`。

`common/control/LegHeight.java#offset` 合并所有有效腿的最大下界、最小上界。WALK 静止站定时，若所有有效站立脚的实际踏面整体高于或低于 `StepProfile` 的过渡参考面 `smoothGroundY`（例如停在台阶边沿过渡区内但双脚已同在上下任一踏面），先把参考基准对齐至实测踏面区间 `[minSurface, maxSurface]`，避免双腿一起屈膝或悬空；再取可行区间内距自然站高最近的值，高低脚冲突时优先减轻高侧穿插，额外升降幅度限制为最短参与链长的 20%。整机按躯干净空筛选，交给 `common/control/SupportHeight.java#advance` 一次限速。没有建议时平滑回到自然站高。根约束只能向上托举，下降依靠重力。

DRIVE 进入连续台阶时固定入口已经施加的站姿偏移，暂停采信新的高度建议。悬挂行程按 H₀ 计算，轮腿伸缩不直接产生上冲冲量。离地后解除承重，落地时由实际站高接管。见 `common/control/MechaCharacter.java#driveSteps` 和 `common/control/MechaCharacter.java#updateDriveContact`。

## 5. 复现与诊断

- `common/control/LegHeightTest.java#lagDoesNotAccumulateAndZeroResidualKeepsTheLimit` 验证跟随滞后和边界保持。`common/control/MechaGroundSupportTest.java#footRayAndWheelEnvelopeSelectOnlyAdjacentTreads` 用 Bullet 测雪层与半砖高度。
- `common/control/LegIkHeightMeasurementTest.java#keepObservedReachLimitWhilePlanted` 用 1 m 双段腿、100 Hz 和理想跟随的根验证双向 0.20 m 修正。运行 `.\gradlew --offline measurementTest --tests '*LegIkHeightMeasurementTest'`。
- `common/gametest/StepProfileGameTest.java#standAcrossSnow` 和 `common/gametest/StepProfileGameTest.java#wheelsAcrossSnow` 在服务端使用实际素体跨越 0.125 m 高差，测量稳定段 201 个物理步。物理末端到目标的最大竖直误差须低于 0.01 m，WALK 预计降约 0.125 m，DRIVE 允许轮腿屈伸而保持自然站高。半砖往返与冲顶离地见 `common/gametest/StepProfileGameTest.java#walkAcrossSlabs` 和 `common/gametest/StepProfileGameTest.java#driveAcrossSlabs`。运行 `.\gradlew --offline runGameTestServer`。
- 录制时 `common/debug/MechaTelemetry.java#appendSupport` 在支撑诊断列写入 `leg_height_offset`、`planted_legs` 和各髋挂点的 `foot_*`。每腿依次记录任务权重、关节最小权重、状态、基础 Y、目标 Y、求解 Y、积分前物理 Y。轮腿的 Y 都指轮心。GameTest 则在积分后读物理 Y。
