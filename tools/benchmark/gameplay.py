"""Compare servers under mixed play: residents walk between animals, villagers, hoppers and redstone while explorers
fly over new terrain. Every run uses a fresh disposable world with the same seed. Only use trusted test inputs."""
import argparse
import itertools
import json
import math
import os
import random
import re
import shutil
import socket
import struct
import tempfile
import threading
import time
from functools import partial
from pathlib import Path

import compare
from release_soak import PORT, ROOT, SAFE, Client, bad_lines, drain, finish, launch, properties, records, rest
from client import offline_id

HALF, LANE, FLOOR = 28, 9, 110  # must match GameplayProbe
WALK, FLY = 0.2, 0.4  # blocks per client tick
DIRECTIONS = [(1, 0), (0, 1), (-1, 0), (0, -1)]
ASKS = 30  # questions per second from all clients together
TOTAL = 'whole process'


def resident(i, n):
    """Position after n client ticks: back and forth along a lane."""
    length = 2 * HALF - 1
    along = n * WALK % (2 * length)
    return -HALF + 0.5 + min(along, 2 * length - along), FLOOR + 1, -HALF + 2 + i * LANE + 0.5


def explorer(i, n):
    dx, dz = DIRECTIONS[i % 4]
    return 0.5 + dx * n * FLY, 280, 0.5 + dz * n * FLY


def rewind(path, n, position):
    """The latest step of a path, up to step n, that is closest to where the server put the player."""
    return min(range(n, max(-1, n - 1200), -1), key=lambda k: math.dist(path(k), position))


def ask(clients, stop):
    """Lets one client after the other ask the server something, at times that are independent of its ticks."""
    for client in itertools.cycle(clients):
        if stop.wait(random.uniform(0, 2 / ASKS)):
            return
        try:
            client.ask()
        except OSError:  # the run has ended or failed, which its main thread reports
            return


def percentile(values, p):
    values = sorted(values)
    return values[max(0, -(-len(values) * p // 100) - 1)]


def kernel_threads(pid, proc=Path('/proc'), hertz=None):
    """CPU time and time spent waiting for a CPU, in ms, per thread name. Includes the collector and compiler threads that Java
    does not report. TOTAL is the CPU time of the process with all threads that have ended. None on other systems than Linux."""
    out = {}
    for task in (proc / str(pid) / 'task').glob('*'):
        try:
            cpu, wait, _ = (task / 'schedstat').read_text().split()
            total = out.setdefault(re.sub(r'\d+', 'N', (task / 'comm').read_text().strip()), [0, 0])
        except OSError:  # the thread has just ended
            continue
        total[0] += int(cpu) / 1e6
        total[1] += int(wait) / 1e6
    if (stat := proc / str(pid) / 'stat').exists():
        user, system = stat.read_text().rsplit(')', 1)[1].split()[11:13]
        out[TOTAL] = [(int(user) + int(system)) * 1000 / (hertz or os.sysconf('SC_CLK_TCK')), 0]
    return out or None


def host_load(proc=Path('/proc'), groups=Path('/sys/fs/cgroup'), hertz=None):
    """[time in ms, CPU ms of the whole computer, CPU ms of the control group of this test], to see later whether other programs
    needed the CPUs while a tick was slow. Time that a hypervisor took away counts for the computer. None without control groups."""
    try:
        path = (proc / 'self/cgroup').read_text().rsplit('0::/', 1)[1].strip()
        own = int(re.search(r'usage_usec (\d+)', (groups / path / 'cpu.stat').read_text())[1]) / 1000
        user, nice, system, _, _, irq, softirq, steal = map(int, (proc / 'stat').read_text().split('\n', 1)[0].split()[1:9])
    except (OSError, IndexError, TypeError, ValueError):
        return None
    return [round(time.time() * 1000), (user + nice + system + irq + softirq + steal) * 1000 // (hertz or os.sysconf('SC_CLK_TCK')), round(own)]


def spent(before, after):
    if not before or not after:
        return None
    # A pool can lose a thread and its time, so a difference may not go below zero.
    rows = {name: [round(max(0, now - then), 1) for now, then in zip(times, before.get(name, [0, 0]))] for name, times in after.items()}
    return {name: row for name, row in rows.items() if any(row)}


def pauses(log):
    """[seconds since the start, ms, kind] of every stop of the server for the collector."""
    return [[float(m[1]), float(m[3]), m[2]] for m in re.finditer(r'(?m)^\[([\d.]+)s\] GC\(\d+\) Pause (.*) ([\d.]+)ms$', log)]


def summary(run):
    ms, reply = [n / 1e6 for n in run['ns']], run.get('replyMs')
    wall = sum(run['intervalNs']) / 1e9
    return dict(tps=round(len(ms) / wall, 2), mean=round(sum(ms) / len(ms), 2), p50=round(percentile(ms, 50), 2),
                p95=round(percentile(ms, 95), 2), p99=round(percentile(ms, 99), 2), max=round(max(ms), 1),
                over50=sum(n > 50 for n in ms), gcMs=run['gcMs'],
                aheadP5=percentile(run['ahead'], 5) if run['ahead'] else None,
                aheadMean=round(sum(run['ahead']) / len(run['ahead']), 2) if run['ahead'] else None,
                chunks=run['chunks'], cpuCores=round(sum(v[0] for v in run['threadCpuMs'].values()) / 1000 / wall, 2),
                mainCore=round(run['threadCpuMs'].get('Server thread', [0])[0] / 1000 / wall, 2),
                replyMean=round(sum(reply) / len(reply), 2) if reply else None, replyP99=percentile(reply, 99) if reply else None,
                entities=run['population'][-1][1], teleports=run['teleports'], flown=run.get('flown'))


def run(jar, cache, probe, residents, explorers, warmup, seconds, view, heap, jvm, jfr=None, log=None):
    names = ['MCTest%d' % i for i in range(residents + explorers)]
    with tempfile.TemporaryDirectory(prefix='armora-play-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/GameplayProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        text = re.sub(r'(?m)^max-players=.*$', 'max-players=%d' % (len(names) + 1), properties(view))
        (root / 'server.properties').write_text(text + 'allow-flight=true\ndifficulty=normal\n')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text(json.dumps([dict(uuid=str(offline_id(n)), name=n) for n in names]))
        (root / 'bukkit.yml').write_text('settings:\n  connection-throttle: -1\n')
        with socket.socket() as check:
            if os.name != 'nt':
                check.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1)
            check.bind(('127.0.0.1', PORT))
        flags = ['-XX:+UseG1GC', '-Xlog:gc:file=gc.log:uptime:filecount=0', *jvm]
        if jfr:
            flags.append('-XX:StartFlightRecording=settings=profile,dumponexit=true,filename=' + str(jfr.resolve()))
        server = launch(jar, root, flags, heap)
        clients = []
        stop = threading.Event()
        try:
            server.wait(r'Done \(', 900)
            for name in names:
                clients.append(Client(route=True, name=name, view=view))
                server.wait(name + ' joined')
            server.command(f'mcplay setup {residents} {explorers}')
            server.wait('GAMEPLAY_READY', 120)
            time.sleep(1)  # let the clients confirm the teleport before they move
            teleports = sum(c.teleports for c in clients)
            begin = time.monotonic()
            chunks = done = None
            load = []
            paths = [partial(resident, i) if i < residents else partial(explorer, i - residents) for i in range(len(clients))]
            steps = [0] * len(clients)
            seen = [c.teleports for c in clients]
            for n in range((warmup + seconds + 300) * 20):
                # Pace by wall clock, so a slow server is not spared.
                delay = begin + n * 0.05 - time.monotonic()
                if delay > 0:
                    time.sleep(delay)
                if n >= warmup * 20 and (now := host_load()):
                    load.append(now)
                if n == warmup * 20:
                    chunks = sum(c.chunks for c in clients)
                    start = steps[:]
                    threads = kernel_threads(server.proc.pid)
                    server.command(f'mcplay measure {seconds}')
                    threading.Thread(target=ask, args=(clients, stop), daemon=True).start()
                for i, client in enumerate(clients):
                    if seen[i] != client.teleports:
                        # Go on from where the server put the player, as a real client does.
                        seen[i] = client.teleports
                        steps[i] = rewind(paths[i], steps[i], client.position)
                    client.send(30, struct.pack('>dddB', *paths[i](steps[i]), i < residents))
                    client.send(13)
                    steps[i] += 1
                if n % 20 == 0:
                    drain(server)
                    if any('GAMEPLAY_DONE ' in line for line in server.all_lines[-50:]):
                        done = True
                        break
            stop.set()
            if not done:
                raise RuntimeError('measurement did not finish')
            peak, threads = compare.rss_hwm(server.proc.pid), spent(threads, kernel_threads(server.proc.pid))
            chunks = sum(c.chunks for c in clients) - chunks
            teleports = sum(c.teleports for c in clients) - teleports
            # Share of the planned flight that the server let the explorers finish.
            flown = sum(steps[residents:]) - sum(start[residents:])
            flown = round(flown / (explorers * (n - warmup * 20)), 3) if explorers else None
        except Exception:
            print('\n'.join(line[:300] for line in server.all_lines[-20:]))
            raise
        finally:
            stop.set()
            for client in clients:
                try:
                    client.close()
                except OSError:
                    pass
            try:
                finish(server, None)
            except (RuntimeError, TimeoutError):
                rest(server)  # a failed stop is when the end of the log matters most
                raise
            finally:
                if log:
                    log.write_text('\n'.join(server.all_lines) + '\n', encoding='utf-8')
        gc_log = root / 'gc.log'  # not here when the server runs on another device
        result, = records(server.all_lines, 'GAMEPLAY_DONE ')
        result.update(hostLoad=load, slow=records(server.all_lines, 'GAMEPLAY_SLOW '), chunks=chunks, teleports=teleports, flown=flown,
                      replyMs=[round(s * 1000, 2) for c in clients for s in c.replies], unanswered=sum(len(c.waiting) for c in clients),
                      peakRssMiB=peak and round(peak / 2**20), kernelThreadMs=threads, pauses=pauses(gc_log.read_text()) if gc_log.exists() else None,
                      badLines=bad_lines(server.all_lines),
                      status=[line.split('GAMEPLAY_STATUS ', 1)[1].strip() for line in server.all_lines
                              if 'GAMEPLAY_STATUS ' in line])
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('probe', type=Path)
    parser.add_argument('output', type=Path)
    parser.add_argument('--server', action='append', required=True, metavar='NAME=JAR[,JVM_FLAG...]',
                        help='run in the given order; repeat a name for more rounds')
    parser.add_argument('--residents', type=int, default=7)
    parser.add_argument('--explorers', type=int, default=3)
    parser.add_argument('--warmup', type=int, default=120)
    parser.add_argument('--seconds', type=int, default=300)
    parser.add_argument('--view', type=int, default=8)
    parser.add_argument('--heap', default='2G')
    parser.add_argument('--jfr', type=Path, help='record a profile of each run into this directory')
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    if args.output.exists():
        raise SystemExit('output exists')
    servers = []
    for spec in args.server:
        name, command = spec.split('=', 1)
        jar, *flags = command.split(',')
        if any(not SAFE.match(f) for f in flags):
            raise SystemExit('unexpected JVM flag')
        servers.append((name, Path(jar), flags))
    report = dict(settings={k: getattr(args, k) for k in ('residents', 'explorers', 'warmup', 'seconds', 'view', 'heap')},
                  probe=compare.jar_hash(args.probe), planned=[name for name, _, _ in servers], runs=[])
    args.output.write_text(json.dumps(report) + '\n')  # so that a crash leaves a report with missing runs
    for i, (name, jar, flags) in enumerate(servers):
        r = run(jar, args.cache, args.probe, args.residents, args.explorers, args.warmup, args.seconds, args.view,
                args.heap, flags, args.jfr and args.jfr / f'{i}-{name}.jfr', args.output.with_suffix(f'.{i}-{name}.log'))
        r.update(name=name, flags=flags, sha256=compare.jar_hash(jar), summary=summary(r))
        report['runs'].append(r)
        args.output.write_text(json.dumps(report) + '\n')
        print(name, json.dumps(r['summary']), *r['status'], 'BAD ' + r['badLines'][0][:200] if r['badLines'] else '',
              flush=True)
