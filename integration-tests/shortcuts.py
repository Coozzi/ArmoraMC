"""Compare a server with the shortcuts for touched blocks, redstone and behaviors with one without them, on a disposable
loopback server without players.

Both servers get the same work from the plugin: random circuits that change for 30 ticks each, with and without a listener for
physics events, and entities that move through random blocks. The digests of the results must be equal. With a listener they also
contain every physics event in its order. The first server, without the shortcuts, also compares every redstone lookup with the
short one at each position. The second one compares the behaviors of mobs with a brain."""
import argparse
import re
import shutil
import socket
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch  # noqa: E402

OFF = [f'-Darmoramc.{name}=true' for name in ('disableTouchedBlockShortcut', 'disableSignalPositionReuse', 'disableUnheardEventSkipping')]
ON = ['-Darmoramc.flatBehaviorLists=true']
AT_ONCE = {'signals': 100, 'touch': 500}  # in one tick
# Every entity needs its own source of chance, so that both servers can start it at the same point.
PURPUR = """world-settings:
  default:
    settings:
      entity:
        shared-random: false
"""


# An empty world, because flowing water elsewhere would add physics events in an order of its own.
WORLD = 'level-type=minecraft\\:flat\ngenerator-settings={"layers"\\:[],"biome"\\:"minecraft\\:the_void"}\n'


def fields(line):
    return {k: int(v) for k, v in re.findall(r'(\w+)=(-?\d+)', line)}


def ask(server, command, answer):
    server.command('shortcutprobe ' + command)
    line, _, first = server.wait(f'SHORTCUT_{answer} ', 300).partition(' first: ')
    return fields(line) | ({'first': first} if first else {})


def several(server, what, count, seed):
    """The answers of several calls. Each has its own tick, because a tick may not take ten seconds."""
    return [ask(server, f'{what} {AT_ONCE[what]} {seed + i}', what.upper()) for i in range(0, max(1, count // AT_ONCE[what]))]


def run(jar, cache, probe, on, args):
    with tempfile.TemporaryDirectory(prefix='armora-shortcut-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/ShortcutProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'purpur.yml').write_text(PURPUR)
        (root / 'server.properties').write_text(properties(8) + WORLD + 'difficulty=normal\npause-when-empty-seconds=-1\n')
        (root / 'eula.txt').write_text('eula=true\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, (ON if on else OFF) + args.flag, '2G')
        out = {}
        try:
            server.wait(r'Done \(', 900)
            for command in ('gamerule minecraft:random_tick_speed 0', 'gamerule minecraft:block_drops false', 'gamerule minecraft:spawn_mobs false', 'kill @e[type=!player]'):
                server.command(command)
            for row in range(-2, 3):
                ask(server, f'load {row}', 'LOADED')
            for name, listen in (('circuits', 0), ('circuits with a listener', 1), ('circuits with a cancelling listener', 2)):
                out[name] = ask(server, f'circuits {args.circuits} {args.seed + listen} {listen}', 'CIRCUITS')
            out['touch'] = several(server, 'touch', args.touch, args.seed)
            if on:
                out['brains'] = ask(server, 'brains', 'BRAINS')
            else:
                out['signals'] = several(server, 'signals', args.signals, args.seed)
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
        out['bad'] = bad_lines(server.all_lines)
    return out


def problems(off, on, control=False):
    """What is wrong with the two runs, as a list of sentences."""
    found = [f'problem line: {line}' for out in (off, on) for line in out['bad']]
    for name in [k for k in off if k.startswith('circuits')]:
        a, b = off[name], on[name]
        if a != b:
            found.append(f'{name}: {b} instead of {a}')
        if a['changes'] < 100 or (a['events'] > 1000) != ('listener' in name):
            found.append(f'{name}: this proves nothing: {a}')
    for number, (a, b) in enumerate(zip(off['touch'], on['touch'])):
        if a['digest'] != b['digest'] or a['affected'] != b['affected'] or a['harmless'] != b['harmless']:
            found.append(f'touched blocks, part {number}: {b} instead of {a}')
        if a['on'] or b['on'] == control or not a['affected'] or not a['harmless']:
            found.append(f'touched blocks, part {number}: this proves nothing: {a} {b}')
    for part in off['signals']:
        if part['on'] or part['different'] or not part['powered']:
            found.append(f'redstone lookups: {part}')
    brains = on.get('brains')
    if not control and (not brains['on'] or brains['different'] or not brains['running'] or brains['brains'] <= 30):
        found.append(f'behaviors: {brains}')
    return found


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--circuits', type=int, default=15, help='random circuits of each kind, 30 ticks each')
    parser.add_argument('--touch', type=int, default=20000, help='entities that move through random blocks')
    parser.add_argument('--signals', type=int, default=4000, help='random spaces for the redstone lookups')
    parser.add_argument('--seed', type=int, default=1)
    parser.add_argument('--control', action='store_true', help='run a second server without the shortcuts instead, to show that the test repeats itself')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    outs = []
    for on in (False, not args.control):
        out = run(args.jar, args.cache, args.probe, on, args)
        outs.append(out)
        print('with the shortcuts' if on else 'without the shortcuts')
        for name, value in out.items():
            if isinstance(value, list) and value and isinstance(value[0], dict):
                value = f'{len(value)} parts, together ' + ' '.join(f'{k}={sum(p[k] for p in value)}' for k in value[0] if isinstance(value[0][k], int) and k not in ('digest', 'on'))
            print(f'  {name}: {value}', flush=True)
    wrong = problems(*outs, args.control)
    print('\n'.join(['FAIL', *wrong]) if wrong else 'PASS')
    raise SystemExit(bool(wrong))
