"""Measure post-flush p99 on exactly the same saved terrain across scheduling and compression policies."""
import argparse
import json
from pathlib import Path

if __package__:
    from . import flush_replay, mixed, priority_summary
else:
    import flush_replay, mixed, priority_summary


MODES = ('normal', 'high', 'taper')
STALL_MODES = MODES + ('fast', 'boost')
CLEAN_MODES = ('normal', 'clean', 'cleanhigh')


def metrics(rows):
    result = priority_summary.metrics(rows)
    tails = [r['follow'] for r in rows]
    result.update(
        firstMaxMs=max(f['tickNs'][0] for f in tails)/1e6,
        reportMaxMs=max(f['reportNs'] for f in tails)/1e6,
        first20Over50=sum(t > 50_000_000 for f in tails for t in f['tickNs'][:20]),
        laterOver50=sum(t > 50_000_000 for f in tails for t in f['tickNs'][20:]),
        afterFirstP99Ms=mixed.percentiles([t for f in tails for t in f['tickNs'][1:]])['p99']/1e6,
        followCpuSeconds=result['totalCpuSeconds'] - result['cpuSeconds'])
    return result


def summarize(reports, deferred=False, clean_mode=False):
    if deferred and clean_mode:
        raise ValueError('choose either deferred or clean mode')
    order = flush_replay.CLEAN_ORDER if clean_mode else (flush_replay.STALL_ORDER if deferred else flush_replay.ORDER)
    modes = CLEAN_MODES if clean_mode else (STALL_MODES if deferred else MODES)
    if tuple(r['name'] for r in reports) != order:
        raise ValueError('expected one capture and three ordered rounds')
    samples = {}
    for r in reports:
        flush_replay.validate(r, deferred, clean_mode)
        if (r['sha256'] != reports[0]['sha256']
                or r['row']['fingerprint'] != reports[0]['row']['fingerprint']):
            raise ValueError('artifact, world, region or sample mismatch')
        if r['name'] != 'freeze':
            samples[r['name']] = r['row']
    runs = {key: metrics([row]) for key, row in samples.items()}
    pooled = {mode: metrics([samples[mode+i] for i in '123']) for mode in modes}
    def lower(candidate, control):
        return {key: sum(runs[candidate+i][key] < runs[control+i][key] for i in '123')
                for key in ('followP99Ms', 'followOver50', 'followMaxMs', 'meanFlushMs',
                            'totalTickP99Ms', 'totalOver50', 'totalCpuSeconds')}

    result = dict(runs=runs, pooled=pooled, automaticEnable=False)
    if clean_mode:
        result['cleanLower'] = lower('clean', 'normal')
        result['cleanHighLower'] = lower('cleanhigh', 'normal')
        result['cleanHighVsClean'] = lower('cleanhigh', 'clean')
        for mode in modes:
            group = [r for r in reports if re_match_mode(r['name'], mode)]
            counts = [sum(r['row']['follow']['cleanCounts'][idx] for r in group) for idx in range(5)]
            pooled[mode].update(
                chunksLoaded=counts[0],
                chunksCleaned=counts[1],
                chunksKeptDirty=counts[2],
                entitiesAbsent=counts[3],
                entityNullSkipped=counts[4],
                payloadBytes=sum(r['recovery']['bytes'] for r in group),
                sectors=sum(r['recovery']['sectors'] for r in group),
                recovered=sum(r['recovery']['markers'] for r in group),
                neighbors=sum(r['recovery']['neighbors'] for r in group),
                fastStreams=sum(r['row']['follow']['queue']['fast'] for r in group),
                watchdogInPartial=sum(r['row']['watchdogFrames']['partial'] > 0 for r in group))
    else:
        result['taperLower'] = {mode: lower('taper', mode) for mode in ('normal', 'high')}
    if deferred:
        result['fastLower'] = lower('fast', 'normal')
        result['boostLower'] = lower('boost', 'high')
        result['boostVsNormal'] = lower('boost', 'normal')
        for mode in modes:
            group = [r for r in reports if r['name'].startswith(mode)]
            pooled[mode].update(
                payloadBytes=sum(r['recovery']['bytes'] for r in group),
                sectors=sum(r['recovery']['sectors'] for r in group),
                recovered=sum(r['recovery']['markers'] for r in group),
                fastStreams=sum(r['row']['follow']['queue']['fast'] for r in group),
                watchdogInPartial=sum(r['row']['watchdogFrames']['partial'] > 0 for r in group))
    return result


def re_match_mode(name, mode):
    return name in (mode + '1', mode + '2', mode + '3')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--deferred', action='store_true')
    group.add_argument('--clean', action='store_true')
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    print(json.dumps(summarize([json.loads(p.read_bytes()) for p in args.reports], args.deferred, args.clean), indent=2))
