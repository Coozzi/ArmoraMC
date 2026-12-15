"""Run one MCProbe trial with only the synthetic world on a private Btrfs mount."""
import argparse
import json
from pathlib import Path
import re
import shutil
import subprocess

if __package__:
    from . import compare, region_usage, worker_matrix, worker_soak, worker_summary
else:
    import compare
    import region_usage
    import worker_matrix
    import worker_soak
    import worker_summary


SCHEMA = 'armoramc.mounted-storage.v1'
TRACE_SCHEMA = 'armoramc.mounted-trace.v1'
CODECS = {'deflate': 2, 'none': 3, 'lz4': 4}
LEVELS = ('off', 'zstd:1', 'zstd:3', 'zstd:-1', 'zstd:-2', 'zstd:-3')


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


def run(seed, jar, fixture, codec, level, windows, *, trace=False):
    if (codec not in CODECS or level not in LEVELS or type(windows) is not int
            or not (windows == 0 and codec == 'deflate' if trace else 2 <= windows <= 100)):
        raise ValueError('invalid trial settings')
    world = fixture / 'world'
    if (fixture.is_symlink() or set(fixture.iterdir()) != {world}
            or seed.resolve() in (fixture.resolve(), *fixture.resolve().parents)):
        raise ValueError('expected a fresh fixture outside the seed')
    check_mount(world, level)
    if allocation(world) != 0:
        raise ValueError('test filesystem already contains data')
    compare.validate_seed(seed, require_native=False)
    hashes = worker_matrix.input_hashes(seed, jar)
    shutil.copytree(seed, fixture, dirs_exist_ok=True)
    with (fixture / 'server.properties').open('ab') as stream:
        stream.write(f'\nregion-file-compression={codec}\n'.encode('ascii'))
    initial = allocation(world)
    server = compare.Server(jar, fixture, 'DEFAULT', workers=1, stages=trace)
    try:
        sample = worker_soak.record(server, 1, windows)
    finally:
        server.stop()
    used = allocation(world)
    sample['regionUsage'] = region_usage.measure(world, False, codec=CODECS[codec])
    sample['reloadedBlocks'] = compare.verify_reload(jar, fixture, 'DEFAULT')
    worker_summary.validate_sample(sample, trace=trace)
    if trace and 'execution' not in sample['trace']['stages']['encode']:
        raise ValueError('rebuild MCProbe with the stage execution counters')
    if hashes != worker_matrix.input_hashes(seed, jar):
        raise ValueError('seed or binaries changed during measurement')
    return dict(schema=TRACE_SCHEMA if trace else SCHEMA, sha256=hashes, codec=codec, filesystemCompression=level,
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
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    if (not args.output.parent.is_dir() or args.output.exists() or args.output.is_symlink()
            or any(parent.resolve() in args.output.resolve().parents for parent in (args.seed, args.fixture))):
        parser.error('use a new report path outside the seed and fixture')
    result = run(args.seed, args.jar, args.fixture, args.codec, args.level,
                 0 if args.trace else args.windows, trace=args.trace)
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream, indent=2)
        stream.write('\n')
