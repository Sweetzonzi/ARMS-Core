"""从 regular 的 Bedrock 原片生成战斗分层。显式指定输出目录，可先输出到 build 下比较。"""
import argparse
import json
import math
import re
from copy import deepcopy
from pathlib import Path


SOURCE = Path(__file__).resolve().parents[1] / "src/main/resources/spark_modules/arms_core.builtin/arms_core/animations/part/regular"
UPPER = {"UpperBody", "LeftArm", "LeftForeArm", "RightArm", "RightForeArm",
         "LeftShoulderBlade", "RightShoulderBlade", "LeftHand", "RightHand", "AllHead", "Head"}
WEAPON = {"AllGun", "GunArmorDown", "GunConnectingRod"}


def matrix(rotation):
    # Bedrock 导出的 X、Y 反号，Blockbench 在模型空间以 ZYX 合成。
    x, y, z = map(math.radians, rotation)
    a, b, c = math.cos(x), math.cos(y), math.cos(z)
    s, t, u = -math.sin(x), -math.sin(y), math.sin(z)
    return [(c*b, c*t*s-u*a, c*t*a+u*s), (u*b, u*t*s+c*a, u*t*a-c*s), (-t, b*s, b*a)]


def angles(m):
    r = [-math.atan2(m[2][1], m[2][2]), math.asin(max(-1, min(1, m[2][0]))),
         math.atan2(m[1][0], m[0][0])]
    return [round(math.degrees(v), 5) or 0 for v in r]


def product(a, b):
    return [[sum(i*j for i, j in zip(row, col)) for col in zip(*b)] for row in a]


def upper(clip, firing=False):
    # 上半身在不同底盘上共用。把原片的转体烘到胸部，不接管腿、根位移或武器展开。
    src = clip["bones"]
    bones = {k: v for k, v in src.items() if k in UPPER or (firing and k in WEAPON)}
    bones["UpBody"] = {"rotation": [0, 0, 0]}
    bones["UpperBody"] = {"rotation": {
        t: angles(product(matrix(src["AllBody"]["rotation"][t]), matrix(r)))
        for t, r in src["UpperBody"]["rotation"].items()
    }}
    return {"loop": not firing, "animation_length": clip["animation_length"], "bones": bones}


def first_pose(clip):
    result = {}
    for name, bone in clip["bones"].items():
        if name in WEAPON:
            continue
        value = bone["rotation"]
        result[name] = {"rotation": value["0.0"] if isinstance(value, dict) else value}
    return {"loop": "hold_on_last_frame", "animation_length": 1, "bones": result}


def retract(clip):
    length = clip["animation_length"]
    def reverse(channel):
        if isinstance(channel, list):
            return channel
        return {str(round(length - float(t), 5)): value for t, value in reversed(channel.items())}
    return {"loop": False, "animation_length": length, "bones": {
        k: {ch: reverse(value) for ch, value in bone.items()} for k, bone in clip["bones"].items()
    }}


def movement(clip, lean=None):
    src = clip["bones"]
    bones = {k: deepcopy(v) for k, v in src.items()
             if k in {"Root", "AllBody", "DownBody", "LeftHorn", "RightHorn"}
             or k.startswith("maowei") or "Leg" in k or "Foot" in k}
    if lean:
        for name in ("MAllBody", "MUpBody", "DownBody"):
            bones[name] = lean["bones"][name]
        if lean is not clip:
            # 原 walk_gun 与现在的 run 同档，run_gun 与 sprint 同档。只取压弯增量，保留美术的屈腿角。
            assert clip["animation_length"] == lean["animation_length"]
            for name in ("LeftLeg", "RightLeg", "LeftLowerLegArmor", "RightLowerLegArmor"):
                for time, rotation in bones[name]["rotation"].items():
                    x = lean["bones"][name]["rotation"][time][0]
                    if isinstance(x, str):
                        offset = re.fullmatch(r"-?[\d.]+( [+-] [\d.]+ \* arms\.drive_lean / 45)", x)
                        if not offset:
                            raise ValueError(f"未识别的压弯曲线 {name} {time}: {x}")
                        rotation[0] = str(rotation[0]) + offset[1]
    # 保留底盘的偏航和步相，在上身父骨抵消原片的 AllBody 转角。转向压弯独立保留。
    rotation = src.get("AllBody", {}).get("rotation")
    if isinstance(rotation, dict):
        bones["MUpperBody"] = {"rotation": {
            t: angles(list(zip(*matrix(r)))) for t, r in rotation.items()
        }}
    return {"loop": True, "animation_length": clip["animation_length"], "bones": bones}


def write(folder, name, clips):
    data = json.dumps({"format_version": "1.8.0", "animations": clips}, indent="\t", ensure_ascii=False)
    data = re.sub(r'\[\n[\t ]+([^\[\]]*?)\n[\t ]*\]', lambda m: "[" + re.sub(r'\n\t+', ' ', m[1]) + "]", data)
    (folder / (name + ".animation.json")).write_text(data + "\n", encoding="utf-8")


def main(folder):
    folder.mkdir(parents=True, exist_ok=True)
    def read(name):
        return json.loads((SOURCE / (name + ".animation.json")).read_text(encoding="utf-8"))["animations"]
    drive = read("drive")
    walk = read("walk")
    fire = upper(drive["drive_idle_gun_shoot"], firing=True)
    deploy = drive["arm_weapon_active"]
    write(folder, "combat", {
        "combat_ready": upper(drive["drive_idle_gun"]),
        "combat_hip": first_pose(fire),
        "combat_fire": fire,
        "weapon_deploy": deploy,
        "weapon_retract": retract(deploy),
    })
    write(folder, "combat_movement", {
        **{"combat_" + k: movement(walk[k]) for k in ("idle", "walk", "run", "sprint")},
        "drive_combat_idle": movement(drive["drive_idle_gun"]),
        "drive_combat_walk": movement(drive["drive_walk"], drive["drive_walk"]),
        "drive_combat_run": movement(drive["drive_walk_gun"], drive["drive_run"]),
        "drive_combat_sprint": movement(drive["drive_run_gun"], drive["drive_sprint"]),
    })


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("output", type=Path)
    main(parser.parse_args().output)
