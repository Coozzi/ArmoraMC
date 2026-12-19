"""Check a local release archive against the checkout's independently pinned manifest."""
import argparse
import hashlib
import json
from pathlib import Path
import re
import zipfile


def verify(archive):
    match = re.fullmatch(r'ArmoraMC-(v\d+\.\d+\.\d+-alpha)-linux-arm64\.zip', archive.name)
    if not match:
        raise ValueError('unexpected release filename')
    version = match.group(1)
    checksum = hashlib.sha256(archive.read_bytes()).hexdigest()
    if archive.with_name('SHA256SUMS').read_text().splitlines() != [f'{checksum}  {archive.name}']:
        raise ValueError('archive checksum mismatch')
    path = f'deployment/manifests/{version}.json'
    manifest = json.loads((Path(__file__).resolve().parents[1] / path).read_text(encoding='utf8'))
    if (manifest['version'] != version or manifest['platform'] != 'linux-arm64'
            or not re.fullmatch('[0-9a-f]{40}', manifest['runtimeCommit'])
            or set(manifest['files']) != {'server.jar', 'libmc_native.so', 'mcserver.yml'}):
        raise ValueError('invalid runtime manifest')
    with zipfile.ZipFile(archive) as z:
        names = z.namelist()
        if len(set(names)) != len(names) or z.testzip() is not None:
            raise ValueError('duplicate or damaged archive member')
        if json.loads(z.read(path)) != manifest:
            raise ValueError('embedded manifest differs from checkout')
        for name in names:
            parts = name.split('/')
            if (any(p in ('', '.', '..') for p in parts) or '\\' in name or ':' in name
                    or parts[0] in ('eula.txt', 'server.properties', 'plugins', 'world', 'logs', 'cache')
                    or (name.endswith('.jar') and name != 'server.jar')):
                raise ValueError('unexpected member ' + name)
        for name, expected in manifest['files'].items():
            if hashlib.sha256(z.read(name)).hexdigest() != expected:
                raise ValueError('runtime mismatch ' + name)
        config = z.read('mcserver.yml')
        if config != z.read('deployment/mcserver.yml') or b'  mode: "OFF"\n' not in config or b'  required: []\n' not in config:
            raise ValueError('unexpected defaults')
        lib = z.read('libmc_native.so')
        if lib[:6] != b'\x7fELF\x02\x01' or lib[16:20] != b'\x03\x00\xb7\x00':
            raise ValueError('expected Linux AArch64 shared object')
        if z.read(f'docs/releases/{version}.md') != archive.with_name('RELEASE_NOTES.md').read_bytes():
            raise ValueError('release notes mismatch')
        for prefix in ('', 'docs/ko/', 'docs/ja/', 'docs/zh-CN/', 'docs/zh-TW/'):
            for guide in ('README.md', 'INSTALL.md'):
                if archive.name.encode() not in z.read(prefix + guide):
                    raise ValueError('guide version mismatch')
            if not z.read(prefix + 'SECURITY.md').strip():
                raise ValueError('missing security guide')
    return checksum


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('archive', type=Path)
    print('PASS', verify(parser.parse_args().archive))
