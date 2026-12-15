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


def check_stages(trace):
    stages = trace.get('stages', {})
    if set(stages) != {'snapshot', 'serialize', 'encode', 'write'}:
        raise ValueError('missing save stages, use a server built with patch 0025 and the matching probe')
    counts = stages['snapshot']['perSave']
    if len(counts) != 12 or any(type(n) is not int or n < 16 for n in counts):
        raise ValueError('incomplete chunk coverage in the 12 save windows')
    has_execution = any('execution' in stage for stage in stages.values())
    for name, stage in stages.items():
        if has_execution:
            execution = stage.get('execution')
            if (not isinstance(execution, dict) or set(execution) != {'server', 'other', 'unknown'}
                    or any(type(n) is not int or n < 0 for n in execution.values())
                    or sum(execution.values()) != sum(counts)):
                raise ValueError(f'invalid {name} execution counts')
        if stage['perSave'] != counts or any(type(n) is not int for n in stage['perSave']):
            raise ValueError(f'inconsistent {name} stage coverage')
        for timer in ('queue', 'work'):
            times = stage[timer]
            values = [times[k] for k in ('p50Ns', 'p95Ns', 'maxNs', 'sumNs')]
            if (any(type(t) is not int or t < 0 for t in values) or sorted(values) != values
                    or times['sumNs'] > sum(counts) * times['maxNs']):
                raise ValueError(f'invalid {name} {timer} measurements')
            if (times['sumNs'] == 0) != (timer == 'queue' and name == 'snapshot'):
                raise ValueError(f'unexpected {name} {timer} duration')
        for field in ('inputBytes', 'deflateNs'):
            v = stage[field]
            if type(v) is not int or (v <= 0 if name == 'encode' else v != 0):
                raise ValueError(f'invalid {name} {field}, expected a DEFLATE world')
        if stage['deflateNs'] > stage['work']['sumNs']:
            raise ValueError('DEFLATE duration exceeds encode stage')


def run(seed, jar, output, mode='SPECIALIZED', reload_world=False, stages=False, center=False, capture_region=None):
    if output.exists():
        raise ValueError('refusing to overwrite output')
    if capture_region is not None and capture_region.resolve() == output.resolve():
        raise ValueError('use different files for the trace and the disposable region')
    compare.validate_seed(seed, require_native=False)
    sample = compare.trial(mode, jar, seed, 'OFF', 1, split=True, trace_saves=True,
                           reload_world=reload_world, stages=stages, center=center, capture_region=capture_region)
    totals = summarize(sample['trace'], sample['metrics']['saveNs'])
    if stages:
        check_stages(sample['trace'])
    report = {'schema': 'armoramc.save-trace.v2' if stages else 'armoramc.save-trace.v1',
              'serverSha256': compare.jar_hash(jar),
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
    parser.add_argument('--stages', action='store_true', help='collect queue, processing and DEFLATE times')
    parser.add_argument('--center', action='store_true', help='move edits to local x,z = 8,8 instead of 0,0 (requires --stages)')
    parser.add_argument('--capture-region', type=Path, help='save the synthetic region locally for DeflateBench')
    args = parser.parse_args()
    if args.center and not args.stages:
        parser.error('--center requires --stages')
    run(args.seed, args.jar, args.output, args.mode, args.verify_reload, args.stages, args.center, args.capture_region)
