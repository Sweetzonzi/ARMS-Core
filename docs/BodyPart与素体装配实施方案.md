# BodyPart 与素体装配实施方案

> 定义加载、素体新建、存档恢复和玩家身体入世已接线。身体核心跟随控制器位姿。内置 AllBody 由整机动画驱动四个髋膝关节，客户端按同步位姿逐部件显示，见 §6.3。断开分裂待接入。

## 1. 范围与职责

| 层 | 权威数据 | 用途 |
|---|---|---|
| BodyPart 定义 | 型号、命名变体、模型、各 SubPart 的刚体与挂点 | 定义一件可整体换装的部件。 |
| 素体定义 | 核心成员、默认部件及变体、成员间的连接列表 | 用同一组部件生成不同的初始身体。成员可为 BodyPart 或 RegularPart。 |
| ArmsCore 实例与存档 | 可选素体 ID、部件 UUID、实际核心、无向装配图、运行状态 | 表达某一具身体，包括实际换装、缺肢、闭环连接及当前位姿。 |

例如「肉腿素体」和「义肢素体」可以共用躯干部件定义，各自选择不同的腿部型号与变体。躯干只声明髋部挂点；载入存档时按当时实际装上的腿恢复。

本文 ARMS 源码坐标相对于 `src/main/java/io/github/sweetzonzi/arms_core/`，以 `../` 开头的坐标相对于仓库根。`common/part/BodyPartType.java#CODEC` 解码部件变体，`common/part/ArmsFrame.java#CODEC` 解码素体结构，`common/part/ArmsFrameModule.java#onFinish` 发布通过引用校验的素体。`common/ArmsCore.java#fromFrame` 根据素体新建机体，`common/ArmsCore.java#enterPhysicsSpace` 统一管理物理入世。现有实例契约见 `docs/BodyPart最小接入.md` §1、§3、§4。

首版验证被动关节、混装与连通性判定。暂不接管正常行走和宿主位置，也不引入换装 UI、游戏内实时换装、残件玩法、伤害转发、能量网络、IK、马达参数 JSON 或资源热重载。BodyPart 禁止撬棍拆卸；ArmsCore 的身体与附件由自己的同步、绘制路径管理，首版均不创建独立的零件代理实体。

## 2. BodyPart 作者格式

### 2.1 文件与变体

部件文件放在内容包的 `<namespace>/parts/<name>.json`，沿用 MM 的文件名注册规则，ID 为 `<namespace>:<name>`。顶层必填 `"type": "arms_core:body"`。类型分发继续走 `../Machine-Max/src/main/kotlin/io/github/sweetzonzi/machine_max/common/resource/modules/PartModule.kt#read`；该模块把文件分派给对应种类的 Codec。

顶层必填 `variants`，直接使用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPartType.java#VARIANT_MAP_CODEC`。其值可以是一个变体对象（名称为 `default`），也可以是非空的「变体名 → 完整变体」映射。变体之间不继承；引用方省略变体时取 `default`，若未定义则报告错误。BodyPart 的种类负责生命周期和存档分派；载具整车伤害系数等 RegularPart 专属字段不属于 BodyPart 定义。

例如 `arms_core:demo_torso`：

```json
{
  "type": "arms_core:body",
  "variants": {
    "model": "arms_core:demo_torso",
    "sub_parts": {
      "body": {
        "start_bone": "torso",
        "mass": 18.0,
        "hit_boxes": { "torso_box": { "type": "box" } },
        "connectors": {
          "left_hip": { "locator": "left_hip", "definition": "arms_core:body_hinge" },
          "right_hip": { "locator": "right_hip", "definition": "arms_core:body_hinge" }
        }
      }
    }
  }
}
```

例如 `arms_core:demo_leg`，两个变体都公开名为 `hip` 的接口，但可使用各自模型内的 Locator 名：

```json
{
  "type": "arms_core:body",
  "variants": {
    "left": {
      "model": "arms_core:demo_leg_left",
      "tags": ["arms_core:leg", "arms_core:left"],
      "sub_parts": {
        "body": {
          "start_bone": "leg",
          "mass": 5.0,
          "hit_boxes": { "leg_box": { "type": "box" } },
          "connectors": {
            "hip": { "locator": "hip_left", "definition": "arms_core:body_mount" }
          }
        }
      }
    },
    "right": {
      "model": "arms_core:demo_leg_right",
      "tags": ["arms_core:leg", "arms_core:right"],
      "sub_parts": {
        "body": {
          "start_bone": "leg",
          "mass": 5.0,
          "hit_boxes": { "leg_box": { "type": "box" } },
          "connectors": {
            "hip": { "locator": "hip_right", "definition": "arms_core:body_mount" }
          }
        }
      }
    }
  }
}
```

### 2.2 变体与刚体字段

| 字段 | 必填与默认值 | 语义 |
|---|---|---|
| `model` | 必填 | 模型资源 ID，沿用 MM 的 `part` 模型索引。 |
| `textures`、`animations` | 可省略 | 沿用 MM 变体对应字段的格式和缺省资源；第一具调试身体允许没有贴图和动画。 |
| `tags` | 可省略，默认空 | MM 的变体标签，用于连接兼容条件。 |
| `start_bone` | MM 默认空 | 本子结构的起始骨骼；非空时必须存在。调试夹具显式填写，以确定局部动画的参考骨骼。 |
| `end_bones` | 可省略，默认空 | 按 MM 的骨骼范围约定排除不属于本子结构的分支。 |
| `mass` | MM 默认 25 | 有限正数，单位 kg。测试支架固定躯干由测试场景负责，不能把部件定义质量写成零。 |
| `durability` | MM 默认 20 | 局部结构耐久定义；首版使用 BodyPart 的共享耐久策略。 |
| `hit_boxes` | 每个 SubPart 至少一个 | 直接使用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/HitBoxAttr.java#MAP_CODEC`。键为形状骨骼名，值为 MM 的命中框对象，仅 `type` 必填。位置、尺寸来自模型几何；材料、厚度和启用条件沿用 MM 字段与默认值。 |
| `connectors` | 可省略，默认空 | MM 连接点。用于部件内部关节、部件间关节及附件连接。 |

变体的 `sub_parts` 直接使用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/VariantAttr.java#SUB_PART_MAP_CODEC`：可以写命名映射，也可以直接写一个 SubPart 对象，后者的名称为 `sub_part.machine_max.main`。示例显式命名为 `body` 以便素体引用。同一部件的不同变体可以采用不同刚体数量；引用方按选定变体校验具体端点。

例如可整体换装的手臂 `arms_core:demo_arm`，肩部为外部挂点，肘部两个 Locator 在模型的静止姿势中按配对约定对齐：

```json
{
  "type": "arms_core:body",
  "variants": {
    "model": "arms_core:demo_arm",
    "sub_parts": {
      "upper_arm": {
        "start_bone": "upper_arm",
        "end_bones": ["forearm"],
        "mass": 3.0,
        "hit_boxes": { "upper_arm_box": { "type": "box" } },
        "connectors": {
          "shoulder": { "locator": "shoulder", "definition": "arms_core:body_mount" },
          "elbow_socket": {
            "locator": "elbow_socket",
            "definition": "arms_core:body_hinge",
            "internal": true
          }
        }
      },
      "forearm": {
        "start_bone": "forearm",
        "mass": 2.0,
        "hit_boxes": { "forearm_box": { "type": "box" } },
        "connectors": {
          "elbow_plug": {
            "locator": "elbow_plug",
            "definition": "arms_core:body_mount",
            "internal": true
          }
        }
      }
    }
  }
}
```

共享结构字段由 MM Codec 直接解码。形状类型、材料及同一 SubPart 内的子系统引用沿用 MM 校验；首个实验夹具使用 `box`。定义和碰撞形状按逻辑端共享，实例独立持有 SubPart 与刚体。结构构造见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#createSubParts`，命中框引用规则见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/HitBoxAttr.java#validate`。内置 `minimal_body` 写成显式单变体定义，保留注册名、`default` 变体、`body` 子结构和模型几何，供只测试控制器的入口使用。

### 2.3 连接兼容与内部关节

- `connectors` 直接使用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/connector/ConnectorAttr.java#MAP_CODEC`；`locator` 和 `definition` 必填，覆写沿用 MM 字段。Locator 指定模型内的端点参考系；`definition` 指定端点类型、法线、兼容条件、关节轴和限位。素体的连接列表指定哪两个端点实际相连。
- 用 MM 的 `required_tags`、`acceptable_tags`、`forbidden_tags` 匹配对侧变体的 `tags`。例如左髋可要求对侧同时有 `arms_core:leg` 与 `arms_core:left`。素体发布使用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/connector/ConnectorAttr.java#matchesTags`，不读取服务器配置；游戏内普通连接的绕过开关见同文件 `#conditionCheck`。标签表达适配性；端点存在、归属、占用、类型及装配图另行校验。
- 同一张 `connectors` 表供身体部件和普通部件使用。外部连接至少一端是 SimpleConnector；如另一端是 AdvancedConnector，其关节属性生效。多 SubPart 部件用 `internal: true` 声明内部配对端，沿用 MM 的对齐和兼容规则。内部端点不能用于素体的部件间连接。
- MM 以变体质量最大的 SubPart 作部件根；首版多刚体变体要求有唯一最大质量，保证作者可预测根。内部连接未匹配、存在歧义，或构造后有子刚体无法通过内部关节到达部件根时，整件身体构造失败。MM 的配对本身可能只记录日志，ARMS 的工厂须在装配体发布前核对实际配对结果，不能把孤立子刚体放进世界。

配对实现参考 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#autoAttachInternalConnectors`；外部连接契约参考 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java#attachJoint`。挂点名称在同一变体内唯一，遵守 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/VariantAttr.java#validateUniqueNames` 的保留名和去重规则。连接仍使用「SubPart 名 + 挂点名」定位并核对端点，避免变体修改子结构时静默接错刚体。

示例使用 `arms_core:body_mount` 和 `arms_core:body_hinge` 表示简单端与高级端；它们是说明用的 ID。实际内置夹具使用 `arms_core:allbody_body_plug`、`arms_core:allbody_hip_hinge`、`arms_core:allbody_knee_hinge`，字段沿用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/connector/ConnectorStaticAttr.java#CODEC`。夹具的髋与膝都开放 `xr`，限位仅用于验证约束。实际成员和端点见 `src/main/resources/spark_modules/arms_core.builtin/arms_core/arms_frames/allbody_joint_test.json`。

## 3. 素体格式与发布

### 3.1 默认装配

素体文件放在 `<namespace>/arms_frames/<name>.json`。素体 ID 由命名空间和文件名确定。首版只定义默认装配；例如 `arms_core:demo_biped`：

```json
{
  "core": "torso",
  "parts": {
    "torso": { "part": "arms_core:demo_torso" },
    "left_leg": { "part": "arms_core:demo_leg", "variant": "left" },
    "right_leg": { "part": "arms_core:demo_leg", "variant": "right" }
  },
  "connections": [
    {
      "a": { "member": "torso", "sub_part": "body", "connector": "left_hip" },
      "b": { "member": "left_leg", "sub_part": "body", "connector": "hip" }
    },
    {
      "a": { "member": "torso", "sub_part": "body", "connector": "right_hip" },
      "b": { "member": "right_leg", "sub_part": "body", "connector": "hip" }
    }
  ]
}
```

- `core` 引用本文件中一个 BodyPart 成员，确定装配锚点和分裂时保留身份的部件；部件定义不需要 `core: true`。
- 核心变体的全部 SubPart 安装属性必须恰好包含一个 `arms_core:mecha_controller`；它由 `common/mech/subsystem/MechaControllerSubsystem.java#requireUnique` 在运行时按类型唯一解析，安装宿主是运动参考根 C。其他成员可以携带同类子系统但不获得运行时。素体不保存任何静态站高字段；站高由装配实际布放姿态与运行时关节 FK 从支撑几何推导，详见[运动控制中枢子系统化实施计划 §6.3](运动控制中枢子系统化实施计划.md#63-删除-core_height_offset统一初始与运行时求高)。
- `locomotion` 按运动模式组织控制参数，可包含 `walk` 与 `drive`。每种模式的 `steering_torque` 是根部偏航伺服的最大力矩，单位为 N·m。`steering_speed` 是目标角速度上限，单位为 °/s，与 MM 内容包保持一致，仅在进入物理计算时转为弧度每秒。两者缺省为 `500` 和 `360`，可按模式分别覆盖。
- `parts` 的每项引用一个已发布的 BodyPart 或 RegularPart 定义；`variant` 默认 `default`。普通部件的出厂状态和实例权限继续由它的工厂决定。
- `connections` 是无向结构边列表，`a`、`b` 两端均写 `member`、`sub_part`、`connector`。顺序不表示驱动方向；创建关节时按 MM 的规则把简单端放到对接侧。单核心素体可以写空列表。
- 每个成员必须能经结构连接到达核心。允许闭环，也允许同两件部件之间有多条边，只要使用不同端点。拒绝部件间自连、不可达成员、未知型号或变体、引用内部端点、重复占点以及不兼容的连接。模型摆放后的闭合检查见 §4.2。
- 成员名仅作模板地址，实例化分配新的 UUID。素体可引用同一个部件定义多次，各次产生不同实例。

腿部变体的 `locomotion` 声明各模式实际参与求高的命名支撑点。入世前以每件支撑刚体相对 C 的实际初始位姿求最低点，运行时以关节伺服目标经 FK 求最低点，两处共用 `offsetY = -控制器半高 - 最低点相对 C 的竖直坐标`。完全未声明支撑几何的机体初始偏移为零，运行时只取根动画竖直位移；失去全部有效支撑几何的机体关闭支撑许可并在首次无值时取零。

### 3.2 加载与失败隔离

1. BodyPart 沿用 MM 的 `parts` 装载和发布机制。共享 Codec 解码结构，定义校验检查模型、骨骼、命中框和 Locator 等引用。ARMS 的有限正质量等规则须接入发布链路：`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/PartDefinitions.java#validateAndPublish` 调用类型的 `validate`，不能只在工厂调用时检查。
2. ARMS 声明在 Machine-Max 之后装载，使 `arms_frames` 排在 `parts` 之后。Spark-Core 1.0.1044 按注册顺序逐个完成模块；`arms_frames` 在自己的 `onFinish` 中用同端已发布的部件表校验型号、变体与端点，再一次性替换素体表。读取候选期间仍可查询上一批已发布的素体。
3. 部件与素体分别按逻辑端发布。只发布通过校验的素体；诊断包含资源 ID 和成员、变体或挂点路径。无效部件和引用它的素体均不可从权威查询入口取到，也不可通过工厂创建。一个候选失败不阻止同批合法定义发布。
4. 双端走服务器内容包链路。客户端按快照中的实际部件和位姿建身体，保留素体 ID，等待本端需要的部件定义发布。服务端新建或恢复时解析素体 ID，内容包热重载与已在世实例迁移另行设计。

## 4. 实例、存档与同步

### 4.1 装配图与分裂

`common/ArmsCore.java#corePart` 保持非空 final；`common/ArmsCore.java#partMap` 保持 final 的只读视图，内容由装配操作维护。成员可为 BodyPart 或 RegularPart，所有跨成员的实际 Connector 连接都构成无向图的边。装配操作统一维护成员及连接，物理线程使用一次性发布的拓扑视图或队列中已确认的修改。

部件没有表示物理归属的 `parent` 字段，也无需 BodyAttachment。仅在首次布放时选择从核心可达的生成树；生成树是布放顺序，图中其他实际边仍建立关节。若将来做纯运动学位姿传播，可以从启用的驱动关系获得传播路径；分裂判定从完整物理图计算。

断开边后计算连通分量，包含 `corePart` 的分量保留 ArmsCore 和宿主绑定。其他分量失去原装配归属；首版在调试场景验证剥离与释放，普通残件的入世、保留与回收策略另定。不能把含 BodyPart 的残件直接交给仅接收 RegularPart 的 VehicleCore。连通性算法参考 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/VehicleCore.java#partNetSpiltCheck`；ARMS 按核心归属保留身份。首版按 Part 计算分量，内部 SubPart 关节随 Part 管理；允许内部结构单独分裂时，须另行确定 Part 如何拆分及其保存规则。

例如腿直接接在躯干上，同时经普通支架与躯干相连。断髋关节会停掉该关节的驱动，但只要支架这条路径完整，腿就留在原装配体中。切断最后一条路径时才剥离。

#### 4.1.1 战斗损伤、脱落与维修（设计约定，待接入）

**可换装的 BodyPart 可以在战斗中始终保持连接。** 作者按连接点选择破坏特性，服务端按实际损伤和装配图结算。首版沿用 MM 的连接器字段，不增设 BodyPart 断开策略枚举。

| 事件 | 服务端处理 |
|---|---|
| SubPart 或子系统失效 | 按受损机构撤销主动输出，重算整机可用能力。关节可保留限位和被动阻尼。轮子失效不连带判定大腿失效。 |
| BodyPart 全部 SubPart 摧毁 | 默认保留部件身份、刚体、外观与尚存连接，允许整备维修。仅凭倒计时到期不清除身体部件。 |
| 外部连接实际解扣 | 停止该边的驱动，按 §4.1 检查与核心的连通性。仅失去最后一条路径的分量脱落。战斗造成的空缺持续保留。 |
| 新建、整备、读档 | 新建按 Frame 分配默认件。整备时可显式补装或换回默认件。读档按 §4.2 恢复实际成员、损伤和连接，空挂点不触发自动补件或耐久重置。 |

**连接器配置。** 需要保护的跨 Part 连接，在 socket 和 plug 两端的定义中都设 `impact_multiplier: 0`，也可在各端点的 `overwrite` 中分别覆盖。受击 SubPart 只在本侧已连接、非内部、倍率为正的端点之间分配冲击，保护某端会影响其它端的分摊。`internal` 专用于 Part 内部配对，见 §2.3。

单次有效冲击为 `(分配量 − impact_reduction) × impact_multiplier`。正值达到当前完整性就请求解扣。完整性损耗按 `impact_absorption` 计算，受击 SubPart 已摧毁时取 `impact_absorption_destroyed`。两种吸收率都为零只能阻止累积削弱，单次强冲击依然可能解扣。见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/SubPart.java#distributeDamageImpactToConnectors` 和 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java#applyImpact`。

**第一方内容建议**

- 人形机娘保护身体关节，允许外挂脱落。常规型的轮足替换件包含大腿，保护髋部能保留整条腿。单轮失效时仅另一侧出力，两轮失效时若步行机构可用则允许步行。客户端可选简化残件表现，碰撞和能力由服务端决定。
- 机械机甲可用正倍率和分状态吸收率表达逐步松脱，保留回收、维修和重新装配的空间。外骨骼若覆盖真实存在的基础肢体，外挂脱落时显露下层，基础肢体沿用自身损伤。

**接入与验收。** `common/ArmsCore.java#disconnect` 当前保留约束，`common/part/BodyPart.java#permitsRepair` 当前拒绝普通维修。MM 的 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/VehicleCore.java#preTick` 会清理倒计时到期的摧毁件。接入身体生命周期时先验失能、维修和能力刷新，再验分裂与回收。分别从连接两端施加冲击，覆盖受保护关节、单次强冲击、损坏后累积削弱、平行连接与缺件读档。MM 的 `applyImpact` 在请求解扣后直接播放撕裂音效，联调时须核对拒绝解扣时的误播，断裂反馈以实际解扣为准。

### 4.2 新建与恢复

| 路径 | 数据来源 | 放置与连接 |
|---|---|---|
| 从素体新建 | 已发布的素体及选定变体 | 先分配全部部件，确定核心与其中央子系统安装宿主 C。把 C 对齐到目标旋转后在原点附近沿生成树放置每个部件一次；校验所有剩余边的挂点闭合，再按公共平移把整机放到目标位置。 |
| 从存档恢复 | 可选素体 ID、实际成员、SubPart 状态、实际连接 | 从素体定义读取控制器配置，按 UUID 恢复实际部件与状态，使用保存的关节参考系建立关节。不得以模板或安装时的对齐动作覆盖保存的世界位姿。 |

新建复用 MM 的安装坐标约定，关节位置与朝向来自两端以质心为基准的局部参考系；移动部件时保持该 Part 内各 SubPart 的相对布局。参考 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java#calculateExtraTransform`。生成树按成员名与端点名稳定排序。`common/part/ArmsBodyAssembly.java#layout` 在原点附近校验所有边的两端参考系能否以零转角闭合，随后整套平移到目标位置。树外边不会再次移动部件或改写枢轴。恢复读取原安装确定的局部参考系，当前弯曲角仍由保存的刚体位姿决定。

两条路径都先验证全部定义和拓扑，构造中途失败要清理整批未发布实例。清理要走无正常拆离掉落的路径，参考 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/AbstractPart.java#discardUnattached`。禁止将半具身体登记、绑定宿主或广播。

### 4.3 保存数据

`common/part/ArmsBodyData.java#codec` 在核心 UUID 与成员数据之外保存 `connections`，旧数据缺省为空。沿用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/data/ConnectionData.java#CODEC`：两端分别记录部件 UUID、SubPart 名、Connector 名和相对刚体质心的关节参考系；MM 的简单侧字段表示对接侧。每条实际外部边只存一次，包括闭环边。内部关节由部件变体的内部挂点构造。

成员数据按定义种类编码，允许混合 BodyPart 与 RegularPart 的存档。用 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/PartFactory.java#encodeData`、`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/part/PartFactory.java#decodeData` 按同一逻辑端已发布的定义选择专用 Codec。网络收包阶段可以先读取 NBT，等待本端定义就绪后才解码成员。恢复校验核心必须是 BodyPart；成员列表不可被窄化为 `BodyPartData`。

缺省 `connections` 可按空集合解码；发布前须验证所有成员能到达核心，只有单核心快照允许没有边。对缺失拓扑的多部件快照报错，不推测原连接。`arms_frame` 是可选的素体资源 ID，不携带站高；服务端恢复若找不到显式引用的素体，会在分配部件前报错。没有素体引用的身体使用角色默认转向参数，初始站高按装配支撑几何求得，无支撑声明时为零。

### 4.4 客户端组成与位姿

创建包携带核心、成员及实际连接；同一装配体的组成更新保留核心对象和成员表视图。应用时先验证整批数据，确定最终 UUID 到实例的映射，再在这些实例的 Connector 间恢复连接。任何边都不能引用用于预检的临时核心。该步骤需要调整 `common/ArmsCore.java#applyBodySnapshot`，当前入口会用临时核心校验状态，再保留原核心对象。

组成快照提供成员、连接及各 SubPart 的同步 ID 和初始位姿。`common/ArmsCore.java#enterClientBody` 把客户端运动学刚体加入物理空间，服务端负责控制器和关节求解。后续位姿沿用 MM 的 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/network/payload/SubPartSyncPayload.java#handler`，按整数 ID 寻址。目标尚未注册时直接跳过该次增量。F3+B 可检查客户端物理形状，AllBody 绘制见 §6.3。创建载荷内 NBT 的拓扑契约或载荷集合变化时，按 `network/ARMSNetwork.java#PROTOCOL_VERSION` 提升协议版本。

## 5. 被动关节物理闭环

1. **玩家场景**：`/arms spawn arms_core:allbody_joint_test` 走现有玩家绑定流程。控制器负责行走，运动参考根 C 由动态刚体经无接触响应的运动学锚点跟随。`common/ArmsCore.java#prePhysicsTick` 每个子步先处理控制器输入、子系统与部件动画，再由 `common/control/MechaControl.java#updateRootConstraint` 调用根约束，随后交给 Bullet 求解。`common/control/MechaRootConstraint.java#bodyTarget` 将根局部 -Z 对齐到控制器局部 +Z；它只做位姿换算，世界 Y 的初始偏移由调用方按实际站高显式传入。锚点保持固定朝向，倾角通过关节角限位表达，偏航由根部旋转伺服辅助；线速度与角速度由约束处理。约束反力由锚点承受，自身碰撞过滤仅针对该控制器与其身体。
2. **物理线程入世**：`common/MechaCoreRegistry.java#enterPhysicsSpace` 向 Spark 物理空间的 PRE 队列投递一个任务。任务对齐出生位姿、添加控制器、锚点与全部 SubPart，最后添加去重后的内部、外部及核心约束。入世成功后才执行宿主位姿回写，失败时回滚已经入世的对象并注销。宿主外部位移经 `common/HostPositionIntake.java#runWarpTask` 投递到同一物理队列，整套身体和控制器随之平移。
3. **碰撞规则**：地形碰撞由角色控制器承担，身体所有 SubPart 使用 `"block_collision": "false"` 排除地形碰撞组；内置定义位于 `src/main/resources/spark_modules/arms_core.builtin/arms_core/parts/`。字段与枚举见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/SubPartAttr.java#BlockCollisionType`，碰撞组配置见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/SubPart.java#SubPart`。同装配体自碰撞由 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/SubPart.java#onPreCollision` 过滤，同机体控制器与身体之间的碰撞由 `common/part/ArmsBodyPhysics.java#enter` 排除。身体保留动态质量、重力和关节响应。
4. **退出与失败**：退出先阻止新的步进／入世任务，再解除关节并移除刚体，清理 owner、装配归属和注册表。释放幂等，涵盖构造失败、命令注销和维度卸载。若测试入口使用 `ArmsCore`，必须明确控制器是否入世，并由同一生命周期负责对称移除。现有注销入口见 `common/MechaCoreRegistry.java#removeServer`。

**根动画的采样边界**。整身位移与旋转应放在核心根 SubPart 的 `start_bone` 上方。例如常规型把整身动作放在 `AllBody`，腹部从 `ARMS_Abdomen` 开始。`common/part/RootBonePose.java#sample` 读取 Spark 物理子步的混合姿态，绕各父骨枢轴按 BB 局部 ZYX 顺序变换质心，再用绑定时的质心坐标系表达结果。`start_bone` 本身到各挂点的动画由 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSampler.java#locatorBoneChain` 确定采样范围。无父骨或无活动动画时，根偏移为零。

`common/control/MechaRootConstraint.java#followControllerStep` 每步对控制器基准叠加一次根偏移，控制器的世界位置和朝向由移动逻辑决定。`LOCKED` 跟随全部平移与旋转。`HORIZONTAL_FREE` 只跟随高度和三轴旋转，锚点保持直立，关节角限位传递倾角，水平滑行不受身体前倾影响。`common/gametest/RegularFrameGameTest.java#regularDriveRootPose` 校验 `drive_walk` 与 `drive_run` 的首帧枢轴位置、根旋转、腰颈合成后的头部俯仰目标和停播复位。

首个验收场景选可观察的单旋转轴：肢体因重力从偏转初态运动，受限位约束，挂点不持续漂离，外力扰动后连接仍在。随后分别加多 SubPart 手臂和 RegularPart 支架，验证内部关节与部件间关节能同时存在，以及绕行路径是否正确参与分裂判定。

### 5.1 人形被动关节预设

`arms_core:regular` 和 `arms_core:regular_wheel` 共用十个被动关节。`src/main/resources/spark_modules/arms_core.builtin/arms_core/connectors/` 中的 `ragdoll_waist`、`ragdoll_neck` 和 `ragdoll_{left,right}_{shoulder,elbow,hip,knee}` 由近端持有。远端使用 `regular_plug`。腰颈的装配法线为近端 `yp`、远端 `yn`，四肢为近端 `yn`、远端 `yp`。普通膝和轮足膝可用各自的枢轴，同侧共用一份预设。`regular_wheel` 轮轴沿 X 自由旋转。`arms_core:allbody_joint_test` 使用 §2.3 的单轴夹具。

**关节顺序与 Blockbench 一致。** 按 BB 局部轴 `ZYX` 合成 `Rz · Ry · Rx`，Bullet `New6Dof` 使用等价的固定轴 `XYZ`。动画驱动和被动弹簧共用关节帧，同一内容命名空间的 `subsystems/joint_driver/regular_*_driver.json` 显式指定 `rotation_order: "XYZ"`。挂点使用关节局部轴，身体直立时右为 `+X`、上为 `+Y`、前为 `−Z`。两端在绑定姿态共点同向，挂点无需为解剖动作重排轴。Bedrock 文件的骨骼角和定位器角经 Spark-Core 换算为模型角，符号为 `(-x, -y, z)`。见 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/pack/modules/ModelModule.kt#read` 和 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/attr/SubPartAttr.java#addLocator`。

| 连接点字段 | 常规型局部动作 | Bullet 平衡角读数 |
|---|---|---|
| `xr` | 肩、肘、髋向前屈为正，低头、屈膝为负 | 同号 |
| `yr` | 左右转头、肢体扭转。膝只允许小幅扭转 | 反号 |
| `zr` | 侧摆。左髋外展为负，右髋外展为正。膝锁定，肘允许 ±12° | 同号 |

MM 的关节帧绕 Y 旋转半圈，写入 Bullet 时自动对 `yr` 平衡角取负并对限位区间取负、交换端点。配置直接填写挂点局部角。中间轴 Y 的限位避开 ±90°。见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java#attachJoint`、同文件的 `adjustJoint` 和 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSampler.java#sample`。

`models/part/regular.json` 左右上臂的绑定角分别为绕 Z 旋转 −18° 和 +18°，肩挂点抵消了这个角。给定期望上臂姿态 `R` 和绑定姿态 `B`，肩的平衡姿态为 `R · B⁻¹`，按 BB 顺序分解。左肩 `(X,Y,Z)` 取 `(22.7444°, −28.0649°, −2.3454°)`，右肩镜像 Y、Z。其他绑定姿态的模型需按各自的 `B` 换算。`animations/part/regular/walk.animation.json` 的 `run` 有 35.75° 髋后摆，`walk` 有约 10° 肘侧摆，因此髋 `xr` 下限取 −40°，肘 `zr` 留出侧摆余量。

活动区间参考成人关节测量，并为模型选取独立轴限位。平衡姿态取低头 10°、肩前屈 30° / 外展 20° / 内旋 20°、屈肘 65°、屈髋 30° / 外展 10°、屈膝 40°。这些角度取自 NASA STS‑57 表 1 所展示的姿态趋势，向较舒展、手臂靠近身体的形态取值。见 [CDC 成人关节活动范围](https://archive.cdc.gov/www_cdc_gov/ncbddd/jointrom/index_1715172647.html)、[颈部活动度测量](https://pmc.ncbi.nlm.nih.gov/articles/PMC6341704/)、[肩部主动活动度测量](https://pmc.ncbi.nlm.nih.gov/articles/PMC9937824/) 和 [NASA/TM-2003-104805 表 1](https://ntrs.nasa.gov/api/citations/20040200967/downloads/20040200967.pdf)。

`lower_limit`、`upper_limit` 和 `equilibrium` 用度，`stiffness` 用 N·m/度，`damping` 用 N·m·s/度。未声明的自由度锁定。直伸姿态与 `equilibrium` 的角差提供被动弹簧的初始力矩，大小约为刚度乘角差。弹簧增益按人形零件的估算惯量起步，最终姿态与回弹速度取决于零件惯量、重力和碰撞。连接点预设和动画驱动共用 Bullet Spring2 的刚度、阻尼限幅。求解器按物理步长和有效惯量限制实际输出。预设写入见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/connector/AbstractConnector.java#applySpringPreset`。

常规型双肘使用 `subsystems/joint_driver/regular_elbow_driver.json`。`XR`、`ZR` 的弹簧平衡角与伺服目标共同跟随动画，刚度为 0.8 N·m/度，阻尼为 0.066 N·m·s/度，伺服上限为 5 N·m 和 900 度/秒。力矩上限只约束伺服，弹簧可以另外出力。`YR` 只移动弹簧平衡角，刚度、阻尼沿用连接点预设。释放时连接点重设被动平衡角和系数，驱动器恢复接管前的电机状态。

`common/gametest/RegularFrameGameTest.java#regularFramesAssemble` 检查两种腿型的 `run` 首帧左膝目标 −12.5°，并核对左肘的驱动模式、目标、限幅开关和释放后的预设。轮足还检查 `drive_idle` 首帧左髋的 Bullet 三轴目标 `(23.788°, −9.552°, −13.704°)`。释放受测驱动、固定腹部、关掉身体重力，在 5.5 秒物理时间后核对十个关节的弹簧、阻尼和实际角度，允许 3° 偏差。双肩另用上臂相对胸部的刚体朝向验证绑定角补偿。根约束释放和落地接触另行验证。

## 6. 后续字段与动画接线

### 6.1 整机配置

| 扩展项 | 放置位置 | 决策前提 |
|---|---|---|
| 控制器尺寸、体型锚点、基础移动／跳跃能力 | 素体的整机配置 | 明确控制器如何承载身体、质量如何分摊，避免把同一份质量算两次。 |
| 默认动画集与整身状态映射 | 素体或其引用的共享动画配置 | 明确动画名、回退资源和表现层选择规则。单个关节用自己的 Locator 取动画目标，见 §6.2。 |
| 马达限速、力矩、刚度与阻尼 | `joint_driver` 定义伺服限速、力矩和动画期间的弹簧参数，连接点定义被动弹簧和阻尼，见 §5.1 | 先测固定角度和往复目标；驱动上限与视觉混合权重各自独立。 |
| 基础能量上限、宿主基础血量 | 可选整机基础属性 | 明确部件能力如何增量合成，以及宿主生命值和部件耐久的权威边界。 |

控制器尺寸、质量、步高与根偏移由 `common/control/attr/MechaControlAttr.java#MechaControlAttr` 描述，总体分工见 `docs/总体设计文档.md` §3.5。表中内容不进入首版 Codec。

### 6.2 关节动画驱动：复用 Machine-Max 子系统

关节目标由关节所在 Part 的本地动画姿态提供，驱动生命周期交给 Machine-Max `JointDriverSubsystem`。每个关节驱动通过 Part 连接点中的 Locator 读取本地混合姿态。每根轴可使用伺服、弹簧或两者共同驱动。没有驱动定义的连接点保持被动。`common/control/JointTargetPose.java#target` 优先读取高级连接点记录的动画目标，避免将被动弹簧的自然角误算成支撑姿态。骨骼采样和关节换基见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointTargetSampler.java#animatedLocator` 与同文件的 `sample`，驱动写入见 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/JointDriverSubsystem.java#onPostAnimationPhysicsTick`。

AllBody 的髋、膝驱动定义位于 `src/main/resources/spark_modules/arms_core.builtin/arms_core/subsystems/joint_driver/`。驱动器与高级连接器都由关节父侧 SubPart 持有：躯干驱动髋关节，大腿驱动膝关节；对应子件提供简单连接器。关节 Locator 绑定到有共享动画轨道的骨骼，子件用独立的实体骨骼承载网格、碰撞与被动插头，具体连接见 §6.3。`ArmsCore` 先推进中央状态机，再推进每个 Part 的动画控制器，最后调用 `SubsystemController#postAnimationPhysicsTick`，使驱动在本物理子步读取已混合的父侧 Part 姿态。关闭、拆卸或切换子系统时由 Machine-Max 管理驱动马达状态恢复。

### 6.3 AllBody 的中央状态机与 Part 动画

无参 `/arms spawn` 使用 `arms_core:allbody_joint_test`。`common/ArmsCore.java` 在所有 Part 与子系统构造完成后，将中央 `MechaBodyAnimation` 和全部 Part 一次性注入 `MechaAnimPresenter`。中央姿态状态机对每个动画目标执行同一状态切换；每个 Part 保留自己的 `AnimController`、`MechMolangContext` 和模型姿态。动画解析复用 Machine-Max / Spark 已有的三级查找：Part 本地动画集优先，其次是当前素体的中央动画集，最后是引擎内置动画集。Part 本地集缺动画时才回退中央集，不复制中央骨骼姿态，也不重复混合。缺少本地动画时，中央集提供共享内容包动画；如果中央集也没有该动画，则由引擎内置集兜底。

`common/ArmsCore.java#prePhysicsTick` 先推进中央状态机，再调用每个 `AbstractPart#onPrePhysicsTick` 混合该 Part 的动画，最后由 `SubsystemController#postAnimationPhysicsTick` 调用关节驱动。髋驱动挂在躯干父 SubPart，Locator 骨骼链为 `AllBody -> DownBody -> LeftLeg/RightLeg`。大腿 SubPart 的 `start_bone` 是 `LeftLeg/RightLeg` 下同枢轴的 `LeftThighBody/RightThighBody`，髋插头在该实体骨上；膝 Locator 在大腿模型内的 `LeftLowerLeg/RightLowerLeg` 动画骨上，仍属大腿实体骨的子树。小腿 SubPart 的 `start_bone` 是 `LeftLowerLeg/RightLowerLeg` 下同枢轴的 `LeftShinBody/RightShinBody`，膝插头在该实体骨上。四个实体骨保留各自的绑定旋转，不参与共享动画轨道。父侧高级 Connector 与驱动器同属一个 SubPart，`JointDriverSubsystem` 按静态定义中的 XR 力矩和速度限制驱动关节。定义位于 `arms_core/subsystems/joint_driver/`，连接配置位于 `arms_core/parts/allbody_torso.json`、`allbody_thigh.json` 与 `allbody_shin.json`。

每个 `BodyPart` 在构造时绑定本地 `MechaMolangContext`：Machine-Max 的 `local.*` 读取当前 Part，ARMS 的运动与姿态 `q.*` 从中央动画上下文同步。`client/MechaPlayerRenderer.java#renderBodyParts` 使用 Part 的原始模型姿态绘制，绘制基矩阵取自 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/vehicle/SubPart.java#getRenderWorldPositionMatrix`。该方法用同一帧插值抵消从模型根到 `start_bone` 的动画，使实体骨保留碰撞所用的绑定变换并跟随刚体。关节目标由父 SubPart 的动画 Locator 提供，从动 SubPart 的位姿由连接器决定；实体骨子树内的装饰骨仍可播放动画。

`src/main/java/io/github/sweetzonzi/arms_core/common/gametest/BodyPartGameTest.java#allBodyFrameConstructsAndRestoresJoints` 验证 AllBody 注册四个 Machine-Max 关节驱动、中央编排器纳入全部 Part，并保留组成恢复验收。客户端站立、行走、跑步和蹲伏观感仍需通过 `/arms spawn` 实机检查。

## 7. 实施顺序与验收

| 阶段 | 可交付结果 | 必须验证的行为 |
|---|---|---|
| A：定义与发布 | MM 结构格式的 BodyPart、命名变体、多 SubPart、内置 MM Connector 定义、素体模块 | 单变体与单 SubPart 简写按 MM 名称解析；左右变体解析正确；共用连接标签规则生效；未知骨骼或 Locator、非法质量、无效引用都报错；失败定义和其依赖素体不能查询或创建。 |
| B：构造与恢复 | 从素体构造无向图，保存并恢复混合成员和实际连接 | 闭环和使用独立端点的平行边可往返；拒绝不闭合的挂点、重复占点、错变体和不可达成员；两次新建的 UUID 不同；缺肢与非默认变体按原样恢复；弯曲关节保留参考系与当前角度；客户端保留核心和成员表身份，所有边指向正式实例。 |
| C：被动入世 | 玩家控制器、运动学锚点和被动身体共同入世 | 已用 AllBody 覆盖移动跟随、外力扰动、膝限位与主动注销。多 SubPart 与普通支架的在世验证，以及断边后的连通分量与残件释放，仍待验收。 |
| D：可视验收 | 两端组成一致，能看到被动物理姿态 | 加入维度、延迟加载、移除与重进；姿态插值、旧包淘汰；客户端不进行重复的关节求解。 |

Codec、引用、拓扑和恢复契约走 `gradlew --offline test`。关节转角、挂点距离、能量增长等数值在靠近原点的裸 `PhysicsSpace` 内测量；GameTest 走 `gradlew --offline runGameTestServer`，验证真实装载、线程入世和生命周期，不用随机远原点的坐标量小幅抖动。该车道的坐标限制见 `docs/GameTest车道指南.md` §4、§5.2。D 阶段另用 `gradlew --offline runClient` 验证展示与重进。

阶段 C 通过即可开始固定角度驱动实验；接到正常宿主路径前，完成 D 的权威位姿验证。动画驱动的最低验收：静止姿态产生零增量，基准与 Locator 一起转动时目标不变，Locator 单独按正、负角度转动时关节沿对应轴跟随。随后量跟踪误差、阻挡后恢复及关闭驱动后的自然下垂。
