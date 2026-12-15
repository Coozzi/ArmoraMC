"""Summarize comparable save-stage diagnostics. Never produce an activation verdict."""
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


def summarize_runs(reports):
    if not reports:
        raise ValueError('expected at least one run')
    baseline = None
    rows = []
    for report in reports:
        if report['schema'] != 'armoramc.save-trace.v2':
            raise ValueError('expected a save-stage trace')
        hashes = (report['serverSha256'], report['probeSha256'])
        if not all(re.fullmatch('[0-9a-f]{64}', h) for h in hashes):
            raise ValueError('invalid artifact digest')
        sample = report['sample']
        paired.check_status('OFF', sample['status'], sample['statusBeforeStorage'])
        trace = sample['trace']
        trace_saves.check_stages(trace)
        totals = trace_saves.summarize(trace, sample['metrics']['saveNs'])
        if totals != report['totals']:
            raise ValueError('inconsistent trace totals')
        stages = trace['stages']
        counts = stages['snapshot']['perSave']
        position = sample.get('editPosition', 'boundary')  # Older v2 probes always edited the corner.
        if position not in ('boundary', 'center'):
            raise ValueError('unknown edit position')
        key = (hashes, sample['variant'], position, counts)
        if baseline is not None and key != baseline:
            raise ValueError('different artifacts, variants, edit positions or task counts')
        baseline = key
        row = {'tasksPerStage': sum(counts), 'wallMs': totals['wallNs'] / 1e6,
               'flushWaitMs': totals['flushWaitNs'] / 1e6,
               'flushWaitPercent': 100 * totals['flushWaitNs'] / totals['wallNs'],
               'deflateMs': stages['encode']['deflateNs'] / 1e6,
               'deflatePercentOfEncode': 100 * stages['encode']['deflateNs'] / stages['encode']['work']['sumNs'],
               'deflateInputBytes': stages['encode']['inputBytes']}
        for name, stage in stages.items():
            for timer in ('queue', 'work'):
                for stat in ('sum', 'p50', 'p95'):
                    row[f'{name}.{timer}.{stat}Ms'] = stage[timer][stat + 'Ns'] / 1e6
        rows.append(row)
    return {k: median(row[k] for row in rows) for k in rows[0]}


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    inputs = [json.loads(path.read_text(encoding='utf-8')) for path in args.reports]
    print(json.dumps(summarize_runs(inputs), indent=2, sort_keys=True))
