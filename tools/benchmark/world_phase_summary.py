"""Summarise world-phase results from file_flush_phone.py runs into a per-arm markdown table.

Each arm is a comma-separated list of result JSON files. The first 5 rows are warmups and are
dropped; the remaining 20 rows are reduced to medians in milliseconds. Ticks are pooled across
the runs of an arm for over-50 ms counts, p99, worst tick and TPS.
"""
import argparse
import json
import math
import statistics
from pathlib import Path

WARMUP = 5
MS = 10 ** 6
TIMING = ('command', 'saveEverything', 'total', 'players', 'global', 'event', 'data', 'wait', 'chunks', 'loop',
          'drain', 'sync', 'disk', 'dispatch', 'chunkOther', 'worldFiles', 'cpuS', 'peakHeapMiB', 'rssMiB',
          'writeMiB')
ROWS = (('Blocking command', 'command'), ('saveEverything', 'saveEverything'), ('saveAllChunks', 'total'), ('Player pass', 'players'),
        ('Global save', 'global'), ('World events', 'event'), ('World data preparation', 'data'),
        ('World data wait', 'wait'), ('Chunk phase', 'chunks'), ('Chunk loop', 'loop'),
        ('Chunk queue drain', 'drain'), ('Region sync', 'sync'), ('Other chunk work', 'chunkOther'),
        ('Low disk space check', 'disk'), ('Command dispatch outside saveEverything', 'dispatch'),
        ('World files per save', 'worldFiles'), ('Ticks over 50 ms', 'over50'), ('Tick p99', 'p99'),
        ('Worst tick', 'worst'), ('TPS', 'tps'), ('JVM CPU s', 'cpuS'), ('Peak heap MiB', 'peakHeapMiB'),
        ('End RSS MiB', 'rssMiB'), ('Process write MiB', 'writeMiB'))


def run_metrics(result):
    """Medians of the measured rows (ms) plus per-run counters and the raw tick and elapsed arrays."""
    samples = result['samples'][WARMUP:]
    worlds = [dict(zip(result['worldColumns'], row)) for row in result['worldSamples'][WARMUP:]]
    pairs = list(zip(samples, worlds))
    median = statistics.median
    m = {'command': median(s[0] for s, _ in pairs) / MS, 'players': median(s[1] for s, _ in pairs) / MS}
    for key in ('saveEverything', 'total', 'global', 'event', 'data', 'wait', 'chunks', 'loop', 'drain', 'sync',
                'disk'):
        m[key] = median(w[key] for w in worlds) / MS
    m['dispatch'] = median(s[0] - w['saveEverything'] for s, w in pairs) / MS
    m['chunkOther'] = median(w['chunks'] - w['loop'] - w['drain'] - w['sync'] for w in worlds) / MS
    m['worldFiles'] = median(w['worldFiles'] for w in worlds)
    m['cpuS'] = result['cpuNs'] / 1e9
    m['peakHeapMiB'] = result['peakHeap'] / 2 ** 20
    m['rssMiB'] = result['endRss'] / 2 ** 20
    m['writeMiB'] = result['ioWriteBytes'] / 2 ** 20
    m['tickNs'] = result['tickNs']
    m['elapsedNs'] = result['elapsedNs']
    return m


def arm_summary(results):
    """Per-arm medians of run metrics plus tick statistics pooled over all runs (no raw arrays)."""
    runs = [run_metrics(r) for r in results]
    summary = {key: statistics.median(run[key] for run in runs) for key in TIMING}
    ticks = sorted(t for run in runs for t in run['tickNs'])
    elapsed = sum(run['elapsedNs'] for run in runs)
    summary.update(over50=sum(t > 50 * MS for t in ticks), ticks=len(ticks),
                   p99=ticks[math.ceil(0.99 * len(ticks)) - 1] / MS, worst=ticks[-1] / MS,
                   tps=len(ticks) / (elapsed / 1e9), runs=len(runs))
    return summary


def cell(summary, key):
    if key == 'over50':
        return f"{summary['over50']}/{summary['ticks']}"
    if key == 'tps':
        return f"{summary['tps']:.3f}"
    if key in ('worldFiles', 'runs'):
        return f"{summary[key]:g}"
    return f"{summary[key]:.2f}"


def pct(base, new):
    return f"{(new - base) / base * 100:+.1f}%" if base else 'n/a'


def render(arms):
    names = list(arms)
    lines = ['| Metric | ' + ' | '.join(names) + ' |', '|' + '---|' * (len(names) + 1)]
    for label, key in ROWS:
        lines.append(f'| {label} | ' + ' | '.join(cell(arms[n], key) for n in names) + ' |')
    base = arms[names[0]]
    for n in names[1:]:
        deltas = ', '.join(f"{k} {pct(base[k], arms[n][k])}" for k in ('command', 'wait', 'p99'))
        lines.append(f'{n} vs {names[0]}: {deltas}')
    return '\n'.join(lines)


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--arm', action='append', required=True, metavar='NAME=path1,path2,...')
    parser.add_argument('--json', type=Path, metavar='OUT')
    args = parser.parse_args(argv)
    if args.json and args.json.exists():
        parser.error(f'{args.json} already exists')
    arms = {}
    for spec in args.arm:
        name, _, paths = spec.partition('=')
        if not name or not paths or name in arms:
            parser.error(f'invalid or duplicate --arm {spec!r}')
        arms[name] = arm_summary([json.loads(Path(p).read_text(encoding='utf-8')) for p in paths.split(',')])
    print(render(arms))
    if args.json:
        with args.json.open('x', encoding='utf-8') as stream:
            json.dump(arms, stream, indent=2)
            stream.write('\n')
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
