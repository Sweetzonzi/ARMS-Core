---
name: arms-ysm-adaptation
description: 将标准或近似 Yes Steve Model（YSM）的 Blockbench 人物工程适配为 ARMS-Core 机娘模型。适用于勘察骨架、划分 Part 与 SubPart、布置关节 locator 和碰撞箱、适配普通腿与轮履足的共用动画、排查绑定姿态或导出错误。纯载具内容包和角色控制器算法开发另行处理。
---

# YSM 人物适配为 ARMS-Core 机娘

先区分需求范围。只要评估时返回骨骼映射、分件表与风险。要求改造时在可回退的工程中实施并复查。模型、动画、内容包配置和游戏联调分别说明完成情况。

## 勘察与规划

1. 用 Blockbench `get_project_info` 确认活动工程、UUID、格式和保存路径。若指定端口，核实该端口的工程与当前连接一致。用 `list_outline` 和动画轨道确认实际层级。区分磁盘、内存和外部动画文件，保护未保存改动。只读勘察可直接用下方脚本。
2. 建立角色映射。对照 `AllBody`、`UpBody`、`UpperBody`、`DownBody`、`Head`、两侧 `Arm → ForeArm` 与 `Leg → LowerLeg → Foot`。这些名称是线索。检查中间控制骨、左右侧、枢轴、静态旋转、关键帧和实际几何，保留大小写及动画引用。缺骨、重名或一骨多义时先给出映射依据，无法确定的分支暂停修改。
3. 按可独立换装或损坏的单元划 Part，按独立物理运动划 SubPart。每行列出 `Part/变体 | SubPart | start_bone | end_bones | HitBox | 驱动端 socket | 被驱动端 plug`。标明哪些关节靠动画驱动，哪些由独立物理机构驱动。见[切分与变体示例](references/rig.md)。

## 工程改造

- 保留源文件，默认另存工作副本。核实副本的外部动画路径，避免保存到源工程引用的文件。已有适配工程先检查同名对象和已有连接，局部修补，避免重复套层。使用 Blockbench 编辑与动画模式。Machine-Max 零件定义模式不参与 ARMS 骨架改造。
- 在编辑模式记录绑定姿态和可见几何。暂停动画并退出预览，动画第零帧也可能有屈膝角。对照原工程按 UUID 检查可见方块的世界位置与朝向，包含暂时隐藏的替换腿。批量编辑用匹配作用域的 Undo 事务。出错时撤回本次事务，保留用户的其它改动。
- **把关节动画骨和 socket 留给上级刚体。** 在该动画骨下插入同枢轴、零旋转的 `ARMS_<部位>` 组，作为下级 `start_bone`。把下级几何、碰撞箱、plug 和下游关节分支归到组内，保留原动画骨的身份与曲线。驱动端与被驱动端分别核对过滤后的骨骼范围。独立车轮等结构见示例。
- 碰撞组用 `XxxxHitBox`，按实际轮廓拟合少量方块。保持导出，隐藏仅供编辑。按 UUID 清空六面 UV 与贴图，检查导出 `uv: {}`。不要清空视觉方块。正面、侧面和屈膝时检查覆盖，避免把装饰轮廓当作承重几何。
- 需要复用 YSM、适配不同腿型或处理同名片段时读[动画与验收](references/animation.md)。

## 只读检查与交付

在 ARMS-Core 根目录使用 Python 3 标准库。路径用实际工程替入。每次 `--set` 传一个动画集内的文件，独立集合分次检查。

```powershell
$check = 'skills/arms-ysm-adaptation/scripts/check_model.py'
python -X utf8 $check 'source.bbmodel'
python -X utf8 $check 'adapted.bbmodel' --rig --baseline 'source.bbmodel'
python -X utf8 $check 'adapted.bbmodel' --rig --shared-legs --set 'frame/walk.animation.json' 'frame/drive.animation.json'
```

默认输出骨架和片段清单。`--rig` 校验本技能的单工程直接套层约定，外接件单端接口、不同命名或分文件骨架可单独人工核实。`--baseline` 按 UUID 对比普通 Bedrock 方块的静态几何，`--shared-legs` 只用于示例的双腿型同曲线方案。检查范围限未压缩 JSON，动画只读取工程内嵌片段和显式提供的文件。遇到无法识别的工程格式，用 Blockbench 原生视图检查。脚本不会写模型。

保存后重读工程和实际导出。报告骨架差异、连接点对、动画冲突、未绑定轨道、验证范围和文件位置。静态检查无法证明游戏中装配正确，动画采样和实机接地分别验证。
