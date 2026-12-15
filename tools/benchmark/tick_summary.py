"""Match slow ticks to saves and JFR pauses in a separate diagnostic JVM."""
import argparse
import json
from pathlib import Path

if __package__:
    from . import worker_summary
else:
    import worker_summary


def details(report):
    sample = report['sample']
    _, is_trace = worker_summary.validate_report(report, allow_fast_trace=True)
    if not is_trace or 'tickNs' not in sample['trace'] or 'tickGcNs' not in sample['trace']:
        raise ValueError('expected a separate worker trace')
    trace, metrics = sample['trace'], sample['windows'][0]
    ticks, pauses = trace['tickNs'], trace['tickGcNs']
    if len(ticks) != 120 or len(pauses) != 120:
        raise ValueError('missing tick samples')
    if any(type(t) is not int or type(g) is not int or t <= 0 or not 0 <= g <= t
           for t, g in zip(ticks, pauses)):
        raise ValueError('invalid tick or GC pause')
    ordered = sorted(ticks)
    if [ordered[i] for i in (113, 118, 119)] != [metrics[k] for k in ('tickP95Ns', 'tickP99Ns', 'tickMaxNs')]:
        raise ValueError('profile percentiles disagree with tick record')
    rows = []
    for index, (duration, pause) in enumerate(zip(ticks, pauses)):
        # MCProbe invokes a single synchronous save at steps 0, 10, ..., 110.
        save = trace['saves'][index // 10] if index % 10 == 0 else None
        saved = save['wallNs'] if save else 0
        if saved > duration:
            raise ValueError('save duration exceeds its tick')
        rows.append(dict(tick=index + 1, tickMs=duration / 1e6, saveMs=saved / 1e6,
                         tickGcMs=pause / 1e6, saveGcMs=save['gcPauseNs'] / 1e6 if save else 0,
                         flushWaitMs=save['flushWaitNs'] / 1e6 if save else 0))
    return dict(workers=sample['workers'], compression=sample['compression'],
                overBudget=sum(t > 50_000_000 for t in ticks),
                worst=max(rows, key=lambda r: r['tickMs']),
                over100ms=[row for row in rows if row['tickMs'] > 100])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    print(json.dumps([details(json.loads(p.read_text(encoding='utf-8'))) for p in args.reports], indent=2))
