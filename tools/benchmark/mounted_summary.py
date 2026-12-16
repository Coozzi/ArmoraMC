"""Compare storage use and timings from independent test worlds on the same filesystem type."""
import argparse
import json
from pathlib import Path
import re
from statistics import median

if __package__:
    from . import mounted_storage, paired, worker_summary, world_flush
else:
    import mounted_storage
    import paired
    import worker_summary
    import world_flush


ORDER = (('deflate', 'lz4', 'none'), ('lz4', 'none', 'deflate'), ('none', 'deflate', 'lz4'))


def summarize(reports, *, checkpoints=False, autosave=False, compression_soak=False):
    if not reports:
        raise ValueError('missing storage reports')
    if compression_soak:
        autosave = True
    if autosave:
        checkpoints = True
        if compression_soak and len(reports) != 3:
            raise ValueError('expected default, fast and queue runs')
        if not compression_soak and len(reports) != 2:
            raise ValueError('expected one fixed and one candidate run')
    hashes = reports[0]['sha256']
    if any(not re.fullmatch('[0-9a-f]{64}', hashes.get(k, '')) for k in ('server', 'probe', 'seed')):
        raise ValueError('invalid artifact digest')
    settings = set()
    rows = []
    durations = set()
    schema = mounted_storage.CHECKPOINT_SCHEMA if checkpoints else mounted_storage.SCHEMA
    if autosave:
        schema = reports[0]['schema']
        if schema not in (mounted_storage.AUTOSAVE_SCHEMA, mounted_storage.EXT4_AUTOSAVE_SCHEMA):
            raise ValueError('invalid autosave schema')
    for report in reports:
        if report['schema'] != schema or report['sha256'] != hashes:
            raise ValueError('different schemas, artifacts or seeds')
        codec, level = report['codec'], report['filesystemCompression']
        if schema == mounted_storage.EXT4_AUTOSAVE_SCHEMA and level != 'off':
            raise ValueError('unexpected ext4 compression setting')
        if codec not in mounted_storage.CODECS or level not in mounted_storage.LEVELS:
            raise ValueError('unknown setting')
        if checkpoints and settings and (codec, level) not in settings:
            raise ValueError('mixed checkpoint compression settings')
        if not checkpoints and (codec, level) in settings:
            raise ValueError('duplicate setting')
        settings.add((codec, level))
        sample = report['sample']
        if ('autosave' in sample) != autosave or ('policy' in sample) != autosave:
            raise ValueError('autosave data must be analyzed separately')
        if ('checkpoint' in sample) != checkpoints:
            raise ValueError('checkpoint data must be analyzed separately')
        worker_summary.validate_sample(sample, trace=False)
        if sample['workers'] != 1 or 'compression' in sample:
            raise ValueError('unexpected worker or DEFLATE override')
        windows, ticks = sample['windows'], sample['ticks']
        durations.add(ticks['count'])
        usage = sample['regionUsage']
        paired.check_region_sizes(usage)
        if ('fastSlots' in usage) != (sample.get('policy') == 'queue'):
            raise ValueError('unexpected mixed header evidence')
        for key in ('initialDataBytes', 'finalDataBytes'):
            value = report[key]
            if type(value) is not int or value <= 0 or value % 4096:
                raise ValueError('invalid filesystem allocation')
        rows.append(dict(codec=codec, filesystemCompression=level,
                         saves=sum(w['saves'] for w in windows),
                         saveMs=sum(w['saveNs'] for w in windows) / 1e6,
                         tickP99Ms=ticks['p99Ns'] / 1e6, maxTickMs=ticks['maxNs'] / 1e6,
                         ticksOver50ms=ticks['overBudget'],
                         jvmCpuMs=sum(w['cpuNs'] for w in windows) / 1e6,
                         maxSampledHeapMiB=max(w['heapUsedBytes'] for w in windows) / 1048576,
                         payloadBytes=usage['payloadBytes'], editedSectors=sum(usage['chunkSectors']),
                         worldFileBytes=usage['worldBytes'], dataKiB=report['finalDataBytes'] // 1024))
        if checkpoints:
            size = sample.get('checkpointRegionBytes')
            if (sample.get('checkpointBlocks') != 98688 or type(size) is not int or not 8192 < size <= 32 << 20
                    or not re.fullmatch('[0-9a-f]{64}', sample.get('checkpointRegionSha256', ''))):
                raise ValueError('missing verified pre-shutdown checkpoint')
            checkpoint = sample['checkpoint']
            if (set(checkpoint) != {'interval', 'cap', 'leadTicks', 'eligibleBefore', 'eligibleDuring'}
                    or any(type(v) is not int or v < 0 for v in checkpoint.values()) or checkpoint['leadTicks'] != 9):
                raise ValueError('invalid checkpoint counters')
            config = (checkpoint['interval'], checkpoint['cap'])
            expected = list(mounted_storage.CHECKPOINTS)
            if autosave:
                mode = sample['policy']
                if config != mounted_storage.CHECKPOINTS['spread'] or any(r.get('mode') == mode for r in rows):
                    raise ValueError('expected different policies with identical spread settings')
                rows[-1]['counters'] = mounted_storage.autosave_counts(sample, mode)
                if mode in world_flush.MODES:
                    if (schema != mounted_storage.EXT4_AUTOSAVE_SCHEMA or codec != 'deflate'
                            or sample.get('markerReloads') != 2 or not rows[-1]['counters']['waitNs']):
                        raise ValueError('world flush trial requires both marker reloads and measured waits')
                    if (reports[0]['sample']['policy'] not in world_flush.MODES
                            or sample['autosave']['order'] != reports[0]['sample']['autosave']['order']):
                        raise ValueError('WorldSaveEvent order changed')
                    timings = world_flush.commands(sample, mode)
                    rows[-1]['slowSaves'] = [c for c in timings if c['tickNs'] > 50_000_000]
                    rows[-1]['otherSlowTicks'] = ticks['overBudget'] - len(rows[-1]['slowSaves'])
                    if rows[-1]['otherSlowTicks'] < 0:
                        raise ValueError('slow saves exceed slow ticks')
                if mode in mounted_storage.TICKET_MODES and (
                        codec != 'deflate' or schema != mounted_storage.EXT4_AUTOSAVE_SCHEMA):
                    raise ValueError('invalid ticket comparison settings')
                if mode in mounted_storage.COMPRESSION_POLICIES:
                    # The reader requires all 16 flags to match in either fixed mode.
                    slots = usage.get('fastSlots', 16 if mode == 'fast' else 0)
                    if codec != 'deflate' or type(slots) is not int or not 0 <= slots <= 16:
                        raise ValueError('invalid queue compression evidence')
                    rows[-1]['fastSlots'] = slots
            else:
                if len(rows) > len(expected) or config != mounted_storage.CHECKPOINTS[expected[len(rows) - 1]]:
                    raise ValueError('expected control then spread settings')
                mode = expected[len(rows) - 1]
            delta = paired.status_counts(sample['status'])['eligible'] - sample['statusBeforeStorage']['eligible']
            if checkpoint['eligibleBefore'] + checkpoint['eligibleDuring'] > delta:
                raise ValueError('checkpoint counters exceed total eligible repacks')
            rows[-1].update(mode=mode, checkpoint=checkpoint, eligibleTotal=delta)
    if len(durations) != 1:
        raise ValueError('mixed trial durations')
    if compression_soak:
        if {row['mode'] for row in rows} != set(mounted_storage.COMPRESSION_POLICIES):
            raise ValueError('expected default, fast and queue runs')
        for report, row in zip(reports, rows):
            row.update(soak_metrics(report['sample'], row['counters']))
    elif autosave:
        policies = {row['mode'] for row in rows}
        if policies not in ({'fixed', 'tick'}, {'fixed', 'adaptive'}, set(mounted_storage.BATCH_POLICIES),
                            set(mounted_storage.QUEUE_POLICIES), set(mounted_storage.TICKET_POLICIES),
                            {'ticket-control', 'ticket-observe'}, set(world_flush.MODES)):
            raise ValueError('missing matching autosave baseline')
    if checkpoints and not autosave and len(rows) != len(mounted_storage.CHECKPOINTS):
        raise ValueError('incomplete checkpoint comparison')
    return dict(ticksPerRun=durations.pop(), runs=rows, automaticEnable=False)


def soak_metrics(sample, counts):
    """One JVM per policy. Window trends are descriptive, never independent rounds."""
    windows = sample['windows']
    if len(windows) < 50:
        raise ValueError('expected at least 50 windows per compression policy')
    if sample['policy'] == 'queue' and not 0 < counts['fast'] < counts['streams']:
        raise ValueError('queue run must exercise both compression levels')
    if not all(w['cpuNs'] > 0 for w in windows):
        raise ValueError('missing JVM CPU timings')
    slow_windows = sum(w['tickMaxNs'] > 50_000_000 for w in windows)
    if not slow_windows <= sample['ticks']['overBudget'] <= slow_windows * 120:
        raise ValueError('over-budget tick count conflicts with window maxima')
    edge = len(windows) // 5
    elapsed = sum(w['elapsedNs'] for w in windows)
    return dict(elapsedSeconds=elapsed / 1e9, effectiveTps=sample['ticks']['count'] * 1e9 / elapsed,
                tickP95Ms=sample['ticks']['p95Ns'] / 1e6, windowsOver50ms=slow_windows,
                initialWindowSaveMs=median(w['saveNs'] for w in windows[:edge]) / 1e6,
                finalWindowSaveMs=median(w['saveNs'] for w in windows[-edge:]) / 1e6,
                gcCount=windows[-1]['gcCount'], gcMs=windows[-1]['gcMs'],
                meanSerializeWaitMs=counts['serializeWaitNs'] / counts['serializations'] / 1e6,
                meanEncodeWaitMs=counts['encodeWaitNs'] / counts['encodes'] / 1e6,
                meanDrainMs=counts['drainNs'] / counts['flushes'] / 1e6,
                fastStreamPercent=100 * counts['fast'] / counts['streams'])


def autosave_rounds(reports, *, batch=False, queue=False, tickets=False, worlds=False):
    """Compare independent JVM pairs in the order they ran."""
    if len(reports) < 6 or len(reports) % 2:
        raise ValueError('expected at least three complete autosave pairs')
    runs = []
    if sum((batch, queue, tickets, worlds)) > 1:
        raise ValueError('choose one comparison')
    modes = mounted_storage.BATCH_POLICIES if batch else ('fixed', 'tick')
    if queue:
        modes = mounted_storage.QUEUE_POLICIES
    if tickets:
        modes = mounted_storage.TICKET_POLICIES
    if worlds:
        modes = world_flush.MODES
    groups = {mode: [] for mode in modes}
    durations = set()
    fields = ('saveMs', 'tickP99Ms', 'maxTickMs', 'ticksOver50ms', 'jvmCpuMs', 'maxSampledHeapMiB')
    for index in range(0, len(reports), 2):
        pair = reports[index:index + 2]
        result = summarize(pair, autosave=True)
        durations.add(result['ticksPerRun'])
        number = index // 2 + 1
        expected = modes if number % 2 else modes[::-1]
        for mode, report, row in zip(expected, pair, result['runs']):
            if (mode != row['mode'] or report['schema'] != reports[0]['schema']
                    or report['sha256'] != reports[0]['sha256']
                    or any(row[k] != reports[0][k] for k in ('codec', 'filesystemCompression'))):
                raise ValueError('mixed inputs or incorrect autosave order')
            sample = report['sample']
            metrics = dict(saveNs=sum(w['saveNs'] for w in sample['windows']), tickP99Ns=sample['ticks']['p99Ns'])
            groups[mode].append(dict(round=number, variant=mode, metrics=metrics))
            if worlds and sample['autosave']['order'] != reports[0]['sample']['autosave']['order']:
                raise ValueError('WorldSaveEvent order differs across rounds')
            if tickets or worlds:
                windows = sample['windows']
                row['elapsedNs'] = sum(w['elapsedNs'] for w in windows)
                row['slowWindows'] = [
                    dict(window=i + 1, maxTickMs=w['tickMaxNs'] / 1e6, tickP99Ms=w['tickP99Ns'] / 1e6,
                         saveMs=w['saveNs'] / 1e6, gcMs=w['gcMs'] - (windows[i - 1]['gcMs'] if i else 0))
                    for i, w in enumerate(windows) if w['tickMaxNs'] > 50_000_000
                ]
                if not len(row['slowWindows']) <= row['ticksOver50ms'] <= len(row['slowWindows']) * 120:
                    raise ValueError('over-budget tick count conflicts with window maxima')
            runs.append(dict(row, round=number))
    if len(durations) != 1:
        raise ValueError('mixed trial durations')
    medians = {mode: {k: median(r[k] for r in runs if r['mode'] == mode) for k in fields} for mode in groups}
    if batch or queue or tickets or worlds:
        for mode in modes:
            rows = [r['counters'] for r in runs if r['mode'] == mode]
            medians[mode]['counters'] = {key: median(row[key] for row in rows) for key in rows[0]}
    ticks_per_run = durations.pop()
    comparison = paired.summarize(groups, *modes)
    if tickets or worlds:
        # A median can conceal isolated long stalls. Preserve all trials for review.
        totals = {}
        for mode in modes:
            rows = [r for r in runs if r['mode'] == mode]
            totals[mode] = dict(worstTickMs=max(r['maxTickMs'] for r in rows),
                                ticksOver50ms=sum(r['ticksOver50ms'] for r in rows),
                                saveMs=sum(r['saveMs'] for r in rows),
                                jvmCpuMs=sum(r['jvmCpuMs'] for r in rows),
                                effectiveTps=len(rows) * ticks_per_run * 1e9 / sum(r['elapsedNs'] for r in rows))
            for key in (('written', 'skipped') if tickets else ('overlap', 'worlds', 'waitNs')):
                totals[mode][key] = sum(r['counters'][key] for r in rows)
        comparison['allRuns'] = totals
        comparison['worstTickRegressed'] = totals[modes[1]]['worstTickMs'] > totals[modes[0]]['worstTickMs']
    return dict(ticksPerRun=ticks_per_run, runs=runs, medians=medians, automaticEnable=False,
                filesystem='ext4' if reports[0]['schema'] == mounted_storage.EXT4_AUTOSAVE_SCHEMA else 'btrfs',
                comparison=comparison)


def codec_rounds(reports):
    """Use one independent JVM per codec per round. Inputs are in execution order."""
    if len(reports) != 9:
        raise ValueError('expected three complete rounds')
    groups = {codec: [] for codec in ORDER[0]}
    runs = []
    durations = set()
    for index, codecs in enumerate(ORDER):
        group = reports[3 * index:3 * index + 3]
        result = summarize(group)
        durations.add(result['ticksPerRun'])
        for codec, report, row in zip(codecs, group, result['runs']):
            if (report['sha256'] != reports[0]['sha256'] or row['codec'] != codec
                    or row['filesystemCompression'] != 'zstd:-1'):
                raise ValueError('different artifacts, seed, level or run order')
            sample = report['sample']
            metrics = dict(saveNs=sum(w['saveNs'] for w in sample['windows']), tickP99Ns=sample['ticks']['p99Ns'])
            groups[codec].append(dict(round=index + 1, variant=codec, metrics=metrics))
            runs.append(dict(row, round=index + 1))
    if len(durations) != 1:
        raise ValueError('mixed trial durations')
    medians = {codec: {field: median(row[field] for row in runs if row['codec'] == codec)
                       for field in ('saveMs', 'tickP99Ms', 'jvmCpuMs', 'dataKiB', 'worldFileBytes')}
               for codec in groups}
    return dict(ticksPerRun=durations.pop(), runs=runs, medians=medians,
                comparisons=[paired.summarize(groups, 'deflate', codec) for codec in ('lz4', 'none')],
                automaticEnable=False)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--codec-rounds', action='store_true', help='nine Zstd -1 trials in rotating order')
    mode.add_argument('--checkpoints', action='store_true', help='control and spread trial, in that order')
    mode.add_argument('--autosave', action='store_true', help='one matching baseline and candidate spread trial')
    mode.add_argument('--batch-rounds', action='store_true', help='at least three alternating observe and batch pairs')
    mode.add_argument('--queue-rounds', action='store_true', help='at least three alternating default and queue pairs')
    mode.add_argument('--ticket-rounds', action='store_true', help='at least three alternating ticket-control and ticket-skip pairs')
    mode.add_argument('--world-rounds', action='store_true', help='at least three alternating serial and parallel flush pairs')
    mode.add_argument('--compression-soak', action='store_true', help='default, fast and queue with 50+ windows each')
    mode.add_argument('--tick-rounds', action='store_true', help='at least three alternating fixed and tick pairs')
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    data = [json.loads(p.read_bytes()) for p in args.reports]
    if args.tick_rounds or args.batch_rounds or args.queue_rounds or args.ticket_rounds or args.world_rounds:
        result = autosave_rounds(data, batch=args.batch_rounds, queue=args.queue_rounds,
                                 tickets=args.ticket_rounds, worlds=args.world_rounds)
    elif args.codec_rounds:
        result = codec_rounds(data)
    else:
        result = summarize(data, checkpoints=args.checkpoints, autosave=args.autosave,
                           compression_soak=args.compression_soak)
    print(json.dumps(result, indent=2))
