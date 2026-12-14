# 切分与变体示例

## 让动画留在驱动端

以同一母工程内的左膝为例。`LeftLowerLeg` 带屈膝关键帧，`ARMS_LeftShin` 只划定刚体边界。这里的空骨骼指没有自身动画和附加旋转的容器，内部可挂几何。

```text
LeftLeg                            髋动画骨，属于躯干驱动端
├─ left_hip_socket
└─ ARMS_LeftThigh                  大腿起点
   ├─ left_hip_plug
   ├─ LeftThighHitBox
   └─ LeftLowerLeg                 膝动画骨，属于大腿驱动端
      ├─ left_knee_socket
      └─ ARMS_LeftShin             小腿起点
         ├─ left_knee_plug
         ├─ LeftShinHitBox
         └─ LeftFoot               普通脚腕保留动画
```

- 大腿侧驱动器读取 `left_knee_socket`。若把 `LeftLowerLeg` 本身列为大腿的结束骨骼，大腿就失去该定位点。肘部同理，`LeftForeArm` 留在上臂侧，手随小臂。采样逻辑见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointDriverSubsystem.java#onPostAnimationPhysicsTick`。
- `start_bone` 包含自身，`end_bones` 排除指定骨及其后代。同一变体内其它下游 SubPart 的起点自动参与排除。跨 Part 共用整棵骨架时显式排除下级起点，例如躯干排除 `ARMS_LeftThigh`，保留 `LeftLeg`。见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/SubPartAttr.java#filterBones` 和 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/VariantAttr.java#computeAutoEndBones`。每个部件按过滤结果核对碰撞骨骼和连接定位点归属。
- 母工程里 `<joint>_socket` 和 `<joint>_plug` 按关节基准对齐位置与轴向。父骨有预旋转时按两侧坐标系换算，局部角度可以非零。导出时用一个已知侧的 locator 核对坐标与旋转，避免手工重复镜像。独立工程需先转到装配空间再比较。

## 常规型轮足的选型

以下取决于机体设计。用实际骨架、换装边界和控制器锚点决定是否采用。

| 部位 | 示例边界 | 注意事项 |
| --- | --- | --- |
| 头胸腹 | `AllBody → ARMS_Abdomen`、`UpperBody → ARMS_Chest`、`Head → ARMS_Head` | 腹部容纳髋分支，核对 `UpBody` 的枢轴与控制器锚点。保留 `M…` 中间骨和上下身两条分支 |
| 手臂 | 上臂、小臂各一刚体 | 手腕能做动画，手与小臂可共用碰撞区 |
| 普通腿 | 大腿、小腿各一刚体 | 小腿与足共用两方块的碰撞组。脚腕关键帧只动外观 |
| 轮足 | 大腿、轮靴、车轮各一刚体 | 踝部固定，靴壳与轮轴共同跟随轮足小腿。轮组单独绕轴旋转，避免同时叠加动画自转和物理自转 |

普通腿和轮足按同侧髋接口互换，共用大腿和 `LeftThighHitBox`。普通腿大腿排除 `LeftLegArmor`、`LeftLowerLegArmor`，轮足大腿排除 `LeftLowerLeg`。普通膝与轮足膝有各自的枢轴和内部连接对。右侧按实际命名对应。检查每个变体只接通一条小腿分支，左右混装分别核对。轮轴可直接在 `ARMS_LeftWheelLeg` 放 `left_wheel_socket`，在其子组 `ARMS_LeftWheel` 放 `left_wheel_plug`。轮子绕轴的驱动力来自物理机构。

若要锁定某个脚腕，先清点旧足骨和后跟的动画影响范围。移动靴壳和轮组时保持绑定世界变换，检查可动后跟随动。不要将预览中 `idle` 的脚腕偏角固化到靴壳、轮组或碰撞箱。
