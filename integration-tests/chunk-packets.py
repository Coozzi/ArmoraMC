"""Build chunk packets on two server JARs and compare them, on disposable servers without players.

With anti-xray the server hides ores in the packets on other threads: they read the palettes and the blocks of live chunks while
the server goes on changing them. A plugin builds the packets of a square of chunks as for a player and reads them back like a
client. Every block must be the real one, or one that the settings show instead of it, also while blocks change. Without
anti-xray and with engine mode 1 the packets of both servers must be equal byte by byte; the modes 2 and 3 use random numbers.
The first start generates the chunks with the blocks of anti-xray in their palettes, the other starts read them from disk."""
import argparse
import re
import shutil
import socket
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / 'tools/benchmark'), str(ROOT / 'integration-tests')]
from generation import wait_generated  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch, properties  # noqa: E402

MODES = (1, 2, 3, 0)  # 0 is without anti-xray
WORLDS = ((0, 0), (0, 0), (80, 0))  # the End at its outer islands
HIDDEN = ('coal_ore', 'copper_ore', 'iron_ore', 'gold_ore', 'diamond_ore', 'redstone_ore', 'lapis_ore', 'deepslate_coal_ore', 'deepslate_copper_ore',
          'deepslate_iron_ore', 'deepslate_gold_ore', 'deepslate_diamond_ore', 'deepslate_redstone_ore', 'deepslate_lapis_ore', 'clay', 'chest',
          'nether_quartz_ore', 'nether_gold_ore', 'ancient_debris', 'chorus_plant')
REPLACED = ('stone', 'deepslate', 'netherrack', 'end_stone')


def settings(mode):
    text = 'chunks:\n  auto-save-interval: 0\n  min-chunk-unload-count: 0\n  min-chunk-unload-fraction: 0.0\n'
    if mode:
        lists = ''.join(f'    {key}:\n' + ''.join(f'    - minecraft:{name}\n' for name in names) for key, names in (('hidden-blocks', HIDDEN), ('replacement-blocks', REPLACED)))
        text += f'anticheat:\n  anti-xray:\n    enabled: true\n    engine-mode: {mode}\n    max-block-height: 320\n{lists}'
    return text


def run(jar, args):
    results, bad = {}, []
    with tempfile.TemporaryDirectory(prefix='armora-packets-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache', 'config'):
            (root / folder).mkdir()
        shutil.copyfile(args.cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(args.generation_probe, root / 'plugins/GenerationProbe.jar')
        shutil.copyfile(args.probe, root / 'plugins/ChunkPacketProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'config/paper-global.yml').write_text('chunk-system:\n  worker-threads: 1\n')
        (root / 'server.properties').write_text(properties(8))
        (root / 'eula.txt').write_text('eula=true\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        for mode in MODES:
            (root / 'config/paper-world-defaults.yml').write_text(settings(mode))
            server = launch(jar, root, args.flag, args.heap)
            try:
                server.wait(r'Done \(', 900)
                server.command('gamerule minecraft:spawn_mobs false')
                for world, (x, z) in enumerate(WORLDS):
                    server.command(f'generationprobe {world} {x} {z} {2 * args.radius + 5}')
                    wait_generated(server, 900)
                    server.command(f'packetprobe {world} {x} {z} {args.radius} {args.rounds} {mode * 10 + world}')
                    line = server.wait('PACKETS_READ |Exception', 300)
                    if 'PACKETS_READ ' not in line:
                        raise RuntimeError(line)
                    text = line.split('PACKETS_READ ')[1].strip()
                    results[mode, world] = {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', text.split(' first: ')[0])} | {'line': text}
                    print(f'{jar.name} mode {mode} world {world}: {text}', flush=True)
            except Exception:
                print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
                raise
            finally:
                finish(server, None)
            bad += bad_lines(server.all_lines)
    return results, bad


def problems(old, new):
    """What is wrong with the two runs, as a list of sentences."""
    found = [f'problem line: {line}' for run in (old, new) for line in run[1]]
    for name, run in (('first', old[0]), ('second', new[0])):
        for (mode, world), now in run.items():
            if now['wrong']:
                found.append(f'{name} server, mode {mode}, world {world}: {now["line"]}')
            if bool(mode) != bool(now['different']):
                found.append(f'{name} server, mode {mode}, world {world}: {now["different"]} blocks were hidden')
        if not sum(now['late'] for (mode, _), now in run.items() if mode):
            found.append(f'{name} server: every packet was ready at once, so nothing ran at the same time')
    for (mode, world), a in old[0].items():
        b = new[0][mode, world]
        for key in ('blocks', 'light') + (('chunks',) if mode < 2 else ()):
            if a[key] != b[key]:
                found.append(f'mode {mode}, world {world}: other {key}: {b["line"]} instead of {a["line"]}')
    return found


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('old', 'new', 'cache', 'generation_probe', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--radius', type=int, default=3, help='chunks around the middle')
    parser.add_argument('--rounds', type=int, default=8, help='blocks change in every second round')
    parser.add_argument('--heap', default='1G')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    wrong = problems(run(args.old, args), run(args.new, args))
    print('\n'.join(['FAIL', *wrong]) if wrong else 'PASS')
    raise SystemExit(bool(wrong))
