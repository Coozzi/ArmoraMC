"""Collect a separate JFR diagnostic for the 12 measured flushes on a synthetic world."""
import argparse
import json
from pathlib import Path

if __package__:
    from . import compare
else:
    import compare


def summarize(trace, save_ns):
    rows = trace['saves']
    keys = ('wallNs', 'serverCpuNs', 'waitNs', 'flushWaitNs', 'monitorNs', 'gcPauseNs')
    if len(rows) != 12 or any(type(r[k]) is not int or r[k] < 0 for r in rows for k in keys):
        raise ValueError('expected 12 nonnegative save records')
    if any(r['wallNs'] == 0 or r['flushWaitNs'] > r['waitNs'] for r in rows):
        raise ValueError('invalid save window or flush wait')
    totals = {key: sum(r[key] for r in rows) for key in keys}
    if totals['wallNs'] != save_ns:
        raise ValueError('trace and profile durations differ')
    return totals


def run(seed, jar, output, mode='SPECIALIZED', reload_world=False):
    if output.exists():
        raise ValueError('refusing to overwrite output')
    compare.validate_seed(seed, require_native=False)
    sample = compare.trial(mode, jar, seed, 'OFF', 1, split=True, trace_saves=True, reload_world=reload_world)
    totals = summarize(sample['trace'], sample['metrics']['saveNs'])
    report = {'schema': 'armoramc.save-trace.v1', 'serverSha256': compare.jar_hash(jar),
              'probeSha256': compare.jar_hash(seed / 'plugins' / 'MCProbe.jar'),
              'sample': sample, 'totals': totals}
    with output.open('x', encoding='utf-8') as f:
        json.dump(report, f, indent=2)
        f.write('\n')
    print(json.dumps({'totals': totals, 'samples': sample['trace']['samples']}))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--output', type=Path, required=True)
    parser.add_argument('--mode', choices=['SPECIALIZED', 'POLL', 'SIGNAL'], default='SPECIALIZED')
    parser.add_argument('--verify-reload', action='store_true', help='restart and check all 384 edited positions')
    args = parser.parse_args()
    run(args.seed, args.jar, args.output, args.mode, args.verify_reload)
