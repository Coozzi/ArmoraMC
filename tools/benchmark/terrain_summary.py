"""Compare fresh terrain generation and pre-shutdown recovery under the same limits."""
import argparse
import json
from pathlib import Path
from statistics import median

if __package__:
    from . import mixed, terrain
else:
    import mixed, terrain


def metrics(rows):
    ticks = [t for r in rows for t in r['tickNs']]
    chunks = [t for r in rows for t in r['chunkNs']]
    seconds = sum(r['elapsedNs'] for r in rows) / 1e9
    before = [t for r in rows for t in r['tickNs'][:-1]]
    return dict(ticks=len(ticks), tps=len(ticks) / seconds, watchdog=sum(r['watchdog'] for r in rows),
                preFlushMaxMs=max(before)/1e6, preFlushOver50=sum(t > 50_000_000 for t in before),
                over50=sum(t > 50_000_000 for t in ticks),
                tickP99Ms=mixed.percentiles(ticks)['p99'] / 1e6, maxTickMs=max(ticks) / 1e6,
                chunkP50Ms=median(chunks) / 1e6, chunkP99Ms=mixed.percentiles(chunks)['p99'] / 1e6,
                maxChunkMs=max(chunks) / 1e6, chunksPerSecond=len(chunks) / seconds,
                meanFlushMs=sum(r['flushNs'] for r in rows) / len(rows) / 1e6,
                cpuSeconds=sum(r['cpuNs'] for r in rows) / 1e9,
                heapMiB=max(r['heapBytes'] for r in rows) / 2**20,
                rssMiB=max(r['rssBytes'] for r in rows) / 2**20,
                readKiB=sum(r['io']['read_bytes'] for r in rows) / 1024,
                writeMiB=sum(r['io']['write_bytes'] for r in rows) / 2**20,
                cancelledMiB=sum(r['io']['cancelled_write_bytes'] for r in rows) / 2**20,
                decodeHits=sum(r['decodeHits'] for r in rows), encodeHits=sum(r['encodeHits'] for r in rows))


def summarize(reports):
    return compare_pairs(reports, terrain.ORDER, 'base', 'reuse', metrics,
                         ('over50', 'tickP99Ms', 'maxTickMs', 'chunkP99Ms', 'cpuSeconds'))


def compare_pairs(reports, order, control, candidate, measure, lower):
    if tuple(r['name'] for r in reports) != order:
        raise ValueError('expected three alternating terrain pairs')
    for report in reports:
        terrain.validate(report)
        if report['sha256'] != reports[0]['sha256']:
            raise ValueError('server, probe or seed changed')
        if report['generate']['fingerprint'] != reports[0]['generate']['fingerprint']:
            raise ValueError('terrain samples differ between runs')
    result = {}
    for phase in ('generate', 'load'):
        runs = {r['name']: measure([r[phase]]) for r in reports}
        pooled = {k: measure([r[phase] for r in reports if r['name'].startswith(k)]) for k in (control, candidate)}
        wins = {k: sum(runs[candidate+i][k] < runs[control+i][k] for i in '123') for k in lower}
        result[phase] = dict(runs=runs, pooled=pooled, pairsLower=wins)
    return dict(result, automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs=len(terrain.ORDER))
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in parser.parse_args().reports]), indent=2))
