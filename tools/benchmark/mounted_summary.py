"""Compare observed Btrfs data use with tick and save times from independent test worlds."""
import argparse
import json
from pathlib import Path
import re

if __package__:
    from . import mounted_storage, paired, worker_summary
else:
    import mounted_storage
    import paired
    import worker_summary


def summarize(reports):
    if not reports:
        raise ValueError('missing storage reports')
    hashes = reports[0]['sha256']
    if any(not re.fullmatch('[0-9a-f]{64}', hashes.get(k, '')) for k in ('server', 'probe', 'seed')):
        raise ValueError('invalid artifact digest')
    settings = set()
    rows = []
    durations = set()
    for report in reports:
        if report['schema'] != mounted_storage.SCHEMA or report['sha256'] != hashes:
            raise ValueError('different schemas, artifacts or seeds')
        codec, level = report['codec'], report['filesystemCompression']
        if (codec not in mounted_storage.CODECS or level not in mounted_storage.LEVELS
                or (codec, level) in settings):
            raise ValueError('unknown or duplicate setting')
        settings.add((codec, level))
        sample = report['sample']
        worker_summary.validate_sample(sample, trace=False)
        if sample['workers'] != 1 or 'compression' in sample:
            raise ValueError('unexpected worker or DEFLATE override')
        windows, ticks = sample['windows'], sample['ticks']
        durations.add(ticks['count'])
        usage = sample['regionUsage']
        paired.check_region_sizes(usage)
        for key in ('initialDataBytes', 'finalDataBytes'):
            value = report[key]
            if type(value) is not int or value <= 0 or value % 4096:
                raise ValueError('invalid filesystem allocation')
        rows.append(dict(codec=codec, filesystemCompression=level,
                         saves=sum(w['saves'] for w in windows),
                         saveMs=sum(w['saveNs'] for w in windows) / 1e6,
                         tickP99Ms=ticks['p99Ns'] / 1e6, maxTickMs=ticks['maxNs'] / 1e6,
                         ticksOver50ms=ticks['overBudget'],
                         jvmCpuMs=sum(w['cpuNs'] for w in windows) / 1e6,
                         maxSampledHeapMiB=max(w['heapUsedBytes'] for w in windows) / 1048576,
                         payloadBytes=usage['payloadBytes'], editedSectors=sum(usage['chunkSectors']),
                         worldFileBytes=usage['worldBytes'], dataKiB=report['finalDataBytes'] // 1024))
    if len(durations) != 1:
        raise ValueError('mixed trial durations')
    return dict(ticksPerRun=durations.pop(), runs=rows, automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in args.reports]), indent=2))
