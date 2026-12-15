"""Stage a disposable loopback server. Never use an operator data directory."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import urllib.request

repo = Path(__file__).resolve().parents[1]
lock = json.loads((repo / 'deployment/manifests/upstream.json').read_text())
parser = argparse.ArgumentParser()
parser.add_argument('jar', type=Path)
parser.add_argument('output', type=Path)
parser.add_argument('--library', type=Path)
parser.add_argument('--luckperms', type=Path)
parser.add_argument('--mode', choices=('OFF', 'SHADOW', 'NATIVE'), default='OFF')
parser.add_argument('--accept-eula', action='store_true', required=True, help='Only use if you agree to https://www.minecraft.net/eula')
args = parser.parse_args()
root = args.output.resolve()
root.mkdir(parents=True, exist_ok=False)
if args.mode != 'OFF' and not args.library:
    parser.error('provide --library for native modes')
shutil.copyfile(args.jar, root / 'server.jar')
(root / 'plugins').mkdir()
(root / 'eula.txt').write_text('eula=true\n')
shutil.copyfile(repo / 'integration-tests/server.properties', root / 'server.properties')
config = (repo / 'deployment/mcserver.yml').read_text().replace('"OFF"', '"' + args.mode + '"')
# Compatibility fixtures deliberately retain LuckPerms as an explicit requirement.
config = config.replace('required: []', 'required: [LuckPerms]')
if args.library:
    shutil.copyfile(args.library, root / args.library.name)
    config = config.replace('libmc_native.so', args.library.name)
(root / 'mcserver.yml').write_text(config)

lp = root / 'plugins/LuckPerms.jar'
if args.luckperms:
    shutil.copyfile(args.luckperms, lp)
else:
    request = urllib.request.Request(
        lock['luckPerms']['url'],
        headers={'User-Agent': 'ArmoraMC/26.3 (LuckPerms deployment)'})
    with urllib.request.urlopen(request, timeout=60) as response:
        data = response.read()
if args.luckperms:
    data = lp.read_bytes()
if hashlib.sha256(data).hexdigest() != lock['luckPerms']['sha256']:
    sys.exit('LuckPerms digest mismatch')
if not args.luckperms:
    lp.write_bytes(data)
cache = repo / 'purpur-server/.gradle/caches/paperweight/taskCache/downloadServerJar.jar'
if cache.exists():
    (root / 'cache').mkdir()
    shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
subprocess.run(['java', '-Dpaperclip.patchonly=true', '-jar', 'server.jar'], cwd=root, check=True)
jars = sorted((root / 'versions').rglob('*.jar')) + sorted((root / 'libraries').rglob('*.jar'))
cp = os.pathsep.join(j.as_posix() for j in jars)
(root / 'classpath.args').write_text('-cp "' + cp + '"', encoding='utf8')
src = repo / 'integration-tests/plugins'
subprocess.run(['javac', '-proc:none', '-d', 'probe', '@classpath.args', str(src / 'Probe.java'), str(src / 'SaveTrace.java')],
               cwd=root, check=True)
subprocess.run(['jar', 'cf', 'plugins/MCProbe.jar', '-C', 'probe', '.', '-C', str(src), 'plugin.yml'],
               cwd=root, check=True)
print('Ready', root)
