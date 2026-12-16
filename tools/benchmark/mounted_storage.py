"""Run one MCProbe trial on private Btrfs or an isolated ext4 autosave fixture."""
import argparse
import csv
import hashlib
import json
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

if __package__:
    from . import world_flush
    from . import compare, region_usage, worker_matrix, worker_soak, worker_summary
else:
    import world_flush
    import compare
    import region_usage
    import worker_matrix
    import worker_soak
    import worker_summary


SCHEMA = 'armoramc.mounted-storage.v1'
TRACE_SCHEMA = 'armoramc.mounted-trace.v1'
CHECKPOINT_SCHEMA = 'armoramc.checkpoint.v1'
AUTOSAVE_SCHEMA = 'armoramc.autosave.v1'
EXT4_AUTOSAVE_SCHEMA = 'armoramc.autosave-ext4.v1'
FLUSH_SCHEMA = 'armoramc.flush-phases-ext4.v1'
CHECKPOINTS = {'control': (6000, 24), 'spread': (5, 4)}
BATCH_POLICIES = ('observe', 'batch')
QUEUE_POLICIES = ('default', 'queue')
COMPRESSION_POLICIES = ('default', 'fast', 'queue')
TICKET_POLICIES = ('ticket-control', 'ticket-skip')
TICKET_MODES = (*TICKET_POLICIES, 'ticket-observe')
POLICIES = ('fixed', 'adaptive', 'tick', *BATCH_POLICIES, *COMPRESSION_POLICIES, *TICKET_MODES, *world_flush.MODES)
CODECS = {'deflate': 2, 'none': 3, 'lz4': 4}
LEVELS = ('off', 'zstd:1', 'zstd:3', 'zstd:-1', 'zstd:-2', 'zstd:-3')
PROBE_REGION = Path('dimensions/minecraft/overworld/region/r.50.50.mca')


def command(*args):
    return subprocess.check_output(args, text=True)


def check_mount(world, level):
    if not world.is_mount() or world.is_symlink() or any(world.iterdir()):
        raise ValueError('expected an empty, dedicated world mount')
    fs, root, options = command('findmnt', '-n', '-o', 'FSTYPE,FSROOT,OPTIONS', '-T', world).strip().split()
    compression = [v for v in options.split(',') if v.startswith('compress')]
    if fs != 'btrfs' or root != '/' or compression != ([] if level == 'off' else ['compress=' + level]):
        raise ValueError('unexpected filesystem or compression option')


def allocation(world):
    # Flush only the test filesystem, outside the measured tick windows.
    subprocess.run(['sync', '-f', world], check=True)
    stats = command('btrfs', 'filesystem', 'df', '--raw', world)
    rows = re.findall(r'^Data, (\w+): total=\d+, used=(\d+)$', stats, re.M)
    if len(rows) != 1 or rows[0][0] != 'single':
        raise ValueError('expected a single data profile')
    return int(rows[0][1])


def ext4_allocation(world):
    # Count only fixture files. Never sync or measure the entire shared filesystem.
    return sum(p.stat().st_blocks * 512 for p in world.rglob('*') if p.is_file() and not p.is_symlink())


def check_ext4(world):
    if (world.is_symlink() or not world.is_dir() or world.is_mount() or any(world.iterdir())
            or command('findmnt', '-n', '-o', 'FSTYPE', '-T', world).strip() != 'ext4'):
        raise ValueError('expected a new empty ext4 fixture directory')


def capture_checkpoint(world):
    # MCProbe has stopped editing. Capture only the private test region before a
    # clean server shutdown could rewrite it and conceal an incomplete checkpoint.
    path = world / PROBE_REGION
    if path.is_symlink() or not path.is_file() or not 8192 <= path.stat().st_size <= 32 << 20:
        raise ValueError('unexpected synthetic region')
    data = path.read_bytes()
    if data != path.read_bytes():
        raise ValueError('unstable checkpoint region')
    # RegionFile.close pads the last sector. An open file can end immediately
    # after its final payload. Check every occupied slot before replaying as-is.
    occupied = {0, 1}
    for pos in range(0, 4096, 4):
        slot = int.from_bytes(data[pos:pos + 4], 'big')
        if slot == 0:
            continue
        start, count = slot >> 8, slot & 255
        offset = start * 4096
        length = int.from_bytes(data[offset:offset + 4], 'big')
        sectors = range(start, start + count)
        if (not occupied.isdisjoint(sectors) or not 2 <= length <= count * 4096 - 4
                or offset + 4 + length > len(data) or data[offset + 4] not in CODECS.values()):
            raise ValueError('invalid checkpoint allocation or payload')
        occupied.update(sectors)
    if len(occupied) == 2:
        raise ValueError('empty checkpoint region')
    return data


def verify_checkpoint(seed, jar, data, markers=None):
    with tempfile.TemporaryDirectory(prefix='armora-checkpoint-') as tmp:
        copy = Path(tmp) / 'fixture'
        if seed.resolve() in copy.resolve().parents:
            raise ValueError('checkpoint copy must be outside the seed')
        shutil.copytree(seed, copy)
        target = copy / 'world' / PROBE_REGION
        target.parent.mkdir(parents=True, exist_ok=True)
        with target.open('xb') as stream:
            stream.write(data)
        if markers:
            for name, contents in markers.items():
                path = copy / 'world' / world_flush.marker_path(name)
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(contents)
        return compare.verify_reload(jar, copy, 'DEFAULT', markers=bool(markers))


def counter_deltas(before, after, policy, keys):
    pattern = policy + ' ' + ' '.join(key + r'=(\d+)' for key in keys)
    start, end = (re.fullmatch(pattern, status) for status in (before, after))
    if not start or not end:
        raise ValueError('unexpected chunk save policy')
    counts = {k: int(b) - int(a) for k, a, b in zip(keys, start.groups(), end.groups())}
    if min(counts.values()) < 0:
        raise ValueError('decreasing counters')
    return counts


def queue_counts(before, after, policy):
    keys = ('serializations', 'serializeWaitNs', 'encodes', 'encodeWaitNs', 'busy', 'streams', 'fast',
            'flushes', 'drainNs')
    # The queue status names the pressure switch. Forced level 1 leaves it off.
    c = counter_deltas(before, after, 'default' if policy == 'fast' else policy, keys)
    expected_fast = {'default': 0, 'fast': c['streams'], 'queue': c['busy']}
    if (not all(c[k] for k in ('serializations', 'encodes', 'streams', 'flushes'))
            or c['fast'] > c['streams'] or c['busy'] > c['encodes']
            or c['fast'] != expected_fast[policy]):
        raise ValueError('invalid compression queue counters')
    return c


def batch_counts(before, after, policy):
    keys = ('snapshots', 'repeats', 'recent', 'delayed', 'encodes', 'writes')
    counts = counter_deltas(before, after, policy, keys)
    if (counts['repeats'] > counts['snapshots']
            or not all(counts[k] for k in ('snapshots', 'encodes', 'writes'))
            or counts['delayed'] != (counts['recent'] if policy == 'batch' else 0)):
        raise ValueError('invalid chunk save counters')
    return counts


def ticket_counts(before, after, mode, minimum=1):
    keys = ('identical', 'skipped', 'written', 'failed', 'compareNs', 'writeNs')
    c = counter_deltas(before, after, mode, keys)
    if (c['failed'] or c['written'] + c['skipped'] < minimum
            or c['identical'] > c['written'] + c['skipped']
            or c['skipped'] != (c['identical'] if mode == 'skip' else 0)
            or (mode == 'control' and (c['identical'] or c['compareNs']))
            or (mode != 'control' and not (c['identical'] and c['compareNs']))
            or (c['written'] > 0) != (c['writeNs'] > 0)):
        raise ValueError('invalid ticket write counters')
    return c


def autosave_counts(sample, policy):
    if policy in world_flush.MODES:
        return world_flush.counts(sample, policy)
    before, after = sample['autosave']
    if policy in TICKET_MODES:
        return ticket_counts(before, after, policy.removeprefix('ticket-'), 36 * len(sample['windows']))
    if policy in COMPRESSION_POLICIES:
        return queue_counts(before, after, policy)
    if policy in BATCH_POLICIES:
        return batch_counts(before, after, policy)
    if policy == 'fixed' and before == after == 'OFF':
        return {}
    if policy == 'tick':
        keys = ('windows', 'deferred', 'catchup', 'scans', 'saves', 'overruns', 'peakDelay', 'workNs')
    else:
        keys = ('decisions', 'limited', 'catchup', 'tickBusy', 'ioBusy', 'cpuBusy', 'peakTasks', 'peakDelay', 'cap')
    pattern = ' '.join(k + r'=(\d+)' for k in keys)
    start, end = (re.fullmatch(pattern, status) for status in (before, after))
    if policy not in ('adaptive', 'tick') or not start or not end:
        raise ValueError('unexpected autosave mode')
    a, b = (dict(zip(keys, map(int, match.groups()))) for match in (start, end))
    if policy == 'tick':
        delta = {key: b[key] - a[key] for key in keys if key != 'peakDelay'}
        if (any(b[k] < a[k] for k in keys) or delta['windows'] == 0 or delta['workNs'] == 0
                or delta['saves'] == 0 or delta['saves'] > delta['scans']
                or delta['overruns'] > delta['windows'] or delta['catchup'] > delta['scans']
                or (delta['catchup'] and b['peakDelay'] < 20)):
            raise ValueError('invalid tick budget counters')
        return dict(delta, peakDelaySinceBoot=b['peakDelay'])
    delta = {key: b[key] - a[key] for key in keys[:-3]}
    if (delta['decisions'] <= 0 or any(v < 0 or v > delta['decisions'] for v in delta.values())
            or delta['limited'] + delta['catchup'] > delta['decisions']
            or not 1 <= b['cap'] <= CHECKPOINTS['spread'][1]
            or any(b[k] < a[k] for k in ('peakTasks', 'peakDelay'))):
        raise ValueError('invalid autosave counters')
    return delta


def run(seed, jar, fixture, codec, level, windows, *, trace=False, checkpoint=None, autosave=None, ext4=False,
        flush_agent=None):
    if flush_agent is not None and (not ext4 or autosave != 'default'):
        raise ValueError('flush tracing requires the ext4 default control')
    if autosave in TICKET_MODES and (not ext4 or codec != 'deflate'):
        raise ValueError('ticket comparisons require the ext4 deflate control')
    worlds = autosave in world_flush.MODES
    if worlds and (not ext4 or codec != 'deflate'):
        raise ValueError('world flush comparisons require the ext4 deflate control')
    if codec not in CODECS or level not in LEVELS or type(windows) is not int:
        raise ValueError('invalid trial settings')
    if (trace and (windows != 0 or codec != 'deflate')) or (not trace and not 2 <= windows <= 100):
        raise ValueError('invalid trial settings')
    if checkpoint is not None and (checkpoint not in CHECKPOINTS or trace):
        raise ValueError('invalid checkpoint mode')
    if autosave is not None and (checkpoint != 'spread' or autosave not in POLICIES):
        raise ValueError('autosave comparisons require the spread checkpoint')
    if autosave in COMPRESSION_POLICIES and codec != 'deflate':
        raise ValueError('queue comparisons require deflate')
    if ext4 and (not autosave or level != 'off'):
        raise ValueError('ext4 requires an autosave comparison with --level off')
    world = fixture / 'world'
    if (fixture.is_symlink() or set(fixture.iterdir()) != {world}
            or seed.resolve() in (fixture.resolve(), *fixture.resolve().parents)):
        raise ValueError('expected a fresh fixture outside the seed')
    if ext4:
        check_ext4(world)
    else:
        check_mount(world, level)
    measure = ext4_allocation if ext4 else allocation
    if measure(world) != 0:
        raise ValueError('test filesystem already contains data')
    compare.validate_seed(seed, require_native=False)
    hashes = worker_matrix.input_hashes(seed, jar)
    if flush_agent is not None:
        agent_hash = hashlib.sha256(flush_agent.read_bytes()).hexdigest()
        phase_file = fixture / 'flush-phases.csv'
        if (seed / phase_file.name).exists():
            raise ValueError('unexpected flush profile in seed')
    shutil.copytree(seed, fixture, dirs_exist_ok=True)
    with (fixture / 'server.properties').open('ab') as stream:
        stream.write(f'\nregion-file-compression={codec}\n'.encode('ascii'))
    settings = CHECKPOINTS.get(checkpoint)
    if settings:
        config = fixture / 'config/paper-world-defaults.yml'
        config.parent.mkdir(exist_ok=True)
        with config.open('x', encoding='utf-8') as stream:
            stream.write(f'_version: 31\nchunks:\n  auto-save-interval: {settings[0]}\n'
                         f'  max-auto-save-chunks-per-tick: {settings[1]}\n')
    initial = measure(world)
    fast = autosave == 'fast'
    server = compare.Server(jar, fixture, 'FAST' if fast else 'DEFAULT', workers=1, stages=trace,
                            adaptive=autosave == 'adaptive', tick_budget=autosave == 'tick',
                            chunk_saves=autosave if autosave in BATCH_POLICIES else None,
                            queue_policy=autosave if autosave in COMPRESSION_POLICIES else None,
                            ticket_policy=autosave.removeprefix('ticket-') if autosave in TICKET_MODES else None,
                            world_flush=autosave if worlds else None,
                            flush_agent=flush_agent)
    try:
        sample = worker_soak.record(server, 1, windows, fast=fast, checkpoint=settings,
                                    inspect_autosave=bool(autosave) and not worlds)
        if settings:
            captured = capture_checkpoint(world)
        markers = world_flush.capture(server, world, sample) if worlds else None
        if autosave:
            autosave_counts(sample, autosave)
    finally:
        server.stop()
    if flush_agent is not None:
        if not phase_file.is_file() or phase_file.is_symlink():
            raise ValueError('missing flush agent output')
        with phase_file.open(encoding='ascii', newline='') as stream:
            reader = csv.reader(stream)
            sample['phaseColumns'] = next(reader, [])
            sample['phaseRows'] = [list(map(int, row)) for row in reader]
        if len(sample['phaseRows']) != 12 * windows:
            raise ValueError('missing measured flush commands')
    used = measure(world)
    sample['regionUsage'] = region_usage.measure(world, fast, codec=CODECS[codec], mixed=autosave == 'queue')
    if settings:
        # This file was created exclusively above. Restart with normal Paper defaults.
        config.unlink()
    sample['reloadedBlocks'] = compare.verify_reload(jar, fixture, 'DEFAULT', markers=worlds)
    if settings:
        sample['checkpointRegionSha256'] = hashlib.sha256(captured).hexdigest()
        sample['checkpointRegionBytes'] = len(captured)
        sample['checkpointBlocks'] = verify_checkpoint(seed, jar, captured, markers)
        if worlds:
            sample['markerReloads'] = 2
    worker_summary.validate_sample(sample, trace=trace)
    if trace and 'execution' not in sample['trace']['stages']['encode']:
        raise ValueError('rebuild MCProbe with the stage execution counters')
    if hashes != worker_matrix.input_hashes(seed, jar):
        raise ValueError('seed or binaries changed during measurement')
    schema = CHECKPOINT_SCHEMA if settings else TRACE_SCHEMA if trace else SCHEMA
    if autosave:
        schema = EXT4_AUTOSAVE_SCHEMA if ext4 else AUTOSAVE_SCHEMA
        sample['policy'] = autosave
    if flush_agent is not None:
        schema = FLUSH_SCHEMA
        if hashlib.sha256(flush_agent.read_bytes()).hexdigest() != agent_hash:
            raise ValueError('agent changed during measurement')
        hashes['agent'] = agent_hash
    return dict(schema=schema, sha256=hashes, codec=codec, filesystemCompression=level,
                initialDataBytes=initial, finalDataBytes=used, sample=sample)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('fixture', type=Path)
    parser.add_argument('--codec', choices=CODECS, required=True)
    parser.add_argument('--level', choices=LEVELS, required=True)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--windows', type=int, default=3)
    mode.add_argument('--trace', action='store_true', help='separate one-window JFR trace with deflate only')
    parser.add_argument('--checkpoint', choices=CHECKPOINTS, help='separate incremental save trial without tracing')
    parser.add_argument('--autosave', choices=POLICIES, help='compare policies with --checkpoint spread')
    parser.add_argument('--ext4', action='store_true', help='use an empty ext4 directory for autosave tests only')
    parser.add_argument('--flush-agent', type=Path, help='separate main-thread flush profile on the ext4 control')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if (not args.output.parent.is_dir() or args.output.exists() or args.output.is_symlink()
            or any(parent.resolve() in args.output.resolve().parents for parent in (args.seed, args.fixture))):
        parser.error('use a new report path outside the seed and fixture')
    result = run(args.seed, args.jar, args.fixture, args.codec, args.level,
                 0 if args.trace else args.windows, trace=args.trace, checkpoint=args.checkpoint,
                 autosave=args.autosave, ext4=args.ext4, flush_agent=args.flush_agent)
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream, indent=2)
        stream.write('\n')
