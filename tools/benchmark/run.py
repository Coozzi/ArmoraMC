import json
from pathlib import Path
import platform
import statistics
import subprocess
import tempfile

REPO = Path(__file__).resolve().parents[2]


def benchmark(root):
    if platform.machine().lower() not in ('arm64', 'aarch64') or platform.system() != 'Linux':
        raise SystemExit("NEON timing requires Linux ARM64. Do not qualify emulated measurements.")
    lib = root / 'libmc_native.so'
    jars = sorted((root / 'versions').rglob('*.jar')) + sorted((root / 'libraries').rglob('*.jar'))
    tools = root / 'jdk/bin'
    if not jars or not lib.is_file():
        raise ValueError('stage an extracted ArmoraMC with its native library first')
    with tempfile.TemporaryDirectory() as work:
        cp = ':'.join([work, *map(str, jars)])
        subprocess.run([tools / 'javac', '-proc:none', '-cp', cp, '-d', work,
                        REPO / 'tools/benchmark/PaletteBench.java',
                        REPO / 'integration-tests/native/NativeChecks.java'], check=True)
        java = [tools / 'java', '--enable-native-access=ALL-UNNAMED', '-cp', cp]
        for kernel in ['scalar', 'neon']:
            subprocess.run([*java, 'org.mcserver.acceleration.NativeChecks', lib, kernel], check=True)
        samples = {v: [] for v in ('java', 'scalar', 'neon')}
        for i in range(3):
            variants = list(samples)
            for kernel in variants[i:] + variants[:i]:
                data = subprocess.check_output([*java, 'org.mcserver.acceleration.PaletteBench', lib, kernel])
                samples[kernel].append(float(data.splitlines()[-1]))
        times = {k: statistics.median(v) for k, v in samples.items()}
        passed = times['neon'] <= times['java'] * .9 and times['neon'] < times['scalar']
        print(json.dumps(dict(ns_per_batch=samples, median=times, kernel_pass=passed)))
        if not passed:
            raise SystemExit('Keep OFF. NEON threshold not met')
