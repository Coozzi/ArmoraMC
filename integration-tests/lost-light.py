"""Check on a disposable loopback server that no light is lost while a light task reads a section and the server thread writes into it.

A data pack writes the same blocks into all sections of 448 chunks in a flat dimension without sky light: a light block, and around it a cube with
253 different stairs. So the light task of a section reads its blocks while the server thread adds 253 entries to its palette. All sections must
end up with the same light in the saved world, and no light task may fail. The original palettes show new blocks to other threads on ARM64 before
their entries, so light tasks fail there. x86 keeps the order of writes and cannot show this fault."""
import argparse
import collections
import json
import random
import re
import shutil
import socket
import struct
import sys
import tempfile
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch  # noqa: E402

AREAS = ((0, 0), (0, 256))  # 16 x 16 chunks each, as many as one command loads
FIRST, LAST_X, LAST_Z = 2, 15, 31  # chunks that are written, the source of the copies is in chunk 0 0
# For the test dimension, and for the normal world, because the server logs an error without settings for a flat world.
FLAT = {'biome': 'minecraft:plains', 'lakes': False, 'features': False, 'layers': [{'block': 'minecraft:bedrock', 'height': 1}],
        'structure_overrides': []}
FAILED = re.compile(r'^\S*(MissingPaletteEntryException|NullPointerException)')
LIGHT = re.compile(rb'\x07\x00\x0aBlockLight\x00\x00\x08\x00')  # a byte array with this name and 2,048 bytes


def data_pack(folder):
    pick = random.Random(1)
    stairs = [f'{kind}_stairs[facing={facing},half={half},shape={shape},waterlogged={water}]'
              for kind in ('oak', 'stone', 'brick', 'birch', 'spruce', 'andesite') for facing in ('north', 'east', 'south', 'west')
              for half in ('top', 'bottom') for shape in ('straight', 'inner_left', 'inner_right', 'outer_left', 'outer_right')
              for water in ('false', 'true')]
    near = [(x, y, z) for y in range(2, 15) for z in range(2, 15) for x in range(2, 15) if 1 < abs(x - 8) + abs(y - 8) + abs(z - 8) <= 6]
    # With air, the light and the barriers that /clone puts first, 253 more fill a palette of 8 bits.
    cube = zip(sorted(pick.sample(near, 253), key=lambda place: (place[1], place[2], place[0])), pick.sample(stairs, 253))
    dark = 'execute in race:dark '
    functions = {
        'start': [*(f'{dark}run forceload add {x} {z} {x + 255} {z + 255}' for x, z in AREAS), 'schedule function race:wait 40t'],
        'wait': [*(f'{dark}unless loaded {x + dx} 0 {z + dz} run return run schedule function race:wait 20t'
                   for x, z in AREAS for dx in (0, 128, 255) for dz in (0, 128, 255)),
                 *(f'{dark}run setblock {x} {240 + y} {z} {state} strict' for (x, y, z), state in cube),
                 f'{dark}run summon marker {FIRST * 16} 0 0 {{Tags:["race"]}}', 'schedule function race:step 40t'],
        'step': ['schedule function race:step 1t', 'execute as @e[type=marker,tag=race] at @s run function race:chunk'],
        'chunk': [*(line for y in range(0, 256, 16) for line in (
                    f'setblock ~8 {y + 8} ~8 light[level=8] strict', f'clone 2 242 2 14 254 14 ~2 {y + 2} ~2 strict masked')),
                  'tp @s ~16 ~ ~', 'execute at @s if loaded ~ ~ ~ run return 1',
                  f'tp @s {FIRST * 16} 0 ~16', 'execute at @s if loaded ~ ~ ~ run return 1',
                  'schedule clear race:step', 'kill @s', 'schedule function race:end 100t'],
        'end': ['say race finished'],
    }
    files = {f'data/race/function/{name}.mcfunction': '\n'.join(lines) + '\n' for name, lines in functions.items()}
    files['data/race/dimension/dark.json'] = json.dumps({'type': 'minecraft:the_nether', 'generator': {'type': 'minecraft:flat', 'settings': FLAT}})
    files['pack.mcmeta'] = json.dumps({'pack': {'description': 'Light tasks against new palette entries', 'min_format': 121, 'max_format': 129}})
    for name, text in files.items():
        (folder / name).parent.mkdir(parents=True, exist_ok=True)
        (folder / name).write_text(text, encoding='utf-8', newline='\n')


def saved_light(region):
    """The saved block light of every section that the data pack wrote, and how often each one is there."""
    seen = collections.Counter()
    for file in region.glob('r.*.mca'):
        at_x, at_z = (32 * int(n) for n in file.name.split('.')[1:3])
        data = file.read_bytes()
        for place in range(1024 if data else 0):
            start = int.from_bytes(data[place * 4:place * 4 + 3], 'big') * 4096
            if not start or not (FIRST <= at_x + place % 32 <= LAST_X and 0 <= at_z + place // 32 <= LAST_Z):
                continue
            size, kind = struct.unpack_from('>IB', data, start)
            if kind != 2:
                raise ValueError(f'{file.name} has a chunk with compression {kind}')
            chunk = zlib.decompress(data[start + 5:start + 4 + size])
            seen.update(chunk[found.end():found.end() + 2048] for found in LIGHT.finditer(chunk))
    return seen


def run(jar, cache, flags, heap):
    with tempfile.TemporaryDirectory(prefix='armora-lost-light-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        (root / 'cache').mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(4) + 'level-type=minecraft\\:flat\ngenerator-settings=' + json.dumps(FLAT) + '\n')
        (root / 'eula.txt').write_text('eula=true\n')
        data_pack(root / 'world/datapacks/race')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, flags, heap)
        try:
            server.wait(r'Done \(', 900)
            server.command('function race:start')
            server.wait('race finished', 300)
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
        regions = [path for path in root.rglob('region') if path.parent.name == 'dark']
        if len(regions) != 1:
            raise RuntimeError(f'expected one folder with the written chunks, found {regions}')
        light = saved_light(regions[0])
    sections, planned = sum(light.values()), 16 * (LAST_X - FIRST + 1) * (LAST_Z + 1)
    failed = sum(bool(FAILED.search(line)) for line in server.all_lines)
    different = sections - max(light.values(), default=0)
    print(f'{failed} light tasks failed, {different} of {sections} sections have other light than the rest', flush=True)
    wrong = [f'{failed} light tasks failed'] if failed else []
    wrong += [f'{different} sections have wrong light'] if different else []
    wrong += [f'{sections} sections with light instead of {planned}'] if sections != planned else []
    return wrong + ['problem line: ' + line for line in bad_lines(server.all_lines)[:5]]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--heap', default='1G')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    problems = run(args.jar, args.cache, args.flag, args.heap)
    print('\n'.join(['FAIL', *problems]) if problems else 'PASS')
    raise SystemExit(bool(problems))
