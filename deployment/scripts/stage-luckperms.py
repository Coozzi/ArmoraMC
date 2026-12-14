"""Pin the initial deployment plugin without overwriting existing JARs."""
from pathlib import Path
import hashlib
import json
import sys
import urllib.request

spec = json.loads((Path(__file__).resolve().parents[1] / 'manifests/upstream.json').read_text())['luckPerms']
parent = Path(sys.argv[1]) / 'plugins'
parent.mkdir(parents=True, exist_ok=True)
request = urllib.request.Request(
    spec['url'], headers={'User-Agent': 'ArmoraMC/26.3 (LuckPerms deployment)'})
with urllib.request.urlopen(request, timeout=60) as response:
    data = response.read()
if hashlib.sha256(data).hexdigest() != spec['sha256']:
    sys.exit('LuckPerms digest mismatch')
with (parent / 'LuckPerms.jar').open('xb') as out:
    out.write(data)
print('Verified LuckPerms', spec['version'])
