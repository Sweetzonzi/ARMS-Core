"""Read-only audit for uncompressed Blockbench Bedrock projects and animation sets."""
import argparse
import json
import math
from collections import Counter
from itertools import product
from pathlib import Path

EPS = 1e-4
ZERO = (0, 0, 0)


def read(path):
    return json.loads(path.read_text(encoding='utf-8-sig'))


class Model:
    def __init__(self, path):
        data = read(path)
        self.clips = data.get('animations', [])
        self.nodes = {n['uuid']: n for n in data['elements'] + data.get('groups', [])}
        self.parent = {}
        self.groups = []
        self.cubes = {}
        self.locators = []
        self.visit(data['outliner'], None)

    def visit(self, children, parent):
        for item in children:
            if isinstance(item, dict):
                uid = item['uuid']
                node = self.nodes.setdefault(uid, item)  # Inline groups in older projects
                self.groups.append(node)
                self.visit(item['children'], node)
            else:
                uid = item
                node = self.nodes[uid]
                if node.get('type') == 'locator':
                    self.locators.append(node)
                elif node.get('type', 'cube') == 'cube':
                    self.cubes[uid] = node
            if uid in self.parent:
                raise ValueError(f'duplicate outliner entry {uid}')
            self.parent[uid] = parent

    def owner(self, node):
        return self.parent[node['uuid']] or {}

    def corners(self, cube):
        # Bedrock bind pose in Blockbench coordinates, with ZYX Euler rotations.
        inflate = cube.get('inflate', 0)
        points = list(product(*[(a - inflate, b + inflate)
                                 for a, b in zip(cube['from'], cube['to'])]))
        node = cube
        while node:
            if node.get('scale', [1, 1, 1]) != [1, 1, 1] or node.get('rescale'):
                raise ValueError(f"check scaled geometry in Blockbench: {node['name']}")
            origin = node.get('origin', ZERO)
            for axis, degrees in enumerate(node.get('rotation', ZERO)):
                if not degrees:
                    continue
                c, s = math.cos(math.radians(degrees)), math.sin(math.radians(degrees))
                i, j = (axis + 1) % 3, (axis + 2) % 3
                for k, point in enumerate(points):
                    p = list(point)
                    x, y = p[i] - origin[i], p[j] - origin[j]
                    p[i], p[j] = origin[i] + c*x - s*y, origin[j] + s*x + c*y
                    points[k] = p
            node = self.owner(node)
        return points


def compare(base, model, errors):
    missing = base.cubes.keys() - model.cubes.keys()
    if missing:
        errors.append(f'{len(missing)} baseline cube UUIDs missing, e.g. {min(missing)}')
    diffs = []
    for uid in base.cubes.keys() & model.cubes.keys():
        before = base.corners(base.cubes[uid])
        after = model.corners(model.cubes[uid])
        gap = max(math.dist(a, b) for a, b in zip(before, after))
        if gap > EPS:
            diffs.append((gap, uid))
    print(f'Bind pose: {len(base.cubes)-len(missing)} original cubes compared')
    if diffs:
        gap, uid = max(diffs)
        errors.append(f'{len(diffs)} moved cubes, max {gap:.6g} bb at {uid}')


def check_rig(m, errors):
    starts = [g for g in m.groups if g['name'].startswith('ARMS_')]
    boxes = [g for g in m.groups if g['name'].endswith('HitBox')]
    if not starts or not boxes:
        errors.append('expected ARMS_ roots and HitBox groups')
    for group in starts + boxes:
        if group.get('export') is False:
            errors.append(f"{group['name']} disabled for export")
    for g in starts:
        if math.dist(g.get('rotation', ZERO), ZERO) > EPS:
            errors.append(f"{g['name']} has a bind rotation, check for baked preview")
        if not any(m.owner(b) is g for b in boxes):
            errors.append(f"{g['name']} lacks a direct HitBox group")
    sides = {'north', 'south', 'west', 'east', 'up', 'down'}
    for box in boxes:
        cubes = [c for c in m.cubes.values() if m.owner(c) is box]
        if not cubes or m.owner(box) not in starts:
            errors.append(f"{box['name']} needs direct cubes under an ARMS_ root")
        for c in cubes:
            faces = c.get('faces', {})
            if c.get('export') is False or any(a >= b for a, b in zip(c['from'], c['to'])):
                errors.append(f"{box['name']} disabled or degenerate cube {c['uuid']}")
            if set(faces) != sides or any(f.get('texture', False) is not None or
                                          f.get('uv') != [0]*4 for f in faces.values()):
                errors.append(f"{box['name']} nonempty or missing face UV {c['uuid']}")
    loc = {l['name']: l for l in m.locators}
    joints = {n.rsplit('_', 1)[0] for n in loc if n.endswith(('_socket', '_plug'))}
    if len(starts) > 1 and not joints:
        errors.append('no socket/plug pairs found')
    plugs = set()
    for name in sorted(joints):
        a, b = loc.get(name+'_socket'), loc.get(name+'_plug')
        if not a or not b:
            errors.append(f'{name} missing socket or plug')
            continue
        child = m.owner(b)
        if child not in starts or not m.owner(a) or m.owner(a) is not m.owner(child):
            errors.append(f'{name} expected socket on parent and plug on ARMS_ child')
            continue
        plugs.add(child['uuid'])
        if a.get('export') is False or b.get('export') is False:
            errors.append(f'{name} locator disabled for export')
        if (math.dist(a['position'], b['position']) > EPS or
                math.dist(a.get('rotation', ZERO), b.get('rotation', ZERO)) > EPS):
            errors.append(f'{name} locator position/rotation mismatch')
    roots = [g['name'] for g in starts if g['uuid'] not in plugs]
    if len(roots) != 1:
        errors.append(f'expected one body root without plug, got {roots}')
    print(f'Rig: {len(starts)} starts, {len(boxes)} HitBox groups, {len(joints)} joint names')


def check_set(files, errors):
    clips, sources = {}, {}
    for path in files:
        for name, clip in read(path)['animations'].items():
            if name in sources:
                errors.append(f'duplicate clip {name}: {sources[name]} and {path}')
            sources[name] = path
            clips[name] = clip
    print(f'Set: {len(files)} files, {len(clips)} clip names')
    return clips


def rotation_keys(track):
    fields = ('time', 'data_points', 'interpolation', 'bezier_left_time', 'bezier_left_value',
              'bezier_right_time', 'bezier_right_value')
    return sorted(({f: key.get(f) for f in fields} for key in track.get('keyframes', [])
                   if key['channel'] == 'rotation'), key=lambda k: k['time'])


def check_legs(data, source, errors):
    for name in ('walk', 'run'):
        if name not in data:
            errors.append(f'{source} missing {name}')
            continue
        curves = data[name]
        for side in ('Left', 'Right'):
            knee = side+'LowerLeg'
            for bone in (knee, knee+'Armor', side+'Foot'):
                if not curves.get(bone):
                    errors.append(f'{source} {name} missing rotation on {bone}')
            if curves.get(knee) != curves.get(knee+'Armor'):
                errors.append(f'{source} {name} mismatched {side} knee curves')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('model', type=Path)
    parser.add_argument('--baseline', type=Path, help='original project with matching cube UUIDs')
    parser.add_argument('--rig', action='store_true', help='check direct ARMS_ wrapper convention')
    parser.add_argument('--shared-legs', action='store_true', help='check standard dual-leg walk/run')
    parser.add_argument('--set', dest='files', nargs='+', type=Path, help='one set of animation files')
    args = parser.parse_args()
    errors = []
    try:
        m = Model(args.model)
        print(f'{args.model.name}: {len(m.groups)} groups, {len(m.cubes)} cubes, '
              f'{len(m.locators)} locators, {len(m.clips)} clips')
        for label, items in [('group', m.groups), ('locator', m.locators)]:
            for name, count in Counter(n['name'] for n in items).items():
                if count > 1:
                    errors.append(f'duplicate {label} {name} ({count})')
        if not args.rig:
            for g in m.groups:
                print(f"{m.owner(g).get('name', '/')} -> {g['name']}  {g.get('origin', ZERO)}")
            print('Clips:', ', '.join(a['name'] for a in m.clips))
        if args.rig:
            check_rig(m, errors)
        if args.baseline:
            compare(Model(args.baseline), m, errors)
        clips = check_set(args.files, errors) if args.files else {}
        if args.shared_legs:
            curves = {}
            for a in m.clips:
                name = a['name']
                if name not in ('walk', 'run'):
                    continue
                if name in curves:
                    errors.append(f'ambiguous {name} in project, check animation paths')
                curves[name] = {g['name']: rotation_keys(a['animators'].get(g['uuid'], {}))
                                for g in m.groups}
            check_legs(curves, 'project', errors)
            if args.files:
                exported = {n: {bone: tr.get('rotation') for bone, tr in a.get('bones', {}).items()}
                            for n, a in clips.items() if n in ('walk', 'run')}
                check_legs(exported, 'export', errors)
    except (OSError, ValueError, TypeError, KeyError, AttributeError, IndexError) as exc:
        parser.error(f'cannot read or unsupported project data: {exc}')
    for error in errors:
        print('ERROR:', error)
    return int(bool(errors))


if __name__ == '__main__':
    raise SystemExit(main())
