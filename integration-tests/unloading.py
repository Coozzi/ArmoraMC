"""Check on a disposable loopback server that chunks do not stay for no reason and that clients get the chunks they asked for.

Unloading: a plugin moves pigs into far chunks that are not loaded, as an arrow or a boat gets there that is faster than the chunks.
The server has to save them and let these chunks go again. Later loads, also after a restart, must find every animal exactly once,
together with the cow that was in the chunk before.
Sending: clients with different view distances join and stand still. Each must get as many chunks as from the original game."""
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
from client import Client, offline_id  # noqa: E402

NAME, SERVER_VIEW = 'MCTest', 8
VIEWS = (None, 0, 2, 4, 6, 8, 12)  # None: the client does not say it, so the server takes 2, the least
# Without settings for the flat world the server logs an error and takes these.
FLAT = ('generator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},{"block":"minecraft:dirt","height":2},'
        '{"block":"minecraft:grass_block","height":1}],"structure_overrides":["minecraft:strongholds","minecraft:villages"]}\n')
# chunk -> pigs that are moved there, one in every tick. While one is saved, the next one arrives.
FULL, EMPTY = (200, 200), [(200 + 40 * i, -300) for i in range(1, 6)]
PIGS = {FULL: 25, EMPTY[0]: 60} | {chunk: 1 for chunk in EMPTY[1:]}


def fields(line):
    return {k: int(v) for k, v in re.findall(r'(\w+)=(-?\d+)', line)}


def ask(server, what, chunk, answer):
    server.command('unloading {} {} {}'.format(what, *chunk))
    return fields(server.wait(answer + ' .*x={} z={}$'.format(*chunk), 60))


def unloaded(server, chunks, seconds):
    """Waits until the server keeps nothing for these chunks. Returns those that it still keeps."""
    end = time.monotonic() + seconds
    while (kept := [c for c in chunks if ask(server, 'look', c, 'UNLOADING_LOOK')['kept']]) and time.monotonic() < end:
        time.sleep(0.5)
    return kept


def count(server, when, wrong):
    """Every animal must be in its chunk exactly once."""
    for chunk, pigs in PIGS.items():
        found = ask(server, 'count', chunk, 'UNLOADING_COUNT')
        cows = int(chunk == FULL)
        if (found['cows'], found['pigs'], found['all'], found['different']) != (cows, pigs, cows + pigs, cows + pigs):
            wrong.append(f'{when}: chunk {chunk} should have {cows} cows and {pigs} pigs, but {found}')


def original(view):
    """How many chunks a player who stands still gets from the original game."""
    view = min(max(view or 0, 2), SERVER_VIEW)
    side = range(-view - 2, view + 3)
    return sum(max(0, abs(x) - 2) ** 2 + max(0, abs(z) - 2) ** 2 < view ** 2 for x in side for z in side)


def received(server, view):
    client = Client(route=True, name=NAME, view=view)
    try:
        last, since = -1, time.monotonic()
        while time.monotonic() - since < 3 or not client.chunks:
            if client.chunks != last:
                last, since = client.chunks, time.monotonic()
            if time.monotonic() - since > 60:
                raise TimeoutError('no chunk')
            time.sleep(0.1)
        return client.chunks
    finally:
        client.close()
        server.wait(NAME + ' left', 30)


def run(jar, cache, probe, flags, heap):
    wrong, lines = [], []
    with tempfile.TemporaryDirectory(prefix='armora-unloading-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/UnloadingProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(SERVER_VIEW) + 'level-type=minecraft\\:flat\n' + FLAT + 'gamemode=creative\nspawn-monsters=false\n')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'bukkit.yml').write_text('settings:\n  connection-throttle: -1\n')
        (root / 'whitelist.json').write_text(f'[{{"uuid":"{offline_id(NAME)}","name":"{NAME}"}}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        for start in (1, 2):
            server = launch(jar, root, flags, heap)
            try:
                server.wait(r'Done \(', 900)
                if start == 1:
                    ask(server, 'leave', FULL, 'UNLOADING_LEFT')
                    if unloaded(server, [FULL], 60):
                        raise RuntimeError('the chunk with the cow does not unload, so this proves nothing')
                    for chunk, pigs in PIGS.items():
                        server.command('unloading push {} {} {}'.format(*chunk, pigs))
                    for _ in PIGS:
                        server.wait('UNLOADING_PUSHED ', 60)
                    kept = unloaded(server, PIGS, 15)
                    print(f'{len(PIGS) - len(kept)} of {len(PIGS)} chunks unloaded', flush=True)
                    wrong += [f'chunk {c} is still kept 15 s after an animal moved there' for c in kept]
                    count(server, 'loaded again', wrong)
                    for view in VIEWS:
                        got, right = received(server, view), original(view)
                        print(f'view distance {view}: {got} chunks, {right} in the original game', flush=True)
                        if got != right:
                            wrong.append(f'a client with view distance {view} got {got} chunks instead of {right}')
                else:
                    count(server, 'after the restart', wrong)
            except Exception:
                print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
                raise
            finally:
                finish(server, None)
            lines += server.all_lines
    return wrong + ['problem line: ' + line for line in bad_lines(lines)]


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--heap', default='1G')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    problems = run(args.jar, args.cache, args.probe, args.flag, args.heap)
    print('\n'.join(['FAIL', *problems]) if problems else 'PASS')
    raise SystemExit(bool(problems))
