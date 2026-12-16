"""Mixed read/save benchmark on private Linux fixtures only."""
import argparse
from bisect import bisect_right
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

if __package__:
    from . import compare, worker_matrix, world_flush
else:
    import compare, worker_matrix, world_flush


PURPUR = '7de4b76859d6611764c250833d5f658166f8a756440c01a27904d2400cf7a1d3'
ORDER = ('purpur1', 'default1', 'parallel1', 'parallel2', 'purpur2', 'default2',
         'default3', 'parallel3', 'purpur3')
REGION = Path('dimensions/minecraft/overworld/region/r.50.50.mca')
SCHEMA = 'armoramc.mixed-storage.v1'
COLUMNS = ['saveNs', 'betweenLoadNs', 'withSaveLoadNs', 'ticksNs', 'writes',
           'maxQueueNs', 'maxWorkerNs', 'lastWorkerNs']


def percentiles(values):
    v = sorted(values)
    return {name: v[(len(v)*p-1)//100] for name, p in [('p50', 50), ('p95', 95), ('p99', 99), ('max', 100)]}


def parse(lines, tasks):
    rows, starts = [], []
    for line in lines:
        if 'MIX_ROW ' not in line:
            continue
        index, start, save, between, during, ticks = line.split('MIX_ROW ')[1].split(' ', 5)
        if int(index) != len(rows):
            raise ValueError('missing mixed sample')
        starts.append(int(start))
        rows.append([int(save), int(between), int(during), json.loads(ticks), 0, 0, 0, 0])
    if len(rows) != 240 or any(a >= b for a, b in zip(starts, starts[1:])):
        raise ValueError('expected 240 ordered commands')
    queue, work = [], []
    for line in tasks:
        sent, began, end = map(int, line.split())
        i = bisect_right(starts, sent) - 1
        if i < 0 or sent >= starts[i] + rows[i][0]:
            continue
        if not sent <= began <= end <= starts[i] + rows[i][0]:
            raise ValueError('saved-data work incomplete at command return')
        queue.append(began - sent)
        work.append(end - began)
        row = rows[i]
        row[4] += 1
        row[5] = max(row[5], began - sent)
        row[6] = max(row[6], end - began)
        row[7] = max(row[7], end - starts[i])
    if any(r[4] < 3 for r in rows):
        raise ValueError('missing saved-data task timestamps')
    return dict(rows=rows, queueNs=percentiles(queue), workerNs=percentiles(work))


def io(pid):
    fields = dict(line.split(': ') for line in Path(f'/proc/{pid}/io').read_text().splitlines())
    return {k: int(fields[k]) for k in ('read_bytes', 'write_bytes', 'rchar', 'wchar', 'cancelled_write_bytes')}


def prepare(seed, purpur):
    compare.validate_seed(seed, require_native=False, new_world=True)
    if compare.jar_hash(purpur) != PURPUR:
        raise ValueError('expected Purpur #2662 and seed without a world')
    with tempfile.TemporaryDirectory() as tmp:
        dest = Path(tmp) / 'prepare'
        shutil.copytree(seed, dest)
        server = compare.Server(purpur, dest, 'OFF', workers=1)
        try:
            server.wait(r'Done \(')
            compare.check_workers(server, 1)
            server.command('mcprobe prepare')
            server.wait('MIX_PREPARED')
        finally:
            server.stop()
        shutil.copytree(dest / 'world', seed / 'world')
        compare.validate_seed(seed, require_native=False)


def shadow_status(server):
    server.command('mcserver native status')
    line = server.wait(r'mode=\w+ kernel=\w+ eligible=', 30)
    match = re.search(r'mode=SHADOW kernel=neon eligible=\d+ calls=(\d+) nativeNs=\d+ '
                      r'fallback=0 mismatch=0 bufferBytes=\d+ readouts=([1-9]\d*)', line)
    if not match:
        raise ValueError('NEON shadow verification failed or no readout calls')
    return dict(packCalls=int(match[1]), readoutCalls=int(match[2]), fallback=0, mismatch=0)


def run(seed, purpur, armora, agent, name, output, shadow_lib=None):
    compare.validate_seed(seed, require_native=False)
    if (name not in (ORDER if shadow_lib is None else ('shadow',))
            or output.exists() or compare.jar_hash(purpur) != PURPUR
            or not (seed / 'world' / REGION).is_file()):
        raise ValueError('invalid inputs or existing output')
    mode = name[:-1] if shadow_lib is None else 'default'
    jar = purpur if mode == 'purpur' else armora
    hashes = worker_matrix.input_hashes(seed, jar)
    hashes['agent'] = compare.jar_hash(agent)
    with tempfile.TemporaryDirectory() as tmp:
        fixture = Path(tmp) / 'fixture'
        shutil.copytree(seed, fixture)
        env = None
        if shadow_lib is not None:
            hashes['library'] = compare.jar_hash(shadow_lib)
            shutil.copyfile(shadow_lib, fixture / 'libmc_native.so')
            config = fixture / 'mcserver.yml'
            config.write_text(re.sub(r'''mode:\s*["']OFF["']''', 'mode: "SHADOW"', config.read_text()))
            env = dict(os.environ, JAVA_TOOL_OPTIONS=os.environ.get('JAVA_TOOL_OPTIONS', '')
                       + ' -Darmoramc.nativeReadout=true')
        server = compare.Server(jar, fixture, 'OFF', workers=1, mixed=mode, queue_agent=agent, env=env)
        try:
            server.wait(r'Done \(')
            compare.check_workers(server, 1)
            server.command('mcprobe measure')
            server.wait('MIX_READY')
            offset = len(server.all_lines)
            pid = server.proc.pid
            initial = io(pid)
            print('ready', flush=True)
            done = server.wait('MIX_DONE ', 260)
            after = io(pid)
            peak = compare.rss_hwm(pid)
            lines = server.all_lines[offset:]
            if sum('Saved the game' in l for l in lines) != 240:
                raise ValueError('wrong command count')
            elapsed, cpu, heap, pending, drain, window = map(int, done.split('MIX_DONE ')[1].split())
            paths = [REGION] + [world_flush.marker_path(w) for w in world_flush.WORLDS]
            captured = {p: (fixture / 'world' / p).read_bytes() for p in paths}
            if shadow_lib is not None:
                verification = shadow_status(server)
            print('captured', flush=True)
        finally:
            server.stop()
        timings = parse(lines, (fixture / 'write-times.txt').read_text().splitlines())
        restored = Path(tmp) / 'restored'
        shutil.copytree(seed, restored)
        for p, data in captured.items():
            target = restored / 'world' / p
            target.parent.mkdir(exist_ok=True, parents=True)
            target.write_bytes(data)
        server = compare.Server(jar, restored, 'OFF', workers=1)
        try:
            server.wait(r'Done \(')
            server.command('mcprobe verify')
            server.wait('MIX_VERIFIED')
        finally:
            server.stop()
        result = dict(schema=SCHEMA, name=name, sha256=hashes, columns=COLUMNS, **timings,
                      elapsedNs=elapsed, windowNs=window, cpuNs=cpu, peakHeap=heap, peakRss=peak,
                      maxPending=pending, drainNs=drain, regionBytes=len(captured[REGION]),
                      io={k: after[k]-v for k, v in initial.items()}, verifiedEdits=3840, verifiedMarkers=3)
        if shadow_lib is not None:
            result.update(schema='armoramc.readout-shadow.v1', verification=verification)
        with output.open('x') as f:
            json.dump(result, f)
            f.write('\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    actions = parser.add_subparsers(required=True, dest='action')
    common = argparse.ArgumentParser(add_help=False)
    common.add_argument('seed', type=Path)
    common.add_argument('purpur', type=Path)
    actions.add_parser('prepare', parents=[common])
    sub = actions.add_parser('run', parents=[common])
    sub.add_argument('armora', type=Path)
    sub.add_argument('agent', type=Path)
    sub.add_argument('name', choices=(*ORDER, 'shadow'))
    sub.add_argument('--shadow-lib', type=Path)
    sub.add_argument('output', type=Path)
    args = vars(parser.parse_args())
    if args.pop('action') == 'prepare':
        prepare(**args)
    else:
        run(**args)


if __name__ == '__main__':
    main()
