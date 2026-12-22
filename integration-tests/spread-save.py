"""Check queued save-all chunk passes on a disposable loopback server, with the switch off and on."""
import argparse
import json
import shutil
import socket
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from release_soak import PORT, bad_lines, finish, launch, records  # noqa: E402


def run(jar, cache, probe, spread):
    props = ['-Darmoramc.spreadSaveAll=' + str(spread).lower(), '-Darmoramc.spreadSaveAllMicros=250',
             '-Darmoramc.spreadSaveAllTicks=20']
    with tempfile.TemporaryDirectory(prefix='armora-spread-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/SpreadProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        shutil.copyfile(ROOT / 'integration-tests/server.properties', root / 'server.properties')
        (root / 'eula.txt').write_text('eula=true\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, props, '2G')
        try:
            server.wait(r'Done \(', 600)
            server.command('spreadprobe run')
            done = server.wait('SPREAD_DONE ', 180)
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
    steps = records(server.all_lines, 'SPREAD_STEP ')
    for line in server.all_lines:
        if 'SPREAD_LEFT ' in line or 'SPREAD_STATUS ' in line:
            print(' ', line.split(']: ', 1)[-1])
    for step in steps:
        print(' ', 'ok  ' if step['ok'] else 'FAIL', step['step'], json.dumps({k: step[k] for k in ('actual', 'min', 'max')}))
    problems = bad_lines(server.all_lines)
    for line in problems:
        print('  problem line:', line)
    # The probe chooses its expectations from the switch it sees, so make sure it saw the requested one.
    expected = f'enabled={str(spread).lower()} budgetNs=250000 maxTicks=20 failures=0'
    return done.rstrip().endswith('SPREAD_DONE ' + expected) and not problems


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    ok = True
    for spread in (False, True):
        passed = run(args.jar, args.cache, args.probe, spread)
        print('PASS' if passed else 'FAIL', 'spreadSaveAll=' + str(spread).lower())
        ok &= passed
    raise SystemExit(0 if ok else 1)
