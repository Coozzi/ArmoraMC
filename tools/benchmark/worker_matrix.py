"""Balanced comparison of Moonrise worker count and region DEFLATE on varied chunks."""
import argparse
import hashlib
import json
from pathlib import Path

if __package__:
    from . import compare, readout_compare
else:
    import compare
    import readout_compare


# Williams design. Each variant occupies each position and follows every other once.
ORDER = (
    ('D1', 'D2', 'F2', 'F1'),
    ('D2', 'F1', 'D1', 'F2'),
    ('F1', 'F2', 'D2', 'D1'),
    ('F2', 'D1', 'F1', 'D2'),
)
SCHEMA = 'armoramc.worker-compression.v1'


def input_hashes(seed, jar):
    hashes = readout_compare.input_hashes(seed, jar)
    digest = hashlib.sha256()
    for path in sorted(p for p in seed.rglob('*') if p.is_file()):
        digest.update(path.relative_to(seed).as_posix().encode('utf-8') + b'\0')
        digest.update(bytes.fromhex(compare.jar_hash(path)))
    hashes['seed'] = digest.hexdigest()
    return hashes


def run(seed, jar, number, output):
    if number not in range(1, 5) or output.exists():
        raise ValueError('expected round 1..4 and a new output file')
    compare.validate_seed(seed, require_native=False)
    hashes = input_hashes(seed, jar)
    samples = []
    for position, variant in enumerate(ORDER[number - 1], 1):
        mode = 'FAST' if variant.startswith('F') else 'DEFAULT'
        row = compare.trial(mode, jar, seed, 'OFF', number, split=True, workers=int(variant[1]))
        row['position'] = position
        samples.append(row)
        metrics = row['metrics']
        print(f"round={number} position={position} {variant} savesMs={metrics['saveNs']/1e6:.2f} "
              f"p99Ms={metrics['tickP99Ns']/1e6:.2f} maxMs={metrics['tickMaxNs']/1e6:.2f}", flush=True)
    if hashes != input_hashes(seed, jar):
        raise ValueError('artifacts or seed changed during measurement')
    report = dict(schema=SCHEMA, sha256=hashes, round=number, samples=samples)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--round', type=int, choices=range(1, 5), required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    run(args.seed, args.jar, args.round, args.output)
