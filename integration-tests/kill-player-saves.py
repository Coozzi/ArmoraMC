"""Kill a disposable loopback server while `spreadSaveAllPlayers` still has players waiting for their save.

Every player is saved with a level of its own. Then each gets a second one, `save-all` starts, and the process is killed a few
ticks later. Every player file must be complete and hold one of the two levels of that player. Both kinds must occur, or the kill
did not hit the request. The restarted server must load every player with the level of its file. This kills the process, not the machine, so it says nothing about a
power failure."""
import argparse
import gzip
import json
import re
import shutil
import socket
import struct
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from release_soak import PORT, bad_lines, finish, launch, rest  # noqa: E402
from client import Client, offline_id  # noqa: E402

OLD, NEW = 100, 200  # plus the number of the player, so a file with the data of another player is found
FLAGS = ['-Darmoramc.spreadSaveAll=true', '-Darmoramc.spreadSaveAllPlayers=true']


def level(path):
    """The experience level in a player file. Raises an error when the file is cut off, because gzip checks its length and sum."""
    data = gzip.decompress(path.read_bytes())
    key = b'\x03' + struct.pack('>H', 7) + b'XpLevel'
    if data.count(key) != 1:
        raise ValueError(f'{path.name}: {data.count(key)} levels')
    return struct.unpack_from('>i', data, data.index(key) + len(key))[0]


def join(server, names):
    clients = []
    for name in names:
        clients.append(Client(name=name))
        server.wait(name + ' joined')
    return clients


def leave(clients):
    for client in clients:
        try:
            client.close()
        except OSError:
            pass  # the server is gone


def run(jar, cache, players, delay):
    names = ['MCTest%d' % i for i in range(players)]
    ids = {str(offline_id(name)): name for name in names}
    with tempfile.TemporaryDirectory(prefix='armora-kill-') as tmp:
        root = Path(tmp)
        (root / 'cache').mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        text = (ROOT / 'integration-tests/server.properties').read_text()
        (root / 'server.properties').write_text(re.sub(r'(?m)^max-players=.*$', 'max-players=%d' % (players + 1), text))
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text(json.dumps([dict(uuid=i, name=n) for i, n in ids.items()]))
        (root / 'bukkit.yml').write_text('settings:\n  connection-throttle: -1\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, FLAGS, '2G')
        clients = []
        try:
            server.wait(r'Done \(', 600)
            clients = join(server, names)
            for i, name in enumerate(names):
                server.command(f'xp set {name} {OLD + i} levels')
            server.command('save-all flush')
            server.wait('Saved the game', 120)
            time.sleep(2)
            for i, name in enumerate(names):
                server.command(f'xp set {name} {NEW + i} levels')
            server.command('save-all')
            server.wait('Saved the game', 120)
            time.sleep(delay)
        finally:
            server.proc.kill()
            server.proc.wait(30)
            leave(clients)
        rest(server)
        problems = bad_lines(server.all_lines)
        files = {p.stem: p for p in root.rglob('*.dat') if p.stem in ids}
        levels = {ids[i]: level(p) for i, p in files.items()}
        saved = sum(levels.get(name) == NEW + i for i, name in enumerate(names))
        print(f'  killed with {saved} of {players} players saved by the last request')
        if any(levels.get(name) not in (OLD + i, NEW + i) for i, name in enumerate(names)):
            problems.append(f'unexpected levels: {levels}')
        if not 0 < saved < players:
            problems.append('the kill missed the request, choose another --delay')

        server = launch(jar, root, FLAGS, '2G')
        try:
            server.wait(r'Done \(', 600)
            clients = join(server, names)
            for name in names:
                server.command(f'data get entity {name} XpLevel')
                found = int(server.wait(name + ' has the following entity data: ', 30).rsplit(' ', 1)[1])
                if found != levels.get(name):
                    problems.append(f'{name} came back with level {found} instead of {levels.get(name)}')
        finally:
            leave(clients)
            finish(server, None)
        return problems + bad_lines(server.all_lines)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--players', type=int, default=20, choices=range(2, 100), metavar='2-99')
    parser.add_argument('--delay', type=float, default=0.4, help='seconds from the end of the command to the kill')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    found = run(args.jar, args.cache, args.players, args.delay)
    print('\n'.join(['FAIL', *found]) if found else 'PASS')
    raise SystemExit(bool(found))
