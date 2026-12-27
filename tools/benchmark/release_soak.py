"""Release soak: one moving loopback player, block and entity edits, periodic saves, a clean stop (or a kill
after the last periodic save) and a restart that compares the world with the probe's ledger. Only use disposable, trusted test inputs."""
import argparse
import contextlib
import json
import math
import os
import re
import shutil
import socket
import struct
import subprocess
import sys
import tempfile
import threading
import time
from pathlib import Path
from queue import Empty, Queue

try:
    import psutil
except ImportError:
    psutil = None

if __package__:
    from . import compare
else:
    import compare

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'integration-tests'))
from client import Client

SAFE = re.compile(r'^-(XX:[+-]?[A-Za-z0-9]+(=[A-Za-z0-9]+)?|D(armoramc|Paper)\.[A-Za-z]+=[A-Za-z0-9]+)$')
# Lines that mean the server lost data or broke a subsystem. These fail the soak.
BAD = re.compile(r'Failed to save|Exception|\bERROR\]|Could not save|Couldn\'t save|Chunk file at .* is in the wrong '
                 r'location|corrupt', re.I)
# Account service lookups that fail on a host without internet access. They say nothing about the world.
OFFLINE = re.compile(r'authlib\.exceptions\.MinecraftClientException|UnknownHostException: \S+\.minecraftservices\.com')
# Lag symptoms. Reported, but they do not fail the soak by themselves.
WARN = re.compile(r'moved too quickly|Can\'t keep up', re.I)
WARMUP = 15  # seconds the player stays still after joining, while the spawn area generates
PORT = 25598
SPEED = 0.4  # blocks per client tick, 8 blocks per second


def properties(view):
    text = (ROOT / 'integration-tests/server.properties').read_text()
    # A normal seeded world: real terrain generation, lighting and natural mob spawning.
    keep = [line for line in text.splitlines()
            if not line.startswith(('level-type=', 'generator-settings=', 'generate-structures=',
                                    'view-distance=', 'simulation-distance='))]
    return '\n'.join(keep + ['generate-structures=true', f'view-distance={view}',
                             f'simulation-distance={min(view, 6)}']) + '\n'


def launch(jar, root, props, heap):
    args = ['java', '-Duser.language=en', '-Duser.country=US', '-Dterminal.jline=false', '-Dterminal.ansi=false',
            f'-Xms{heap}', f'-Xmx{heap}', '--enable-native-access=ALL-UNNAMED', *props,
            '-jar', str(jar.resolve()), '--nogui']
    server = compare.Server.__new__(compare.Server)
    env = {k: v for k, v in os.environ.items() if k not in ('JDK_JAVA_OPTIONS', 'JAVA_TOOL_OPTIONS')}
    server.proc = subprocess.Popen(args, cwd=root, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace', bufsize=1)
    server.lines = Queue()
    server.all_lines = []
    threading.Thread(target=server._read, daemon=True).start()
    return server


def spiral(seconds):
    """Positions for a square spiral around the origin, one per client tick."""
    x = z = 0.5
    leg, direction, travelled = 48, 0, 0
    steps = [(1, 0), (0, 1), (-1, 0), (0, -1)]
    for _ in range(int(seconds * 20)):
        dx, dz = steps[direction]
        x += dx * SPEED
        z += dz * SPEED
        travelled += SPEED
        if travelled >= leg - 1e-9:
            travelled = 0
            direction = (direction + 1) % 4
            if direction % 2 == 0:
                leg += 48
        yield x, z


def records(lines, key):
    return [json.loads(line.split(key, 1)[1]) for line in lines if key in line]


def bad_lines(lines):
    return [line for line in lines if BAD.search(line) and not OFFLINE.search(line)]


def warn_lines(lines):
    return [line for line in lines if WARN.search(line) and not BAD.search(line)]


def drain(server):
    """Move pending log lines into all_lines without blocking."""
    while not server.lines.empty():
        line = server.lines.get()
        if line is None:
            raise RuntimeError('server exited during soak')
        server.all_lines.append(line)


def load_sample(process):
    """Wall time, busy CPU seconds of the whole host and CPU seconds of the server."""
    host, own = psutil.cpu_times(), process.cpu_times()
    # Windows already counts interrupt time in system, and Linux counts guest time in user.
    return time.monotonic(), host.user + host.system + getattr(host, 'nice', 0), own.user + own.system


def host_load(samples):
    """Average cores used per interval: by the server, and by everything else on the host."""
    out = []
    for (t0, host0, own0), (t1, host1, own1) in zip(samples, samples[1:]):
        if t1 - t0 < 1:
            continue
        own = (own1 - own0) / (t1 - t0)
        out.append(dict(server=round(own, 2), other=round((host1 - host0) / (t1 - t0) - own, 2)))
    return out


def rest(server):
    """Read the log of an exited server to its end, so that errors during shutdown count too."""
    try:
        while (line := server.lines.get(timeout=10)) is not None:
            server.all_lines.append(line)
    except Empty:
        pass  # an earlier read already took the end marker


def finish(server, kill_after):
    """Stop the server normally, or kill it without a final save after the last periodic save had time to land."""
    if kill_after is None or server.proc.poll() is not None:
        server.stop()
        rest(server)
        return
    deadline = time.monotonic() + kill_after
    while time.monotonic() < deadline:
        drain(server)
        time.sleep(0.2)
    server.proc.kill()
    server.proc.wait()
    rest(server)


@contextlib.contextmanager
def workspace(keep):
    """A temporary server folder. A failed run also leaves its logs and spark reports in keep."""
    with tempfile.TemporaryDirectory(prefix='armora-soak-') as tmp:
        root = Path(tmp)
        try:
            yield root
        finally:
            if keep:
                if (root / 'logs').is_dir():
                    shutil.copytree(root / 'logs', keep / 'logs', dirs_exist_ok=True)
                for report in root.rglob('*.sparkprofile'):
                    shutil.copyfile(report, keep / report.name)


def run(jar, cache, probe, output, minutes, props, view, heap, keep, spark=False, kill_after=None):
    if output.exists():
        raise FileExistsError(output)
    if any(not SAFE.match(p) for p in props):
        raise ValueError('unexpected JVM option')
    seconds = int(minutes * 60)
    with workspace(keep) as root:
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/MCProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(view))
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text('[{"uuid":"deaea73f-02d3-37de-9848-1abaa24659e7","name":"MCTest"}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        result = dict(minutes=minutes, props=props, view=view, heap=heap)
        if kill_after is not None:
            result['killedAfterSeconds'] = kill_after
        server = launch(jar, root, props, heap)
        client = None
        rss = []
        try:
            started = time.monotonic()
            server.wait(r'Done \(', 600)
            result['startupSeconds'] = round(time.monotonic() - started, 1)
            client = Client(route=True, view=view)
            server.wait('MCTest joined')
            server.command(f'mcsoak start {seconds}')
            server.wait('SOAK_READY', 60)
            if spark:
                # Sample only ticks over 100 ms. The report is saved locally and never uploaded.
                server.command('spark profiler start --only-ticks-over 100 --interval 4')
            time.sleep(WARMUP)
            process = psutil.Process(server.proc.pid) if psutil else None
            io0 = process.io_counters() if process else None
            cpu0 = process.cpu_times() if process else None
            load = [load_sample(process)] if process else []
            begin = time.monotonic()
            done = False
            for n, (x, z) in enumerate(spiral(seconds + 60)):
                # Pace by wall clock, one position per 50 ms, so a slow server is not flooded.
                delay = begin + n * 0.05 - time.monotonic()
                if delay > 0:
                    time.sleep(delay)
                client.send(30, struct.pack('>dddB', x, 120, z, 0))
                client.send(13)
                if n % 1200 == 0 and process:
                    rss.append(process.memory_info().rss)
                    load.append(load_sample(process))
                if n % 20 == 0:
                    drain(server)
                    if any('SOAK_DONE ' in line for line in server.all_lines[-50:]):
                        done = True
                        break
            if not done:
                server.wait('SOAK_DONE ', 300)
            if process:
                io, cpu = process.io_counters(), process.cpu_times()
                result.update(ioReadBytes=io.read_bytes - io0.read_bytes, ioWriteBytes=io.write_bytes - io0.write_bytes,
                              cpuSeconds=round(cpu.user + cpu.system - cpu0.user - cpu0.system, 2),
                              hostLoad=host_load(load), rss=rss, peakRss=max(rss + [process.memory_info().rss]))
            result.update(chunksReceived=client.chunks, teleports=client.teleports)
            if spark:
                server.command('spark profiler stop --save-to-file')
                result['sparkReport'] = server.wait(r'(?i)saved .*\.sparkprofile|sparkprofile', 300)
            client.close()
            client = None
            server.wait('MCTest left', 60)
        except Exception:
            print('\n'.join(server.all_lines[-20:]), file=sys.stderr)
            raise
        finally:
            try:
                if client:
                    client.close()
            finally:
                finish(server, kill_after)
        first = server.all_lines
        result['minutesStats'] = records(first, 'SOAK_MINUTE ')
        result['stalls'] = records(first, 'SOAK_STALL ')
        result['soak'], = records(first, 'SOAK_DONE ')
        result['saveAll'] = records(first, 'SOAK_SAVEALL ')
        result['switchStatus'] = [line.split('SOAK_SPREAD ', 1)[1] for line in first if 'SOAK_SPREAD ' in line]
        result['savedGame'] = sum('Saved the game' in line for line in first)
        result['badLines'] = bad_lines(first)
        result['warnLines'] = warn_lines(first)
        result['worldBytes'] = sum(p.stat().st_size for p in (root / 'world').rglob('*') if p.is_file())
        # Restart the stopped world and compare it with the ledger written at the end of the soak.
        server = launch(jar, root, props, heap)
        try:
            started = time.monotonic()
            server.wait(r'Done \(', 600)
            result['restartSeconds'] = round(time.monotonic() - started, 1)
            started = time.monotonic()
            server.command('mcsoak verify')
            result['verified'] = server.wait('SOAK_VERIFIED ', 300).split('SOAK_VERIFIED ', 1)[1]
            result['verifySeconds'] = round(time.monotonic() - started, 1)
        except Exception:
            print('\n'.join(server.all_lines[-20:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
        result['restartBadLines'] = bad_lines(server.all_lines)
    result['sha256'] = {k: compare.jar_hash(p) for k, p in [('server', jar), ('probe', probe), ('cache', cache)]}
    with output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
    if result['badLines'] or result['restartBadLines']:
        raise SystemExit('FAIL soak: problem lines in the server log, see ' + str(output))
    print('PASS soak', json.dumps(summary(result)))


def summary(result):
    """Whole-run tick distribution and resource use."""
    soak = result['soak']
    ms = lambda ns: round(ns / 1e6, 2)
    later = result['minutesStats'][1:]
    return dict(ticks=soak['ticks'], p50=ms(soak['p50']), p99=ms(soak['p99']), max=ms(soak['max']),
                over50=soak['over50'], laterMaxP99=ms(max((m['p99'] for m in later), default=0)),
                laterMax=ms(max((m['max'] for m in later), default=0)), warnings=len(result.get('warnLines', [])),
                peakHeapMiB=round(max(m['heapUsed'] for m in result['minutesStats']) / 2**20, 1),
                peakRssMiB=round(result.get('peakRss', 0) / 2**20, 1), chunks=result['chunksReceived'],
                verified=result['verified'],
                saveAllMaxMs=ms(max((w['max'] for w in result.get('saveAll', [])), default=0)))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--minutes', type=float, default=30)
    parser.add_argument('--prop', action='append', default=[], help='-Darmoramc.x=true or -XX options. JDK_JAVA_OPTIONS is ignored')
    parser.add_argument('--view', type=int, default=8)
    parser.add_argument('--heap', default='4G')
    parser.add_argument('--keep', type=Path, help='copy the server logs and spark reports here')
    parser.add_argument('--spark', action='store_true', help='profile ticks over 100 ms with the bundled spark')
    parser.add_argument('--kill-after', type=float,
                        help='after the final save-all, wait this many seconds and kill the server instead of stopping it')
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    args = vars(parser.parse_args())
    args.pop('accept_eula')
    args['props'] = args.pop('prop')
    if not math.isfinite(args['minutes']) or args['minutes'] <= 0:
        raise SystemExit('minutes must be positive')
    if args['kill_after'] is not None and not (math.isfinite(args['kill_after']) and args['kill_after'] >= 0):
        raise SystemExit('kill-after must be a non-negative number of seconds')
    run(**args)
