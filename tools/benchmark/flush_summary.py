"""Validate independent ext4 MCProbe phase profiles. All timings are main-thread wall time."""
import argparse
import json
from pathlib import Path
import re
from statistics import median

if __package__:
    from . import mounted_storage, paired, worker_summary
else:
    import mounted_storage
    import paired
    import worker_summary


# Direct children only. Subtracting all descendants would double-count nested time.
CHILDREN = {
    'dispatch': ('saveEverything',),
    'saveEverything': ('players', 'diskCheck', 'global', 'world'),
    'global': ('levelDat', 'globalJoin'),
    'levelDat': ('writeLevel', 'replaceLevel'),
    'world': ('worldData', 'chunks', 'worldEvent'),
    'chunks': ('drain', 'storage'),
    'storage': ('cache',),
    'cache': ('chunkForce', 'poiForce', 'entityForce'),
}
WORLD_DATA = {
    'worldData': ('schedule', 'join'),
    'schedule': ('collect',),
    'collect': ('clocks', 'weather', 'overrides', 'random', 'raids', 'dragon', 'timers', 'border', 'other'),
}
PER_WORLD = {'world', 'worldData', 'worldEvent', 'chunks', 'drain', 'storage', 'schedule', 'join', 'collect'}


def commands(sample, tree, phases):
    columns, rows = sample['phaseColumns'], sample['phaseRows']
    expected = {'save', *(name + suffix for name in phases for suffix in ('Ns', 'Calls'))}
    if len(columns) != len(expected) or set(columns) != expected or len(rows) != 12 * len(sample['windows']):
        raise ValueError('unexpected phase layout or command count')
    window_ns = 0
    for number, values in enumerate(rows, 1):
        if len(values) != len(columns) or any(type(v) is not int or v < 0 for v in values):
            raise ValueError('invalid phase values')
        row = dict(zip(columns, values))
        if row['save'] != number:
            raise ValueError('unordered saves')
        for name in phases:
            calls = row[name + 'Calls']
            if name.endswith('Force') or name in tree.get('collect', ()):
                if (not calls and row[name + 'Ns']) or (name == 'chunkForce' and not calls):
                    raise ValueError('missing or inconsistent file or tag calls')
            elif calls != (9 if name == 'cache' else 3 if name in PER_WORLD else 1):
                raise ValueError(f'unexpected calls for {name}')
            if row[name + 'Ns'] < sum(row[c + 'Ns'] for c in tree.get(name, ())):
                raise ValueError(f'overlapping phase times under {name}')
        window_ns += row['dispatchNs']
        if number % 12 == 0:
            if not 0 < window_ns <= sample['windows'][number // 12 - 1]['saveNs']:
                raise ValueError('dispatches exceed measured window')
            window_ns = 0
        yield row


def analyze(report):
    if (report['schema'] != mounted_storage.FLUSH_SCHEMA or report['codec'] != 'deflate'
            or report['filesystemCompression'] != 'off'
            or any(not re.fullmatch('[0-9a-f]{64}', report['sha256'].get(k, ''))
                   for k in ('seed', 'server', 'probe', 'agent'))):
        raise ValueError('expected a traced ext4 default control')
    s = report['sample']
    worker_summary.validate_sample(s, trace=False)
    paired.check_region_sizes(s['regionUsage'])
    checkpoint = s['checkpoint']
    if (s['workers'] != 1 or s['policy'] != 'default' or s['checkpointBlocks'] != 98688
            or 'compression' in s or 'fastSlots' in s['regionUsage']
            or not re.fullmatch('[0-9a-f]{64}', s['checkpointRegionSha256'])
            or (checkpoint['interval'], checkpoint['cap'], checkpoint['leadTicks']) != (5, 4, 9)):
        raise ValueError('invalid control or checkpoint')
    counters = mounted_storage.autosave_counts(s, 'default')
    tree = CHILDREN | WORLD_DATA if 'joinNs' in s['phaseColumns'] else CHILDREN
    if 'ticketsNs' in s['phaseColumns'] and 'collect' in tree:
        tree['collect'] += ('tickets',)
    names = ['dispatch', *(name for children in tree.values() for name in children)]
    rows = list(commands(s, tree, names))
    if counters['flushes'] != 3 * (len(rows) + 1):
        raise ValueError('expected three world flushes for setup and every measured command')
    total = sum(r['dispatchNs'] for r in rows)
    # Select the same slow commands for every phase, rather than adding unrelated percentiles.
    slow = sorted(rows, key=lambda r: r['dispatchNs'], reverse=True)[:(len(rows) + 19) // 20]
    phases = {}
    for name in names:
        times = sorted(r[name + 'Ns'] for r in rows)
        own = sum(times) - sum(r[child + 'Ns'] for child in tree.get(name, ()) for r in rows)
        phases[name] = dict(calls=sum(r[name + 'Calls'] for r in rows), totalMs=sum(times) / 1e6,
                            meanMs=sum(times) / len(rows) / 1e6, medianMs=median(times) / 1e6,
                            slowCommandMeanMs=sum(r[name + 'Ns'] for r in slow) / len(slow) / 1e6,
                            p95Ms=times[(95 * len(times) - 1) // 100] / 1e6, maxMs=times[-1] / 1e6,
                            inclusivePercent=100 * sum(times) / total, exclusivePercent=100 * own / total)
    return dict(saves=len(rows), probeSaveMs=sum(w['saveNs'] for w in s['windows']) / 1e6,
                phases=phases, slowCommandCount=len(slow), worstCommand=slow[0])


def summarize(reports):
    runs = [analyze(r) for r in reports]
    if (not runs or len({r['saves'] for r in runs}) != 1
            or any(r['sha256'] != reports[0]['sha256'] for r in reports)
            or any(r['phases'].keys() != runs[0]['phases'].keys() for r in runs)):
        raise ValueError('expected matching input hashes, phases and durations')
    return dict(runs=runs, automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('profiles', type=Path, nargs='+')
    args = parser.parse_args()
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in args.profiles]), indent=2))
