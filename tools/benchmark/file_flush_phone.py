"""Repeated forced writes on a fresh one-player flat world on an Android ARM64 phone over ADB.

The phone must already hold BASE/android (Termux OpenJDK 25 layout) and BASE/libraries. Each run uses a new
directory under BASE with its own world, binds only the phone's loopback and reaches the PC client through
`adb forward --no-rebind`. Files are captured over ADB before the client disconnects.
"""
import argparse
import json
from pathlib import Path
import queue
import re
import shlex
import subprocess
import threading
import time

if __package__:
    from . import file_flush as ff
    from .player_route import Client, ROOT, compare
else:
    import file_flush as ff
    from player_route import Client, ROOT, compare

BASE = '/data/local/tmp/armora-wp'
PORT = 25598
JVM = ('-Djava.io.tmpdir=$PWD -Duser.home=$PWD -XX:-UsePerfData -XX:-UseContainerSupport '
       '-XX:ActiveProcessorCount=2 -XX:+UseSerialGC -Xms64m -Xmx768m -Duser.language=en -Duser.country=US '
       '-Djava.awt.headless=true --enable-native-access=ALL-UNNAMED -Dterminal.jline=false -Dterminal.ansi=false '
       '-DPaper.WorkerThreadCount=1')
SAFE = re.compile(r'^-Darmoramc\.[A-Za-z]+=(true|false|control|observe|skip)$')


def adb(*args, check=True, **kwargs):
    return subprocess.run(['adb', *args], check=check, **kwargs)


def out(command):
    return adb('exec-out', command, stdout=subprocess.PIPE).stdout


def phone_server(run_dir, props):
    """A compare.Server whose JVM runs on the phone. Only wait, command and stop are used."""
    if any(not SAFE.match(p) for p in props):
        raise ValueError('unexpected JVM property')
    command = (f'cd {run_dir} && export JAVA_HOME={BASE}/android/lib/jvm/java-25-openjdk HOME=$PWD TMPDIR=$PWD && '
               f'export LD_LIBRARY_PATH=$JAVA_HOME/lib/server:$JAVA_HOME/lib:{BASE}/android/lib && '
               f'exec "$JAVA_HOME/bin/java" {JVM} {" ".join(props)} -jar server.jar --nogui')
    server = compare.Server.__new__(compare.Server)
    server.proc = subprocess.Popen(['adb', 'shell', '-T', command], stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                   stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace',
                                   bufsize=1)
    server.lines = queue.Queue()
    server.all_lines = []
    threading.Thread(target=server._read, daemon=True).start()
    return server


def java_pid():
    pids = out('pidof java').split()
    if len(pids) != 1:
        raise RuntimeError('expected exactly one phone JVM, found %r' % pids)
    return int(pids[0])


def proc_io(pid):
    fields = dict(line.split(': ') for line in out(f'cat /proc/{pid}/io').decode().splitlines())
    return int(fields['read_bytes']), int(fields['write_bytes'])


def rss(pid):
    return int(re.search(rb'VmRSS:\s+(\d+) kB', out(f'cat /proc/{pid}/status')).group(1)) * 1024


def stage(run_dir, jar, cache, probe):
    adb('shell', f'test ! -e {run_dir} && mkdir -p {run_dir}/plugins {run_dir}/cache && '
                 f'ln -s {BASE}/libraries {run_dir}/libraries')
    for local, remote in [(jar, 'server.jar'), (cache, 'cache/mojang_26.3.jar'), (probe, 'plugins/MCProbe.jar'),
                          (ROOT / 'deployment/mcserver.yml', 'mcserver.yml'),
                          (ROOT / 'integration-tests/server.properties', 'server.properties')]:
        adb('push', str(local), f'{run_dir}/{remote}', stdout=subprocess.DEVNULL)
    whitelist = json.dumps([dict(uuid=ff.UUID, name='MCTest')])
    adb('shell', f'echo eula=true > {run_dir}/eula.txt && echo {shlex.quote(whitelist)} > {run_dir}/whitelist.json')
    hashes = out(f'cd {run_dir} && sha256sum server.jar cache/mojang_26.3.jar plugins/MCProbe.jar').decode().split()
    expected = [compare.jar_hash(jar), compare.jar_hash(cache), compare.jar_hash(probe)]
    if hashes[0::2] != expected:
        raise ValueError('phone copies do not match local hashes')


def run(jar, cache, probe, name, props, log_path):
    run_dir = f'{BASE}/{name}'
    stage(run_dir, jar, cache, probe)
    adb('forward', '--no-rebind', f'tcp:{PORT}', f'tcp:{PORT}')
    server = phone_server(run_dir, props)
    client = None
    try:
        server.wait(r'Done \(', 600)
        compare.check_workers(server, 1)
        client = Client(route=True)
        server.wait('MCTest joined', 120)
        pid = java_pid()
        initial = proc_io(pid)
        battery = out('dumpsys battery').decode()
        server.command('mcfiles json')
        server.wait('FILE_TICKS ', 600)
        lines = server.all_lines
        samples, ticks = ff.check_window(lines)
        world = f'{run_dir}/world'
        ff.check_metadata(lambda rel: out(f'cat {world}/{rel}'))
        result = dict(samples=samples, tickNs=ticks, levels=[25, 24], **ff.world_result(lines, samples))
        if 'worldSamples' not in result:
            raise ValueError('run with -Darmoramc.trackWorldFlush=true')
        paths = out(f'cd {world} && find . -name level_overrides.dat').decode().split()
        result['worldTimes'] = ff.check_world_times(lines, {p[2:]: out(f'cat {world}/{p[2:]}') for p in paths})
        if any('IDLE_TICKETS ' in line for line in lines):
            paths = out(f'cd {world} && find . -name chunk_tickets.dat').decode().split()
            result['idleTickets'] = ff.check_forced_tickets(lines, {p[2:]: out(f'cat {world}/{p[2:]}') for p in paths})
        io = proc_io(pid)
        result.update(endRss=rss(pid), ioReadBytes=io[0] - initial[0], ioWriteBytes=io[1] - initial[1])
        window, = [line.split('JSON_WINDOW ', 1)[1] for line in lines if 'JSON_WINDOW ' in line]
        result.update(ff.player_json_metrics(ff.record(lines, 'JSON_SAMPLES '), samples,
                                             list(map(int, window.split()))))
        ff.check_player_json(*(out(f'cat {world}/players/{k}/{ff.UUID}.json') for k in ('stats', 'advancements')))
        temps = [int(m) for m in re.findall(r'temperature: (\d+)', battery + out('dumpsys battery').decode())]
        result.update(jump=125, mineStone=True, properties=props, batteryTenthsC=temps,
                      sha256=dict(server=compare.jar_hash(jar), probe=compare.jar_hash(probe),
                                  cache=compare.jar_hash(cache)))
    finally:
        try:
            if client:
                client.close()
        finally:
            try:
                server.stop()
            finally:
                adb('forward', '--remove', f'tcp:{PORT}', check=False)
                # Keep the server log of a failed run too.
                with open(log_path, 'w', encoding='utf-8') as log:
                    log.write('\n'.join(server.all_lines) + '\n')
    return result


def restart_check(name, props):
    """Restart the same disposable world and require it to load with the probe enabled."""
    run_dir = f'{BASE}/{name}'
    adb('forward', '--no-rebind', f'tcp:{PORT}', f'tcp:{PORT}')
    server = phone_server(run_dir, props)
    try:
        server.wait(r'Done \(', 600)
        client = Client(route=True)
        try:
            server.wait('MCTest joined', 120)
            server.command('mcfiles verify')
            server.wait('JSON_RELOADED', 60)
        finally:
            client.close()
    finally:
        try:
            server.stop()
        finally:
            adb('forward', '--remove', f'tcp:{PORT}', check=False)
    return True


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('server', 'cache', 'probe', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--name', required=True)
    parser.add_argument('--prop', action='append', default=[])
    parser.add_argument('--restart', action='store_true')
    parser.add_argument('--accept-eula', required=True, action='store_true')
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    started = time.time()
    result = run(args.server.resolve(), args.cache.resolve(), args.probe.resolve(), args.name, args.prop,
                 args.output.with_suffix('.log'))
    if args.restart:
        result['reloaded'] = restart_check(args.name, args.prop)
    result['wallSeconds'] = round(time.time() - started, 1)
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
