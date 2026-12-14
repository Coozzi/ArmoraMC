"""Check that SHADOW mode refuses to start without its required plugin."""
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import threading
import time


def main():
    if len(sys.argv) != 2:
        raise SystemExit('usage: missing-plugin.py STOPPED_SHADOW_DIRECTORY')
    source = Path(sys.argv[1]).resolve()
    template = Path(__file__).with_name('server.properties').read_bytes()
    if (source / 'server.properties').read_bytes() != template:
        raise SystemExit('source server.properties must match the loopback template')

    files = ('server.jar', 'cache/mojang_26.3.jar', 'eula.txt',
             'server.properties', 'mcserver.yml')
    output = []
    with tempfile.TemporaryDirectory(prefix='mcserver-missing-plugin-') as temp:
        root = Path(temp)
        for relative in files:
            target = root / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            shutil.copyfile(source / relative, target)

        args = ['java', '-Xmx2G', '-XX:ActiveProcessorCount=4',
                '-Dterminal.jline=false', '-Duser.language=en',
                '-jar', 'server.jar', '--nogui']
        proc = subprocess.Popen(args, cwd=str(root), stdout=subprocess.PIPE,
                                stderr=subprocess.STDOUT, universal_newlines=True,
                                errors='replace')
        lines = []

        def collect():
            for line in proc.stdout:
                lines.append(line)

        reader = threading.Thread(target=collect)
        reader.daemon = True
        reader.start()
        deadline = time.monotonic() + 120
        try:
            while time.monotonic() < deadline:
                if any('ArmoraMC required plugin unavailable: LuckPerms' in line
                       for line in lines):
                    break
                if proc.poll() is not None:
                    break
                time.sleep(0.1)
            else:
                raise RuntimeError('server did not report missing LuckPerms within 120s')
        finally:
            if proc.poll() is None:
                proc.terminate()
            try:
                proc.wait(timeout=10)
            except subprocess.TimeoutExpired:
                proc.kill()
                proc.wait()
            reader.join(timeout=5)

        output = ''.join(lines)
        if 'ArmoraMC required plugin unavailable: LuckPerms' not in output:
            raise RuntimeError('missing LuckPerms diagnostic not found:\n' + output)
        if 'Done (' in output:
            raise RuntimeError('server reached Done despite missing LuckPerms:\n' + output)
    print('PASS missing-plugin')


if __name__ == '__main__':
    main()
