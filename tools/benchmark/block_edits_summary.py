"""Summarize matched block-edit trials without hiding the synchronous flush tick."""
import json
from pathlib import Path
from statistics import median
import sys

if __package__:
    from . import block_edits
else:
    import block_edits


def distribution(values):
    ordered = sorted(values)
    return dict(count=len(values), p99Ms=ordered[(99 * len(ordered) - 1) // 100] / 1e6,
                worstMs=ordered[-1] / 1e6, over50=sum(v > 50_000_000 for v in ordered))


def describe(rows):
    follow = [r['follow'] for r in rows]
    active = [t for r in rows for t in r['tickNs'][:-1]]
    flush_ticks = [r['tickNs'][-1] for r in rows]
    post = [t for f in follow for t in f['tickNs']]
    seconds = sum(f['elapsedNs'] for f in follow) / 1e9
    # Both CPU and IO in the follow report are cumulative from TERRAIN_START.
    return dict(active=distribution(active), flushTicks=distribution(flush_ticks),
                post20=distribution([t for f in follow for t in f['tickNs'][:20]]),
                postRest=distribution([t for f in follow for t in f['tickNs'][20:]]),
                post=distribution(post), allTicks=distribution(active + flush_ticks + post),
                chunks=distribution([t for r in rows for t in r['chunkNs']]),
                edits=distribution([t for r in rows for t in r['editNs']]),
                flushMedianMs=median(r['flushNs'] for r in rows) / 1e6,
                elapsedSeconds=seconds, observedTps=(len(active) + len(rows) + len(post)) / seconds,
                chunksPerActiveSecond=96 * len(rows) * 1e9 / sum(r['elapsedNs'] - r['flushNs'] for r in rows),
                cpuSeconds=sum(f['cpuNs'] for f in follow) / 1e9,
                peakHeapBytes=max(f['heapBytes'] for f in follow), peakRssBytes=max(f['rssBytes'] for f in follow),
                readBytes=sum(f['io']['read_bytes'] for f in follow),
                writeBytes=sum(f['io']['write_bytes'] for f in follow),
                watchdogs=sum(r['watchdog'] for r in rows), resizes=sum(r['growth'] for r in rows),
                startTasks=sum(r['postFlush'][2] for r in rows), yields=sum(r['postFlush'][3] for r in rows),
                longestDrainMs=max(r['postFlush'][5] for r in rows) / 1e6,
                maxPending=max(r['postFlush'][6] for r in rows),
                outstandingAtEnd=[[f['settled'][i] - f['settled'][i+1] for i in range(0, 10, 2)] for f in follow])


def summarize(reports):
    if set(reports) != set(block_edits.ORDER):
        raise ValueError('expected three complete pairs')
    first = reports['base1']
    for name, report in reports.items():
        block_edits.validate(report)
        if (name != report['name'] or report['sha256'] != first['sha256']
                or report['row']['fingerprint'] != first['row']['fingerprint']
                or report['recovery']['neighbors'] != first['recovery']['neighbors']):
            raise ValueError('unmatched trials')
    groups = {key: describe([reports[key + str(i)]['row'] for i in (1, 2, 3)]) for key in ('base', 'budget')}
    wins = 0
    for i in ('1', '2', '3'):
        base, candidate = (distribution(reports[key + i]['row']['follow']['tickNs']) for key in ('base', 'budget'))
        wins += candidate['p99Ms'] < base['p99Ms'] and candidate['over50'] <= base['over50']
    base, candidate = groups['base'], groups['budget']
    pooled = (candidate['post']['p99Ms'] < base['post']['p99Ms']
              and candidate['post']['over50'] <= base['post']['over50'])
    exercised = all(reports['budget' + i]['row']['postFlush'][3] > 0 for i in ('1', '2', '3'))
    return dict(**groups, pairedPostWins=wins, pooledPostImproved=pooled,
                exercised=exercised, automaticEnable=False)


if __name__ == '__main__':
    directory = Path(sys.argv[1])
    print(json.dumps(summarize({name: json.loads((directory / (name + '.json')).read_text())
                                for name in block_edits.ORDER}), indent=2))
