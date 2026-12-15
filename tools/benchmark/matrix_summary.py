"""Validate a complete four-round matrix and compare like-for-like settings."""
import argparse
import json
import re
from pathlib import Path
from statistics import median

if __package__:
    from . import paired, worker_matrix
else:
    import paired
    import worker_matrix


def analyze(reports):
    if len(reports) != 4:
        raise ValueError('expected four independent rounds')
    hashes = reports[0]['sha256']
    if any(not re.fullmatch('[a-f0-9]{64}', hashes[k]) for k in ('server', 'probe', 'seed')):
        raise ValueError('invalid artifact digest')
    samples = {key: [] for key in worker_matrix.ORDER[0]}
    seen = set()
    for report in reports:
        if report['schema'] != worker_matrix.SCHEMA or report['sha256'] != hashes:
            raise ValueError('different schemas, artifacts or world seeds')
        n = report['round']
        if type(n) is not int or not 1 <= n <= 4 or n in seen or len(report['samples']) != 4:
            raise ValueError('duplicate or incomplete round')
        seen.add(n)
        for position, row in enumerate(report['samples'], 1):
            variant = worker_matrix.ORDER[n - 1][position - 1]
            expected = 'FAST' if variant[0] == 'F' else 'DEFAULT'
            if (row['round'] != n or row['variant'] != expected or row['position'] != position
                    or type(row['workers']) is not int or row['workers'] != int(variant[1])):
                raise ValueError('incorrect treatment or run order')
            if not isinstance(row['statusBeforeStorage'], dict):
                raise ValueError('missing initial status')
            paired.check_status('OFF', row['status'], row['statusBeforeStorage'])
            paired.check_region_usage(row)
            m = row['metrics']
            g = row['phaseMetrics']['generate']
            if ((m['ticks'], m['saves'], m['chunks'], m['genNs']) != (120, 12, 16, 0)
                    or (g['ticks'], g['saves'], g['chunks'], g['editNs'], g['saveNs']) != (120, 0, 16, 0, 0)
                    or min(g['genNs'], m['editNs']) <= 0 or m['elapsedNs'] < m['saveNs'] + m['editNs']
                    or not 0 < m['tickP95Ns'] <= m['tickP99Ns'] <= m['tickMaxNs']):
                raise ValueError('incorrect workload or timing')
            samples[variant].append(dict(row, variant=variant))
    stats = {}
    for key, rows in samples.items():
        stats[key] = dict(
            saveMs=median(row['metrics']['saveNs'] for row in rows) / 1e6,
            p99Ms=median(row['metrics']['tickP99Ns'] for row in rows) / 1e6,
            worstTickMs=max(row['metrics']['tickMaxNs'] for row in rows) / 1e6,
            runsOver100ms=sum(row['metrics']['tickMaxNs'] > 100_000_000 for row in rows),
            compressedBytes=median(row['regionUsage']['payloadBytes'] for row in rows),
            sectors=median(sum(row['regionUsage']['chunkSectors']) for row in rows),
        )
    comparisons = [paired.summarize(samples, a, b) for a, b in (
        ('D1', 'D2'), ('F1', 'F2'), ('D1', 'F1'), ('D2', 'F2'), ('D1', 'F2'))]
    return dict(stats=stats, comparisons=comparisons, automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=4)
    args = parser.parse_args()
    print(json.dumps(analyze([json.loads(p.read_text(encoding='utf-8')) for p in args.reports]), indent=2))
