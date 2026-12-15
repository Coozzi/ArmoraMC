"""Compare one- and two-worker diagnostics without treating windows as independent JVMs."""
import argparse
import json
import re
from pathlib import Path
from statistics import median

if __package__:
    from . import paired, trace_saves
else:
    import paired
    import trace_saves


def validate_report(report, *, allow_fast_trace=False):
    schema = report['schema']
    fast = schema == 'armoramc.fast-worker-trace.v1'
    if schema not in ('armoramc.worker-trace.v1', 'armoramc.worker-soak.v1') and not (fast and allow_fast_trace):
        raise ValueError('unexpected worker schema')
    trace = fast or schema == 'armoramc.worker-trace.v1'
    sample = report['sample']
    if sample.get('compression', 'DEFAULT') != ('FAST' if fast else 'DEFAULT'):
        raise ValueError('inconsistent worker compression setting')
    if any(not re.fullmatch('[0-9a-f]{64}', report['sha256'][key]) for key in ('server', 'probe')):
        raise ValueError('invalid SHA-256')
    validate_sample(sample, trace=trace)
    return sample['workers'], trace


def validate_sample(sample, *, trace):
    workers = sample['workers']
    if type(workers) is not int or workers not in (1, 2):
        raise ValueError('invalid worker count')
    if not isinstance(sample.get('statusBeforeStorage'), dict):
        raise ValueError('missing initial native status')
    paired.check_status('OFF', sample['status'], sample['statusBeforeStorage'])
    rows = sample['windows']
    if (trace and len(rows) != 1) or (not trace and not 2 <= len(rows) <= 100):
        raise ValueError('unexpected number of storage windows')
    for row in rows:
        if (any(type(v) is not int or v < 0 for v in row.values())
                or (row['ticks'], row['saves'], row['chunks'], row['genNs']) != (120, 12, 16, 0)
                or min(row['editNs'], row['saveNs'], row['heapUsedBytes']) <= 0
                or row['elapsedNs'] < row['saveNs'] + row['editNs']
                or not 0 < row['tickP95Ns'] <= row['tickP99Ns'] <= row['tickMaxNs']):
            raise ValueError('invalid storage window')
    if trace:
        trace_saves.check_stages(sample['trace'])
        trace_saves.summarize(sample['trace'], rows[0]['saveNs'])
    else:
        # MCProbe v1 accumulates GC deltas across windows of this ProfileRun.
        if any(b[k] < a[k] for a, b in zip(rows, rows[1:]) for k in ('gcMs', 'gcCount')):
            raise ValueError('decreasing cumulative GC counters')
        t = sample['ticks']
        if 'trace' in sample or sample.get('reloadedBlocks') != 98688:
            raise ValueError('expected untraced soak with verified restart')
        if (any(type(v) is not int for v in t.values()) or t['count'] != 120 * len(rows)
                or not 0 <= t['overBudget'] <= t['count'] or not 0 < t['p95Ns'] <= t['p99Ns'] <= t['maxNs']
                or t['maxNs'] != max(row['tickMaxNs'] for row in rows)):
            raise ValueError('invalid whole-run tick counters')


def summarize(reports):
    indexed = {}
    for report in reports:
        key = validate_report(report)
        if key in indexed or report['sha256'] != reports[0]['sha256']:
            raise ValueError('duplicate run or different artifacts')
        indexed[key] = report['sample']
    if len(indexed) != 4:
        raise ValueError('need one trace and one soak per worker setting')
    if len(indexed[1, False]['windows']) != len(indexed[2, False]['windows']):
        raise ValueError('different soak durations')
    result = {}
    for workers in (1, 2):
        sample = indexed[workers, False]
        trace = indexed[workers, True]['trace']
        stage = trace['stages']['serialize']
        rows = sample['windows']
        ticks = sample['ticks']
        elapsed = sum(row['elapsedNs'] for row in rows)
        edge = max(1, len(rows) // 5)
        result[workers] = {
            'diagnosticTasks': sum(stage['perSave']),
            'diagnosticQueueP50Ms': stage['queue']['p50Ns'] / 1e6,
            'diagnosticQueueP95Ms': stage['queue']['p95Ns'] / 1e6,
            'diagnosticWorkP95Ms': stage['work']['p95Ns'] / 1e6,
            'elapsedSeconds': elapsed / 1e9,
            'effectiveTps': ticks['count'] * 1e9 / elapsed,
            'saves': len(rows) * 12,
            'saveTotalMs': sum(row['saveNs'] for row in rows) / 1e6,
            'medianWindowSaveMs': median(row['saveNs'] for row in rows) / 1e6,
            'initialWindowSaveMs': median(row['saveNs'] for row in rows[:edge]) / 1e6,
            'finalWindowSaveMs': median(row['saveNs'] for row in rows[-edge:]) / 1e6,
            'tickP95Ms': ticks['p95Ns'] / 1e6,
            'tickP99Ms': ticks['p99Ns'] / 1e6,
            'tickMaxMs': ticks['maxNs'] / 1e6,
            'overBudget': ticks['overBudget'],
            'gcCount': rows[-1]['gcCount'],
            'gcMs': rows[-1]['gcMs'],
            'maxSampledHeapMiB': max(row['heapUsedBytes'] for row in rows) / 1048576,
        }
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=4)
    args = parser.parse_args()
    print(json.dumps(summarize([json.loads(p.read_text(encoding='utf-8')) for p in args.reports]), indent=2))
