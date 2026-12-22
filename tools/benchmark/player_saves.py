"""Time synchronous player saves with several idle loopback clients on a disposable flat server."""
import argparse
import json
import os
import re
import shutil
import socket
import statistics
import tempfile
import time
from pathlib import Path

import compare
from release_soak import PORT, ROOT, Client, bad_lines, finish, launch, records
from client import offline_id


MODES = {'off': [], 'chunks': ['-Darmoramc.spreadSaveAll=true'],
         'players': ['-Darmoramc.spreadSaveAll=true', '-Darmoramc.spreadSaveAllPlayers=true']}


def run(jar, cache, probe, count, rounds, mode):
    """Time saves, or check file contents when rounds is zero."""
    props = MODES[mode] + ([] if rounds else ['-Darmoramc.spreadSaveAllTicks=20'])
    names = ['MCTest%d' % i for i in range(count)]
    with tempfile.TemporaryDirectory(prefix='armora-players-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/PlayerSaveProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        text = (ROOT / 'integration-tests/server.properties').read_text()
        (root / 'server.properties').write_text(re.sub(r'(?m)^max-players=.*$', 'max-players=%d' % (count + 1), text))
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text(json.dumps([dict(uuid=str(offline_id(n)), name=n) for n in names]))
        # All clients come from one address, so lift the per-address reconnect delay.
        (root / 'bukkit.yml').write_text('settings:\n  connection-throttle: -1\n')
        with socket.socket() as check:
            if os.name != 'nt':
                # Connections of the previous server may still linger. On Windows this would hide a live server.
                check.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, props, '2G')
        clients = []
        try:
            server.wait(r'Done \(', 600)
            for name in names:
                clients.append(Client(name=name))
                server.wait(name + ' joined')
            time.sleep(5)
            server.command('playersave run %d' % rounds if rounds else 'playersave check')
            while 'PLAYERSAVE_REJOIN ' in (done := server.wait(
                    'PLAYERSAVE_(DONE|CHECKED|REJOIN) ', 120 + rounds * 10)):
                clients.append(Client(name=done.split('PLAYERSAVE_REJOIN ', 1)[1].strip()))
        finally:
            for client in clients:
                try:
                    client.close()
                except OSError:
                    pass  # kicked by the check
            finish(server, None)
        if not rounds:
            steps = records(server.all_lines, 'PLAYERSAVE_STEP ')
            for step in steps:
                print(' ', 'ok  ' if step['ok'] else 'FAIL', step['step'], step['actual'], '[%(min)d, %(max)d]' % step)
            for line in server.all_lines:
                if 'PLAYERSAVE_SEEN' in line or 'PLAYERSAVE_STATUS' in line:
                    print(' ', line.split(']: ', 1)[-1])
            expected = f"PLAYERSAVE_CHECKED players={str(mode == 'players').lower()} maxTicks=20 failures=0"
            return done.rstrip().endswith(expected) and not bad_lines(server.all_lines)
        result, = records(server.all_lines, 'PLAYERSAVE_DONE ')
        if result['online'] != count or bad_lines(server.all_lines):
            raise RuntimeError('players left early or the log has errors: ' + str(bad_lines(server.all_lines)[:3]))
        files = list((root / 'world').rglob('playerdata/*.dat')) + list((root / 'world').rglob('players/data/*.dat'))
        result['playerFileBytes'] = [p.stat().st_size for p in files]
    result['mode'] = mode
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--players', default='1,8,20')
    parser.add_argument('--rounds', type=int, default=20)
    parser.add_argument('--modes', default='off,chunks,players')
    parser.add_argument('--check', action='store_true', help='check file contents instead of timing')
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    if args.output.exists():
        raise SystemExit('output exists')
    results = []
    for count in map(int, args.players.split(',')):
        for mode in args.modes.split(','):
            r = run(args.jar, args.cache, args.probe, count, 0 if args.check else args.rounds, mode)
            if args.check:
                print('PASS' if r else 'FAIL', count, 'players', mode, flush=True)
                results.append(r)
                continue
            results.append(r)
            ms = {k: [round(f(r[k]) / 1e6, 1) for f in (statistics.median, max)] for k in ('players', 'saveAll', 'worstTick')}
            print(count, 'players', mode, 'median/max ms', ms, flush=True)
    if args.check:
        raise SystemExit(0 if all(results) else 1)
    args.output.write_text(json.dumps(dict(runs=results, sha256=dict(
        server=compare.jar_hash(args.jar), probe=compare.jar_hash(args.probe)))) + '\n')
