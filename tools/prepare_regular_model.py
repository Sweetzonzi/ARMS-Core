"""从常规型的 Blockbench Bedrock 导出生成 ARMS 运行时几何，保留母工程的动画层级。"""

import argparse
import json
from pathlib import Path
import re


# 每个下游驱动只采自己 start_bone 到 socket 的局部动画。
# 保留 Blockbench 父链，检查分段骨与上级动画骨共用枢轴。
DRIVER_PARENTS = {
    "ARMS_Chest": "UpperBody",
    "ARMS_LeftUpperArm": "LeftArm",
    "ARMS_RightUpperArm": "RightArm",
    "ARMS_LeftThigh": "LeftLeg",
    "ARMS_RightThigh": "RightLeg",
}


def prepare(source: str) -> str:
    document = json.loads(source)
    geometry, = document["minecraft:geometry"]
    bones = {bone["name"]: bone for bone in geometry["bones"]}
    if len(bones) != len(geometry["bones"]) or bones["MRoot"].get("parent"):
        raise ValueError("常规型需要唯一骨骼名与顶层 MRoot")
    geometry["description"]["identifier"] = "geometry.regular"
    for name, parent in DRIVER_PARENTS.items():
        if bones[name]["parent"] != parent or bones[name]["pivot"] != bones[parent]["pivot"]:
            raise ValueError(f"请核对 {name} 与 {parent} 的层级和枢轴")

    # 保留 Blockbench 输出的紧凑 UV 与方块排版，逐项比对解析结果。
    output = re.sub(r'("identifier"\s*:\s*)"[^"]*"', r'\1"geometry.regular"', source, count=1)
    if json.loads(output) != document:
        raise ValueError("请检查 Blockbench Bedrock 导出的字段顺序")
    return output.rstrip() + "\n"


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("source", type=Path, help="Blockbench 原生导出的 .geo.json")
    parser.add_argument("output", type=Path, help="内容包 models/part/regular.json")
    args = parser.parse_args()
    if args.source.resolve() == args.output.resolve():
        parser.error("输出文件须与母工程导出文件分开")
    text = prepare(args.source.read_text(encoding="utf-8-sig"))
    args.output.write_text(text, encoding="utf-8", newline="\n")
