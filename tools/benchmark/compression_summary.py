"""Validate four paired compression soaks and compare whole JVM runs."""
import argparse
import json
import re
from pathlib import Path
from statistics import median

if __package__:
    from . import compression_soak, paired, worker_summary
else:
    import compression_soak
    import paired
    import worker_summary


def analyze(reports):
    if len(reports) != 4:
        raise ValueError('four independent pairs required')
    hashes = reports[0]['sha256']
    if any(not re.fullmatch('[0-9a-f]{64}', hashes.get(key, '')) for key in ('server', 'probe', 'seed')):
        raise ValueError('invalid SHA-256')
    system, machine = reports[0]['system'], reports[0]['machine']
    if not all(isinstance(value, str) and value.strip() for value in (system, machine)):
        raise ValueError('missing platform')
    samples = {'DEFAULT': [], 'FAST': []}
    seen = set()
    settings = set()
    for report in reports:
        if (report['schema'] != compression_soak.SCHEMA or report['sha256'] != hashes
                or (report['system'], report['machine']) != (system, machine)):
            raise ValueError('different schemas, platforms, binaries or seeds')
        n = report['round']
        if type(n) is not int or not 1 <= n <= 4 or n in seen or len(report['samples']) != 2:
            raise ValueError('duplicate or incomplete round')
        seen.add(n)
        for mode, sample in zip(compression_soak.order(n), report['samples']):
            if sample.get('compression') != mode:
                raise ValueError('wrong compression or run order')
            worker_summary.validate_sample(sample, trace=False)
            usage = sample['regionUsage']
            paired.check_region_sizes(usage)
            windows = sample['windows']
            settings.add((sample['workers'], len(windows)))
            ticks = sample['ticks']
            # One observation per JVM. A window percentile cannot be averaged into a run percentile.
            metrics = dict(saveNs=sum(row['saveNs'] for row in windows), tickP99Ns=ticks['p99Ns'])
            samples[mode].append(dict(
                round=n, variant=mode, metrics=metrics, payloadBytes=usage['payloadBytes'],
                sectors=sum(usage['chunkSectors']), overBudget=ticks['overBudget'], maxNs=ticks['maxNs'],
                firstNs=windows[0]['saveNs'], lastNs=windows[-1]['saveNs']))
    if len(settings) != 1:
        raise ValueError('mixed worker counts or durations')
    workers, windows = settings.pop()
    stats = {}
    for mode, rows in samples.items():
        stats[mode] = dict(
            medianFirstSaveWindowMs=median(row['firstNs'] for row in rows) / 1e6,
            medianLastSaveWindowMs=median(row['lastNs'] for row in rows) / 1e6,
            worstTickMs=max(row['maxNs'] for row in rows) / 1e6,
            totalTicksOver50ms=sum(row['overBudget'] for row in rows),
            medianPayloadBytes=median(row['payloadBytes'] for row in rows),
            medianSectors=median(row['sectors'] for row in rows))
    return dict(system=system, machine=machine, workers=workers, windowsPerRun=windows,
                savesPerRun=12 * windows, ticksPerRun=120 * windows, stats=stats,
                comparison=paired.summarize(samples, 'DEFAULT', 'FAST'), automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=4)
    args = parser.parse_args()
    print(json.dumps(analyze([json.loads(p.read_bytes()) for p in args.reports]), indent=2))
