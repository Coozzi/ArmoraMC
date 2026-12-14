"""Verify ArmoraMC starts with no plugins and an empty required-plugin list."""
from pathlib import Path
from queue import Queue, Empty
import re
import shutil
import subprocess
import sys
import tempfile
import threading
import time


def main():
    if len(sys.argv) != 2:
        raise SystemExit('usage: no-plugins.py STOPPED_OFF_FIXTURE_DIRECTORY')
    source = Path(sys.argv[1]).resolve()
    tests = Path(__file__).resolve().parent
    repo = tests.parent
    template = (tests / 'server.properties').read_bytes()
    if (source / 'server.properties').read_bytes() != template:
        raise SystemExit('source server.properties must match the loopback template')
    if not (source / 'eula.txt').is_file() or 'eula=true' not in (source / 'eula.txt').read_text():
        raise SystemExit('source fixture must contain its already-consenting eula.txt')
    if not (source / 'server.jar').is_file():
        raise SystemExit('source fixture is missing server.jar')

    files = ('server.jar', 'cache/mojang_26.3.jar', 'eula.txt', 'server.properties')
    output = []
    with tempfile.TemporaryDirectory(prefix='mcserver-no-plugins-') as temp:
        root = Path(temp)
        for relative in files:
            origin = source / relative
            if not origin.is_file():
                raise SystemExit('source fixture is missing ' + relative)
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(origin, target)

        config = (repo / 'deployment/mcserver.yml').read_text()
        if not re.search(r'(?m)^\s*required:\s*\[\s*\]\s*$', config):
            raise SystemExit('deployment/mcserver.yml must have required: []')
        (root / 'mcserver.yml').write_text(config, encoding='utf8')
        (root / 'plugins').mkdir()
        if any((root / 'plugins').iterdir()):
            raise AssertionError('temporary plugins directory is not empty')
        if (root / 'world').exists():
            raise AssertionError('temporary test root already has a world')

        args = ['java', '-Xmx2G', '-XX:ActiveProcessorCount=4',
                '-Dterminal.jline=false', '-Duser.language=en',
                '-jar', 'server.jar', '--nogui']
        proc = subprocess.Popen(args, cwd=str(root), stdin=subprocess.PIPE,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                universal_newlines=True, encoding='utf8', errors='replace')
        lines = Queue()

        def collect():
            for line in proc.stdout:
                output.append(line)
                lines.put(line)
            lines.put(None)

        reader = threading.Thread(target=collect, daemon=True)
        reader.start()

        def wait(pattern, timeout):
            deadline = time.monotonic() + timeout
            while time.monotonic() < deadline:
                try:
                    line = lines.get(timeout=max(.1, deadline - time.monotonic()))
                except Empty:
                    break
                if line is None:
                    raise RuntimeError('server exited before ' + pattern)
                if re.search(pattern, line, re.IGNORECASE):
                    return line
            raise TimeoutError(pattern)

        try:
            wait(r'Done\s*\(', 180)
            proc.stdin.write('armoramc doctor\n')
            proc.stdin.flush()
            wait(r'No required plugins configured', 30)

            proc.stdin.write('armoramc native status\n')
            proc.stdin.flush()
            status = wait(r'mode=.*eligible=', 30)
            if not re.search(r'\bmode=OFF\b', status):
                raise AssertionError('expected native status OFF, got: ' + status)
        finally:
            if proc.poll() is None:
                proc.stdin.write('stop\n')
                proc.stdin.flush()
                try:
                    proc.wait(timeout=120)
                except subprocess.TimeoutExpired:
                    proc.terminate()
                    try:
                        proc.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        proc.kill()
                        proc.wait()
                    raise RuntimeError('server did not stop cleanly')
            reader.join(timeout=5)

        if proc.returncode:
            raise RuntimeError('server exited with code %s:\n%s' % (proc.returncode, ''.join(output)))
    print('PASS no-plugins')


if __name__ == '__main__':
    main()
