#!/usr/bin/env python3
"""Generate the two-storey site and articulated construction hoist from YAML."""
from pathlib import Path
from xml.etree import ElementTree as ET
import math
import yaml

PACKAGE = Path(__file__).resolve().parents[1]
CONFIG = yaml.safe_load((PACKAGE / 'config/two_floor.yaml').read_text())
BUILDING, LIFT = CONFIG['building'], CONFIG['elevator']


def element(parent, tag, value=None, **attributes):
    child = ET.SubElement(parent, tag, attributes)
    if value is not None:
        child.text = str(value)
    return child


def vec(*values):
    return ' '.join(f'{value:.6g}' for value in values)


def box(link, name, xyz, size, color, collision=True, layer=None, rotation=(0, 0, 0)):
    for kind in (('collision', 'visual') if collision else ('visual',)):
        shape = element(link, kind, name=name)
        element(shape, 'pose', vec(*xyz, *rotation))
        element(element(element(shape, 'geometry'), 'box'), 'size', vec(*size))
        if kind == 'visual':
            material = element(shape, 'material')
            element(material, 'ambient', vec(*color, 1))
            element(material, 'diffuse', vec(*color, 1))
            if layer is not None:
                element(element(shape, 'meta'), 'layer', layer)
        else:
            ode = element(element(element(shape, 'surface'), 'friction'), 'ode')
            element(ode, 'mu', 1)
            element(ode, 'mu2', 1)


def body(model, name, xyz, mass):
    link = element(model, 'link', name=name)
    element(link, 'pose', vec(*xyz, 0, 0, 0))
    inertia = element(link, 'inertial')
    element(inertia, 'mass', mass)
    tensor = element(inertia, 'inertia')
    for axis in ('ixx', 'iyy', 'izz'):
        element(tensor, axis, mass * 0.7)
    return link


def slide(model, name, parent, child, xyz, axis, low, high):
    joint = element(model, 'joint', name=name, type='prismatic')
    element(joint, 'parent', parent)
    element(joint, 'child', child)
    # SDF joint position is relative to its child link.
    element(joint, 'pose', vec(*xyz, 0, 0, 0))
    direction = element(joint, 'axis')
    element(direction, 'xyz', vec(*axis))
    limit = element(direction, 'limit')
    element(limit, 'lower', low)
    element(limit, 'upper', high)
    element(limit, 'effort', 30000)
    element(limit, 'velocity', 2)
    element(element(direction, 'dynamics'), 'damping', 10)


def generate():
    length, width, h, slab, wall, opening = (
        BUILDING[key] for key in ('length', 'width', 'storey', 'slab', 'wall', 'doorway'))
    open_sides = set(BUILDING['open_sides'])
    if open_sides - {'south', 'north'}:
        raise ValueError('open_sides supports south and north')
    cage_length, cage_width, cage_height, gap = (
        LIFT[key] for key in ('length', 'width', 'height', 'sill_gap'))
    edge = length / 2
    cage_x = edge + gap + cage_length / 2
    concrete = (0.60, 0.59, 0.55)
    dark = (0.42, 0.42, 0.40)
    orange = (0.94, 0.47, 0.09)
    steel = (0.21, 0.24, 0.26)
    root = ET.Element('sdf', version='1.7')
    world = element(root, 'world', name='two_floor_site')
    element(world, 'gravity', '0 0 -9.7946')
    physics = element(world, 'physics', type='ode')
    element(physics, 'max_step_size', 0.001)
    element(physics, 'real_time_update_rate', 1000)
    solver = element(element(physics, 'ode'), 'solver')
    element(solver, 'iters', 120)
    element(element(world, 'include'), 'uri', 'model://sun')
    gui = element(world, 'gui')
    camera_pose = '28 -30 19 0 0.43 2.30'
    if open_sides:
        sign = -1 if 'south' in open_sides else 1
        camera_pose = vec(13.5, sign*22, 5.3, 0, .12, -sign*1.93)
    element(element(gui, 'camera', name='site_view'), 'pose', camera_pose)

    site = element(world, 'model', name='concrete_shell')
    element(site, 'static', 'true')
    structure = element(site, 'link', name='structure')
    box(structure, 'site_grade', (0, 0, -.55), (70, 60, .3), (.51, .48, .43))
    # Open-air yard; leave a vehicle gate on the west boundary.
    for name, x, y, sx, sy in (
        ('south', 0, -24, 66, .14), ('north', 0, 18, 66, .14),
        ('east', 33, -3, .14, 42), ('west', -33, 2, .14, 32),
        ('west_return', -33, -22, .14, 4)):
        box(structure, 'yard_fence_'+name, (x,y,.60), (sx,sy,2), steel)
    for index in range(3):
        box(structure, f'slab_{index}', (0, 0, index*h-slab/2),
            (length, width, slab), concrete, layer=1 if index == 2 else None)
    clear_height = h-slab
    for index in range(2):
        floor = index + 1
        z = index*h
        for side, sign in (('south', -1), ('north', 1)):
            is_open = side in open_sides
            height = BUILDING['curb_height'] if is_open else clear_height
            name = f'{side}_curb' if is_open else f'side_{sign}'
            if floor == 1 and side == 'south':
                for end in (-1, 1):
                    box(structure, f'exit_curb_{end}', (end*(length+4)/4, -(width-wall)/2, height/2),
                        ((length-4)/2, wall, height), concrete)
            else:
                box(structure, f'f{floor}_{name}', (0, sign*(width-wall)/2, z+height/2),
                    (length, wall, height), concrete)
            # Full wall segments leave the east hoist opening clear.
            box(structure, f'f{floor}_east_{sign}', (edge-wall/2, sign*(width+opening)/4, z+clear_height/2),
                (wall, (width-opening)/2, clear_height), concrete)
        box(structure, f'f{floor}_west', (-edge+wall/2, 0, z+clear_height/2),
            (wall, width, clear_height), concrete)
        box(structure, f'f{floor}_lintel', (edge-wall/2, 0, z+2.97),
            (wall, opening, .78), concrete)
        for x in (-6, 0, 6):
            for y in (-5.5, 5.5):
                box(structure, f'f{floor}_column_{x}_{y}', (x, y, z+clear_height/2),
                    (.55, .55, clear_height), dark)
            box(structure, f'f{floor}_beam_{x}', (x, 0, z+clear_height-.18),
                (.48, width, .36), dark, layer=1 if floor == 2 else None)
        partition = (-3.5, -5.9) if floor == 1 else (2.5, 5.9)
        box(structure, f'f{floor}_partition', (*partition, z+1.4), (5.4, .2, 2.8), concrete)
        box(structure, f'f{floor}_pallet', (-8.3, -4.0+index*8.2, z+.30),
            (1.25, 1.0, .6), (.56, .37, .18))
        for number, (x, y, sx, sy, sz) in enumerate(CONFIG['concrete_blocks'][f'F{floor}'], 1):
            box(structure, f'f{floor}_concrete_block_{number}', (x, y, z+sz/2),
                (sx, sy, sz), dark)
        box(structure, f'f{floor}_landing_sill', (edge-.15, 0, z-.025), (.30, opening, .05), steel)
        for label, (x,y,_) in CONFIG['points'][f'F{floor}'].items():
            box(structure, f'f{floor}_{label}_marker', (x,y,z+.003), (.65,.65,.006),
                (.87,.68,.16) if 'landing' in label else (.31,.59,.66), collision=False)
    # Both ramps connect the -0.40 m yard to a level platform at z=0.
    run, rise, thickness = 5.0, .40, .12
    angle = math.atan2(rise, run)
    slope = math.hypot(run, rise)
    shift = thickness/2 * math.sin(angle)
    z_mid = -rise/2 - thickness/2 * math.cos(angle)
    box(structure, 'south_exit_ramp', (0, -width/2-run/2+shift, z_mid),
        (4, slope, thickness), concrete, rotation=(angle, 0, 0))
    outer = cage_x + cage_length/2
    platform_start = outer + gap
    platform_end = platform_start + 6
    box(structure, 'outdoor_waiting_platform', (platform_start+3,0,-rise/2), (6,5,rise), concrete)
    box(structure, 'outdoor_approach_ramp', (platform_end+run/2-shift,0,z_mid),
        (slope,5,thickness), concrete, rotation=(0,angle,0))
    box(structure, 'f1_building_barrier', (edge-wall/2,0,clear_height/2),
        (wall,opening,clear_height), concrete)
    # Side-mounted mast leaves the through passage clear.
    for x in (cage_x-.65,cage_x+.65):
        box(structure, f'mast_{x}', (x,3.1,4.1), (.26,.26,8.7), orange)
    for z in (.15,1.7,3.35,5,6.65,8.3):
        box(structure, f'mast_brace_{z}', (cage_x,3.1,z), (1.55,.18,.16), orange)
    panel_span = opening / 2
    door_stroke = panel_span + .06
    guard_offset = panel_span + door_stroke + .16
    for side in (-1,1):
        box(structure, f'hoist_guard_{side}', (cage_x,side*guard_offset,.58),
            (4.5,.12,1.15), steel)

    lift = element(world, 'model', name='construction_elevator_proxy')
    cage = body(lift, 'cage', (cage_x,0,0), 420)
    box(cage, 'deck', (0,0,-.08), (cage_length,cage_width,.16), steel)
    box(cage, 'roof', (0,0,cage_height), (cage_length,cage_width,.14), orange, layer=1)
    for side in (-1,1):
        box(cage, f'side_{side}', (0,side*(cage_width/2-.05),cage_height/2),
            (cage_length-.50,.1,cage_height), steel)
        box(cage, f'cap_{side}', (0,side*(cage_width/2-.05),2.51),
            (cage_length-.50,.12,.19), orange)
    slide(lift, 'hoist', 'world', 'cage', (0,0,0), (0,0,1), -.012, h+.012)
    for name, door_x, floor_z, parent in (
        ('cage',edge+gap+.11,0,'cage'), ('outer',outer-.11,0,'cage'), ('f1',platform_start+.30,0,'world'),
        ('f2',edge-.30,h,'world')):
        for side, suffix in ((-1,'left'),(1,'right')):
            link_name = f'{name}_door_{suffix}'
            door = body(lift,link_name,(door_x,side*panel_span/2,floor_z+1.24),24)
            box(door,'panel',(0,0,0),(.085,panel_span-.015,2.44),orange)
            for z in (-.69, 0, .69):
                box(door,f'bar_{z}',(-.05,0,z),(.022,panel_span-.02,.08),steel,False)
            slide(lift,link_name+'_slide',parent,link_name,(0,0,0),(0,side,0),0,door_stroke)
    plugin = element(lift, 'plugin', name='physical_elevator', filename='libtranscar_elevator.so')
    for key, value in dict(floor_height=h, cage_x=cage_x, cage_length=cage_length,
                           cage_width=cage_width, doorway=opening, door_stroke=door_stroke,
                           speed=LIFT['speed'], door_speed=LIFT['door_speed'],
                           cabin_door_x=edge+gap+.11, landing_door_x=edge-.30).items():
        element(plugin,key,value)
    # Python 3.8 on Noetic has no ElementTree.indent.
    def indent(node, level=0):
        if len(node):
            node.text = '\n'+'  '*(level+1)
            for child in node:
                indent(child,level+1)
            node[-1].tail = '\n'+'  '*level
        node.tail = '\n'+'  '*level
    indent(root)
    (PACKAGE/'worlds/two_floor.world').write_text(ET.tostring(root,encoding='unicode')+'\n')


if __name__ == '__main__':
    generate()
