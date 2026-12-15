"""Compare save cost and tick latency within each benchmark round."""
from __future__ import annotations

import argparse
import json
import re
from pathlib import Path
from statistics import median


STATUS_RE = re.compile(r'mode=(OFF|NATIVE)\s+kernel=([^\s]+)\s+eligible=(\d+)\s+calls=(\d+)\s+nativeNs=(\d+)\s+fallback=(\d+)\s+mismatch=(\d+)\s+bufferBytes=(\d+)')


def status_counts(line: str) -> dict[str, int | str]:
    m = STATUS_RE.search(line)
    if not m:
        raise ValueError('malformed native status: ' + line)
    return {'mode': m.group(1), 'kernel': m.group(2), 'eligible': int(m.group(3)),
            'calls': int(m.group(4)), 'nativeNs': int(m.group(5)),
            'fallback': int(m.group(6)), 'mismatch': int(m.group(7)),
            'bufferBytes': int(m.group(8))}


def check_status(expected, status, before):
    after = status_counts(status)
    kernel = 'neon' if expected == 'NATIVE' else 'none'
    for record in ([after] if before is None else [before, after]):
        if record['mode'] != expected or record['kernel'] != kernel:
            raise ValueError('unexpected mode or kernel')
        if any(type(record[k]) is not int or record[k] < 0
               for k in ('eligible', 'calls', 'fallback', 'mismatch')):
            raise ValueError('invalid native counters')
        if record['fallback'] or record['mismatch']:
            raise ValueError('native fallback or mismatch recorded')
        if expected == 'OFF' and record['calls']:
            raise ValueError('OFF mode must have zero native calls')
    start = before if before is not None else {'eligible': 0, 'calls': 0}
    eligible = after['eligible'] - start['eligible']
    if eligible <= 0:
        raise ValueError('eligible counter did not increase')
    if expected == 'NATIVE' and after['calls'] - start['calls'] != eligible:
        raise ValueError('native calls must cover the eligible workload')


def _rounds(rows, label):
    indexed = {}
    for row in rows:
        number = row['round']
        if type(number) is not int or number < 1 or number in indexed or row['variant'] != label:
            raise ValueError(f'invalid or duplicate {label} round: {number}')
        metrics = row['metrics']
        if 'phaseMetrics' in row and metrics != row['phaseMetrics']['storage']:
            raise ValueError('split metrics must match storage')
        for field in ('saveNs', 'tickP99Ns'):
            if type(metrics[field]) is not int or metrics[field] <= 0:
                raise ValueError(f'{field} must be a positive integer')
        indexed[number] = metrics
    return indexed


def summarize(samples, baseline='OFF', candidate='NATIVE'):
    left = _rounds(samples.get(baseline, []), baseline)
    right = _rounds(samples.get(candidate, []), candidate)
    if len(left) < 3 or left.keys() != right.keys() or set(left) != set(range(1, len(left) + 1)):
        raise ValueError('at least three complete consecutive pairs required, starting at round 1')
    pairs = []
    for number in sorted(left):
        a, b = left[number], right[number]
        save_gain = b['saveNs'] < a['saveNs']
        bounded = b['tickP99Ns'] * 100 <= a['tickP99Ns'] * 102
        pairs.append({
            'round': number,
            'saveChangePct': 100 * (b['saveNs'] - a['saveNs']) / a['saveNs'],
            'p99ChangePct': 100 * (b['tickP99Ns'] - a['tickP99Ns']) / a['tickP99Ns'],
            'saveImproved': save_gain, 'p99Within2Percent': bounded,
            'bothPassed': save_gain and bounded,
        })
    medians = {label: {key: median(row[key] for row in rows.values())
                       for key in ('saveNs', 'tickP99Ns')}
               for label, rows in ((baseline, left), (candidate, right))}
    a, b = medians[baseline], medians[candidate]
    faster = b['saveNs'] < a['saveNs']
    bounded = b['tickP99Ns'] * 100 <= a['tickP99Ns'] * 102
    passed = sum(p['bothPassed'] for p in pairs)
    return {
        'baseline': baseline, 'candidate': candidate,
        'medians': medians, 'saveImproved': faster, 'p99Within2Percent': bounded,
        'pairs': pairs, 'pairsPassed': passed,
        'medianPairedSaveChangePct': median(p['saveChangePct'] for p in pairs),
        'medianPairedP99ChangePct': median(p['p99ChangePct'] for p in pairs),
        'consistentImprovement': faster and bounded and passed * 2 > len(pairs),
    }


def check_region_usage(row):
    if row.get('preparedBlocks') != 98304 or 'trace' in row:
        raise ValueError('expected varied chunks without tracing')
    if row['round'] == 1 and row.get('reloadedBlocks') != 98688:
        raise ValueError('missing verified restart with default compression')
    check_region_sizes(row['regionUsage'])


def check_region_sizes(usage):
    sectors = usage['chunkSectors']
    if len(sectors) != 16 or any(type(n) is not int or not 1 <= n <= 255 for n in sectors):
        raise ValueError('invalid chunk sector count')
    for field in ('payloadBytes', 'regionBytes', 'worldBytes', 'worldAllocatedBytes'):
        value = usage[field]
        if field == 'worldAllocatedBytes' and value is None:
            continue  # st_blocks is not available on Windows.
        if type(value) is not int or value <= 0:
            raise ValueError('invalid byte counter')
    if (usage['payloadBytes'] + 5 * 16 > sum(sectors) * 4096
            or not (2 + sum(sectors)) * 4096 <= usage['regionBytes'] <= usage['worldBytes']):
        raise ValueError('inconsistent region sizes')


def analyze(report):
    schema = report['schema']
    labels = {
        'mcserver.compare.v0.2.0-alpha': ('OFF', 'NATIVE'),
        'mcserver.compare.v0.3.0-alpha': ('OFF', 'NATIVE'),
        'mcserver.compare.v0.4.0-alpha': ('OFF', 'NATIVE'),
        'armoramc.readout.server.v1': ('GENERAL', 'SPECIALIZED'),
        'armoramc.flush.server.v1': ('POLL', 'SIGNAL'),
        'armoramc.deflate.server.v1': ('DEFAULT', 'FAST'),
    }
    if schema not in labels:
        raise ValueError('unknown comparison schema')
    compression = schema == 'armoramc.deflate.server.v1'
    control = compression or schema in ('armoramc.readout.server.v1', 'armoramc.flush.server.v1')
    if control and (report['rounds'] < 4 or report['rounds'] % 2):
        raise ValueError('Java controls require complete, balanced rounds')
    split = schema != 'mcserver.compare.v0.2.0-alpha'
    if schema == 'mcserver.compare.v0.4.0-alpha':
        if report['workload'] not in ('combined', 'split'):
            raise ValueError('unknown workload')
        split = report['workload'] == 'split'
    for label in labels[schema]:
        rows = report['samples'][label]
        if type(report['rounds']) is not int or len(rows) != report['rounds']:
            raise ValueError('unexpected round count')
        for row in rows:
            if compression:
                check_region_usage(row)
            if control:
                first = labels[schema][0 if row['round'] % 2 else 1]
                if row['position'] != (1 if label == first else 2):
                    raise ValueError('incorrect Java control run order')
            before = row['statusBeforeStorage'] if split else None
            if split and not isinstance(before, dict):
                raise ValueError('missing pre-storage counters')
            check_status('NATIVE' if label == 'NATIVE' else 'OFF', row['status'], before)
            m = row['metrics']
            if (('phaseMetrics' in row) != split or (m['ticks'], m['saves'], m['chunks']) != (120, 12, 16)
                    or (m['genNs'] != 0 if split else m['genNs'] <= 0) or m['editNs'] <= 0):
                raise ValueError('wrong workload or phase')
            if split:
                g = row['phaseMetrics']['generate']
                if (g['ticks'], g['chunks'], g['saves'], g['editNs'], g['saveNs']) != (120, 16, 0, 0, 0) or g['genNs'] <= 0:
                    raise ValueError('wrong generation workload')
    result = summarize(report['samples'], *labels[schema])
    if compression:
        result['sizeMedians'] = {}
        for label in labels[schema]:
            sizes = [r['regionUsage'] for r in report['samples'][label]]
            stats = {'chunkSectors': median(sum(u['chunkSectors']) for u in sizes)}
            for key in ('payloadBytes', 'regionBytes', 'worldBytes', 'worldAllocatedBytes'):
                values = [u[key] for u in sizes]
                stats[key] = None if None in values else median(values)
            result['sizeMedians'][label] = stats
        result['automaticEnable'] = False
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('report', type=Path)
    args = parser.parse_args()
    try:
        print(json.dumps(analyze(json.loads(args.report.read_text(encoding='utf-8'))), indent=2))
    except (OSError, KeyError, ValueError, TypeError) as exc:
        parser.error(str(exc))
