"""Compare every shortened lookup of natural mob spawning with the original one, on a disposable loopback server.

One player visits places where the lists of mobs differ: structures with their own mobs, the Nether and the End. The server
repeats each original lookup, and the whole check of a position with equal random numbers, and counts differences. A listener
that appears while the server runs must see and be able to cancel every attempt. A second server without the comparison must
pass the same listener test, because only that one uses the results of the shortened check."""
import argparse
import re
import shutil
import socket
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch  # noqa: E402
from client import Client  # noqa: E402

NAME = 'MCTest'
# dimension, what to locate, height, distance to it. Some mobs cost extra in a soul sand valley.
PLACES = [('overworld', 'structure monument', 62, 40), ('overworld', 'structure pillager_outpost', 90, 40),
          ('overworld', 'structure swamp_hut', 80, 30), ('the_nether', 'structure fortress', 70, 40),
          ('the_nether', 'biome soul_sand_valley', 70, 0), ('the_end', None, 75, 0)]


KINDS = ('start', 'drawn', 'costs', 'structures', 'checks')


def fields(line):
    return {k: int(v) for k, v in re.findall(r'(\w+)=(\d+)', line)}


def status(server):
    server.command('spawnprobe status')
    return fields(server.wait('SPAWN_STATUS ', 60))


def visit(server, seconds):
    """[(place, counters after it)]"""
    out = [('start', status(server))]
    for dimension, place, y, away in PLACES:
        x = z = 0
        if place:
            server.command(f'execute in minecraft:{dimension} positioned 0 64 0 run locate ' + place.replace(' ', ' minecraft:'))
            x, z = map(int, re.search(r'is at \[(-?\d+), [^,]+, (-?\d+)\]', server.wait(r'is at \[', 120)).groups())
        server.command(f'execute in minecraft:{dimension} run tp {NAME} {x + away} {y} {z}')
        server.wait('Teleported ' + NAME, 60)
        time.sleep(seconds)
        out.append((f'{dimension} {place or "origin"}', status(server)))
        print(f'  {out[-1][0]}:', *(f'{k}={v}' for k, v in out[-1][1].items()), flush=True)
    return out


def listen(server, seconds):
    """(counters while a listener cancels every attempt, counters after it has gone)"""
    server.command(f'execute in minecraft:overworld run tp {NAME} 0 120 0')
    server.command('kill @e[type=!player]')
    server.command('spawnprobe cancel')
    server.wait('SPAWN_COUNT ')
    time.sleep(seconds / 2)
    server.command('spawnprobe allow')
    cancelled = fields(server.wait('SPAWN_COUNT '))
    time.sleep(seconds / 2)
    server.command('spawnprobe allow')
    return cancelled, fields(server.wait('SPAWN_COUNT '))


def run(jar, cache, probe, seconds, flags, verify):
    with tempfile.TemporaryDirectory(prefix='armora-spawn-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/SpawnProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(8) + 'allow-flight=true\ndifficulty=normal\n')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text('[{"uuid":"deaea73f-02d3-37de-9848-1abaa24659e7","name":"MCTest"}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, [f'-Darmoramc.spawnLookupsVerify={str(verify).lower()}', *flags], '2G')
        client = None
        try:
            server.wait(r'Done \(', 900)
            client = Client(route=True, name=NAME, view=8)
            server.wait(NAME + ' joined')
            server.command('gamemode creative ' + NAME)
            server.command('time set midnight')
            visited = visit(server, seconds) if verify else []
            cancelled, allowed = listen(server, seconds)
            visited.append(('the end of the run', status(server)))
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            if client:
                client.close()
            finish(server, None)
    return visited, cancelled, allowed, bad_lines(server.all_lines)


def problems(visited, cancelled, allowed, bad, least=1_000_000):
    """What is wrong with a run, as a list of sentences."""
    out = ['problem line: ' + line for line in bad]
    if early := visited[0][1].get('differences', 0):
        out.append(f'{early} differences before the first place')
    for (_, before), (place, after) in zip(visited, visited[1:]):
        if missing := [k for k in KINDS if after.get(k, 0) <= before.get(k, 0)]:
            out.append(f'{place}: never compared ' + ', '.join(missing))
        if new := after.get('differences', 0) - before.get('differences', 0):
            out.append(f'{place}: {new} differences')
    total = sum(visited[-1][1].get(k, 0) for k in KINDS)
    if len(visited) > 1 and total < least:
        out.append(f'only {total} comparisons')
    if len(visited) == 1 and total:
        out.append('the server without the comparison compared as well')
    if not cancelled['attempts'] or cancelled['spawns']:
        out.append(f'a listener added later does not control spawning: {cancelled}')
    if allowed['attempts'] or not allowed['spawns']:
        out.append(f'spawning does not go on without the listener: {allowed}')
    return out


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--seconds', type=int, default=40, help='time at each place')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    found = []
    for verify in (True, False):
        result = run(args.jar, args.cache, args.probe, args.seconds, args.flag, verify)
        print(f"  {'with' if verify else 'without'} comparison: cancelled {result[1]}, allowed {result[2]}", flush=True)
        found += [('' if verify else 'without comparison: ') + p for p in problems(*result)]
    print('\n'.join(['FAIL', *found]) if found else 'PASS')
    raise SystemExit(bool(found))
