# 腿部 IK 与骨盆高度

服务端物理线程每步为每条腿选择至多一个末端目标。WALK 支撑脚锁定世界落点，摆动脚根据预测踏面抬起越障。带主动踝的脚掌同时追踪位置和朝向。DRIVE 按轮心贴地，轮轴可以自由滚动。关节驱动器跟随解算姿态，客户端显示同步的刚体运动。

ARMS 源码坐标相对 `src/main/java/io/github/sweetzonzi/arms_core/`，单元测试相对同包的 `src/test/java/`。Machine-Max 坐标相对 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/`，Spark-Core 坐标相对 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/`。原片支撑期的测量方法和楼梯预测实验见 [步态分析与行走预测 IK](步态分析与行走预测IK.md) §1–4、§7–8。

## 1. 高度与职责

| 记号 | 含义 |
| --- | --- |
| G | 中央控制器的 `smoothGroundY`，提供连续的承重参考。各脚下的实际踏面可以不同。 |
| H₀ | 当前模式的自然站高。静立 WALK 优先使用加载期的静立姿态，其余情况按基础动画做正向运动学（FK），排除腿部 IK 修正。 |
| R₀ | 自然根高度 G + H₀。 |
| R | 本步采样时物理参考根质心的实际世界 Y。骨盆指这个根，髋枢轴允许有安装偏移。 |
| A、T、S | 同一末端点在基础动画、地形目标、IK 解算姿态下的世界位置。三者共用同一步父刚体变换。 |
| H | 限速后的承重站高指令。根约束的竖直下限为 G + H，失去支撑时下限失效。 |

单位为米和秒。中央控制器负责接地、换层、悬挂、牵引和起跳。单脚探地只能给出位移建议，不能授予承重或爬墙许可。逻辑探针底部 `controllerBottomY` 和中央命中的 `groundY` 都不代替单脚踏面。见 `common/control/MechaCharacter.java#prePhysicsTick` 和 `common/control/MechaControl.java#updateRootConstraint`。

## 2. 装配与姿态

`common/control/LocomotionAssembly.java#bindSupport` 按部件变体的 `walk.supports` 与 `drive.supports` 分别收集支撑形状。WALK 接受盒、球和轮胎，DRIVE 的轮式牵引与贴地定位只取轮胎接地球。一个命中箱内的各个形状都参与求高，末端参考点取绑定姿态最低盒的底面中心、球心或轮心。

`common/control/LocomotionAssembly.java#bindFoot` 从运动参考根沿唯一的 A → B 关节路径找到末端。第一节连接腿部件根，其余各节都在该件内，链长与主动关节数由实际装配决定。服务端通过 Machine-Max 的 `common/mech/subsystem/AssemblyIK.java#bindPath` 检查首关节的驱动器、各节的配对和挂点。某个模式在同一部件上有多个独立落点时，只跳过该模式的 IK，支撑几何和动力资格各自计算。

普通腿使用小腿上的鞋底盒。共用轮足的两种模式都定位同一轮心。M18 小腿下并列安装脚掌和被动轮，WALK 定位脚掌盒，DRIVE 定位轮心。`common/control/LocomotionAssembly.java#prepareFeet` 在切换时释放退出任务的接触记录和求解历史。`common/control/LocomotionAssembly.java#bindWalkTracks` 只给 WALK 末端按部件安装序分配相位，髋部独占分支与整条腿的局部轨道使用相同下标。`common/control/WalkCycleLoader.java#sample` 沿完整关节链预采样每条腿的轨迹，DRIVE 专用末端不占网络相位。

`common/control/LegIk.java#readChain` 根据本步骨架中允许 IK 写入的关节识别任务。双段腿的第二节若可绕局部 X 轴屈膝，单向限位决定屈膝侧，双向膝采用动画中的弯曲分支，膝关节识别和折叠限制分别见 `common/control/LegIk.java#kneeSlot` 和 `common/control/LegIk.java#foldLimit`。被动轮轴不增加主动关节数。DRIVE 只提交位置目标，屈膝初值取自动画。

有至少三个可写关节、末端可转动且支撑形状为盒时，WALK 按独立脚掌处理。`common/control/LegIk.java#soleOrientation` 以平放的脚掌和落地方向确定支撑姿态，摆动时按 `sin²(π × 摆动进度)` 向原片朝向插值，落地时回到支撑姿态。`common/control/LegIk.java#soleGap` 计算所选朝向下参考点到最低盒顶点的高度差，用它补偿脚尖和脚跟的高度。M18 踝部三个旋转轴参与求解，收脚平移轴配置 `ik: false`，由动画控制。逐轴写入规则见 Machine-Max 的 `common/mech/subsystem/attr/static_attr/JointDriverAxisAttr.java#ik` 和 `common/mech/subsystem/JointPose.java#JointPose`。

物理步的顺序由 `common/ArmsCore.java#prePhysicsTick` 决定。

1. 动画混合前，`common/control/ArmAim.java#requestPose` 和 `common/control/MechaControl.java#prepareLegs` 声明本步需要完整采样的链。此时只确定采样范围，每条链都可以独立决定是否提供 IK 目标。
2. 混合后，Machine-Max 的 `common/mech/subsystem/AssemblyIK.java#sample` 采样关节并更新基础 FK，返回 Spark 的 `SkeletonInstance`。无有效路径时返回空。装配路径及顺序稳定时复用同一份骨架。当前节点索引从链的 `binding()` 获取，不能跨步缓存。
3. `common/control/ArmAim.java#submitTarget` 和 `common/control/LocomotionAssembly.java#submitFootTargets` 向同一实例提交目标。WALK 由 `common/control/LegIk.java#prepareWalkInput` 读取 A 和关节权重，整机协调落点后，`common/control/LegIk.java#applyWalkState` 将目标转回父质心系。DRIVE 使用 `common/control/LegIk.java#submitTarget`。
4. 宿主调用一次 Spark-Core 的 `animation/skeleton/SkeletonInstance.kt#solve`，让所有目标在同一份基础动画上求解。`common/control/LegIk.java#evaluate` 读取 S 和求解状态，按链的自由度判定行程。实际脚底位置包含弹性、碰撞和跟随滞后，只用于诊断。
5. Machine-Max 的 `common/mech/subsystem/SubsystemController.java#applyAnimationTargets` 把坐标交给关节驱动器。WALK 静立时，`common/control/MechaControl.java#updateRootConstraint` 优先采用加载期的 `idle` 站高，避免转身动画带来的屈膝影响骨盆。缺少静立数据或处于其他状态时，`common/control/LocomotionAssembly.java#supportOffsetY` 使用本步基础姿态和关节目标求高。中央探地结束后才决定是否采纳建议，根约束每步只写一次。
6. 物理步退出时在 finally 中调用 `common/mech/subsystem/AssemblyIK.java#finish`，释放完整采样请求。基础和求解姿态属于 Spark，宿主在本步使用期间不得改写基础姿态，也不保留跨步矩阵引用。独立采样、跳过求解与驱动提交的回归见 `common/gametest/RegularFrameGameTest.java#checkPosePhases`。

## 3. 地形采样与权重

`common/control/GroundProbe.java#footSurface` 在给定水平位置探测带接触响应的静态地形。当前踏面的查询窗口以 G 为中心，范围取模式步高和链长中的较小者。预测落点使用 `common/control/LegIk.java#predictedGroundY` 估计落地时刻的参考高度，查询范围取链长。首个地形面的法线、范围或悬空板底面检查不通过时放弃该点。

- WALK 用 `common/control/GroundProbe.java#footPatchSurface` 取中心和前后两点，三点都有效时取中位数。仅部分命中时优先取中心，中心缺失时要求两端都命中并取较高面。主动脚掌的单侧偏移为盒在质心系 Z 轴上全长的 40%，固定在小腿上的盒另设 0.10 m 上限。球形和轮形支撑取半径的 80%，见 `common/control/LocomotionAssembly.java#footprintReach`。
- DRIVE 用 `common/control/GroundProbe.java#wheelSurface` 沿水平车头方向取轮心及前后 0.8 倍半径处的三个样本。半径 r、水平距离 s、踏面 Y 对应轮心候选 `Y + sqrt(r² − s²)`。取有效样本中的最大值，轮心目标按站高限速过渡，过渡期间跳过高度建议。

`common/control/MechaCharacter.java#prepareLegs` 在 WALK 站姿、无移动输入且水平速度低于 0.10 m/s 时进入静立，速度达到 0.20 m/s 或出现输入时交给行走调度。跳跃、闪避、失能、传送、骑乘、悬浮、动态甲板或失去支撑会释放定位。姿态准备依据最近一次接地结果，承重许可取本步中央判定。离地当步禁止高度建议。

**按腿判定满权重。** `common/control/LegIk.java#blend` 在端点显式钳到 0 或 1。任务权重 w 和该腿所有可写关节的动画 IK 权重都达到 1 才能参与站高协调。被动轮轴和只跟随动画的关节不计。WALK 还要求处于支撑期且未沿移动轨迹行进。Spark-Core 对位置任务追踪 `Q = A + w × (T − A)`。淡入期间 S 可能已到达 Q，却与 T 相距很远。两个无符号误差分别对应 S 到 Q、S 到 T 的距离，见 `animation/skeleton/ik/IKSolveContext.kt#prepare` 和 `animation/skeleton/ik/IKSolveContext.kt#measure`。

## 4. 从位移建议到站高

腿部输出竖直差 `deltaY = T.y − S.y` 和行程状态。控制器用实际 R 换算边界，不能把差值累加到上一条站高指令。`common/control/LegIk.java#evaluate` 按链长 L 排除水平误差超过 0.02 L、结果无效或求解冲突的样本。双段腿可以用膝角确认行程。其他链只在迭代达到上限或停滞时，按连续两步的同向竖直差给出边界。求解状态本身不足以触发骨盆升降。

| 竖直差 | 双段腿的行程证据 | 其他链的求解状态 | 连续两步满足时的处理 |
| --- | --- | --- | --- |
| deltaY < −0.005 L | 髋至足端距离达到 0.999 L、膝距伸直小于 3°，或 WALK 目标距髋达到 L | 迭代达到上限或停滞 | 根的上界为 R + deltaY，允许降低骨盆。 |
| deltaY > +0.005 L | 膝距屈曲限位小于 2° | 迭代达到上限或停滞 | 根的下界为 R + deltaY，允许抬高骨盆。 |

例如根高 1.20，脚还差 0.20 才能够到地，得到上界 1.00。根下降 0.03 后余差为 −0.17，上界同为 1.00。差值回到死区时保持同一落点测得的边界，避免反复起身。踏面、髋相对根高度或水平伸距分量变化超过 0.01 L 时重新测量。权重不足、丢地、任务失效或模式切换释放该腿记录。见 `common/control/LegHeight.java#observe`。

`common/control/LegHeight.java#offset` 合并所有有效腿的最大下界、最小上界。WALK 静止站定时，若所有有效站立脚的实际踏面整体高于或低于 `StepProfile` 的过渡参考面 `smoothGroundY`（例如停在台阶边沿过渡区内但双脚已同在上下任一踏面），先把参考基准对齐至实测踏面区间 `[minSurface, maxSurface]`，避免双腿一起屈膝或悬空；再取可行区间内距自然站高最近的值，高低脚冲突时优先减轻高侧穿插，额外升降幅度限制为最短参与链长的 20%。整机按躯干净空筛选，交给 `common/control/SupportHeight.java#advance` 一次限速。没有建议时平滑回到自然站高。根约束只能向上托举，下降依靠重力。

DRIVE 进入连续台阶时固定入口已经施加的站姿偏移，暂停采信新的高度建议。悬挂行程按 H₀ 计算，轮腿伸缩不直接产生上冲冲量。离地后解除承重，落地时由实际站高接管。见 `common/control/MechaCharacter.java#driveSteps` 和 `common/control/MechaCharacter.java#updateDriveContact`。

## 5. 复现与诊断

- `common/gametest/WalkCycleGameTest.java#m18FootAndWheelShareOneWalkPhasePerLeg` 在入场前核对 M18 的踝和轮轴分支、两条脚掌轨迹、安装顺序与轨道相位，再检查脚掌损坏后轮驱是否可用。单元测试 `common/control/LocomotionAssemblyTest.java#activeSoleProbesTheFullLengthButFixedBoxesAndWheelsKeepTheirOwnReach` 核对支撑形状的采样半径。
- `common/control/LegHeightTest.java#lagDoesNotAccumulateAndZeroResidualKeepsTheLimit` 验证跟随滞后和边界保持。`common/control/MechaGroundSupportTest.java#footRayAndWheelEnvelopeSelectOnlyAdjacentTreads` 用 Bullet 测雪层与半砖高度。
- `common/control/LegIkHeightMeasurementTest.java#keepObservedReachLimitWhilePlanted` 用 1 m 双段腿、100 Hz 和理想跟随的根验证双向 0.20 m 修正。运行 `.\gradlew --offline measurementTest --tests '*LegIkHeightMeasurementTest'`。
- `common/gametest/StepProfileGameTest.java#standAcrossSnow` 和 `common/gametest/StepProfileGameTest.java#wheelsAcrossSnow` 在服务端使用实际素体跨越 0.125 m 高差，测量稳定段 201 个物理步。物理末端到目标的最大竖直误差须低于 0.01 m，WALK 预计降约 0.125 m，DRIVE 允许轮腿屈伸而保持自然站高。半砖往返与冲顶离地见 `common/gametest/StepProfileGameTest.java#walkAcrossSlabs` 和 `common/gametest/StepProfileGameTest.java#driveAcrossSlabs`。运行 `.\gradlew --offline runGameTestServer`。
- 录制时 `common/debug/MechaTelemetry.java#appendSupport` 在支撑诊断列写入 `leg_height_offset`、`planted_legs` 和各髋挂点的 `foot_*`。每腿依次记录任务权重、关节最小权重、状态、基础 Y、目标 Y、求解 Y、积分前物理 Y。各 Y 取当前模式的末端参考点，M18 在 WALK 读脚掌底面中心，在 DRIVE 读轮心。积分后的物理位置由 `common/debug/MechaTelemetry.java#onFeetIntegrated` 写入 `foot_post`，可按装配 id、髋挂点和 `physics_step` 与同一步的支撑记录配对。
