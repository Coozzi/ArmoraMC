"""Compare live flush priority, including the 240 ticks after the command."""
import argparse
import json
from pathlib import Path

if __package__:
    from . import mixed, terrain, terrain_summary
else:
    import mixed, terrain, terrain_summary


def metrics(rows):
    primary = terrain_summary.metrics(rows)
    tails = [r['follow'] for r in rows]
    ticks = [t for f in tails for t in f['tickNs']]
    # The follow-up resources and elapsed time already include the primary window.
    combined = terrain_summary.metrics([
        {**r, **f, 'tickNs': r['tickNs'] + f['tickNs']} for r, f in zip(rows, tails)
    ])
    result = {**primary, **{'total' + k[0].upper() + k[1:]: combined[k] for k in (
        'ticks', 'tps', 'over50', 'tickP99Ms', 'maxTickMs', 'chunksPerSecond',
        'cpuSeconds', 'heapMiB', 'rssMiB', 'readKiB', 'writeMiB', 'cancelledMiB')}}

    def queue(key):
        return sum(f['queue'][key] for f in tails)

    result.update(promoted=sum(f['promoted'] for f in tails),
                  meanPartialMs=sum(f['partialNs'] for f in tails)/len(tails)/1e6,
                  meanFinalMs=sum(f['fullNs'] for f in tails)/len(tails)/1e6,
                  serializations=queue('serializations'), encodes=queue('encodes'),
                  meanSerializeWaitMs=queue('serializeWaitNs')/queue('serializations')/1e6,
                  meanEncodeWaitMs=queue('encodeWaitNs')/queue('encodes')/1e6,
                  followOver50=sum(t > 50_000_000 for t in ticks),
                  followP99Ms=mixed.percentiles(ticks)['p99']/1e6, followMaxMs=max(ticks)/1e6)
    for index, key in enumerate(('Gen', 'Load', 'Save', 'Compression', 'IO')):
        # Queue snapshots are not atomic. Report changes separately, never infer exact backlog.
        for offset, label in enumerate(('Scheduled', 'Executed')):
            i = index * 2 + offset
            result['follow' + key + label] = sum(f['settled'][i] - f['returned'][i] for f in tails)
    return result


def summarize(reports):
    return terrain_summary.compare_pairs(reports, terrain.PRIORITY_ORDER, 'normal', 'high', metrics,
                                         ('meanFlushMs', 'meanFinalMs', 'chunkP99Ms', 'totalOver50',
                                          'totalTickP99Ms', 'totalMaxTickMs', 'totalCpuSeconds', 'followOver50'))


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=len(terrain.PRIORITY_ORDER))
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in parser.parse_args().reports]), indent=2))
