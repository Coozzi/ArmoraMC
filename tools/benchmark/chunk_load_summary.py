"""Summarize paired Stage 2 chunk-reload trials and shadow verification."""
import argparse
import json
from pathlib import Path
import statistics

if __package__:
    from . import chunk_load
else:
    import chunk_load


MODES = ('base', 'direct', 'neon', 'combo')


def pct(values: list[int], q: int) -> float:
    ordered = sorted(values)
    idx = (len(ordered) * q - 1) // 100
    return ordered[max(0, min(len(ordered) - 1, idx))] / 1e6


def round_num(name: str) -> int:
    return int(name[-1])


def summarize(directory: Path) -> dict:
    reports = {}
    for name in chunk_load.ORDER:
        path = directory / f'{name}.json'
        data = json.loads(path.read_text(encoding='utf-8'))
        chunk_load.validate(data)
        reports[name] = data

    ref = reports['freeze']
    for name, rep in reports.items():
        if rep['sha256'] != ref['sha256']:
            raise ValueError(f'sha256 mismatch in {name}')
        if rep['row']['fingerprint'] != ref['row']['fingerprint']:
            raise ValueError(f'fingerprint mismatch in {name}')

    by_mode = {}
    for mode in MODES:
        items = [reports[f'{mode}{r}'] for r in (1, 2, 3)]
        load_walls = [(x['row']['elapsedNs'] - x['row']['flushNs']) / 1e6 for x in items]
        chunks = [n for x in items for n in x['row']['chunkNs']]
        load_ticks = [n for x in items for n in x['row']['tickNs'][:-1]]
        follow_ticks = [n for x in items for n in x['row']['follow']['tickNs']]
        cpu_s = [x['row']['cpuNs'] / 1e9 for x in items]
        rss_mib = [x['row']['rssBytes'] / (1024.0 * 1024.0) for x in items]
        heap_mib = [x['row']['heapBytes'] / (1024.0 * 1024.0) for x in items]
        flush_ms = [x['row']['flushNs'] / 1e6 for x in items]
        mean_load_wall = statistics.mean(load_walls)
        bc_tot = [sum(x['stage2']['blockCounting'][i] for x in items) for i in range(5)]
        dd_tot = [sum(x['stage2']['directDecode'][i] for x in items) for i in range(6)]
        by_mode[mode] = {
            'runs': [x['name'] for x in items],
            'loadWallMsMean': round(mean_load_wall, 3),
            'loadWallMsPerRound': [round(v, 3) for v in load_walls],
            'chunksPerSec': round(96.0 / (mean_load_wall / 1000.0), 3),
            'chunkP50Ms': round(pct(chunks, 50), 3),
            'chunkP95Ms': round(pct(chunks, 95), 3),
            'chunkP99Ms': round(pct(chunks, 99), 3),
            'chunkMaxMs': round(max(chunks) / 1e6, 3),
            'loadTickCount': len(load_ticks),
            'loadOver50': sum(t > 50_000_000 for t in load_ticks),
            'loadOver50Pct': round(100.0 * sum(t > 50_000_000 for t in load_ticks) / len(load_ticks), 3),
            'loadTickP50Ms': round(pct(load_ticks, 50), 3),
            'loadTickP99Ms': round(pct(load_ticks, 99), 3),
            'loadTickMaxMs': round(max(load_ticks) / 1e6, 3),
            'flushMsMean': round(statistics.mean(flush_ms), 3),
            'watchdogs': sum(x['row']['watchdog'] for x in items),
            'cpuSTotal': round(sum(cpu_s), 3),
            'cpuSMean': round(statistics.mean(cpu_s), 3),
            'peakHeapMiB': round(max(heap_mib), 2),
            'rssMiBMean': round(statistics.mean(rss_mib), 2),
            'rssMiBMax': round(max(rss_mib), 2),
            'readKiBTotal': round(sum(x['row']['io']['read_bytes'] for x in items) / 1024.0, 2),
            'writeMiBTotal': round(sum(x['row']['io']['write_bytes'] for x in items) / (1024.0 * 1024.0), 2),
            'followP99Ms': round(pct(follow_ticks, 99), 3),
            'followOver50': sum(t > 50_000_000 for t in follow_ticks),
            'stage2Totals': {
                'blockCounting': bc_tot,
                'directDecode': dd_tot,
                'nativeBlockCountCalls': sum(x['stage2']['nativeBlockCountCalls'] for x in items),
            },
            'markers': sum(x['recovery']['markers'] for x in items),
            'neighbors': sum(x['recovery']['neighbors'] for x in items),
        }

    comparisons = {}
    for cand in ('direct', 'neon', 'combo'):
        wins = {k: 0 for k in ('loadWallMs', 'chunkP50Ms', 'chunkP99Ms', 'loadTickP99Ms', 'cpuS', 'rssMiB')}
        deltas = {}
        for r in (1, 2, 3):
            b = reports[f'base{r}']
            c = reports[f'{cand}{r}']
            pairs = {
                'loadWallMs': ((c['row']['elapsedNs'] - c['row']['flushNs']) / 1e6,
                               (b['row']['elapsedNs'] - b['row']['flushNs']) / 1e6),
                'chunkP50Ms': (pct(c['row']['chunkNs'], 50), pct(b['row']['chunkNs'], 50)),
                'chunkP99Ms': (pct(c['row']['chunkNs'], 99), pct(b['row']['chunkNs'], 99)),
                'loadTickP99Ms': (pct(c['row']['tickNs'][:-1], 99), pct(b['row']['tickNs'][:-1], 99)),
                'cpuS': (c['row']['cpuNs'] / 1e9, b['row']['cpuNs'] / 1e9),
                'rssMiB': (c['row']['rssBytes'] / (1024.0 * 1024.0), b['row']['rssBytes'] / (1024.0 * 1024.0)),
            }
            for k, (cv, bv) in pairs.items():
                if cv < bv:
                    wins[k] += 1
        base = by_mode['base']
        me = by_mode[cand]
        for k in ('loadWallMsMean', 'chunksPerSec', 'chunkP50Ms', 'chunkP99Ms', 'loadTickP99Ms', 'loadOver50', 'cpuSTotal', 'rssMiBMean', 'flushMsMean'):
            bv, cv = base[k], me[k]
            deltas[k] = round(100.0 * (cv - bv) / bv, 2) if bv else None
        comparisons[f'{cand}_vs_base'] = {'deltasPct': deltas, 'winsOutOf3': wins}

    sh = reports['shadow']
    return {
        'schema': 'armoramc.chunk-load-summary.v1',
        'fingerprint': ref['row']['fingerprint'],
        'sha256': ref['sha256'],
        'order': list(chunk_load.ORDER),
        'totalMarkers': sum(r['recovery']['markers'] for r in reports.values()),
        'totalNeighbors': sum(r['recovery']['neighbors'] for r in reports.values()),
        'shadow': {
            'stage2': sh['stage2'],
            'recovery': sh['recovery'],
            'loadWallMs': round((sh['row']['elapsedNs'] - sh['row']['flushNs']) / 1e6, 3),
            'flushMs': round(sh['row']['flushNs'] / 1e6, 3),
        },
        'modes': by_mode,
        'comparisons': comparisons,
    }


def main() -> None:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('directory', type=Path)
    args = parser.parse_args()
    print(json.dumps(summarize(args.directory), indent=2))


if __name__ == '__main__':
    main()
