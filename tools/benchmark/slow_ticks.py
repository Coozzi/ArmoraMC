"""Says for every slow tick of gameplay.py reports what the server thread did: it ran, it waited for a CPU, or neither (the collector
stopped it, or it waited for a lock or a disk). For waits it also shows how much of the CPUs other programs took at that time.
usage: slow_ticks.py REPORT... [--over MS] [--all]"""
import argparse, bisect, json
from pathlib import Path


def around(load, begin, end):
    """[share of all CPUs that other programs took, CPUs that this test took] between the last sample before and the first after."""
    if not load:
        return None
    times = [t for t, _, _ in load]
    a, b = max(0, bisect.bisect_right(times, begin) - 1), min(len(load) - 1, bisect.bisect_left(times, end))
    span = load[b][0] - load[a][0]
    if span <= 0:
        return None
    everything, own = ((load[b][i] - load[a][i]) / span for i in (1, 2))
    return max(0, everything - own), own


def cause(tick):
    """The largest part of the time that the tick was late."""
    rest = tick['ms'] - tick['ran'] - tick['waited']
    return max((tick['waited'], 'waited for a CPU'), (tick['gc'], 'collector'), (rest - tick['gc'], 'blocked'), (tick['ran'], 'work'))[1]


def slow(run, over):
    ends = {s['tick'] - 1: s for s in run['slow']}
    for i, ns in enumerate(run['ns']):
        if ns > over * 1e6:
            s = ends.get(i, {})
            end = s.get('endMs')
            yield dict(tick=i, ms=ns / 1e6, ran=min(run['ranNs'][i], ns) / 1e6, waited=min(run['waitedNs'][i], ns) / 1e6, gc=s.get('gcMs', 0),
                       others=end and around(run.get('hostLoad'), end - ns / 1e6, end))


if __name__ == '__main__':
    p = argparse.ArgumentParser(description=__doc__); p.add_argument('reports', nargs='+', type=Path); p.add_argument('--over', type=float, default=50); p.add_argument('--all', action='store_true')
    a = p.parse_args(); total = {}
    for f in a.reports:
        for run in json.loads(f.read_text())['runs']:
            if 'ranNs' not in run:
                print(f.name, run['name'], 'has no CPU time per tick'); continue
            row = total.setdefault(run['name'], {})
            for t in slow(run, a.over):
                kind = cause(t); row[kind] = row.get(kind, 0) + 1
                if a.all:
                    o = t['others']; print(f"{f.stem} {run['name']:7} tick {t['tick']:5} {t['ms']:6.1f} ms: ran {t['ran']:.1f}, waited {t['waited']:.1f}, collector {t['gc']}, {kind}" + (f"; other programs {o[0]:.1f} CPUs, this test {o[1]:.1f}" if o else ''))
    for name, row in total.items():
        print(f'{name:8} over {a.over:g} ms: {sum(row.values())}', ', '.join(f'{k} {v}' for k, v in sorted(row.items(), key=lambda x: -x[1])))
