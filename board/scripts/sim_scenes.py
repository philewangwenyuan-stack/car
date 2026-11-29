"""Spawn floors and local storage profiles for the simulator entry points."""

SCENE_FLOORS = {
    'single_floor': (1,),
    'two_floor': (1, 2),
    'hnlbzf': (3,),
}


def add_scene_arguments(parser, default_scene):
    parser.add_argument('--scene', choices=SCENE_FLOORS, default=default_scene)
    parser.add_argument('--spawn-floor', type=int,
                        help='starting floor (default: F3 for hnlbzf, F1 otherwise)')


def resolve_spawn_floor(parser, args):
    floors = SCENE_FLOORS[args.scene]
    if args.spawn_floor is None:
        return floors[0]
    if args.spawn_floor not in floors:
        parser.error(f'{args.scene} supports --spawn-floor ' + ' or '.join(map(str, floors)))
    return args.spawn_floor


def local_profile(scene):
    if scene not in SCENE_FLOORS:
        raise ValueError(f'unknown simulation scene: {scene}')
    return 'local' if scene == 'single_floor' else scene
