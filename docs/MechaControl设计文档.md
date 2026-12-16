# MechaControl — 运动控制编排器设计

> **状态**: 草案 · **创建**: 2026-07-03\
> **关联**: 总体设计文档.md · 角色控制器-行走物理设计.md · 分层控制器与状态机设计.md

---

## 目录

1. [MechaControl 的定位](#1-mechacontrol-的定位)
2. [MechaControlHolder — 持有者接口](#2-mechacontrolholder--持有者接口)
3. [MechaConditionSnapshot — 条件快照](#3-mechaconditionsnapshot--条件快照)
4. [MechaEvent — 离散事件](#4-mechaevent--离散事件)
5. [MechaControl — 编排器核心](#5-mechacontrol--编排器核心)
6. [数据流](#6-数据流)
7. [两条产品线](#7-两条产品线)
8. [与现有系统的对接](#8-与现有系统的对接)

---

## 1. MechaControl 的定位

`MechaControl` 是 ARMS-Core 角色运动系统的**唯一编排器**。它位于物理线程内，聚合以下职责：

| 职责 | 说明 |
|------|------|
| 输入消费 | 接收 Holder 写入的 `MechaConditionSnapshot` 和 `MechaEvent`，连同 KCC 内部采集的物理状态，汇入 `StateVariableContainer` |
| 状态机驱动 | 管理中央 `MultiAnimStateMachine`（全局动作）和本地 `AnimStateMachine`（零件自主动作），每物理帧推进 |
| 动画编排 | 从根 SubPart 提取 `animRootDelta` 写入 KCC，聚合动画完成状态 |
| 物理桥接 | 转发玩家输入给 `MechaCharacter`（KCC），调用 `prePhysicsTick(dt)` |
| MoLang 集成 | 将 `StateVariableContainer` 注入 `MechaMolangContext`，供 JSON 动画控制器 `ctrl.*` 查询 |

**为什么不是子系统**：MechaControl 是直接操作物理刚体的纯逻辑组件，不依赖信号总线。它作为 `ArmsCore` 私有字段（机娘）或 `MechaControllerSubsystem` 持有（可驾驶机甲），不暴露为 UGC 可配置的子系统。

---

## 2. MechaControlHolder — 持有者接口

```java
public interface MechaControlHolder extends PhysicsHost {
    MechaControl getMechaControl();    // 委托 default 方法
    SubPart getRootSubPart();          // 根 SubPart → 追溯装配体整体
    MechaControlAttr getControlAttr();  // 控制器物理参数

    // 默认方法 — 输入写入
    default void writeConditionSnapshot(MechaConditionSnapshot snapshot) { ... }
    default void postEvent(MechaEvent event) { ... }
    default void postEvents(Collection<MechaEvent> events) { ... }
}
```

### 两条产品线实现

| | 机娘/外骨骼 | 可驾驶机甲 |
|---|---|---|
| 实现类 | `ArmsCore` | `MechaControllerSubsystem` |
| MechaControl 归属 | ArmsCore 私有字段 | 子系统持有 |
| `getRootSubPart()` | 核心部件的根 SubPart | 子系统安装所在的 SubPart |
| 输入来源 | IArmsHost Capability | SeatSubsystem → 信号总线 |

### 控制器参数与根部约束

`common/control/MechaControlHolder.java#getControlAttr` 只提供控制器物理参数，允许持有者保留自己的装配定义和子系统属性。`common/control/attr/MechaControlAttr.java#MechaControlAttr` 定义圆柱半径、全高、质量、步高和根刚体相对控制器中心的世界 Y 偏移，单位为米和千克。`common/ArmsCore.java#controlAttr` 采用人物预设尺寸、质量和步高，从素体读取 `core_height_offset`，无素体时偏移为零。

`common/control/MechaRootConstraint.java#enter` 要求根刚体已在目标物理空间，只添加运动学锚点与根关节。`leave` 移除这两个对象，`release` 在离世或物理空间关闭后调用一次，解除刚体与关节的本地引用。人物身体的出生对齐、成员刚体、内部关节与碰撞忽略关系由 `common/part/ArmsBodyPhysics.java#ArmsBodyPhysics` 管理。载具接入时可直接引用已有的根刚体。

`src/main/java/io/github/sweetzonzi/arms_core/common/control/MechaRootConstraint.java:80 @ cfe38ee` 提供三种约束。步行采用六轴锁定的 `LOCKED`。`HORIZONTAL_FREE` 只释放水平平移，供对照测量。行驶采用 `HORIZONTAL_FREE_Y_SPRING`，X/Z 自由，Y 由弹簧支承。锚点保持直立，身体倾角通过关节角限位传递。

`common/ArmsCore.java#prePhysicsTick` 在骨骼混合和关节伺服写入后调用 `common/control/MechaControl.java#updateRootConstraint`。地面步行和行驶按当前根旋转、安装帧和关节目标求当前模式的 HitBox 相对根的最低高度，用控制器底面减去该高度得到根目标 Y。支撑形状固定在各自的 SubPart 上。空中沿用离地前的高度修正。机娘与载具的职责划分见 [共用运动控制备忘](机娘与载具共用运动控制备忘.md)。

`common/control/LocomotionAssembly.java#refresh` 统计仍通过关节连通的机体质量，包含损坏但挂在机体上的肢体，不计控制器。行驶弹簧按支承质量 m 标定，目标角频率 ω = 20 rad/s，阻尼比 ζ = 0.8，刚度 k = mω²，阻尼系数 c = 2ζmω。Bullet 对阻尼保留单步保护，轻躯干的实际阻尼可能低于目标。名义高度下额外下压 0.1 倍机重，平衡点下偏 2.45 mm。锚点相对躯干的高度误差限于 ±7.5 cm，限制台阶跳变引起的弹簧力。

`common/control/MechaRootConstraint.java#followControllerStep` 在 Bullet 内部 Pre 回调中每步写锚点位姿和速度。行驶直接取控制器线速度，越障和动画位移只改变压缩量。在物理空间更新前写入的运动学速度会被位姿差分覆盖。`common/ArmsCore.java#postPhysicsTick` 在求解后把躯干水平位置和速度写回控制器。回到步行时扣除当步动画水平偏移再锁定。

### 中央接触与整机支撑（待实施）

当前 `common/control/MechaCharacter.java#updateGround` 根据圆柱扫掠和短时保持写入 `grounded`。`common/control/MechaControl.java#writeStateInputs` 通过 `isOnGround()` 写入逻辑树的 `ON_GROUND`。控制器内部的跳跃、越障和步行也直接读取 `grounded`，仅覆盖查询方法不能改变这些分支。

计划让人形、轮足和大型多足共用一套控制器。中央扫掠负责地面间隙和实体越障，实际接触负责摩擦和冲量采集。地面步态、跳跃、落地和空中控制统一读取整机支撑结果。跨沟时有效支撑足可以提供竖直辅助力和牵引预算。没有中央接触时，驻停也需要主动制动。多足的落脚规划和 IK 按需启用，内容包无需配置支撑策略枚举。

实施时先保持仅有中央地面探测的步行行为，再利用通用支撑形状接入远端落脚与受力。质量、目标高度和验收场景见 [共用运动控制备忘](机娘与载具共用运动控制备忘.md#统一支撑设计待实施) 和 [大型多足移动与支撑备忘 §4](大型多足移动与支撑备忘.md#4-身体悬在沟上)。

---

## 3. MechaConditionSnapshot — 条件快照

每物理帧由 Holder 采集的条件快照。**仅包含从外部世界进入 MechaControl 的数据**。

```java
public class MechaConditionSnapshot {
    // 玩家输入
    float inputForward, inputStrafe;  // [-1, 1]
    boolean jumpPressed, trySprint;
    // 视角
    float viewYaw, viewPitch;
    // 宿主环境条件
    boolean inWater, inLava, isDead, isSleeping, isFallFlying, isInWall, isOnFire;
}
```

**边界原则**：KCC 推导状态（onGround、speed 等）**不在快照中**——这些由 MechaControl 内部从 KCC 直接采集。快照只负责"外部 → 内部"的单向数据流动。

### 与 YSM 的关系

YSM 的 `QueryBinding`（`q.is_on_ground`、`q.ground_speed` 等）直接查询实体——因为 YSM 模型一定属于实体。ARMS-Core **不一定**——载具机甲没有对应的 LivingEntity。所以环境条件通过 Snapshot 由 Holder 采集：机娘 Holder 从实体采集，载具 Holder 固定返回 false。

### 字段策略

字段全量保留，当前不支持的条件固定返回 false/0。

---

## 4. MechaEvent — 离散事件

与 Snapshot 的职责边界：

| | MechaConditionSnapshot | MechaEvent |
|---|---|---|
| 语义 | 持续状态，每帧采样 | 一次性触发，瞬发瞬逝 |
| 生命周期 | 每帧覆盖 | latch 到帧末，消费后清除 |
| 例子 | 按住前进、在水中、死亡中 | 按下开火、使用物品、切换状态 |

```java
public enum MechaEvent {
    // 当前实现
    ATTACK_PRIMARY, ATTACK_SECONDARY, USE_ITEM, INTERACT,
    TOGGLE_DRIVE, TOGGLE_PRONE, TOGGLE_FLY, DODGE,
    HURT, STUN,
    MOUNT, DISMOUNT,
    JUMP_RELEASE,
    // 未来扩展: DIVE, TACTICAL_SPRINT, SLIDE
}
```

线上身份取 `MechaInputPayload.eventBits` 的位序，即位序 = `ordinal()`，因此新常量只能追加在末尾；在中间插入会让该位置之后的全部事件位平移。

### 与 Snapshot 的分工示例

- `TOGGLE_DRIVE` 必须是事件（不能是快照字段）——它在按下那帧触发一次。放快照里需要 Holder 手动记"上一帧"来比较，容易重复触发。
- 快照字段 `jumpPressed` 表示跳跃键的持续状态，按住保持助推窗口，松开终止窗口。
- `JUMP_RELEASE` 是事件——`jumpPressed` 只表达"此刻是否按住"，而松键是"发生过一次"的事实。放进快照就会在每个物理步被重复读到，从而把稍后重新按下的那一次助推窗口提前掐断。

### 事件不经过信号总线

事件由 Holder → `MechaControl.postEvent()` → `pendingEvents` → 状态机推进前消费 → 清除。子系统若需响应（如武器开火触发弹药消耗），走独立路径。

---

## 5. MechaControl — 编排器核心

### 5.1 结构

```java
public class MechaControl {
    MechaControlHolder holder;
    MechaCharacter kcc;                              // KCC 运动学控制器

    MechaConditionSnapshot conditionSnapshot;       // 本帧条件快照
    EnumSet<MechaEvent> pendingEvents;              // 本帧事件队列

    // TODO: 状态机与动画（待 Spark-Core 基础设施）
    StateVariableContainer variables;               // 统一状态变量
    Map<String, MultiAnimStateMachine> centralMachines; // 中央状态机
    List<IAnimatable<SubPart>> allAnimatables;       // 全体可动画 SubPart
    IAnimatable<SubPart> chassisAnimatable;          // 根骨骼提供者
    MechaMolangContext molangContext;                // MoLang 上下文
}
```

### 5.2 构造

```java
public MechaControl(MechaControlHolder holder, MechaCharacter kcc)
```

构造时建立双向绑定：holder 持有 MechaControl，MechaControl 持有 holder。

### 5.3 物理帧主流程

```
public void onPhysicsStep(float dt):

  1. 朝向与输入
     ├─ applyFacing() → kcc.setViewYaw(snapshot.viewYaw)   —— 朝向的绝对权威（死亡 / ragdoll 时跳过）
     ├─ forwardInputToKCC()
     │    └─ → kcc.setMoveIntent(forward, strafe)  —— KCC 用本步朝向转成世界方向
     └─ → kcc.setJumpInput(held, released)

  2. 汇入快照字段到 StateVariableContainer
     variables.set(INPUT_FORWARD,    snapshot.inputForward)
     variables.set(TRY_SPRINT,       snapshot.trySprint())
     variables.set(IN_WATER,         snapshot.inWater)
     variables.set(IS_DEAD,          snapshot.isDead)
     ...

  3. 内部采集 KCC 状态
     variables.set(ON_GROUND,        kcc.isOnGround())
     variables.set(SPEED,            kcc.getHSpeed())
     ...

  4. 事件 → latched flags
     variables.set(EVENT_ATTACK_PRIMARY, pendingEvents.contains(ATTACK_PRIMARY))
     variables.set(EVENT_HURT,          pendingEvents.contains(HURT))
     ...

  5. molangContext.setVariables(variables)
     → ctrl.is_on_ground / ctrl.speed / ctrl.is_in_water 等可直接查询

  6. centralMachines.forEach { it.progress() }
     └─ PlayAnimAction → AnimGroup 分层广播 → 三级动画回退

  7. dispatchEventsToLocalMachines()
     → weaponPart.animController.stateMachines["fire"].triggerEvent("fire")

  8. extractAnimRootDelta()
     ├─ body_root 骨骼帧间世界坐标差 → kcc.setAnimRootDelta(dx, dy, dz)
     └─ body_root 骨骼 Y 轴旋转帧间差 → kcc.setAnimRootYawDelta(deltaYaw)
        （用于转身斩、回旋踢、idle 微晃等动画驱动面向变化）

  9. kcc.prePhysicsTick(dt)
     → 行走力模型 + 跳跃冲量与助推窗口 + 碰撞 sweep + 多通道合成

  10. pendingEvents.clear()
```

### 5.4 移动输入方向转换

Minecraft yaw：0=南(+Z)，90=西(-X)。体系意图到世界方向的转换与原版 `Entity.getInputVector` 同式，实现在 `MechaCharacter.setMoveIntent`：

```
worldDirX = strafe × cos(yaw) - forward × sin(yaw)
worldDirZ = forward × cos(yaw) + strafe × sin(yaw)
```

其中 `yaw` 是 KCC 本步的 `currentYaw`，即 `MechaControl.applyFacing()` 刚按 `snapshot.viewYaw` 写入的那个角（`MechaCharacter.setViewYaw`）。朝向因此只被计入一次，且 WASD 的前后左右始终是当前朝向下的一对轴。

输入约定与原版 `Input.leftImpulse` 一致：`forward` 正=前进，`strafe` 正=**左移**。
校验：yaw=0（面向南）按左 → +X（东）；yaw=90（面向西）前进 → -X（西）。

Holder 不需要关心坐标转换——它只需提供原始的 `[-1,1]` 前/左输入。

### 5.5 动画根运动（位移 + Y 轴旋转）

根运动（Root Motion）不仅包含位移，还包含面向变化。MechaControl 从 body_root 骨骼每帧提取两样东西：

```
提取源：body_root 骨骼的帧间世界位姿差

  位移 (dx, dy, dz, m/tick)
    → kcc.setAnimRootDelta(dx, dy, dz)
    → 在 updateWalk() 中与物理位移叠加写入 KCC XZ
    
  Y 轴旋转 (deltaYaw, rad/tick)
    → kcc.setAnimRootYawDelta(deltaYaw)   —— 阶段 4 接入点，当前不参与朝向合成
    → 朝向的权威是 kcc.setViewYaw(viewYaw)：视野偏航绝对赋值给 KCC 的 currentYaw
    → 动画增量要先生成与它的合成方式（叠加为随时间长回视野的偏移，或动画层活跃时暂停跟随）
```

**旋转的应用场景**：

| 场景 | animDelta | animYawDelta |
|------|:---:|:---:|
| 正常行走 | 0 | 0（面向由玩家视角决定） |
| 转身斩 | 小（可能前冲） | 大（~π rad/tick，快速转向） |
| 回旋踢 | 中等 | 大（~2π rad，完整一圈） |
| idle 微晃 | 0 | 小（±0.05 rad 摆动） |
| 受击后仰 | Y ≈ 0.3 | 0 或微小 |

**±π 环绕处理**：提取 yaw 帧间差时，若 delta > π 则减 2π，若 delta < -π 则加 2π，保证增量是"最短路径"而非绕远路。

**分离距离折减对朝向生效吗**？不。朝向的权威是视野偏航（`MechaCharacter.setViewYaw`），分离距离只折减行走力（`MechaCharacter.java#updateWalk` 的 `sepFactor`：分离超过 `SEP_MAX` 时行走力归零），两者互不影响。

---

## 6. 数据流

```mermaid
flowchart TB
    subgraph Holder["MechaControlHolder (ArmsCore / MechaControllerSubsystem)"]
        direction LR
        Input[玩家按键 + 视角] --> S1[MechaConditionSnapshot]
        Entity[宿主实体状态<br/>isInWater/isDead/...] --> S1
        Discrete[离散操作] --> E1[MechaEvent]
    end

    S1 -->|writeConditionSnapshot| MC[MechaControl]
    E1 -->|postEvent| MC

    subgraph MC["MechaControl（物理线程）"]
        direction TB
        KCC[KCC 内部采集<br/>onGround/speed/...] --> VARS[StateVariableContainer]
        S1 --> VARS
        E1 -->|latched flags| VARS

        VARS -->|Java 直接读| CSM[中央状态机<br/>MultiAnimStateMachine]
        VARS -->|ctrl.* 绑定| ML[MoLang JSON 条件]
        E1 -->|triggerEvent| LSM[本地状态机<br/>AnimStateMachine]

        CSM -->|AnimGroup 分层| Render[Spk-Core AnimController 混合]
        LSM --> Render

        S1 -->|forward/strafe/jump| MECHC[MechaCharacter(KCC)]
        KCC -->|setAnimRootDelta| MECHC
    end

    MECHC -->|prePhysicsTick| Phys[行走力/跳跃/碰撞sweep]
    Render -->|骨骼位姿 + 插值| GPU[渲染]
```

### 三条路径，一个数据源

```
StateVariableContainer
    ├──→ 硬编码 StateCondition  (Java 直接读，无开销)
    ├──→ MoLang ctrl.* 绑定     (JSON 动画控制器调用)
    └──→ 行走力模型等物理计算    (读 speed、onGround 等)
```

MoLang 不是状态机的必经路径——Java 硬编码条件直接读 `variables.get(...)`，只有 UGC JSON 动画控制器的 MoLang 条件才走 MoLang 评估。

---

## 7. 两条产品线

### 7.1 机娘/外骨骼（ArmsCore）

```java
class ArmsCore implements IPartAssembly, MechaControlHolder {
    MechaControl control;     // 私有字段，非子系统

    // MechaControlHolder 实现
    SubPart getRootSubPart() { /* 核心部件的根 SubPart */ }
    MechaControlAttr getControlAttr() { return controlAttr; }
}

// 物理步回调
ArmsCore.onPhysicsStep(dt):
    MechaConditionSnapshot snap = collectFromHost();  // IArmsHost + 实体
    writeConditionSnapshot(snap);
    control.onPhysicsStep(dt);
```

- 输入路径：`IArmsHost.consumeMoveInput()` → `MechaControl.processInput()`（直接调用，不走信号总线）
- 伤害路径：Part → `ArmsCore.applyDamage()` → `IArmsHost.applyMechDamage()`
- 渲染：宿主实体 Renderer 遍历 Part → SubPart 模型

### 7.2 可驾驶机甲（MechaControllerSubsystem，接入设想）

```java
class MechaControllerSubsystem extends BasicSubsystem implements MechaControlHolder {
    MechaControl control;

    // MechaControlHolder 实现
    SubPart getRootSubPart() { /* 本子系统安装所在的 SubPart */ }
    MechaControlAttr getControlAttr() { /* 由子系统配置提供 */ }
}

// 物理步回调
MechaControllerSubsystem.onPhysicsStep(dt):
    MechaConditionSnapshot snap = collectFromSignalBus();  // SeatSubsystem → 信号总线
    writeConditionSnapshot(snap);
    control.onPhysicsStep(dt);
```

- 输入路径：`SeatSubsystem` → 信号总线 → `MechaControllerSubsystem.updateMoveInputs()` → `MechaControl.processInput()`
- `handShake()` 自动发现下属轮子/机翼/推进器
- 渲染走载具代理实体（`MMVehicleEntity`）

### 7.3 对比

| | 机娘/外骨骼 (ArmsCore) | 可驾驶机甲 (VehicleCore 扩展) |
|---|---|---|
| MechaControl 归属 | ArmsCore 私有字段 | MechaControllerSubsystem 持有 |
| 输入来源 | IArmsHost Capability | SeatSubsystem → 信号总线 |
| UGC 可见性 | 不可见（MechaControl 非子系统） | 可见（Part JSON 子系统） |
| 可被载具搭载 | ✓ (外骨骼坐高达) | ✗ (SeatSubsystem 互斥) |

---

## 8. 与现有系统的对接

### 8.1 MechaCharacter（KCC）

`MechaCharacter` 已实现完整的行走/跳跃物理（`prePhysicsTick`）。MechaControl 在它之前：
1. `applyFacing()` 写入 `setViewYaw`；`forwardInputToKCC()` 写入 `setMoveIntent` / `setJumpInput`
2. 动画编排后写入 `setAnimRootDelta` / `setGravityScale` / `setSeparationDistance`
3. 最后调用 `kcc.prePhysicsTick(dt)` 完成物理积分

### 8.2 分层控制器与状态机

`分层控制器与状态机设计.md` 描述的状态机体系依赖以下 Spark-Core 基础设施（待实现）：

- `StateVariableContainer` — 统一状态变量容器
- `MultiAnimStateMachine` — 中央状态机（分组广播 + 三级回退）
- `AnimStateMachine` — 本地状态机（零件独立动画）
- `MechaMolangContext` — MoLang ctrl.* 绑定上下文

这些就绪后，MechaControl 中的 TODO 区域将逐项填补。

### 8.3 子系统合力叠加

WALK 使用控制器行走力。DRIVE 关闭控制器的水平驱动和制动，轮足暂时被动滚动。闪避事件消费时给躯干一次等值冲量供测试。后续由轮履机构直接对装配体出力。
