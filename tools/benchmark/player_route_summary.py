"""Verify and pool a rotated three-build player route comparison."""
import json
import math
from pathlib import Path
from statistics import median
import sys

if __package__:
    from .block_edits_summary import distribution
else:
    from block_edits_summary import distribution


BUILDS = ('candidate', 'previous', 'purpur')
ORDER = [name + str(i + 1) for i in range(3) for name in BUILDS[i:] + BUILDS[:i]]
MIB = 1024 ** 2


def validate(row, hashes):
    ticks = row['tickNs']
    index = row['flushIndex']
    if (row['sha256'] != hashes or type(index) is not int or index < 1
            or len(ticks) != index + 121 or any(type(t) is not int or t <= 0 for t in ticks)
            or any(type(row[k]) is not int or row[k] <= 0 for k in
                   ('elapsedNs', 'cpuNs', 'peakHeap', 'chunksReceived', 'teleports', 'flushNs'))
            or row['flushNs'] > ticks[index] or sum(ticks) > row['elapsedNs']
            or not math.isclose(row['tps'], len(ticks) * 1e9 / row['elapsedNs'])
            or row['active'] != distribution(ticks[:index])
            or row['post'] != distribution(ticks[index + 1:])
            or row['allTicks'] != distribution(ticks)):
        raise ValueError('invalid route, stale statistics or unexpected binary')


def summarize(root):
    meta = json.loads((root / 'trials.json').read_text(encoding='utf8'))
    if [run['name'] for run in meta['runs']] != ORDER:
        raise ValueError('expected three rotated rounds')
    servers = meta['serverSha256']
    if len({servers[name] for name in BUILDS}) != 3:
        raise ValueError('expected three distinct server binaries')
    groups = {name: [] for name in BUILDS}
    for run in meta['runs']:
        name = run['name']
        build = name[:-1]
        row = json.loads((root / (name + '.json')).read_text(encoding='utf8'))
        hashes = dict(server=servers[build], cache=meta['cacheSha256'], probe=meta['probeSha256'])
        validate(row, hashes)
        if (any(type(run[k]) is not int or run[k] < 0 for k in
                ('memoryPeakBytes', 'cpuUsec', 'readBytes', 'writeBytes'))
                or not 0 < run['memoryPeakBytes'] <= meta['memoryLimitBytes']
                or run['cpuUsec'] * 1000 < row['cpuNs'] or run['oomKills'] != 0):
            raise ValueError('invalid cgroup counters for ' + name)
        groups[build].append((row, run))

    results = {}
    for build, trials in groups.items():
        rows, units = zip(*trials)
        ticks = [t for r in rows for t in r['tickNs']]
        results[build] = dict(
            tps=len(ticks) * 1e9 / sum(r['elapsedNs'] for r in rows),
            allTicks=distribution(ticks),
            active=distribution([t for r in rows for t in r['tickNs'][:r['flushIndex']]]),
            worstTickIndices=[r['tickNs'].index(max(r['tickNs'])) for r in rows],
            flushIndices=[r['flushIndex'] for r in rows],
            flushTicks=distribution([r['tickNs'][r['flushIndex']] for r in rows]),
            post=distribution([t for r in rows for t in r['tickNs'][r['flushIndex'] + 1:]]),
            flushMs=[r['flushNs'] / 1e6 for r in rows],
            medianFlushMs=median(r['flushNs'] for r in rows) / 1e6,
            medianCpuSeconds=median(r['cpuNs'] for r in rows) / 1e9,
            medianPeakHeapMiB=median(r['peakHeap'] for r in rows) / MIB,
            maxUnitPeakMiB=max(u['memoryPeakBytes'] for u in units) / MIB,
            medianUnitReadMiB=median(u['readBytes'] for u in units) / MIB,
            medianUnitWriteMiB=median(u['writeBytes'] for u in units) / MIB,
            chunksReceived=[r['chunksReceived'] for r in rows])
    return results


if __name__ == '__main__':
    print(json.dumps(summarize(Path(sys.argv[1])), indent=2))
