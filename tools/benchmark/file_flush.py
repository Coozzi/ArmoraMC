"""Repeated forced writes on a fresh, private, one-player flat world."""
import argparse
import gzip
import json
from pathlib import Path
import shutil
import socket
import struct
import tempfile

if __package__:
    from .player_route import Client, ROOT, compare
else:
    from player_route import Client, ROOT, compare


def run(jar, cache, probe):
    with tempfile.TemporaryDirectory(prefix='armora-files-') as tmp:
        root = Path(tmp)
        (root / 'plugins').mkdir()
        (root / 'cache').mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/MCProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        shutil.copyfile(ROOT / 'integration-tests/server.properties', root / 'server.properties')
        (root / 'eula.txt').write_text('eula=true\n')
        uuid = 'deaea73f-02d3-37de-9848-1abaa24659e7'
        (root / 'whitelist.json').write_text(json.dumps([dict(uuid=uuid, name='MCTest')]))
        with socket.socket() as check:
            check.bind(('127.0.0.1', 25598))
        server = compare.Server(jar, root, 'OFF', workers=1)
        client = None
        try:
            server.wait(r'Done \(', 300)
            compare.check_workers(server, 1)
            client = Client(route=True)
            server.wait('MCTest joined')
            server.command('mcfiles')
            server.wait('FILE_TICKS ', 180)

            def record(key):
                line, = [s.split(key, 1)[1] for s in server.all_lines if key in s]
                return json.loads(line)

            samples, ticks = record('FILE_SAMPLES '), record('FILE_TICKS ')
            if (len(samples) != 25 or len(ticks) != 200
                    or any(type(t) is not int or t <= 0 for t in ticks)
                    or any(len(row) != 7 or any(type(x) is not int or x < 0 for x in row)
                           or row[0] <= 0 or row[3] > row[4] or sum(row[1:3]) + row[4] > row[0]
                           for row in samples)
                    or any(row[0] > ticks[i * 10] for i, row in enumerate(samples[5:]))
                    or sum('Saved the game' in s for s in server.all_lines) != 25
                    or any('Failed to save' in s or 'Exception when flushing' in s for s in server.all_lines)):
                raise ValueError('invalid repeated save window')
            for suffix, expected in [('', 25), ('_old', 24)]:
                folder = root / 'world'
                player = gzip.decompress((folder / 'players/data' / (uuid + '.dat' + suffix)).read_bytes())
                level = gzip.decompress((folder / ('level.dat' + suffix)).read_bytes())
                if (b'\x03\x00\x07XpLevel' + struct.pack('>i', expected) not in player
                        or not level.startswith(b'\x0a\0\0\x0a\0\x04Data')):
                    raise ValueError('unexpected current or backup metadata')
            return dict(samples=samples, tickNs=ticks, levels=[25, 24],
                        sha256=dict(server=compare.jar_hash(jar), probe=compare.jar_hash(probe),
                                    cache=compare.jar_hash(cache)))
        finally:
            try:
                if client:
                    client.close()
            finally:
                server.stop()


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('server', 'cache', 'probe', 'output'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--accept-eula', required=True, action='store_true')
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    result = run(args.server.resolve(), args.cache.resolve(), args.probe.resolve())
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
