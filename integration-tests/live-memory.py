"""Print how much memory the live objects of a started server need, for each JAR, and which classes make the difference.

Each server starts once with an empty flat world and without players. After a short rest, jcmd counts all objects that are still in use."""
import argparse
import re
import shutil
import socket
import subprocess
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch  # noqa: E402

FLAT = ('level-type=minecraft\\:flat\ngenerator-settings={"biome":"minecraft:plains","layers":[{"block":"minecraft:bedrock","height":1},'
        '{"block":"minecraft:dirt","height":2},{"block":"minecraft:grass_block","height":1}],"structure_overrides":[]}\n')


def histogram(server):
    """class name -> (objects, bytes). Counts only what is still in use, because jcmd collects all garbage first."""
    java = shutil.which('java')
    text = subprocess.run([str(Path(java).resolve().parent / 'jcmd'), str(server.proc.pid), 'GC.class_histogram'], capture_output=True, text=True, check=True).stdout
    rows = re.findall(r'^\s*\d+:\s+(\d+)\s+(\d+)\s+(\S+)', text, re.M)
    return {name: (int(count), int(size)) for count, size, name in rows}


def run(jar, cache, flags, heap):
    with tempfile.TemporaryDirectory(prefix='armora-memory-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        (root / 'cache').mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(8) + FLAT)
        (root / 'eula.txt').write_text('eula=true\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, flags, heap)
        try:
            server.wait(r'Done \(', 900)
            time.sleep(10)
            found = histogram(server)
        finally:
            finish(server, None)
        for line in bad_lines(server.all_lines):
            print('problem line:', line)
        return found


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('cache', type=Path)
    parser.add_argument('jar', type=Path, nargs='+')
    parser.add_argument('--heap', default='1G')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    first = None
    for jar in args.jar:
        found = run(jar, args.cache, args.flag, args.heap)
        objects, size = (sum(row[i] for row in found.values()) for i in (0, 1))
        print(f'{jar.name}: {size / 2 ** 20:.1f} MiB in {objects / 1e6:.2f} million objects', flush=True)
        if first is None:
            first = found
            continue
        change = {name: [found.get(name, (0, 0))[i] - first.get(name, (0, 0))[i] for i in (0, 1)] for name in found.keys() | first.keys()}
        for name, (count, more) in sorted(change.items(), key=lambda row: -abs(row[1][1]))[:14]:
            print(f'  {more / 2 ** 20:+9.2f} MiB {count:+10} objects  {name}')
