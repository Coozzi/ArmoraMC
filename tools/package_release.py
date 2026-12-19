"""Assemble a Linux ARM64 alpha from pinned binaries and committed documentation."""
import argparse
import hashlib
import json
import re
import stat
import subprocess
import tempfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
SOURCES = ('LICENSE', 'README.md', 'INSTALL.md', 'SECURITY.md', 'CONTRIBUTING.md',
           'deployment', 'docs', 'integration-tests', 'tools', 'native/include/mc_native.h')
EXTRA_SOURCES = {
    'LICENSE', 'tools/mcserver', 'integration-tests/server.properties',
    'docs/results/arm64-flush-phases/ticket-samples.csv',
    'docs/results/arm64-uniform-readout.patch',
    'tools/benchmark/first-edit/MANIFEST.MF',
    'tools/benchmark/queue-agent/MANIFEST.MF',
}
RUNTIME = {'server.jar', 'libmc_native.so', 'mcserver.yml'}


def digest(data):
    return hashlib.sha256(data).hexdigest()


def source_files():
    # Package only indexed blobs. Ignore local caches, test worlds and build products.
    listing = subprocess.check_output(['git', 'ls-files', '-s', '-z', '--', *SOURCES], cwd=ROOT)
    with subprocess.Popen(['git', 'cat-file', '--batch'], cwd=ROOT,
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as git:
        for entry in sorted(listing.split(b'\0')):
            if not entry:
                continue
            attrs, raw = entry.split(b'\t', 1)
            mode, oid, stage = attrs.split()
            name = raw.decode()
            if mode not in (b'100644', b'100755') or stage != b'0':
                raise ValueError('unexpected index entry ' + name)
            if name in EXTRA_SOURCES or (
                    Path(name).suffix in {'.md', '.java', '.json', '.py', '.h', '.c', '.yml', '.service', '.txt'}):
                git.stdin.write(oid + b'\n')
                git.stdin.flush()
                sha, kind, length = git.stdout.readline().split()
                if sha != oid or kind != b'blob':
                    raise ValueError('expected git blob ' + name)
                content = git.stdout.read(int(length))
                if git.stdout.read(1) != b'\n':
                    raise ValueError('incomplete git blob ' + name)
                yield name, content, int(mode, 8) & 0o777
            else:
                raise ValueError('review new release file type ' + name)
        git.stdin.close()
        if git.wait():
            raise RuntimeError('failed to read release files')


def package(version, jar, library, destination):
    if not re.fullmatch(r'v[0-9]+\.[0-9]+\.[0-9]+-alpha', version):
        raise ValueError('expected a version such as v1.0.0-alpha')
    files = {name: (data, mode) for name, data, mode in source_files()}
    manifest = json.loads(files[f'deployment/manifests/{version}.json'][0])
    if manifest['version'] != version or set(manifest['files']) != RUNTIME:
        raise ValueError('unexpected release manifest')
    files['server.jar'] = (jar.read_bytes(), 0o644)
    files['libmc_native.so'] = (library.read_bytes(), 0o644)
    files['mcserver.yml'] = files['deployment/mcserver.yml']
    for name in RUNTIME:
        if digest(files[name][0]) != manifest['files'][name]:
            raise ValueError('SHA-256 mismatch for ' + name)
    config = files['mcserver.yml'][0]
    if b'  mode: "OFF"\n' not in config or b'  required: []\n' not in config:
        raise ValueError('unsafe alpha defaults')
    archive = f'ArmoraMC-{version}-linux-arm64.zip'
    for lang in ('', 'docs/ko/', 'docs/ja/', 'docs/zh-CN/', 'docs/zh-TW/'):
        for guide in ('README.md', 'INSTALL.md'):
            if archive.encode() not in files[lang + guide][0]:
                raise ValueError('wrong archive name in ' + lang + guide)
        if not files[lang + 'SECURITY.md'][0]:
            raise ValueError('empty security policy')
    destination.parent.mkdir(parents=True, exist_ok=True)
    if destination.exists():
        raise FileExistsError('choose a new release directory')
    with tempfile.TemporaryDirectory(dir=destination.parent) as scratch:
        out = Path(scratch) / version
        out.mkdir()
        target = out / archive
        with zipfile.ZipFile(target, 'x') as z:
            for name, (data, mode) in sorted(files.items()):
                info = zipfile.ZipInfo(name)
                info.create_system = 3
                info.external_attr = (stat.S_IFREG | mode) << 16
                compression = zipfile.ZIP_STORED if name == 'server.jar' else zipfile.ZIP_DEFLATED
                z.writestr(info, data, compress_type=compression)
        with zipfile.ZipFile(target) as z:
            if z.namelist() != sorted(files) or any(z.read(k) != data for k, (data, _) in files.items()):
                raise ValueError('archive integrity check failed')
        checksum = digest(target.read_bytes())
        (out / 'SHA256SUMS').write_bytes(f'{checksum}  {archive}\n'.encode())
        (out / 'RELEASE_NOTES.md').write_bytes(files[f'docs/releases/{version}.md'][0])
        out.rename(destination)
    print(checksum, archive)


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('version')
    parser.add_argument('--jar', type=Path, default=ROOT / 'build/mcserver/server.jar')
    parser.add_argument('--library', type=Path, required=True)
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    package(args.version, args.jar, args.library, args.output)
