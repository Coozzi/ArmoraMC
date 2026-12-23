"""Compare two servers from the reports of gameplay.py, pair by pair, and judge the difference by limits.

Each report must hold pairs of neighbouring runs, one of each server. The difference of a value is the median of its paired
differences. Slow ticks (over50) are added up over all runs instead, because single runs have few of them.

  gameplay_summary.py REPORT... --base purpur --candidate armora --limit "p99<=-3" --limit "over50<=-20%" \\
      --limit "monsters>=-10%" --limit "entities>=-5%" --limit "max<=+50"

A limit that asks for a gain, like the first two, must also hold its direction in more than half of the pairs. Limits need at
least four pairs. Always limit monsters and entities as well: a server that spawns fewer mobs is faster for the wrong reason.
Always limit max too, because one long stall is only one slow tick. intervalP99 and intervalMax are the time from tick to tick,
which also holds the work that a server does between its ticks.

Exit code 0: every limit holds. 1: a limit fails. A run that proves nothing (missing, throttled, faulty log) is an error."""
import argparse
import json
import math
import re
import statistics
from pathlib import Path

from gameplay import TOTAL, percentile

LIMIT = re.compile(r'^(\w+)(<=|>=)([+-]?\d+(?:\.\d+)?)(%?)$')
LEAST_PAIRS = 4


def values(run):
    row = dict(run['summary'])
    cpu = run['threadCpuMs']
    row['serverCpuPerTick'] = cpu['Server thread'][0] / len(run['ns'])
    row['loadedChunks'] = statistics.mean(p[0] for p in run['population'])
    row['entities'] = statistics.mean(p[1] for p in run['population'])
    row['monsters'] = statistics.mean(p[2] for p in run['population'])
    row['intervalP99'] = percentile(run['intervalNs'], 99) / 1e6
    row['intervalMax'] = max(run['intervalNs']) / 1e6
    row['peakRssMiB'] = run.get('peakRssMiB')
    if threads := run.get('kernelThreadMs'):
        whole = threads[TOTAL][0] if TOTAL in threads else sum(t[0] for t in threads.values())
        row['processCpuPerTick'] = whole / len(run['ns'])
        row['mainWaitPerTick'] = threads['Server thread'][1] / len(run['ns'])
    return {k: v for k, v in row.items() if isinstance(v, (int, float))}


def keys(rows):
    """The values that every run has."""
    return [k for k in rows[0][0] if all(k in side for row in rows for side in row)]


def check(run, settings, servers, known):
    def reject(reason):
        raise ValueError(f"{run['name']}: {reason}")
    if len(run['ns']) != settings['seconds'] * 20:
        reject(f"{len(run['ns'])} ticks instead of {settings['seconds'] * 20}")
    if run.get('throttled'):
        reject('the machine throttled')
    if bad := [line for line in run['badLines'] if not any(re.search(k, line) for k in known)]:
        reject('log: ' + bad[0][:200])
    if run.get('flown') is not None and run['flown'] < 0.98:
        reject(f"explorers have only flown {run['flown']} of their way")
    jar, flags = servers.setdefault(run['name'], (run['sha256'], run['flags']))
    if jar != run['sha256']:
        reject('another JAR than before')
    if flags != run['flags']:
        reject('other flags than before')


def pairs(reports, base, candidate, known=()):
    """[(values of base, values of candidate)] for each pair. Raises ValueError for anything that is no fair comparison."""
    out, servers = [], {}
    for report in reports:
        if report['settings'] != reports[0]['settings'] or report['probe'] != reports[0]['probe']:
            raise ValueError('reports with different settings')
        runs = [r for r in report['runs'] if r['name'] in (base, candidate)]
        names = [r['name'] for r in runs]
        for name in (base, candidate):
            if (planned := report.get('planned', names).count(name)) != names.count(name):
                raise ValueError(f'{names.count(name)} runs of {name} instead of {planned}')
        if len(runs) % 2:
            raise ValueError('a run is missing')
        for one, two in zip(runs[::2], runs[1::2]):
            if one['name'] == two['name']:
                raise ValueError('two runs of the same arm in one pair')
            for run in (one, two):
                check(run, report['settings'], servers, known)
            out.append((values(one), values(two)) if one['name'] == base else (values(two), values(one)))
    if not out:
        raise ValueError('no pairs')
    if servers[base] == servers[candidate]:
        raise ValueError('the same JAR with the same flags, nothing to compare')
    return out


def difference(rows, key):
    """(absolute, percent)"""
    if key == 'over50':
        a, b = sum(x[key] for x, _ in rows), sum(y[key] for _, y in rows)
        change = b - a
    else:
        a = statistics.median(x[key] for x, _ in rows)
        change = statistics.median(y[key] - x[key] for x, y in rows)
    return change, 100 * change / a if a else math.copysign(math.inf, change) if change else 0.0


def direction(rows, key, higher):
    """In how many pairs the candidate is higher, or lower."""
    return sum(y[key] > x[key] if higher else y[key] < x[key] for x, y in rows)


def judge(rows, limits):
    """The limits that do not hold, as text."""
    if limits and len(rows) < LEAST_PAIRS:
        raise ValueError(f'{len(rows)} pairs, a judgement needs {LEAST_PAIRS}')
    failed = []
    for limit in limits:
        match = LIMIT.match(limit)
        if not match or match[1] not in keys(rows):
            raise ValueError('unknown limit ' + limit)
        key, side, number, percent = match.groups()
        change = difference(rows, key)[bool(percent)]
        if not (change <= float(number) if side == '<=' else change >= float(number)):
            shown = f'{change:+.1f}%' if percent else f'{change:+.2f}'
            failed.append(f'{key} {shown}, limit {side}{number}{percent}')
            continue
        higher, gain = side == '>=', float(number) > 0 if side == '>=' else float(number) < 0
        if gain and (agree := direction(rows, key, higher)) * 2 <= len(rows):
            failed.append(f"{key} {'higher' if higher else 'lower'} in only {agree} of {len(rows)} pairs")
    return failed


def table(rows, base, candidate):
    lines = [f"{'':17}{base:>10}{candidate:>10}{'change':>10}{'':>9}  {candidate} lower in"]
    for key in keys(rows):
        a, b = (statistics.median(row[side][key] for row in rows) for side in (0, 1))
        if key == 'over50':
            a, b = (sum(row[side][key] for row in rows) for side in (0, 1))
        change, percent = difference(rows, key)
        lines.append(f'{key:17}{a:10.2f}{b:10.2f}{change:+10.2f}{percent:+8.1f}%  {direction(rows, key, False)} of {len(rows)} pairs')
    return '\n'.join(lines)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('reports', nargs='+', type=Path)
    parser.add_argument('--base', required=True)
    parser.add_argument('--candidate', required=True)
    parser.add_argument('--limit', action='append', default=[])
    parser.add_argument('--known', action='append', default=[], help='regular expression of a log line that is no fault on this machine')
    args = parser.parse_args()
    rows = pairs([json.loads(p.read_text()) for p in args.reports], args.base, args.candidate, args.known)
    print(table(rows, args.base, args.candidate))
    failed = judge(rows, args.limit)
    if args.limit:
        print('\n'.join(['FAIL', *failed]) if failed else 'PASS')
    raise SystemExit(bool(failed))
