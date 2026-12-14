"""Replay an isolated 26.3 test fixture on ARM hardware. Never opens an operator world."""
from pathlib import Path
import json
import platform
import re
import shutil
from statistics import median
import subprocess
import sys
import tempfile

REPO = Path(__file__).resolve().parents[2]


def evaluate(measurements):
    times = {}
    for mode in ('OFF', 'NATIVE'):
        rows = measurements[mode]
        if len(rows) != 3 or any(min(r) <= 0 for r in rows):
            raise ValueError('three nonzero samples required')
        times[mode] = [median(series) for series in zip(*rows)]
    off, native = times['OFF'], times['NATIVE']
    return native[0] < off[0] and native[1] <= off[1] * 1.02


def replay(seed):
    if platform.machine().lower() != 'aarch64' or platform.system() != 'Linux':
        raise SystemExit('Requires physical Linux ARM64')
    if not (seed / 'plugins/MCProbe.jar').exists() or not (seed / 'world/level.dat').exists():
        raise SystemExit('Use a stopped, tested disposable SHADOW fixture with MCProbe only')
    config = (seed / 'mcserver.yml').read_text()
    if 'mode: "SHADOW"' not in config or 'preferred: neon' not in config:
        raise SystemExit('Expected template SHADOW config')
    results = {'OFF': [], 'NATIVE': []}
    for order in [('OFF', 'NATIVE'), ('NATIVE', 'OFF'), ('OFF', 'NATIVE')]:
        for mode in order:
            with tempfile.TemporaryDirectory() as folder:
                test = Path(folder) / 'replay'
                shutil.copytree(seed, test)
                (test / 'mcserver.yml').write_text(config.replace('"SHADOW"', '"' + mode + '"'))
                command = [sys.executable, str(REPO / 'integration-tests/smoke.py'),
                           '--repeat', '--replay', '--mode', mode]
                run = subprocess.run(command, cwd=test, stdout=subprocess.PIPE,
                                     stderr=subprocess.STDOUT, text=True, timeout=600)
                lines = [line for line in run.stdout.splitlines() if line.startswith('MEASUREMENT ')]
                if (run.returncode or len(lines) != 1 or run.stdout.count('Saved the game') < 12
                        or (mode == 'NATIVE' and 'kernel=neon ' not in lines[0])):
                    print(run.stdout[-4000:], file=sys.stderr)
                    raise ValueError('invalid replay')
                print(lines[0], flush=True)
                sample = re.search(r'saveNs=(\d+) tickP99Ns=(\d+)', lines[0])
                results[mode].append(list(map(int, sample.groups())))
    ok = evaluate(results)
    print(json.dumps({'save_and_p99_ns': results, 'replay_pass': ok}))
    if not ok:
        raise SystemExit('Keep OFF. Storage or tick target missed.')


if __name__ == '__main__':
    replay(Path(sys.argv[1]).resolve())
