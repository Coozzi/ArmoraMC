"""Check on a disposable loopback server that an empty server pauses after pause-when-empty-seconds, and only then.

The game time must stand still during a pause, and tasks of plugins must go on. A ping must not end it, a player must.
The setting can change while the server runs. Every pause must be in the log and save the worlds, also after such a change."""
import argparse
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
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, drain, finish, launch  # noqa: E402
from client import Client, number, offline_id, string  # noqa: E402

NAME, SECONDS = 'MCTest', 5


def state(server, *setting):
    server.command(' '.join(map(str, ('pauseprobe', *setting))))
    return {k: int(v) for k, v in re.findall(r'(\w+)=(-?\d+)', server.wait('PAUSE_STATE ', 20))}


def ping():
    """The question of the server list."""
    with socket.create_connection(('127.0.0.1', PORT), timeout=10) as s:
        for data in (number(0) + number(777) + string('localhost') + struct.pack('>H', PORT) + number(1), number(0)):
            s.sendall(number(len(data)) + data)
        return bool(s.recv(4096))


class Check:
    def __init__(self, server, root):
        self.server, self.root, self.wrong, self.pauses = server, root, [], 0
        self.saved = self.saves()

    def saves(self):
        return max((f.stat().st_mtime_ns for f in self.root.rglob('level.dat')), default=0)

    def moves(self, when, paused):
        """Compares what the server says with what it does."""
        before = state(self.server)
        time.sleep(2)
        after = state(self.server)
        ticks, tasks = after['time'] - before['time'], after['ran'] - before['ran']
        print(f'{when}: says {"paused" if after["paused"] else "running"}, game time +{ticks}, task of a plugin +{tasks}', flush=True)
        if after['paused'] != paused:
            self.wrong.append(f'{when}: the server says that it is {"paused" if after["paused"] else "running"}')
        if (ticks == 0) != paused:
            self.wrong.append(f'{when}: the game time moved by {ticks} ticks')
        if tasks < 20:
            self.wrong.append(f'{when}: the task of a plugin ran only {tasks} times')

    def pause(self, when, least, most):
        """Waits for the pause. It must begin in time, be in the log once and save the worlds."""
        begin = time.monotonic()
        while not state(self.server)['paused'] and time.monotonic() - begin < most + 10:
            time.sleep(0.2)
        waited = time.monotonic() - begin
        time.sleep(1)
        drain(self.server)
        logged = sum('seconds, pausing' in line for line in self.server.all_lines)
        new, saved = logged - self.pauses, self.saves()
        print(f'{when}: paused after {waited:.1f} s, {new} new lines in the log, worlds {"saved" if saved > self.saved else "not saved"}', flush=True)
        if not least <= waited <= most:
            self.wrong.append(f'{when}: paused after {waited:.1f} s instead of {least} to {most} s')
        if new != 1:
            self.wrong.append(f'{when}: {new} lines about the pause in the log instead of one')
        if saved <= self.saved:
            self.wrong.append(f'{when}: the worlds were not saved')
        self.pauses, self.saved = logged, saved


def run(jar, cache, probe, flags, heap):
    with tempfile.TemporaryDirectory(prefix='armora-pause-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/PauseProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        text = re.sub(r'(?m)^pause-when-empty-seconds=.*\n?', '', properties(6))
        (root / 'server.properties').write_text(text + 'pause-when-empty-seconds=-1\n')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'bukkit.yml').write_text('settings:\n  connection-throttle: -1\n')
        (root / 'whitelist.json').write_text(f'[{{"uuid":"{offline_id(NAME)}","name":"{NAME}"}}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, flags, heap)
        try:
            server.wait(r'Done \(', 900)
            check = Check(server, root)
            time.sleep(SECONDS + 2)
            check.moves('empty, never pauses', False)
            state(server, SECONDS)
            check.pause('switched on', SECONDS - 1, SECONDS + 3)
            if not ping():
                check.wrong.append('no answer to a ping during the pause')
            check.moves('after a ping', True)

            client = Client(route=True, name=NAME, view=6)
            time.sleep(3)
            check.moves('with a player', False)
            client.close()
            server.wait(NAME + ' left', 30)
            check.pause('the player left', SECONDS - 1, SECONDS + 3)

            state(server, -1)
            time.sleep(1)
            check.moves('switched off during the pause', False)
            state(server, SECONDS)
            check.pause('switched on again', SECONDS - 1, SECONDS + 3)

            state(server, 600)
            time.sleep(1)
            check.moves('a longer time during the pause', False)
            state(server, SECONDS)
            check.pause('a shorter time that is over already', 0, 2)
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
        return check.wrong + ['problem line: ' + line for line in bad_lines(server.all_lines)]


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
