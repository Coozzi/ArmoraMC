"""Validate and pool equal-duration mixed read/save trials in their execution order."""
import argparse
import json
from pathlib import Path
import re
from statistics import median

if __package__:
    from . import mixed
else:
    import mixed


MODES = ('purpur', 'default', 'parallel')


def validate(report):
    if (report['schema'] != mixed.SCHEMA or report['columns'] != mixed.COLUMNS
            or report['name'] not in mixed.ORDER or len(report['rows']) != 240
            or report['verifiedEdits'] != 3840 or report['verifiedMarkers'] != 3):
        raise ValueError('incomplete recovery or invalid mixed report')
    hashes = report['sha256']
    if (set(hashes) != {'server', 'probe', 'agent', 'seed'}
            or any(not re.fullmatch('[a-f0-9]{64}', h) for h in hashes.values())
            or (hashes['server'] == mixed.PURPUR) != report['name'].startswith('purpur')):
        raise ValueError('invalid mixed inputs')
    if (not 1 <= report['maxPending'] <= 480 or not 0 < report['windowNs'] <= report['elapsedNs']
            or not 0 <= report['drainNs'] <= report['elapsedNs'] - report['windowNs']
            or any(report[k] <= 0 for k in ('cpuNs', 'peakHeap', 'peakRss', 'regionBytes'))
            # Captured before close, so the final MCA sector may still be unpadded.
            or report['regionBytes'] < 8192 or set(report['io']) != {
                'read_bytes', 'write_bytes', 'cancelled_write_bytes', 'rchar', 'wchar'}
            or any(v < 0 for v in report['io'].values())):
        raise ValueError('invalid resource or timing data')
    for save, between, during, ticks, writes, queue, work, last in report['rows']:
        if (len(ticks) != 10 or any(type(n) is not int or n <= 0 for n in
                                   (save, between, during, writes, last, *ticks))
                or writes < 3 or save > ticks[-1] or not 0 <= max(queue, work) <= last <= save
                or min(queue, work) < 0):
            raise ValueError('invalid tick or worker boundary')
    for key, column in [('queueNs', 5), ('workerNs', 6)]:
        p = report[key]
        if (not 0 <= p['p50'] <= p['p95'] <= p['p99'] <= p['max']
                or p['max'] != max(row[column] for row in report['rows'])):
            raise ValueError('invalid task durations')


def latency(rows):
    ticks = [v for row in rows for v in row[3]]
    result = dict(ticks=len(ticks), over50=sum(v > 50_000_000 for v in ticks),
                  slowSaves=sum(r[3][-1] > 50_000_000 for r in rows),
                  savesSeconds=sum(r[0] for r in rows)/1e9)
    for key, values in [('tick', ticks), ('save', [r[0] for r in rows]),
                        ('between', [r[1] for r in rows]), ('during', [r[2] for r in rows]),
                        ('worstQueuePerSave', [r[5] for r in rows]),
                        ('worstWorkerPerSave', [r[6] for r in rows])]:
        result[key+'Ms'] = {k: v/1e6 for k, v in mixed.percentiles(values).items()}
    return result


def metrics(reports):
    rows = [row for r in reports for row in r['rows']]
    result = latency(rows)
    result.update(tps=result['ticks']*1e9/sum(r['elapsedNs'] for r in reports),
                  cpuSeconds=sum(r['cpuNs'] for r in reports)/1e9,
                  maxPending=max(r['maxPending'] for r in reports),
                  drainMs=max(r['drainNs'] for r in reports)/1e6,
                  peakHeapMiB=max(r['peakHeap'] for r in reports)/2**20,
                  peakRssMiB=max(r['peakRss'] for r in reports)/2**20,
                  ioBytes={k: sum(r['io'][k] for r in reports) for k in reports[0]['io']},
                  writes=sum(r[4] for r in rows),
                  after120=latency([row for r in reports for row in r['rows'][12:]]))
    return result


def summarize(reports):
    if tuple(r['name'] for r in reports) != mixed.ORDER:
        raise ValueError('expected all nine runs in execution order')
    for r in reports:
        validate(r)
    for field in ('agent', 'probe', 'seed', 'server'):
        if len({r['sha256'][field] for r in reports}) != (2 if field == 'server' else 1):
            raise ValueError('mixed input drift')
    runs = {r['name']: metrics([r]) for r in reports}
    pooled = {}
    for mode in MODES:
        group = [r for r in reports if r['name'][:-1] == mode]
        pooled[mode] = metrics(group)
        pooled[mode]['medianTickP99Ms'] = median(runs[r['name']]['tickMs']['p99'] for r in group)
    return dict(runs=runs, pooled=pooled, automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=9)
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in parser.parse_args().reports]), indent=2))
