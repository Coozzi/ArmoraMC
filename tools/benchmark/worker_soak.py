"""Run a sustained varied storage load or an isolated queue trace on a disposable seed."""
import argparse
import json
import re
import shutil
import tempfile
from pathlib import Path

if __package__:
    from . import compare, paired, readout_compare, region_usage, trace_saves
else:
    import compare
    import paired
    import readout_compare
    import region_usage
    import trace_saves


DONE = re.compile(r'SOAK_DONE windows=(\d+) ticks=(\d+) p95Ns=(\d+) p99Ns=(\d+) maxNs=(\d+) overBudget=(\d+)$')
CHECKPOINT = re.compile(r'CHECKPOINT interval=(\d+) cap=(\d+) lead=(\d+)$')
CHECKPOINT_DONE = re.compile(r'CHECKPOINT_DONE saves=(\d+) before=(\d+) during=(\d+)$')


def checkpoint_counts(lines, expected, windows):
    settings = [m.groups() for m in map(CHECKPOINT.search, lines) if m]
    totals = [m.groups() for m in map(CHECKPOINT_DONE.search, lines) if m]
    if len(settings) != 1 or tuple(map(int, settings[0])) != (*expected, 9):
        raise ValueError('unexpected autosave settings or checkpoint lead')
    if len(totals) != 1 or int(totals[0][0]) != 12 * windows:
        raise ValueError('missing or incomplete checkpoint counters')
    return dict(interval=expected[0], cap=expected[1], leadTicks=9,
                eligibleBefore=int(totals[0][1]), eligibleDuring=int(totals[0][2]))


def check_startup(server, workers, *, fast=False):
    server.wait(r'\[bootstrap\] Loading ArmoraMC 26\.3-DEV-', 300)
    server.wait(r'Enabling MCProbe v1\.0\b', 300)
    server.wait(r'Done \(', 180)
    compare.check_workers(server, workers)
    for cmd, marker in [('readout', 'READOUT specialized=true'), ('flushmode', 'FLUSH_MODE signal=false')]:
        server.command('mcprobe ' + cmd)
        if not server.wait(marker.split()[0], 20).endswith(marker):
            raise ValueError('unexpected setting: ' + cmd)
    compare.check_deflate(server, fast)


def autosave_status(server):
    server.command('mcprobe autosavestatus')
    return server.wait('AUTOSAVE_STATUS ', 20).split('AUTOSAVE_STATUS ', 1)[1]


def record(server, workers, windows, *, fast=False, checkpoint=None, inspect_autosave=False):
    check_startup(server, workers, fast=fast)
    start = len(server.all_lines)
    server.command('mcprobe generate')
    compare.collect_split_profile(server, 'generate', start)
    if inspect_autosave:
        baseline = autosave_status(server)
    start = len(server.all_lines)
    mode = 'checkpoint' if checkpoint else 'soak'
    server.command('mcprobe storage ' + (f'{mode} {windows}' if windows else 'trace varied'))
    marker_start = start
    if not server.wait('STORAGE_READY', 180).endswith('STORAGE_READY offset=0 varied=98304'):
        raise ValueError('unexpected prepared workload')
    if sum('Saved the game' in line for line in server.all_lines[start:]) != 1:
        raise ValueError('expected one setup flush')
    server.command('mcserver native status')
    before = paired.status_counts(server.wait(paired.STATUS_RE.pattern, 30))
    rows = []
    start = len(server.all_lines)
    for index in range(windows or 1):
        rows.append(compare.collect_split_profile(server, 'storage', len(server.all_lines)))
        if (index + 1) % 10 == 0:
            print(f'workers={workers} windows={index+1}/{windows}', flush=True)
    sample = dict(workers=workers, windows=rows, statusBeforeStorage=before)
    if windows:
        done = DONE.search(server.wait('SOAK_DONE', 20))
        if not done or int(done[1]) != windows:
            raise ValueError('incomplete soak')
        sample['ticks'] = dict(zip(('count', 'p95Ns', 'p99Ns', 'maxNs', 'overBudget'), map(int, done.groups()[1:])))
    server.command('mcserver native status')
    sample['status'] = paired.STATUS_RE.search(server.wait(paired.STATUS_RE.pattern, 30)).group()
    paired.check_status('OFF', sample['status'], before)
    if checkpoint:
        sample['checkpoint'] = checkpoint_counts(server.all_lines[marker_start:], checkpoint, windows)
    if inspect_autosave:
        sample['autosave'] = [baseline, autosave_status(server)]
    lines = server.all_lines[start:]
    traces = [line.split('SAVE_TRACE ', 1)[1] for line in lines if 'SAVE_TRACE ' in line]
    if len(traces) != (0 if windows else 1) or sum('Saved the game' in line for line in lines) != 12 * len(rows):
        raise ValueError('unexpected trace or save count')
    if traces:
        sample['trace'] = json.loads(traces[0])
        trace_saves.check_stages(sample['trace'])
        trace_saves.summarize(sample['trace'], rows[0]['saveNs'])
    return sample


def measure(seed, jar, workers, windows, *, fast=False, scratch=None):
    """Measure a fresh seed copy. Reopen sustained runs with default compression."""
    parent = Path(scratch or tempfile.gettempdir()).resolve(strict=True)
    if seed.resolve() in (parent, *parent.parents):
        raise ValueError('temporary copies must be outside the seed')
    with tempfile.TemporaryDirectory(prefix='armora-workers-', dir=parent) as tmp:
        fixture = Path(tmp) / 'fixture'
        shutil.copytree(seed, fixture)
        server = compare.Server(jar, fixture, 'FAST' if fast else 'DEFAULT', workers=workers, stages=not windows)
        try:
            sample = record(server, workers, windows, fast=fast)
        finally:
            server.stop()
        sample['regionUsage'] = region_usage.measure(fixture / 'world', fast)
        sample['compression'] = 'FAST' if fast else 'DEFAULT'
        if windows:
            sample['reloadedBlocks'] = compare.verify_reload(jar, fixture, 'DEFAULT')
    return sample


def run(seed, jar, output, workers, windows, *, fast=False):
    if fast and windows:
        raise ValueError('use compression_soak.py for paired fast compression runs')
    if windows != 0 and not 2 <= windows <= 100:
        raise ValueError('expected 2 to 100 windows or a separate trace')
    if output.exists():
        raise ValueError('refusing to overwrite report')
    compare.validate_seed(seed, require_native=False)
    hashes = readout_compare.input_hashes(seed, jar)
    sample = measure(seed, jar, workers, windows, fast=fast)
    if hashes != readout_compare.input_hashes(seed, jar):
        raise ValueError('artifacts changed during the run')
    schema = 'armoramc.fast-worker-trace.v1' if fast else ('armoramc.worker-soak.v1' if windows else 'armoramc.worker-trace.v1')
    report = dict(schema=schema,
                  sha256=hashes, sample=sample)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')
    print(f'PASS workers={workers} windows={windows} output={output.name}', flush=True)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--workers', type=int, required=True, choices=(1, 2))
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--trace', action='store_true', help='record one separate JFR window')
    parser.add_argument('--fast', action='store_true', help='use level 1 compression for a separate trace')
    mode.add_argument('--windows', type=int, choices=range(2, 101), metavar='2..100')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    run(args.seed, args.jar, args.output, args.workers, args.windows or 0, fast=args.fast)
