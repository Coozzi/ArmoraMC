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

REPO = Path(__file__).resolve().parents[2]
PROPERTIES = REPO / 'integration-tests' / 'server.properties'
METRIC_NAMES = ('ticks', 'saves', 'chunks', 'genNs', 'editNs', 'saveNs', 'tickMeanNs',
                'tickP95Ns', 'tickP99Ns', 'tickMaxNs', 'elapsedNs', 'cpuNs', 'heapUsedBytes', 'gcCount', 'gcMs')
PROFILE_RE = re.compile(r'\b' + r'\s+'.join(re.escape(k) + r'=(\d+)' for k in METRIC_NAMES) + r'\b')
STATUS_RE = re.compile(r'eligible=(\d+).*?fallback=(\d+).*?mismatch=(\d+)')


def parse_profile(line: str) -> dict[str, int]:
    if 'PROFILE ' not in line:
        raise ValueError('missing PROFILE record')
    match = PROFILE_RE.search(line)
    if not match:
        raise ValueError('malformed PROFILE record')
    values = dict(zip(METRIC_NAMES, map(int, match.groups())))
    if any(values[k] <= 0 for k in ('ticks', 'saves', 'chunks', 'elapsedNs')):
        raise ValueError('profile counters must be positive')
    if values['ticks'] != 120 or values['saves'] != 12 or values['chunks'] != 16:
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
    if any(len(samples.get(k, [])) < 3 for k in ('OFF', 'NATIVE')):
        raise ValueError('at least three OFF and NATIVE runs required')
    off_save = statistics.median(x['metrics']['saveNs'] for x in samples['OFF'])
    nat_save = statistics.median(x['metrics']['saveNs'] for x in samples['NATIVE'])
    off_p99 = statistics.median(x['metrics']['tickP99Ns'] for x in samples['OFF'])
    nat_p99 = statistics.median(x['metrics']['tickP99Ns'] for x in samples['NATIVE'])
    return {'saveImproved': nat_save < off_save,
            'p99Within2Percent': nat_p99 <= off_p99 * 1.02,
            'eligibleForManualReview': nat_save < off_save and nat_p99 <= off_p99 * 1.02,
            'automaticEnable': False,
            'medians': {'OFF': {'saveNs': off_save, 'tickP99Ns': off_p99},
                        'NATIVE': {'saveNs': nat_save, 'tickP99Ns': nat_p99}}}


def validate_seed(seed: Path) -> None:
    required = ['plugins/MCProbe.jar', 'cache/mojang_26.3.jar', 'world/level.dat',
                'server.properties', 'eula.txt', 'whitelist.json', 'mcserver.yml', 'libmc_native.so']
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
    def __init__(self, jar: Path, cwd: Path, mode: str):
        args = ['java', '-Duser.language=en', '-Duser.country=US', '-Dterminal.jline=false',
                '-Dterminal.ansi=false', '-Xms512M', '-Xmx2150M', '-XX:ActiveProcessorCount=1',
                '--enable-native-access=ALL-UNNAMED']
        if mode == 'NATIVE':
            args.append('-Dmcserver.approved=true')
        args += ['-jar', str(jar), '--nogui']
        self.proc = subprocess.Popen(args, cwd=cwd, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, encoding='utf-8', errors='replace',
                                     bufsize=1)
        self.lines: Queue[str | None] = Queue()
        self.all_lines: list[str] = []
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        for line in self.proc.stdout:
            line = re.sub(r'\x1b\[[0-9;?]*[a-zA-Z]', '', line)
            self.all_lines.append(line.rstrip())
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


def trial(label: str, jar: Path, seed: Path, expected: str, round_no: int) -> dict:
    with tempfile.TemporaryDirectory(prefix='mcserver-compare-') as temp:
        fixture = Path(temp) / 'fixture'
        shutil.copytree(seed, fixture)
        if label == 'NATIVE':
            config = (fixture / 'mcserver.yml').read_text()
            (fixture / 'mcserver.yml').write_text(re.sub(r'mode:\s*["\']OFF["\']', 'mode: "NATIVE"', config, count=1))
        server = Server(jar, fixture, label)
        try:
            if label == 'PURPUR':
                server.wait(r'\[bootstrap\] Loading Purpur 26\.3-2662-HEAD@f819952', 300)
            else:
                server.wait(r'\[bootstrap\] Loading ArmoraMC 26\.3-DEV-', 300)
            server.wait(r'Enabling MCProbe v1\.0\b', 300)
            server.wait(r'Done \(', 180)
            started = time.monotonic()
            server.command('mcprobe profile')
            metrics = collect_profile(server)
            status = None
            if label != 'PURPUR':
                server.command('mcserver native status')
                status = server.wait(r'eligible=\d+.*fallback=\d+.*mismatch=\d+', 30)
                m = STATUS_RE.search(status)
                if not m or int(m.group(1)) <= 0 or int(m.group(2)) != 0 or int(m.group(3)) != 0:
                    raise ValueError('native status eligibility/fallback/mismatch gate failed: ' + status)
                if (('mode=OFF' not in status) if label == 'OFF' else
                    ('mode=NATIVE' not in status or 'kernel=neon' not in status or
                     not re.search(r'calls=[1-9]\d*', status))):
                    raise ValueError('native mode/kernel/call gate failed: ' + status)
            elapsed = time.monotonic() - started
            sample = {'round': round_no, 'variant': label, 'jar': jar.name, 'metrics': metrics,
                      'effectiveTps': 120 / (metrics['elapsedNs'] / 1e9),
                      'cpuPercentOfOneCore': metrics['cpuNs'] / metrics['elapsedNs'] * 100,
                      'rssHwmBytes': rss_hwm(server.proc.pid), 'status': status,
                      'wallSeconds': elapsed}
            server.stop()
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


def run(seed: Path, purpur: Path, armora: Path, rounds: int, output: Path | None):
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
    jars = {'PURPUR': purpur, 'OFF': armora, 'NATIVE': armora}
    for r in range(rounds):
        for label in rotations[r % len(rotations)]:
            sample = trial(label, jars[label], seed, label, r + 1)
            samples[label].append(sample)
            print(json.dumps({'sample': sample}, separators=(',', ':')), flush=True)
    result = {'schema': 'mcserver.compare.v0.2.0-alpha', 'rounds': rounds,
              'jarSha256': hashes, 'samples': samples,
              'medians': {k: {name: statistics.median(s['metrics'][name] for s in rows)
                              for name in METRIC_NAMES}
                          for k, rows in samples.items()},
              'effectiveTpsMedian': {k: statistics.median(s['effectiveTps'] for s in rows)
                                     for k, rows in samples.items()},
              'cpuPercentOfOneCoreMedian': {k: statistics.median(s['cpuPercentOfOneCore'] for s in rows)
                                            for k, rows in samples.items()},
              'nativeActivation': activation_verdict(samples)}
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
    args = parser.parse_args()
    try:
        run(args.seed_dir, args.purpur_jar, args.armora_jar, args.rounds, args.output)
    except Exception as exc:
        print(f'compare failed: {exc}', file=sys.stderr, flush=True)
        raise SystemExit(1)


if __name__ == '__main__':
    main()
