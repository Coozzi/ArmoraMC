"""Controlled Purpur vs ArmoraMC benchmark on a disposable synthetic fixture."""
from __future__ import annotations

import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import statistics
import subprocess
import sys
import tempfile
import threading
import time
from queue import Queue, Empty

if __package__:
    from . import paired, region_usage
else:
    import paired
    import region_usage

DEFLATE_LABELS = ('DEFAULT', 'FAST')
JAVA_CONTROLS = ('GENERAL', 'SPECIALIZED', 'POLL', 'SIGNAL') + DEFLATE_LABELS

REPO = Path(__file__).resolve().parents[2]
PROPERTIES = REPO / 'integration-tests' / 'server.properties'
METRIC_NAMES = ('ticks', 'saves', 'chunks', 'genNs', 'editNs', 'saveNs', 'tickMeanNs',
                'tickP95Ns', 'tickP99Ns', 'tickMaxNs', 'elapsedNs', 'cpuNs', 'heapUsedBytes', 'gcCount', 'gcMs')
PROFILE_RE = re.compile(r'\b' + r'\s+'.join(re.escape(k) + r'=(\d+)' for k in METRIC_NAMES) + r'\b')


def parse_split_profile(line: str, phase: str) -> dict[str, int]:
    values = parse_profile(line, phase)
    if phase == 'generate':
        if values['saves'] != 0 or values['genNs'] <= 0 or any(values[k] != 0 for k in ('editNs', 'saveNs')):
            raise ValueError('generate PROFILE must have saves=0, genNs>0, editNs=0, saveNs=0')
    elif phase == 'storage':
        if values['saves'] != 12 or values['genNs'] != 0 or values['saveNs'] <= 0 or values['editNs'] <= 0:
            raise ValueError('storage PROFILE must have saves=12, genNs=0, saveNs>0, editNs>0')
    else:
        raise ValueError('unknown PROFILE phase: ' + phase)
    return values


def collect_split_profile(server, phase: str, line_start: int) -> dict[str, int]:
    line = server.wait(r'PROFILE ticks=', 180)
    metrics = parse_split_profile(line, phase)
    saved = sum(bool(re.search(r'Saved the game', item)) for item in server.all_lines[line_start:])
    if phase == 'generate' and saved != 0:
        raise ValueError(f'expected zero Saved the game lines during generate phase, got {saved}')
    if phase == 'storage' and saved != 12:
        raise ValueError(f'expected exactly 12 measured Saved the game lines, got {saved}')
    return metrics


def parse_profile(line: str, split_phase: str | None = None) -> dict[str, int]:
    if 'PROFILE ' not in line:
        raise ValueError('missing PROFILE record')
    match = PROFILE_RE.search(line)
    if not match:
        raise ValueError('malformed PROFILE record')
    values = dict(zip(METRIC_NAMES, map(int, match.groups())))
    if any(values[k] <= 0 for k in ('ticks', 'chunks', 'elapsedNs')) or values['saves'] < 0:
        raise ValueError('profile counters must be positive')
    saves = 0 if split_phase == 'generate' else 12
    if values['ticks'] != 120 or values['saves'] != saves or values['chunks'] != 16:
        raise ValueError('profile workload counts differ from requested workload')
    return values


def collect_profile(server) -> dict[str, int]:
    """Profile records follow the probe's twelve save log lines in the console stream."""
    line = server.wait(r'PROFILE ticks=', 180)
    metrics = parse_profile(line)
    saved_count = sum(bool(re.search(r'Saved the game', item)) for item in server.all_lines)
    if saved_count != 12:
        raise ValueError(f'expected exactly 12 Saved the game log lines before PROFILE, got {saved_count}')
    return metrics


def activation_verdict(samples: dict[str, list[dict]]) -> dict:
    summary = paired.summarize(samples)
    return {**summary, 'eligibleForManualReview': summary['consistentImprovement'],
            'automaticEnable': False}


def validate_seed(seed: Path, *, require_native: bool = True, new_world: bool = False) -> None:
    required = ['plugins/MCProbe.jar', 'cache/mojang_26.3.jar',
                'server.properties', 'eula.txt', 'whitelist.json', 'mcserver.yml']
    if new_world:
        if (seed / 'world').exists():
            raise ValueError('expected uninitialized seed')
    else:
        required.append('world/level.dat')
    if require_native:
        required.append('libmc_native.so')
    missing = [p for p in required if not (seed / p).is_file()]
    if missing:
        raise ValueError('seed missing required files: ' + ', '.join(missing))
    if any(p.is_symlink() for p in [seed, *seed.rglob('*')]):
        raise ValueError('seed must not contain symlinks')
    plugin_files = {p.relative_to(seed / 'plugins').as_posix() for p in (seed / 'plugins').rglob('*') if p.is_file()}
    if plugin_files != {'MCProbe.jar'}:
        raise ValueError('plugins directory must contain MCProbe.jar only')
    if (seed / 'eula.txt').read_text().strip() != 'eula=true':
        raise ValueError('seed eula.txt must contain eula=true')
    if (seed / 'server.properties').read_bytes() != PROPERTIES.read_bytes():
        raise ValueError('seed server.properties must match integration-tests/server.properties')
    config = (seed / 'mcserver.yml').read_text()
    for required in (r'mode:\s*["\']OFF["\']', r'library:\s*libmc_native\.so',
                     r'abi-version:\s*1', r'palette-packing:\s*true', r'preferred:\s*neon',
                     r'scalar-fallback:\s*true', r'required:\s*\[\s*\]', r'enabled:\s*true'):
        if not re.search(required, config):
            raise ValueError('seed mcserver.yml must match deployment/mcserver.yml OFF defaults')
    if any((seed / name).exists() for name in ('versions', 'libraries')):
        raise ValueError('seed must omit versions and libraries')


class Server:
    def __init__(self, jar: Path, cwd: Path, mode: str, *, stages: bool = False, workers: int | None = None,
                 adaptive: bool = False, tick_budget: bool = False, chunk_saves: str | None = None,
                 queue_policy: str | None = None, flush_agent: Path | None = None,
                 ticket_policy: str | None = None, world_flush: str | None = None,
                 mixed: str | None = None, queue_agent: Path | None = None, env=None):
        args = ['java', '-Duser.language=en', '-Duser.country=US', '-Dterminal.jline=false',
                '-Dterminal.ansi=false', '-Xms512M', '-Xmx2150M', '-XX:ActiveProcessorCount=1',
                '--enable-native-access=ALL-UNNAMED']
        if mixed is not None or queue_agent is not None:
            if (mixed not in ('purpur', 'default', 'parallel') or mode != 'OFF' or workers != 1
                    or queue_agent is None or not queue_agent.is_file() or flush_agent or stages
                    or adaptive or tick_budget or chunk_saves or queue_policy or ticket_policy or world_flush):
                raise ValueError('expected isolated mixed storage mode')
            path = queue_agent.resolve()
            if '=' in str(path) or os.pathsep in str(path):
                raise ValueError('expected a plain queue agent path')
            args.extend([f'-Xbootclasspath/a:{path}', f'-javaagent:{path}'])
            if mixed == 'parallel':
                args.append('-Darmoramc.parallelWorldFlush=true')
        if flush_agent is not None:
            path = flush_agent.resolve(strict=True)
            if stages or mode != 'DEFAULT' or queue_policy != 'default' or '=' in str(path) or os.pathsep in str(path):
                raise ValueError('flush tracing requires the default compression control and a plain agent path')
            args.extend([f'-Xbootclasspath/a:{path}', f'-javaagent:{path}'])
        if stages:
            args.append('-Darmoramc.profileSaveStages=true')
        if (sum((adaptive, tick_budget, chunk_saves is not None, queue_policy is not None,
                 ticket_policy is not None, world_flush is not None)) > 1
                or chunk_saves not in (None, 'observe', 'batch')):
            raise ValueError('choose one autosave policy')
        if world_flush is not None:
            if world_flush not in ('serial', 'parallel') or mode != 'DEFAULT' or stages:
                raise ValueError('invalid world flush comparison')
            args.extend(['-Darmoramc.trackWorldFlush=true',
                         '-Darmoramc.parallelWorldFlush=' + str(world_flush == 'parallel').lower()])
        if ticket_policy is not None:
            if ticket_policy not in ('control', 'observe', 'skip') or mode != 'DEFAULT' or stages:
                raise ValueError('invalid ticket write comparison')
            args.extend(['-Darmoramc.trackTicketWrites=true', '-Darmoramc.ticketWrites=' + ticket_policy])
        if queue_policy is not None:
            required_mode = 'FAST' if queue_policy == 'fast' else 'DEFAULT'
            if queue_policy not in ('default', 'fast', 'queue') or mode != required_mode or stages:
                raise ValueError('invalid queue comparison')
            args.append('-Darmoramc.trackSaveQueue=true')
            args.append('-Darmoramc.queueDeflate=' + str(queue_policy == 'queue').lower())
        if chunk_saves:
            args.append('-Darmoramc.trackChunkSaves=true')
            args.append('-Darmoramc.coalesceChunkSaves=' + str(chunk_saves == 'batch').lower())
        if tick_budget:
            args.append('-Darmoramc.tickBudgetAutosave=true')
        if adaptive:
            args.append('-Darmoramc.adaptiveAutosave=true')
        if workers is not None:
            if type(workers) is not int or workers not in (1, 2):
                raise ValueError('expected one or two Moonrise workers')
            args.append(f'-DPaper.WorkerThreadCount={workers}')
        if mode == 'NATIVE':
            args.append('-Dmcserver.approved=true')
        if mode in JAVA_CONTROLS:
            args.append('-Darmoramc.fastRegionDeflate=' + str(mode == 'FAST').lower())
            args.append('-Darmoramc.disableUniformReadout=' + ('true' if mode == 'GENERAL' else 'false'))
            args.append('-Darmoramc.signalRegionFlush=' + ('true' if mode == 'SIGNAL' else 'false'))
        args += ['-jar', str(jar.resolve()), '--nogui']
        self.proc = subprocess.Popen(args, cwd=cwd, env=env, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace',
                                     bufsize=1)
        self.lines: Queue[str | None] = Queue()
        self.all_lines: list[str] = []
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.proc.stdout:
            line = re.sub(r'\x1b\[[0-9;?]*[a-zA-Z]', '', line)
            self.lines.put(line.rstrip())
        self.lines.put(None)

    def wait(self, pattern: str, timeout: float = 180) -> str:
        end = time.monotonic() + timeout
        while True:
            left = end - time.monotonic()
            if left <= 0:
                raise TimeoutError('timeout waiting for ' + pattern)
            try:
                line = self.lines.get(timeout=left)
            except Empty:
                raise TimeoutError('timeout waiting for ' + pattern)
            if line is None:
                raise RuntimeError('server exited before ' + pattern)
            self.all_lines.append(line)
            if re.search(r'(?i)\bERROR\b.*\bMCProbe\b|\bMCProbe\b.*\bERROR\b', line):
                raise RuntimeError('MCProbe reported an error: ' + line)
            if re.search(pattern, line):
                return line

    def command(self, command: str):
        if self.proc.poll() is not None:
            raise RuntimeError('server is not running')
        self.proc.stdin.write(command + '\n')
        self.proc.stdin.flush()

    def stop(self):
        if self.proc.poll() is None:
            self.command('stop')
            try:
                self.proc.wait(timeout=120)
            except subprocess.TimeoutExpired:
                self.proc.terminate()
                try:
                    self.proc.wait(timeout=10)
                except subprocess.TimeoutExpired:
                    self.proc.kill()
                    self.proc.wait()
                raise TimeoutError('server did not stop cleanly')
        if self.proc.returncode:
            raise RuntimeError('server exit code ' + str(self.proc.returncode))


def rss_hwm(pid: int) -> int | None:
    status = Path(f'/proc/{pid}/status')
    try:
        match = re.search(r'^VmHWM:\s+(\d+)\s+kB', status.read_text(), re.M)
        return int(match.group(1)) * 1024 if match else None
    except OSError:
        return None


def jar_hash(path: Path) -> str:
    h = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            h.update(chunk)
    return h.hexdigest()


def check_workers(server, workers):
    counts = [m.groups() for line in server.all_lines
              for m in re.finditer(r'Paper is using (\d+) worker threads, (\d+) I/O threads', line)]
    if counts != [(str(workers), '1')]:
        raise ValueError(f'worker and I/O thread settings not confirmed: {counts}')


def check_deflate(server, fast):
    server.command('mcprobe deflatemode')
    actual = server.wait(r'DEFLATE_MODE (?:fast=(?:true|false)|unavailable)', 20)
    if not actual.endswith('DEFLATE_MODE fast=' + str(fast).lower()):
        raise ValueError('region compression setting not confirmed: ' + actual)


def verify_reload(jar: Path, fixture: Path, label: str, *, center=False, markers=False) -> int:
    # Restore the exact loopback test settings after the first JVM has stopped.
    shutil.copyfile(PROPERTIES, fixture / 'server.properties')
    varied = label in DEFLATE_LABELS
    server = Server(jar, fixture, 'DEFAULT' if varied else label)
    try:
        server.wait(r'Enabling MCProbe v1\.0\b', 300)
        server.wait(r'Done \(', 180)
        if varied:
            check_deflate(server, False)
        if markers:
            server.command('mcprobe flush-verify')
            if not server.wait('FLUSH_VERIFY ', 30).endswith('FLUSH_VERIFY restored=true'):
                raise ValueError('missing WorldSaveEvent marker after restart')
        server.command('mcprobe verify-storage' + (' varied' if varied else ' center' if center else ''))
        expected = 98688 if varied else 384
        result = server.wait(r'RELOAD (?:blocks=|failed)', 120)
        if not result.endswith(f'RELOAD blocks={expected}'):
            raise ValueError('world reload verification failed: ' + result)
        return expected
    finally:
        server.stop()


def trial(label: str, jar: Path, seed: Path, expected: str, round_no: int, split: bool = False,
          *, trace_saves: bool = False, reload_world: bool = False, stages: bool = False,
          center: bool = False, capture_region: Path | None = None, workers: int | None = None) -> dict:
    control = label in JAVA_CONTROLS
    compression = label in DEFLATE_LABELS
    if workers is not None and not compression:
        raise ValueError('worker overrides require a compression control')
    if compression and (not split or trace_saves or expected != 'OFF'):
        raise ValueError('compression trials require split timing with native OFF and no tracing')
    if capture_region is not None and (not stages or not reload_world or capture_region.exists()):
        raise ValueError('region capture requires stages, verified reload and a new output path')
    if center and not stages:
        raise ValueError('center edits require a save-stage diagnostic')
    if stages and (not trace_saves or not split):
        raise ValueError('stage events require a diagnostic trace')
    if reload_world and not trace_saves:
        raise ValueError('reload checks belong to a separate diagnostic')
    if trace_saves and not control:
        raise ValueError('save trace is only for a separate Java diagnostic')
    if (control and (expected != 'OFF' or not split)) or (not control and expected != label):
        raise ValueError('inconsistent trial mode')
    with tempfile.TemporaryDirectory(prefix='mcserver-compare-') as temp:
        fixture = Path(temp) / 'fixture'
        shutil.copytree(seed, fixture)
        if label == 'NATIVE':
            config = (fixture / 'mcserver.yml').read_text()
            (fixture / 'mcserver.yml').write_text(re.sub(r'mode:\s*["\']OFF["\']', 'mode: "NATIVE"', config, count=1))
        options = {} if workers is None else {'workers': workers}
        server = Server(jar, fixture, label, stages=stages, **options)
        try:
            if label == 'PURPUR':
                server.wait(r'\[bootstrap\] Loading Purpur 26\.3-2662-HEAD@f819952', 300)
            else:
                server.wait(r'\[bootstrap\] Loading ArmoraMC 26\.3-DEV-', 300)
            server.wait(r'Enabling MCProbe v1\.0\b', 300)
            server.wait(r'Done \(', 180)
            if workers is not None:
                check_workers(server, workers)
            if control:
                server.command('mcprobe readout')
                actual = server.wait(r'READOUT (?:specialized=(?:true|false)|unavailable)', 20)
                if 'READOUT specialized=' + str(label != 'GENERAL').lower() not in actual:
                    raise ValueError('Java readout setting not confirmed: ' + actual)
                if label in ('POLL', 'SIGNAL') or compression:
                    server.command('mcprobe flushmode')
                    flush = server.wait(r'FLUSH_MODE (?:signal=(?:true|false)|unavailable)', 20)
                    if 'FLUSH_MODE signal=' + str(label == 'SIGNAL').lower() not in flush:
                        raise ValueError('region flush setting not confirmed: ' + flush)
                if compression:
                    check_deflate(server, label == 'FAST')
            started = time.monotonic()
            if split:
                generate_start = len(server.all_lines)
                server.command('mcprobe generate')
                generate = collect_split_profile(server, 'generate', generate_start)
                after_generate = len(server.all_lines)
                command = 'mcprobe storage trace' if trace_saves else 'mcprobe storage'
                server.command(command + (' varied' if compression else ' center' if center else ''))
                ready = server.wait(r'STORAGE_READY', 180)
                if compression and not ready.endswith('STORAGE_READY offset=0 varied=98304'):
                    raise ValueError('varied workload not confirmed')
                if stages and not ready.endswith('STORAGE_READY offset=' + ('8' if center else '0')):
                    raise ValueError('probe did not confirm the requested edit position')
                storage_start = len(server.all_lines)
                setup_saves = sum(bool(re.search(r'Saved the game', item))
                                  for item in server.all_lines[after_generate:storage_start])
                if setup_saves != 1:
                    raise ValueError(f'expected exactly one setup Saved the game line before STORAGE_READY, got {setup_saves}')
                status_before = None
                if label != 'PURPUR':
                    server.command('mcserver native status')
                    status_before = paired.status_counts(server.wait(paired.STATUS_RE.pattern, 30))
                storage = collect_split_profile(server, 'storage', storage_start)
                metrics = storage
            else:
                server.command('mcprobe profile')
                metrics = collect_profile(server)
                status_before = None
            status = None
            if label != 'PURPUR':
                server.command('mcserver native status')
                status = paired.STATUS_RE.search(server.wait(paired.STATUS_RE.pattern, 30)).group()
                paired.check_status(expected, status, status_before)
            elapsed = time.monotonic() - started
            sample = {'round': round_no, 'variant': label, 'jar': jar.name, 'metrics': metrics,
                      'effectiveTps': 120 / (metrics['elapsedNs'] / 1e9),
                      'cpuPercentOfOneCore': metrics['cpuNs'] / metrics['elapsedNs'] * 100,
                      'rssHwmBytes': rss_hwm(server.proc.pid), 'status': status,
                      'wallSeconds': elapsed}
            if split:
                sample['phaseMetrics'] = {'generate': generate, 'storage': storage}
                sample['statusBeforeStorage'] = status_before
                if stages:
                    sample['editPosition'] = 'center' if center else 'boundary'
                if trace_saves:
                    records = [line.split('SAVE_TRACE ', 1)[1] for line in server.all_lines[storage_start:]
                               if 'SAVE_TRACE ' in line]
                    if len(records) != 1:
                        raise ValueError('expected one save trace from MCProbe')
                    sample['trace'] = json.loads(records[0])
            server.stop()
            if compression:
                sample['regionUsage'] = region_usage.measure(fixture / 'world', label == 'FAST')
                sample['preparedBlocks'] = 98304
                if workers is not None:
                    sample['workers'] = workers
            if reload_world or (compression and round_no == 1):
                sample['reloadedBlocks'] = verify_reload(jar, fixture, label, center=center)
            if capture_region is not None:
                # MCProbe generates a fresh 4x4 square starting at (1600, 1600).
                region = fixture / 'world/dimensions/minecraft/overworld/region/r.50.50.mca'
                with region.open('rb') as src, capture_region.open('xb') as dst:
                    shutil.copyfileobj(src, dst)
            return sample
        except Exception as exc:
            tail = server.all_lines[-10:]
            if tail:
                exc.args = (*exc.args, 'last server log lines: ' + ' | '.join(tail))
            if server.proc.poll() is None:
                try:
                    server.stop()
                except Exception:
                    pass
            raise


def run(seed: Path, purpur: Path, armora: Path, rounds: int, output: Path | None, split: bool = False):
    seed, purpur, armora = seed.resolve(), purpur.resolve(), armora.resolve()
    if rounds < 3:
        raise ValueError('at least three rounds are required')
    validate_seed(seed)
    for jar in (purpur, armora):
        if not jar.is_file():
            raise ValueError('JAR does not exist: ' + str(jar))
    if output is not None and output.exists():
        raise ValueError('refusing to overwrite output: ' + str(output))
    hashes = {'PURPUR': jar_hash(purpur), 'ARMORA': jar_hash(armora)}
    samples = {'PURPUR': [], 'OFF': [], 'NATIVE': []}
    rotations = [('PURPUR', 'OFF', 'NATIVE'), ('OFF', 'NATIVE', 'PURPUR'), ('NATIVE', 'PURPUR', 'OFF')]
    rotations += [order[::-1] for order in rotations]
    jars = {'PURPUR': purpur, 'OFF': armora, 'NATIVE': armora}
    for r in range(rounds):
        for position, label in enumerate(rotations[r % len(rotations)], 1):
            sample = trial(label, jars[label], seed, label, r + 1, split)
            sample['position'] = position
            samples[label].append(sample)
            print(json.dumps({'sample': sample}, separators=(',', ':')), flush=True)
    result = {'schema': 'mcserver.compare.v0.4.0-alpha', 'workload': 'split' if split else 'combined', 'rounds': rounds,
              'jarSha256': hashes, 'samples': samples,
              'medians': {k: {name: statistics.median(s['metrics'][name] for s in rows)
                              for name in METRIC_NAMES}
                          for k, rows in samples.items()},
              'effectiveTpsMedian': {k: statistics.median(s['effectiveTps'] for s in rows)
                                     for k, rows in samples.items()},
              'cpuPercentOfOneCoreMedian': {k: statistics.median(s['cpuPercentOfOneCore'] for s in rows)
                                            for k, rows in samples.items()},
              'nativeActivation': activation_verdict(samples)}
    if split:
        result['phaseMedians'] = {variant: {phase: {name: statistics.median(row['phaseMetrics'][phase][name] for row in rows)
                                                       for name in METRIC_NAMES}
                                             for phase in ('generate', 'storage')}
                                  for variant, rows in samples.items()}
    rendered = json.dumps(result, indent=2)
    print(rendered, flush=True)
    if output is not None:
        with output.open('x', encoding='utf-8') as stream:
            stream.write(rendered + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed_dir', type=Path)
    parser.add_argument('purpur_jar', type=Path)
    parser.add_argument('armora_jar', type=Path)
    parser.add_argument('--rounds', type=int, default=3)
    parser.add_argument('--output', type=Path)
    parser.add_argument('--split', action='store_true')
    args = parser.parse_args()
    try:
        run(args.seed_dir, args.purpur_jar, args.armora_jar, args.rounds, args.output, args.split)
    except Exception as exc:
        print(f'compare failed: {exc}', file=sys.stderr, flush=True)
        raise SystemExit(1)


if __name__ == '__main__':
    main()
