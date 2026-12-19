"""Paired normal-terrain trials on fresh, private Linux fixtures."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import tempfile
import time

if __package__:
    from . import compare, mixed, worker_matrix
else:
    import compare, mixed, worker_matrix


ORDER = ('base1', 'reuse1', 'reuse2', 'base2', 'base3', 'reuse3')
SCHEMA = 'armoramc.section-nbt.v1'
PRIORITY_ORDER = ('normal1', 'high1', 'high2', 'normal2', 'normal3', 'high3')
PRIORITY_SCHEMA = 'armoramc.flush-priority.v1'
QUEUE_KEYS = {'serializations', 'serializeWaitNs', 'encodes', 'encodeWaitNs', 'busy',
              'streams', 'fast', 'flushes', 'drainNs'}


def parse_follow(line):
    header, before, after, returned, settled, ticks, *details = line.split('TERRAIN_FOLLOW ', 1)[1].split('|')
    mode, elapsed, cpu, heap, counts = header.split(' ', 4)
    promoted, partial, full = json.loads(counts)

    def status(raw):
        kind, *pairs = raw.split()
        fields = dict(pair.split('=') for pair in pairs)
        if kind != 'default' or fields.keys() != QUEUE_KEYS or len(pairs) != len(fields):
            raise ValueError('unexpected queue configuration')
        return {key: int(value) for key, value in fields.items()}

    if mode not in ('true', 'false'):
        raise ValueError('invalid flush priority')
    start, end = status(before), status(after)
    extra = {}
    if details:
        taper, report_ns, *clean_details = details
        if taper not in ('true', 'false'):
            raise ValueError('invalid taper flag')
        extra.update(taper=taper == 'true', reportNs=int(report_ns))
        if clean_details:
            if len(clean_details) != 2 or clean_details[0] not in ('true', 'false'):
                raise ValueError('invalid clean-load follow details')
            clean_counts = json.loads(clean_details[1])
            if len(clean_counts) != 5 or any(type(n) is not int or n < 0 for n in clean_counts):
                raise ValueError('invalid clean-load counters')
            extra.update(clean=clean_details[0] == 'true', cleanCounts=clean_counts)
    return dict(**extra, high=mode == 'true', elapsedNs=int(elapsed), cpuNs=int(cpu), heapBytes=int(heap),
                promoted=promoted, partialNs=partial, fullNs=full,
                queue={k: end[k]-v for k, v in start.items()},
                returned=json.loads(returned), settled=json.loads(settled), tickNs=json.loads(ticks))


def validate_follow(row, high, taper=False, fast=False, clean=None):
    f = row['follow']
    q = f['queue']
    counters = [f['promoted'], f['partialNs'], f['fullNs'], *q.values(), *f['returned'], *f['settled']]
    if clean is not None:
        if f.get('clean') is not clean or 'cleanCounts' not in f or len(f['cleanCounts']) != 5:
            raise ValueError('invalid clean-load flag or counters')
        counters.extend(f['cleanCounts'])
    if (f['high'] is not high or bool(f['promoted']) != high or f.get('taper', False) is not taper
            or (taper and f['promoted'] >= q['serializations'])
            or any(type(n) is not int or n < 0 for n in counters)
            or not 0 < f['partialNs'] + f['fullNs'] <= row['flushNs']
            or q.keys() != QUEUE_KEYS or bool(q['fast']) != fast or q['fast'] > q['streams'] or not q['flushes']
            or not q['serializations'] or not q['encodes']
            or len(f['returned']) != 10 or len(f['settled']) != 10
            or len(f['tickNs']) != 240 or any(type(n) is not int or n <= 0 for n in f['tickNs'])
            or f['elapsedNs'] <= row['elapsedNs']
            or any(f[k] < row[k] for k in ('cpuNs', 'heapBytes', 'rssBytes'))
            or f['io'].keys() != row['io'].keys() or any(f['io'][k] < v for k, v in row['io'].items())):
        raise ValueError('invalid priority, drain, follow-up or resources')


def parse(lines, phase, enabled):
    def records(key):
        return [line.split(key, 1)[1] for line in lines if key in line]
    done, = records('TERRAIN_DONE ')
    generated, cached, elapsed, cpu, heap, save, reads, writes, sample = done.split()
    if (generated != str(phase == 'generate').lower() or cached != str(enabled).lower()
            or not re.fullmatch('[0-9a-f]{1,8}', sample)
            or sum('Saved the game' in line for line in lines) != 1):
        raise ValueError('unexpected terrain mode, sample or flush count')
    latency, = records('TERRAIN_LATENCY ')
    watchdog = sum('The server has not responded for' in l for l in lines)
    return dict(elapsedNs=int(elapsed), cpuNs=int(cpu), heapBytes=int(heap), flushNs=int(save), watchdog=watchdog,
                decodeHits=int(reads), encodeHits=int(writes), fingerprint=sample,
                chunkNs=json.loads(latency), tickNs=[n for row in records('TERRAIN_TICKS ') for n in json.loads(row)])


def validate_row(r, enabled):
    if (not 192 <= len(r['tickNs']) <= 6000 or len(r['chunkNs']) != 96
            or any(type(n) is not int or n <= 0 for n in r['chunkNs'] + r['tickNs'])
            or not 0 < r['flushNs'] <= r['tickNs'][-1] <= r['elapsedNs']
            or any(r[k] <= 0 for k in ('cpuNs', 'heapBytes', 'rssBytes'))
            or set(r['io']) != {'rchar', 'wchar', 'read_bytes', 'write_bytes', 'cancelled_write_bytes'}
            or min(r['io'].values()) < 0 or min(r['decodeHits'], r['encodeHits']) < 0):
        raise ValueError('invalid timings or resources')
    if not enabled and (r['decodeHits'] or r['encodeHits']):
        raise ValueError('control reused palettes')


def validate(report):
    if report['name'] not in {SCHEMA: ORDER, PRIORITY_SCHEMA: PRIORITY_ORDER}.get(report['schema'], ()):
        raise ValueError('unknown terrain trial')
    if set(report['sha256']) != {'probe', 'server', 'seed'} or any(
            not re.fullmatch('[0-9a-f]{64}', h) for h in report['sha256'].values()):
        raise ValueError('missing artifact identity')
    enabled = report['name'].startswith('reuse')
    if (report['generate']['fingerprint'] != report['load']['fingerprint']
            or not re.fullmatch('[0-9a-f]{1,8}', report['load']['fingerprint'])
            or report['capturedBytes'] <= 8192):
        raise ValueError('pre-shutdown sample mismatch or missing region')
    for phase in ('generate', 'load'):
        r = report[phase]
        validate_row(r, enabled)
        if report['schema'] == PRIORITY_SCHEMA:
            validate_follow(r, report['name'].startswith('high'))
    if enabled and (not report['generate']['encodeHits'] or not report['load']['decodeHits']):
        raise ValueError('candidate did not exercise both paths')


def properties():
    lines = compare.PROPERTIES.read_text().splitlines()
    lines = [s for s in lines if not s.startswith(('level-type=', 'generator-settings='))]
    return '\n'.join(lines + ['level-type=minecraft:normal', ''])


def wait(server, marker, timeout):
    deadline = time.monotonic() + timeout
    while True:
        try:
            line = server.wait(marker + r'|MCProbe.*generated an exception', deadline - time.monotonic())
            if marker not in line:
                raise RuntimeError('terrain probe task failed')
            return line
        except RuntimeError:
            # The shared reader treats any ERROR line mentioning MCProbe as a
            # plugin failure. A watchdog stack frame identifies the caller only.
            recent = server.all_lines[-100:]
            if (recent and re.search(r'\sMCProbe\.jar//org\.mcserver\.test\.TerrainProbe\$1\.run\(TerrainProbe\.java:\d+\)$', recent[-1])
                    and any('The server has not responded for' in s for s in recent)
                    and any('SaveAllCommand.saveAll(' in s for s in recent)):
                continue
            for item in recent:
                if 'ERROR' in item or 'Exception' in item:
                    print(item, flush=True)
            raise


def measure(fixture, jar, phase, options, enabled=False, profile=False, high=None, taper=False, deferred=False, fast=False, clean=None, observe=None):
    region = fixture / 'world' / mixed.REGION
    captured = None
    (fixture / 'server.properties').write_text(properties())
    server = compare.Server(jar, fixture, 'OFF', workers=1, env=dict(os.environ, JAVA_TOOL_OPTIONS=options))
    try:
        server.wait(r'Done \(', 300)
        compare.check_workers(server, 1)
        offset = len(server.all_lines)
        pid = server.proc.pid
        server.command('mcprobe ' + phase)
        wait(server, 'TERRAIN_START', 60)
        initial = mixed.io(pid)
        print(phase, 'ready', flush=True)
        # Use the command's own completion line. No reporting, hashing or disk inspection
        # on the server thread during the 240 follow-up ticks.
        if deferred:
            wait(server, 'Saved the game', 360)
            after = mixed.io(pid)
            primary_rss = compare.rss_hwm(pid)
        wait(server, 'TERRAIN_DONE ', 80 if deferred else 360)
        if not deferred:
            after = mixed.io(pid)
            primary_rss = compare.rss_hwm(pid)
        row = parse(server.all_lines[offset:], phase, enabled)
        if deferred:
            lines = server.all_lines[offset:]
            row['watchdogFrames'] = {key: sum(token in line for line in lines) for key, token in (
                ('partial', 'MoonriseRegionFileIO.partialFlush('), ('full', 'MoonriseRegionFileIO.flush('),
                ('force', 'MoonriseRegionFileIO.flushRegionStorages('))}
            if any('Failed to save chunk' in line or 'Exception when flushing' in line
                   or 'Serialization task for chunk data failed' in line for line in lines):
                raise ValueError('server reported a failed save')
        if profile:
            raw, = (s.split('TERRAIN_TRACE ', 1)[1] for s in server.all_lines[offset:] if 'TERRAIN_TRACE ' in s)
            trace = json.loads(raw)
            if (len(trace['saves']) != 1 or trace['saves'][0]['wallNs'] != row['flushNs']
                    or set(trace['stages']) != {'snapshot', 'serialize', 'encode', 'write'}):
                raise ValueError('incomplete save trace')
            row['trace'] = trace
        row.update(io={k: after[k]-v for k, v in initial.items()}, rssBytes=primary_rss)
        if phase == 'generate' and not deferred:
            captured = region.read_bytes()
            if captured != region.read_bytes():
                raise ValueError('region still changing after flush')
        if high is not None:
            follow = parse_follow(wait(server, 'TERRAIN_FOLLOW ', 80))
            final = mixed.io(pid)
            follow.update(io={k: final[k]-v for k, v in initial.items()}, rssBytes=compare.rss_hwm(pid))
            row['follow'] = follow
            validate_follow(row, high, taper, fast, clean)
        if deferred:
            captured = region.read_bytes()
            if captured != region.read_bytes():
                raise ValueError('region still changing after observation')
        if observe is not None:
            observe(row, server.all_lines[offset:])
        print(phase, 'complete', row['fingerprint'], flush=True)
    finally:
        server.stop()
    return row, captured


def run(seed, jar, name, output, profile=False):
    compare.validate_seed(seed, require_native=False, new_world=True)
    priority = name in PRIORITY_ORDER
    if name not in ORDER + PRIORITY_ORDER or output.exists() or (priority and profile):
        raise ValueError('expected a new, named trial')
    enabled = name.startswith('reuse')
    options = os.environ.get('JAVA_TOOL_OPTIONS', '') + ' -Darmoramc.trackSectionNbt=true'
    if enabled:
        options += ' -Darmoramc.sectionNbt=true'
    if profile:
        options += ' -Darmoramc.profileSaveStages=true'
    if priority:
        options += ' -Darmoramc.trackFlushPriority=true -Darmoramc.trackSaveQueue=true'
        options += ' -Darmoramc.prioritizeFlush=' + str(name.startswith('high')).lower()
    report = dict(name=name, schema=PRIORITY_SCHEMA if priority else SCHEMA,
                  sha256=worker_matrix.input_hashes(seed, jar))
    with tempfile.TemporaryDirectory(prefix='terrain-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        region = fixture / 'world' / mixed.REGION
        for phase in ('generate', 'load'):
            high = name.startswith('high') if priority else None
            row, captured = measure(fixture, jar, phase, options, enabled, profile, high)
            report[phase] = row
            if phase == 'generate':
                # Only replace our stopped disposable copy. Retain the neighbouring regions.
                report['capturedBytes'] = len(captured)
                region.write_bytes(captured)
    validate(report)
    if profile:
        report['schema'] = 'armoramc.section-nbt-profile.v1'
    with output.open('x') as stream:
        json.dump(report, stream)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('name', choices=ORDER + PRIORITY_ORDER)
    parser.add_argument('output', type=Path)
    parser.add_argument('--profile', action='store_true', help='separate JFR diagnostic, excluded from timing pairs')
    run(**vars(parser.parse_args()))
