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


# regular 回身射击预览的平举姿态与上下两个端点，均为 Bedrock 导出角（度）。
# 每行依次为胸、右上臂、右小臂。末列为头部相对胸口的平视偏航。
HOLDS = {
    "combat_hip": (
        ([10.32, -37.33, -0.91], [9.9, 19.88, 10.53], [-52.61, -9.05, -0.41]),
        ([-3.18, -37.0141, 0], [-7.347, 27.703, 23.897], [-56.969, 0, 0]),
        ([-17.76, -36.81, -0.57], [-27.95, 34.66, 27.27], [-65.18, 6.15, 0.2]), 37),
    "combat_hip_left": (
        ([3.85, -50.24, 8.91], [-28.37, -3.01, 42.27], [-79.44, -44.39, -0.82]),
        ([0, -50, 0], [-44.6, 8.5, 32.8], [-83.6, -31.5, -0.8]),
        ([-2.96, -49.79, -9.08], [-54.42, 16.63, 16.66], [-87.41, -17.59, -0.8]), -32),
    "combat_hip_right": (
        ([0.67, 24.65, -9.11], [27.9, 19.79, 30.59], [-48.07, -4.84, 0.09]),
        ([0, 25, 0], [17.65, 25.1, 52.45], [-50.1, 6.49, 0.72]),
        ([-3.33, 25.42, 8.92], [11.55, 35.37, 67.34], [-57.27, 18.75, 1.26]), 44),
    "combat_hip_back": (
        ([-12.26, 55.37, -1.06], [47, 70.3, 47.29], [-23.75, 48.92, 5.98]),
        ([0, 55, 0], [39.6, 66.6, 62.4], [-40, 45, 6]),
        ([11.55, 55.39, 1.11], [18.95, 68.23, 73], [-57.93, 50.19, 6.56]), 54),
    # 从左侧跨胸，右肘留在身前，前臂由左腋下向后送出。
    "combat_hip_back_left": (
        ([-17.44, -15.44, 18.88], [-103.8, -46.34, 47.53], [-105.4, -77, 11]),
        ([-8.86, -27.07, -0.14], [-72.14, -47.82, 7.42], [-114.91, -77, 0.44]),
        ([-1.74, -13.59, -10.16], [-66.38, -48.49, 3.79], [-127.14, -48.42, -11]), -54),
    "combat_aim": (
        ([15.26, 0, 0], [-34.19632, -6.77515, 23.07828], [-34.82, -19.77, -1.49]),
        ([0, 0, 0], [-57.04102, 6.70839, 27.33022], [-34.8, -11.6, -0.8]),
        ([-16.31, 0, 0], [-72.88994, 19.68721, 17.91664], [-39.95, -3.09, -0.17]), 0),
}


def hold(clip, name):
    down, level, up, yaw = HOLDS[name]
    bones = {}
    for key, bone in clip["bones"].items():
        if key not in WEAPON:
            r = bone["rotation"]
            bones[key] = {"rotation": r["0.0"] if isinstance(r, dict) else r}
    for key, values in zip(("UpperBody", "RightArm", "RightForeArm"), zip(down, level, up)):
        bones[key]["rotation"] = dict(zip(("0.0", "1.0", "2.0"), values))
    bones["AllHead"]["rotation"] = [0, 0, 0]
    bones["Head"]["rotation"] = {"0.0": [21, yaw, 0], "1.0": [-level[0][0], yaw, 0], "2.0": [-22, yaw, 0]}
    if name == "combat_hip_back":
        bones["LeftArm"]["rotation"] = [-15, 5, -6]
        bones["LeftForeArm"]["rotation"] = [-40, 5, 0]
    elif name == "combat_hip_back_left":
        bones["LeftArm"]["rotation"] = [-22, -8, -52]
        bones["LeftForeArm"]["rotation"] = [-54, 12, -3]
    elif name == "combat_aim":
        bones["LeftArm"]["rotation"] = [-16, 8, -12]
        bones["LeftForeArm"]["rotation"] = [-56, 9, 1]
        # 胸口带动双臂和头，颈部只接剩余偏航。俯仰由同一片段的三个姿势给出。
        twist = "math.clamp(arms.aim_yaw, -55, 55)"
        for time, (x, _, z) in bones["UpperBody"]["rotation"].items():
            bones["UpperBody"]["rotation"][time] = [x, f"-{twist}", z]
            bones["Head"]["rotation"][time][1] = f"math.clamp({twist} - arms.aim_yaw, -55, 55)"
    return {"loop": "hold_on_last_frame", "animation_length": 2,
            "anim_time_update": "math.clamp(1 + arms.aim_pitch / 45, 0, 2)", "bones": bones}


def recoil(clip, deploy):
    # Spark 右乘局部旋转增量。以开火首帧为基准，机构首帧须吻合展开终点。
    bones = {}
    for key, bone in clip["bones"].items():
        for channel, frames in bone.items():
            if not isinstance(frames, dict):
                continue
            def value(frame):
                return frame["post"] if isinstance(frame, dict) else frame
            base = value(frames["0.0"])
            if key in WEAPON:
                deployed = deploy["bones"][key][channel]
                if isinstance(deployed, dict):
                    deployed = next(reversed(deployed.values()))
                assert base == value(deployed), (key, channel)
            assert base == value(next(reversed(frames.values()))), (key, channel)
            if all(value(frame) == base for frame in frames.values()):
                continue
            delta = {}
            for time, frame in frames.items():
                v = value(frame)
                if channel == "rotation":
                    offset = angles(product(list(zip(*matrix(base))), matrix(v)))
                else:
                    assert channel == "position"
                    offset = [round(x - y, 5) for x, y in zip(v, base)]
                delta[time] = dict(frame, post=offset) if isinstance(frame, dict) else offset
            bones.setdefault(key, {})[channel] = delta
    return {"loop": False, "animation_length": clip["animation_length"], "bones": bones}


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
        **{name: hold(fire, name) for name in HOLDS},
        "combat_fire": recoil(fire, deploy),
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
