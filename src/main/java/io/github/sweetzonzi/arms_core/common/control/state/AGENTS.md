# ARMS-Core 状态机设计原则

适用于逻辑图、表现图和双端同步。以下源码坐标相对 `src/main/java/io/github/sweetzonzi/arms_core/`。

## 权威与表现

服务端裁决输入许可、状态转移、冲量、伤害与计时。服务端动画可驱动关节。客户端动画只负责画面，不能施力、决定命中或反向写入权威状态。玩家、伙伴和怪物共用这条边界。

服务端发布逻辑输出，客户端将同一份快照中的姿态、步态、垂直状态、运动模式等一起写入共享变量，再推进本地表现图。客户端不重跑逻辑树。网络只补充表现确实需要且无法从快照推导的信息，避免复制输入、全部判据、动画节点、混合权重和逐步播放时间。见 `common/control/MechaControl.java#LogicStateSnapshot`、`common/control/MechaControl.java#beginPhysicsStep`。

## 区分请求、瞬时事件和持续状态

| 语义 | 权威端判据 | 表现与同步 |
| --- | --- | --- |
| 跳跃请求 | 玩家按键或 AI 意图，可能被拒绝 | 不能据此断言起跳成功 |
| 起跳事件 | `common/control/MechaCharacter.java#updateJump` 实际施加起跳冲量并返回 `true` | 需要主动起跳过渡时，同步一次成功事件。自然跌落不发。起跳片段可持续播放，无需为它设置定时逻辑节点 |
| 跳跃助推 | `common/control/state/domain/Vertical.java#JUMP_BOOST` 表示持续助推窗口 | 同步当前垂直状态。短按可使整个助推窗口落在两次采样之间，不能靠进入助推来识别每次起跳 |
| 闪避 | `common/control/state/domain/Gait.java#DODGE` 有持续时间，进入时施加一次冲量 | 同步闪避状态，方向按需补充。服务端独立维护无敌窗口，见 `common/control/MechaCharacter.java#updateInvulnerability` |
| 着地 | 服务端结合支撑、腾空经历和相对落速判定 | 普通过渡可由空中转地面推导。需要区分冲击时补充有效落地信息。影响操作许可的硬直归逻辑层，收腿片段归表现层 |

通用起跳和落地语义跨 WALK、DRIVE 保持。模式决定支撑查询和选片。空中切换模式不能凭空产生起跳或落地。

## 事件交付与自愈

- 需要跨采样保留的事件由物理线程暂存至主线程取走。单个物理步的布尔值可能在发包前消失。按发生顺序消费，同一动作只触发一次。仅在需要区分重入或判断时效时携带发生时刻。
- 客户端按位姿的呈现时刻解释动作。首次跟踪或资源就绪时，从当前快照直接进入合法姿态。跳过已过期的瞬时动作，禁止补播历史起跳或将落地后的机体拉回空中。
- 持续表现每次推进都要检查当前逻辑状态。允许遗漏短过渡或有少量相位差。即使权威状态保持不变，错误节点也要能回到正确的持续动作，不能依赖下一次事件或网络更新。
- 过渡可被着地、再次起跳、骑乘或死亡等打断。缺片、动画结束回调缺失时要有退出路径。结束时按当前步态选片。选片入口见 `common/control/presentation/MechaPresentationGraphs.java#stand` 和 `common/control/presentation/MechaPresentationGraphs.java#air`。

## 现有实现与验证

`common/control/DriveMotion.java#advance` 维护 DRIVE 专用阶段。协议 `arms_core:9` 通过 `common/ArmsCore.java#DATA_DRIVE_PHASE` 和 `common/ArmsCore.java#DATA_DRIVE_PHASE_TIME` 下发阶段和时间。通用起跳事件是设计目标，当前协议没有单独下发该事件。修改字段表时遵守根指南的协议版本约定。

修改相关逻辑时，用短按跳跃、起跳被拒、自然跌落和空中切换模式验证事件来源。表现图测试应覆盖漏过中间状态、重复读取同一快照、中途加入、落地打断起跳以及错误节点在固定快照下恢复。
