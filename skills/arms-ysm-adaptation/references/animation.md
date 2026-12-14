# 动画与验收

## 选择片段

- 列出工程内嵌片段、外部文件路径、实际文件、关联控制器和骨骼轨道。核实哪个版本包含用户最新编辑。区分编辑器分隔项、没有目标骨的辅助轨道与真正的缺骨。只从用户提供或项目可用的素材中取所需动作，不搬运其它角色的全套资源。
- 内置站立图的基础名为 `idle`、`walk`、`run`，见 `common/control/presentation/MechaAnimPreset.java#createPostureStateAnimations`。行驶分支约定同一动作加 `drive_`，例如 `drive_walk` 和 `drive_run`。这套前缀是内容约定，接入时检查目标版本的状态图。保留用户指定控制器的命名和引用。先判断动作实际用途，蹬地滑行可以属于行驶模式。避免批量给共用层、无关动作加前缀。
- 目录 `animations/<类型>/<集合名>/` 在同一命名空间内共享集合键。后读入的同名片段整条覆盖。部件命中自己的片段时不会从整机拼入缺失的骨骼曲线。依据为 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/pack/modules/AnimationModule.kt#read` 和 `../Spark-Core/src/main/kotlin/cn/solarmoon/spark_core/animation/state/MultiAnimStateMachine.kt#findAnimation`。明确列出每个集合需要的片段，不假设引擎会提供 YSM 默认动画或从别的动作补片。

## 常规型的双腿型测试

以同级 YesSteveModel 工作区的 `src/main/resources/assets/ysm/builtin/default/animations/main.animation.json` 中 `animations.walk`、`animations.run` 为来源示例。先核对目标文件和实际轨道，内容包有定制版本时以选定来源为准。

1. 普通腿和轮足共用大腿、周期与姿态时，每条片段保留 `LeftLowerLeg`、`RightLowerLeg`、`LeftFoot`、`RightFoot`，把两条膝曲线完整复制给同侧 `LeftLowerLegArmor`、`RightLowerLegArmor`。轮靴脚腕固定。重复执行时先核对已有轨道，保留手调差异供作者决定。两种腿需要不同节奏时才考虑独立部件集，同时处理整机髋、膝相位配合。
2. 保留源片段的循环、时长、关键帧时间、前后值、插值和表达式。使用原生 Bedrock 导入导出或在同一坐标系内复制轨道。编辑器里的旋转数值和文件里的角度符号可能不同，按往返导出结果比较。另查 `ysm.*` 表达式、`molang` 和缺失的装饰骨，报告运行时待核对项。
3. 整机集合每个名字只出现一次。可用 `walk.animation.json` 放共用步态，`drive.animation.json` 放行驶片段。导入其它默认动作时排除同名 `walk`、`run`。修改名称要同步核对显式引用。检查导出路径，避免混入其它机体的动作。

## 动态复查

- 记录正在编辑的动画、播放头和显隐状态。在无动画的编辑姿态对照基线，切入动画后分开观察普通腿、轮足和混装。结束时恢复现场。不要把预览角度写回静态骨骼。
- 按实际采样率检查完整周期、屈膝峰值和首尾帧。记录两种膝的角度差、普通脚腕活动范围、靴壳相对小腿的旋转、轮轴到轮心距离。比较同一母工程里 socket 与 plug 的世界位置与朝向，另确认 socket 随动画发生**预期的**相对运动。两端一起挂错骨时也可能重合。
- 保存后再次读取 `.bbmodel` 和导出 JSON。核实同名覆盖、空 UV、导出标志、骨骼范围、locator 方向、动画引用及关键帧。若已接入游戏，再查站立、步行、冲刺、模式切换、受力后接地和左右混装。按实际验证范围报告结果。
