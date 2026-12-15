"""Compare region compression in alternating, independent JVM pairs."""
import argparse
import json
import platform
from pathlib import Path

if __package__:
    from . import compare, worker_matrix, worker_soak
else:
    import compare
    import worker_matrix
    import worker_soak


SCHEMA = 'armoramc.compression-soak.v1'


def order(number):
    return ('DEFAULT', 'FAST') if number % 2 else ('FAST', 'DEFAULT')


def run(seed, jar, output, workers, windows, number, *, scratch=None):
    if type(number) is not int or not 1 <= number <= 4:
        raise ValueError('expected round 1..4')
    if type(windows) is not int or not 2 <= windows <= 100:
        raise ValueError('expected 2..100 windows')
    if type(workers) is not int or workers not in (1, 2):
        raise ValueError('expected one or two workers')
    if seed.resolve() in output.resolve().parents:
        raise ValueError('report must be outside the seed')
    if output.exists():
        raise ValueError('refusing to overwrite report')
    if not output.parent.is_dir():
        raise ValueError('report directory does not exist')
    compare.validate_seed(seed, require_native=False)
    hashes = worker_matrix.input_hashes(seed, jar)
    samples = []
    for mode in order(number):
        print(f'round={number} compression={mode} workers={workers} windows={windows}', flush=True)
        sample = worker_soak.measure(seed, jar, workers, windows, fast=mode == 'FAST', scratch=scratch)
        if hashes != worker_matrix.input_hashes(seed, jar):
            raise ValueError('artifacts or seed changed during measurement')
        samples.append(sample)
        print(f"reloaded={sample['reloadedBlocks']} p99Ms={sample['ticks']['p99Ns']/1e6:.2f}", flush=True)
    report = dict(schema=SCHEMA, sha256=hashes, round=number, system=platform.system(),
                  machine=platform.machine(), samples=samples)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--workers', type=int, required=True, choices=(1, 2))
    parser.add_argument('--windows', type=int, required=True, metavar='2..100')
    parser.add_argument('--round', type=int, required=True, choices=range(1, 5))
    parser.add_argument('--scratch', type=Path, help='existing directory on the storage device under test')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    run(args.seed, args.jar, args.output, args.workers, args.windows, args.round, scratch=args.scratch)
