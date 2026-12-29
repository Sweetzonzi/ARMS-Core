# regular 右肩导弹巢接入实施计划

**状态**　2026-12-29，A0 至 A2 已接入，A3、A4 待实施。`regular` 与 `regular_wheel` 在战斗模式按 E 逐管单发，使用理想导引头。长按 Tab 可查看右肩站和总弹量。A2 服务端验收见第 5 节，客户端画面记录属于 A1。

**目标**　玩家用主手跟踪 A，同时按住右肩键扫入 B、C。松开后肩巢按序轮射，主手可以立即转向 D。已发导弹各自追踪本发目标。测试覆盖 `arms_core:regular` 与 `arms_core:regular_wheel`。

本文落实[单手射击与武器站设计](机娘武器接入-单手射击与武器站设计.md)第 7 节 P3。槽位和主锁交互见[机娘武器管理与操控布局设计备忘](机娘武器管理与操控布局设计备忘.md)第 3.1、6.3 节及[机娘目标锁定接入计划](机娘目标锁定接入计划.md)第 1 至 3 节。跨仓按同级工作树定位。

## 1. 交付边界和基线

**射击调度。** MM 的 W1 用 K17 的 2A42 验证按站选档、动态调速和同步。右肩 A1、A2 使用 W2 的 `PRESS` 单发和 MM 的轮射选管逻辑。共用躯干定义供两种构型安装，机体沿用四槽输入和主锁。

| 依赖 | 本站消费的结果 |
| --- | --- |
| [MM 射击调度实施计划](../../Machine-Max/docs/plan/进行中/武器系统-武器控制器与发射器射击调度实施计划.md)第 1.1、2 至 4、6 节 | W1 提供按站选档与快切框架。W2 提供翻译键模式表、默认档、共享模式菜单和 `PRESS` 单发。W3 提供有限齐射、轮射与逐发额度。W4 提供准备、可靠动作、`RELEASE` 与中止。W5 联调。右肩按单管额定射速工作 |
| [MM 多目标锁定与自主制导实施计划](../../Machine-Max/docs/plan/进行中/武器系统-多目标锁定与自主制导实施计划.md)第 2 至 6 节 | T1、T2 支持单发自主弹，T3、T4 提供站级准备名单、逐发装订和操作端反馈。MM 执行候选复核、弹药扣取、制导和命中 |
| ARMS | 固定肩站的模型与内容、机体输入和失权处理、提供宿主观察源与选敌许可、操作提示、两构型验收。ARMS 不另存每管库存、轮射游标、跟踪目标或飞行状态 |

本文源码短路径以 `src/main/java/io/github/sweetzonzi/arms_core/` 为根，内容短路径以 `src/main/resources/spark_modules/arms_core.builtin/arms_core/` 为根。JSON 的 `#` 后是可检索的字段或骨骼名。

| 核对位置 | 当前事实 |
| --- | --- |
| `arms_frames/regular.json#torso`、`arms_frames/regular_wheel.json#torso`、`parts/regular_torso.json#chest` | 两构型共用 `arms_core:regular_torso`，主手 `aim_arm` 指向 `shotgun_muzzle`。肩巢归躯干的 `chest`，不挂右前臂 |
| `models/part/regular.json#ConnectingRodC` | 挂架链为 `ARMS_Chest → ConnectingRodA → ConnectingRodB → ConnectingRodC`。B 控制整体外倾，C 承载两列发射箱和 32 个管口 |
| `control_groups/mecha_default.json#weapon_4_targets`、`client/ARMSKeyMappings.java#FIRE_SECONDARY_RIGHT`、`network/payload/MechaInputPayload.java#BIT_WEAPON_4_FIRE` | 人形战斗默认 E 对应 `WEAPON_4`。该槽已有 `right_shoulder_weapon_control` 和 `secondary_weapon_control` 两条全局路线。Q 属于第 3 槽 |
| `subsystems/regular_control.json#targeting`、`common/mech/subsystem/MechaControllerSubsystem.java#targetLockAnchor` | 逻辑眼位是全向观察源。基准搜索、识别、锁定距离依次为 128、64、96 格，实际结果由 MM 求值 |
| `common/control/ArmAim.java#VIEW_RANGE`、`#trace` | 战斗手瞄射线长 64 格。无命中时也能得到远端坐标。必须区分射线命中与末端 |
| `parts/regular_arm.json#subsystem.arms_core.right_shotgun_controller`、`common/ArmsCore.java#tickBody` | 主手有独立武器站和弹药路径。整机开火动作以本刻主手站的提交结果触发 |

## 2. 先确认模型，再接内容

### 2.1 逐管核验

**管口与顺序。** `models/part/regular.json#ConnectingRodC` 的两列发射箱各有 16 个独立开口，合计 `N = 32`。每个开口对应一根长 10.775 模型单位、截面为 0.5 × 0.5 的管。定位器 `right_pod_muzzle_01` 至 `right_pod_muzzle_32` 直接挂在该骨骼下，`offset` 取各管旋转后的顶面中心，模型坐标 Y 为 41.99919，`rotation` 为 `[-90, 0, 0]`。沿管轴朝下看，机体前方朝上。奇数在外侧，偶数在内侧。两列各自由前向后，同排先取靠外的管。各管都合格时按 01、02、03 至 32 轮选，空管、冷却管和越角管会被跳过。

![两列管口编号及低姿下头饰与离架路径的后视投影](images/regular-right-pod.svg)

**离架。** 胸部竖直出管的对照中，低姿和前闪时内侧管线段与右侧头饰 `RightHorn` 相交。头部命中框不包含头饰。支架 `models/part/regular.json#ConnectingRodB` 绕自身枢轴旋转 `[0, 0, -20]`，让发射箱和定位器共同向机体右侧外倾 20°。在胸部局部坐标中，单位出射方向约为 `(0.3420, 0.9397, 0)`，与右臂指向无关。管口最小中心距为 0.02935 格。

按 0.7 倍模型比例把头部、右臂、霰弹枪各几何盒变换到采样的子部件姿态。对每管从管口起算 1 格的线段，取到各盒的最短距离，再扣除测试弹半径 0.008 格。样本包括站立、跑动、前闪、低姿、俯仰、主手开火及轮式驾驶。下表合计 248 帧姿态回放与外倾支架实机复测的 223 帧，列值为最小净距，向下取整到 0.001 格。该估算不含装饰骨骼的逐帧动画、弹体转弯和外部障碍。

| 构型 | 帧数 | 头部含头饰 | 右上臂 | 右前臂 | 霰弹枪 |
| --- | ---: | ---: | ---: | ---: | ---: |
| `regular` | 225 | 0.073 | 0.424 | 0.477 | 0.429 |
| `regular_wheel` | 246 | 0.128 | 0.424 | 0.365 | 0.401 |

**开火许可。** `fire_direction=local`、`fire_correction_max_angle=0` 固定管轴。肩站用 `aim_tolerance_deg=115`，按 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherSubsystem.java#isAimedAt` 逐管比较管轴和管口至目标的夹角。实机轮式驾驶中，向约 2.13 格外地面俯瞄时各管夹角在 126° 至 130° 之间，按 E 拒射。转向侧后上方，管轴夹角约 69° 时允许发射。这个角度只决定许可，导弹沿管轴离架，转向由飞行中的制导律控制。

`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/subsystem/LauncherSubsystem.java#registerSelfExclusion` 排除发射器所属 Part 的命中框，躯干以外的独立手臂仍参与碰撞。A2 保持 16 mm 口径，两构型的对地、对空和带锁离架均按第 5 节实射。表中直线净距只适用于 A0 量测，运动中的全姿态转弯净距待客户端复核。

### 2.2 内容路径与接线

所有发射管复用同一型号，各管在 `parts/regular_torso.json` 的 `variants.sub_parts.chest.subsystems` 内独立安装。物理挂架与胸部共用子部件。两份帧定义和右手的 IK 挂点无需复制。

| 内容根下的文件 | 接线与阶段 |
| --- | --- |
| `subsystems/weapons/right_pod_controller.json` | 一台 `machine_max:weapon_controller`，只接 `right_shoulder_weapon_control`，跟瞄许可由 `track_locked_target` 与宿主开关共同决定。安装侧用 `weapon.missile.right_pod` 按管号点名本巢各管 |
| `subsystems/weapons/right_pod_launcher.json` | `machine_max:launcher`，只接本巢输出频道。每管独立 locator、膛室、冷却与装填。每管容纳一枚，额定 30 RPM，专用标签 `arms_core:cartridge/regular_pod`，各管按 `ammo_right_pod` 找装弹机 |
| `subsystems/weapons/right_pod_loader.json` | 共用 `machine_max:ammo_loader`，`can_supply_multiple=true`，逐管并行装填，每管 2 秒，通过同一发现频道点名肩巢弹药架 |
| `subsystems/weapons/right_pod_rack.json` | 独立 `machine_max:regen_ammo_rack`，安装侧 `belt_definition` 每份一枚。容量 32 枚，耗尽后延迟 1.5 秒，按 480 枚/分钟整批再生 4 秒。满载合计 32 枚在管、32 枚备弹 |
| `projectiles/regular_pod_missile.json` | `arms_core:regular_pod_missile`，`ballistic` 弹种，每整发一枚。使用 `machine_max:ideal` 理想导引头和 `machine_max:pure_pursuit` 制导律。口径 16 mm，基础速度 96，寿命 5.5 秒。命中产生小范围爆炸，最大作用半径 2.25 格，关闭方块破坏与点火 |
| `particles/regular_pod_trail.particle.json` | 弹种的 `visual.trail_particles` 绑定 `arms_core:regular_pod_trail`，橙色曳光配短烟迹 |
| `lang/zh_cn.json`、`lang/en_us.json` | A1 提供肩站、各管、装弹机和弹仓名称。A3 提供第 3 节两个 `arms_core` 专用模式的译文。通用单发键由 MM 的 `Machine-Max_Builtin` 包提供 |

安装侧按 `parts/regular_arm.json#ammo_discovery_targets` 的结构，以明确子系统名连成「各管 → 共享装弹机 → 肩巢弹药架」。独立频道、标签和弹链避免与 `ammo_shotgun` 互取。核对命名空间、型号引用、语言键、图标和音效。首期不为肩巢增加独立零件、持握状态或损伤体系。

**A2 单发。** `common/mech/subsystem/MechaControllerSubsystem.java#publishWeaponSignals` 把观察者眼位、手瞄点与获准跟踪的主锁送给肩站。有效主锁可以在 64 格手瞄射程外。没有活动锁定时，服务端把 `common/control/ArmAim.java#trace` 的实际命中位置作为 `PositionTarget` 传给武器站。即使命中的是实体，本发也只记住这个位置。瞄空时射程末端仅供指向，导弹沿出射方向飞行。清锁、移动准星或切换目标不改变在飞导弹的归属。

`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/physics/SimulationScale.java#muzzleSpeed` 在默认交战压缩比 3、静止平台下给出约 32 格/秒的初速。`../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/common/mech/projectile/BallisticProjectile.java#updateIdealSeeker` 在飞行期间保留手瞄命中点或失锁后的最后有效点。导弹可以向上离架后转向地面，也可以在飞过目标后回头追踪。实际转弯受弹种的过载、转率和剩余寿命限制。

## 3. 操作与内容预设

肩巢按单发、多锁轮射、全管齐射的声明顺序循环。`fire_modes` 的每个键同时是站内模式 ID 和完整翻译键。快切与准星按键显示本地译文，型号、脚本和双端同步使用完整键。两种构型共享同一份型号和语言条目。模式值只写行为参数。

下例是 A3 的完整配置片段。A1、A2 只接首项 `fire_mode.machine_max.single`，使用 `PRESS` 和 `RIPPLE`，利用单次请求缺省一发的语义，省略 `burst_count`。单模式期间隐藏模式菜单。两种松手模式在 W4 和 T3 就绪后接入。

省略 `default_fire_mode` 时取首项 `fire_mode.machine_max.single`。例如指定多锁轮射为默认档，在型号顶层写 `"default_fire_mode": "fire_mode.arms_core.multi_lock"`。MM 静态属性构造时找不到显式指定的键就警告一次并取首项。缺译只影响显示，按原键单行省略，不影响查表。

```json
{
  "control_inputs": ["right_shoulder_weapon_control"],
  "track_locked_target": true,
  "aim_tolerance_deg": 115,
  "fire_modes": {
    "fire_mode.machine_max.single": {
      "trigger_mode": "PRESS",
      "fire_pattern": "RIPPLE",
      "ripple_interval": 0.1
    },
    "fire_mode.arms_core.multi_lock": {
      "trigger_mode": "RELEASE",
      "fire_pattern": "RIPPLE",
      "burst_count": 6,
      "ripple_interval": 0.1,
      "max_lock_targets": 4,
      "lock_interval": 0.2
    },
    "fire_mode.arms_core.salvo": {
      "trigger_mode": "RELEASE",
      "fire_pattern": "SALVO",
      "burst_count": 1
    }
  }
}
```

| 模式 ID 与翻译键 | 中文 / 英文建议译名 | E 键操作 | 服务端结果 |
| --- | --- | --- | --- |
| `fire_mode.machine_max.single` | 单发 / Single | 按下时请求 | 按序选择一根合格管，提交一枚。长按不连发 |
| `fire_mode.arms_core.multi_lock` | 多锁轮射 / Multi-lock ripple | 按住准备，主动松开确认 | 主锁优先，每 4 刻至多补一个合格目标，最多四个。确认后每 2 刻一次机会，整站最多六枚 |
| `fire_mode.arms_core.salvo` | 全管齐射 / Full salvo | 主动松开确认 | 缺省单锁。所有当刻合格管各一枚，同刻向同一目标或指定点发射。空管、故障管和越角管不补射 |

六发和四锁仅为多锁档的试调上限。全管齐射按第 2.1 节核验的 `N` 根真实管口和当刻许可决定数量。各管独立扣弹。本巢不设置分组选管数量，不额外提供射速档、切仓或弹药程序。`ripple_interval` 仅规定选管机会，单管冷却仍由 MM 发射器执行。

在松手触发的两档中，短按就是一次准备时间很短的 `RELEASE`，同刻按下和松开也只尝试一轮。本巢没有额外充能门槛。提前松手时使用已确认的目标，不补算锁定进度。若只取得 A，多锁档可以向 A 连续分配最多六枚，节省弹药时选单发。无锁时有真实手瞄命中就固定该轮指定点，瞄空则沿获准方向飞行，不追踪 64 格远端。

### 3.1 同一大型目标的多个部位

`common/mech/subsystem/MechaControllerSubsystem.java#canAutoAcquireTarget` 只允许自动获取符合条件的敌怪。直接把这个条件套给额外锁，会排除整车和全部命中框。保留空锁自动选敌的语义，对主动多锁提供单独的宿主许可。

- 玩家指定一辆车或其中一个部位后，在多锁档按住 E 可继续获取该车其他合格 `HitBox`。同一辆车、同一 Part、同一子零件上的不同可锁框都可分别占位。整车本身也可作为独立目标。逐框核对视场、遮挡、距离、当前有效性与自身排除。
- 对未指定的其他对象，按宿主允许的选敌范围和观察方向筛选。用 `client/ARMSClient.java#acquireCombatTarget` 中的 12° 半角作为试调起点，服务端按已接受的观察方向复核。全向传感器不等于允许自动扫入身后的对象。
- 若已确认顺序是同车 A、B、C 三个部位，六发按 A、B、C、A、B、C 分配。每枚弹按自己的部位点更新。确认后 B 失效，仅 B 对应的分配使用最后合法坐标。A、C 继续各自跟踪。

## 4. 输入、授权与表现

### 4.1 可靠地区分主动松开与撤权

A1、A2 用 W2 的按下请求验证单发和长按不连发，撤权时停止投递。A3 接 W4 的完整动作顺序与准备状态后再验证主动松开。持续位归零不能触发肩巢发射。

1. `client/ARMSClient.java#collectAndSend` 按刻采集四路按住位。`#weaponInputEnabled` 在快切界面打开时会屏蔽武器输入，单看键位从 1 变 0 无法区分松开和屏蔽。结合 `#onKey` 与 `#onMouseMapped` 收集完整的按下、主动松开及中止，支持重绑，忽略键盘重复。两次采样之间完成的短按要保留顺序。
2. 建议在 `network/payload/MechaInputPayload.java#STREAM_CODEC` 保留连续位，按控制会话为武器动作编号。`common/MechaInputHandler.java#applyWeaponInput` 主线程核对机体、实际玩家、战斗状态、已按住记录和序号。`PRESS` 按下时请求一轮。`RELEASE` 要求本会话在同站同模式 ID 下已经接受按下，主动松开时才请求一轮。动作走武器链，不能作为 `#dispatchEvents` 的移动或闪避事件送入物理线程。
3. `common/mech/subsystem/MechaControllerSubsystem.java#publishWeaponSignals` 在四个实际激活槽合并同站路线。复用 MM 的模式解释与请求投递。用 `#acceptServerWeaponInput` 接收的观察方向和逻辑眼位执行一次 `ArmAim` 射线，同时保留命中类别、位置和主锁许可。传入有效主锁、手瞄点及准备意图。主手专用容差、扳机和换弹不得跨到独立肩站。
4. 保持 `network/payload/MechaAcceptedInputPayload.java#handle` 的持有状态回播。一次性动作由服务端受理，加入跟踪、重放持有状态和恢复选态不重复提交。由 MM 同步当前模式 ID 及带会话信息的有序目标名单，ARMS 按 ID 读取已加载的型号。客户端不能上传命中结果或分弹名单。变更线格式时核对 `network/ARMSNetwork.java#PROTOCOL_VERSION` 的兼容检查。
5. 打开快切、切换模式、失焦、换人、骑乘、进入探索、死亡、布娃娃、拆卸、断线均走明确中止。服务端通过 `common/mech/subsystem/MechaControllerSubsystem.java#revokeServerWeaponInput` 等入口释放相应授权。仅失去肩站时不得清掉其他武器站。切回后已按住的键须先回到松开态。切锁改变跟瞄解，不制造扳机动作。

### 4.2 共享快切和右肩选档

`client/ARMSClient.java#tickWeaponSelectorTab` 使用 `#TAB_HOLD_THRESHOLD_NS` 区分短按切换探索与战斗、长按 180 ms 打开 MM 快切。复用 MM 的 `../Machine-Max/src/main/java/io/github/sweetzonzi/machine_max/client/render/gui/hud/WeaponSelectorOverlay.java#open` 与 `#close`。从探索态打开时，有实际选态改动并提交才按宿主回调切入战斗。仅悬停浏览不触发切换。

[武器快切交互原型](../../Machine-Max/prototype/weapon-selector/fire-modes.html)可直接用浏览器打开。画面展示右肩展开状态和跨武器调档。原型中的机炮、其他试装武器和示意管数不定义 regular 的配装。两种构型都按第 2.1 节核验的实际管口接线。

1. **选站。** 第 4 槽显示实际绑定键（默认 E）和肩站名。武器行左键本槽独选、右键加选或退选。调档只作用于具体控制器，保留同槽其他激活站和主手选态。同一站跨槽共用模式草稿。
2. **调档。** 悬停已激活肩站的行尾模式名，贴行向右展开单发、多锁轮射、全管齐射三项。左键直选，滚轮按第 3 节顺序双向循环。转到其他武器的模式条目即切换展开对象，跨过间隙或斜向移入选项时保持原菜单。固定行高、半透明底色，选中项反白。菜单只列三个译名，省去重复的键帽、站名和操作说明。肩巢菜单不提供调速、切弹或调整锁定数的入口。
3. **预览。** 悬停武器行高亮对应挂点。进入子菜单后，连线从该武器首行右缘经列表与菜单的间隙绕开中央观察区和命中回放，在机体侧分叉到肩巢实际管口。切档时起点和分叉保持稳定。分叉数与多锁进度、计划发数无关。
4. **应用。** 点空白处收起菜单并保留各站草稿。松开 Tab 一次提交选态，服务端复核第 4 槽权限、站和完整模式键。Esc 或失权丢弃草稿。悬停不获取目标，松开 Tab 不确认发射。若按住 E 时打开快切，第 4.1 节的中止立即生效，回到战斗后须先松开 E 再重新按下。

### 4.3 战斗反馈

- `client/ARMSClient.java#trySelectCombatAmmoBelt` 的数字键 1 至 4 只服务主手切弹。模式选择、主手切弹和操作回放互不触发。默认 E 仅在战斗输入生效时接管，退出后检查物品栏可用。
- 用 `client/camera/MechaCrosshair.java#onClientTick` 和 `#render` 的准星路径核对每根管的位置与右上槽位标记。肩站显示就绪管数、模式、多锁进度和已确认序号。主锁与额外锁使用不同标记，同车多部位按各自插值点显示。标记重叠时错开文字，保留每个锚点。
- 保持 `common/mech/subsystem/MechaControllerSubsystem.java#mainWeaponFiredThisTick` 的主手判据。肩站单独射击不触发霰弹枪动作或更改右臂 IK。出膛、尾迹、声音、弹量和后坐均来自 MM 确认，禁止用按键直接播放一轮发射效果。

## 5. 实施顺序与验收矩阵

| 阶段 | 依赖 | 本阶段可交付结果 |
| --- | --- | --- |
| A0 几何核验（完成） | 独立于 MM 调度 | 管数与 locator 表、装配顺序、离架路径、两构型姿态对照。记录不能安全发射的角度 |
| A1 单发站和供弹（完成） | A0、MM W2 | 两构型都能发现独立第 4 槽。用测试弹验证按下单发、长按不连发、逐管轮选、装填、弹量、射手归属及主手隔离 |
| A2 单锁自主弹（完成） | A1、MM T2（含 T1） | 有锁跟踪对象，无锁命中追固定点，瞄空直出。主手和镜头独立。单发自主跟踪可直接验收，无需等待 W3、W4 或多锁 HUD |
| A3 三档与主动多锁 | A2、MM W3 和 W4、T3 | 用第 3 节完整配置核对默认档和模式顺序。验证松开确认、全管齐射、有限轮射、主动获取许可、同车多部位、提前释放和跨模式动作隔离。先测服务端分配，再接 HUD |
| A4 双端验收 | A3，协同 MM W5、T4 | 单人及双客户端确认快切、准备反馈、在飞归属和各回归项。记录试调结果，确定正式配置 |

下表为完整接入的验收矩阵。A1 先核验 R1、R6、R7 的装配、单发与主手隔离，A2 覆盖 R2。A3 覆盖三档操作和分配，A4 在两构型上回归 R1 至 R8。

**A1 实测。** `common/gametest/RightPodGameTest.java#rightPodOnRegular` 和 `common/gametest/RightPodGameTest.java#rightPodOnWheels` 在实际装配中核对 32 个定位器、逐管顺序、向下拒射、长按单发、射手归属、独立装填与备弹回满。`common/gametest/MechaShotgunGameTest.java#launcherOf` 点名右臂发射器。

单人客户端中，两构型可同时使用主手和肩站。[步行构型发射画面](images/regular-right-pod/regular-launch.png)可见外倾管轴和短烟迹。轮式构型单独发射 01、02 管，驾驶中发射 03 管，补膛后[轮式构型快切画面](images/regular-right-pod/regular-wheel-tab.png)显示肩站 61 枚，主手 25 发。同刻按下与松开、切档和撤权的可靠动作留给 A3。

**A2 服务端实射。** 两构型均通过 R2。`common/gametest/RightPodGameTest.java#verifyFlight` 在物理步末按射手和弹丸身份取样。第 1 管向上离架，转移准星后继续转向地面固定点。第 2 管瞄空，目标坐标为空且保持上行。第 3 管通过实际传感器锁定约 73 格外的铁傀儡，出膛后清锁并将目标横移 6 格，弹上目标点跟随移动，铁傀儡受到伤害。余管完成轮射和补弹。源码联调基线为 MM `b8b187be2` 与 ARMS `764fa32`，叠加本节的导弹内容、手瞄命中传递、固定点判定和测试。

**服务端用例。** 以 `common/gametest/RegularFrameGameTest.java#regularFramesAssemble` 的两构型组装、`common/gametest/MechaTargetLockGameTest.java#rightArmFollowsWeaponLockAndReturnsToSight` 的主手跟瞄和 `common/gametest/M18WeaponGameTest.java#fourSlotControlGroupAndLayer2SelectionWorkOnMecha` 的槽位权限为回归入口。按[GameTest 车道指南](GameTest车道指南.md)第 4、5 节使用相对坐标并隔离其他用例的候选。

| 编号 | 场景 | 判定 |
| --- | --- | --- |
| R1 | 两构型装配、恢复、指定非首项、晚加入 | 缺省取 `fire_mode.machine_max.single`，显式指定 `fire_mode.arms_core.multi_lock` 可生效。两端顺序与第 3 节一致。错误默认键告警并取首项，运行时非法 ID 不切档。只有一台右肩站，右臂霰弹和 M18 不变 |
| R2 | 无锁命中地面 P，发射后转身。再对空发射。另测 64 格外、实际可锁的活动目标 | 第一枚追固定 P，第二枚不回头，第三枚持续取活动目标点。手瞄长度不截断有效锁 |
| R3 | 主手跟 A，肩站确认 A、B、C 后切锁 D。准备六管就绪的测试条件 | 发射机会为相对第 0、2、4、6、8、10 刻，分配 ABCABC。D 只改变新瞄准。模型管数较少时用 MM 六管夹具验证完整序列，实机验收对应前缀 |
| R4 | 同一辆测试车提供三个可锁框，其中两个属于同一子零件。确认后令一个框失效 | 三个身份分别占位并轮流分弹，HUD 各有锚点。只有失效框落到最后合法点，其他弹跟随各自部位移动 |
| R5 | 全管齐射时一管空仓、一管越角。多锁轮射期间拒射、耗尽、换装 | 全部合格管同刻各一枚。无效管不占额度和目标序号，补装后无迟发弹。逐管扣弹合计等于站级提交数 |
| R6 | 同刻短按、持续一刻后松开、重复动作包、按住开快切、失焦、切档、换人、退出战斗、断线 | 单发档在按下时打一枚。多锁档松开时只认已有目标，单锁可打满一轮。撤权零误射，跨模式松开无效。在飞弹保持原归属和目标。新操作者不继承待发任务 |
| R7 | 主手与右肩并发，单独禁用肩站，走跑、换肩、俯仰、驾驶和贴墙射击 | 肩站无主手动作串扰，库存互不影响。无合法离架方向时拒射，发射后命中归属指向实际射手 |
| R8 | 两构型快切，中文与英文客户端分别直选、滚轮跨首尾、悬停换站、斜移、收起、Esc 和松开 Tab | 三档显示与第 3 节一致，按同一完整键同步。行高稳定，连线避让菜单、准星和回放，终点对应实测管口。悬停零提交，Esc 不改档，松开 Tab 一次应用，主手选态和弹链不受肩站调档影响。按住 E 时开菜单按 R6 验证 |

**客户端验收。** 操作者与旁观者分别记录同一回合。核对主锁、额外锁、模式、已就绪管数、剩余弹量、确认序号、发射表现和真实弹道。旁观者只看获得授权的表现。至少留一组同车多部位和一组按住时失权的对照。日志按机体、站、管、轮次、提交序号和目标身份关联，不以屏幕烟迹数量统计整发。

## 6. 联调命令与完成条件

实施后在 ARMS-Core 根目录使用匹配的 MM 源码联调。分开运行检查、游戏测试和客户端。客户端测试使用本工作树自己的运行目录。

```powershell
.\gradlew --offline -ParmsUseUpstreamSources=true :Machine-Max:check check
.\gradlew --offline -ParmsUseUpstreamSources=true runGameTestServer
.\gradlew --offline -ParmsUseUpstreamSources=true runClient
```

交付记录包含两仓提交、已核实的管数和配置、R1 至 R8 结果、两构型截图或日志、未通过场景及对应复现条件。客户端挂入后检查实际生效的内容包和模组来源。整个计划不要求发布制品或调整模组、依赖版本。
