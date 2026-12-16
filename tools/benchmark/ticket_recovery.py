"""Verify forced chunk persistence from pre-shutdown ticket files in fresh isolated worlds."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import shutil
import tempfile
import time

if __package__:
    from . import compare, mounted_storage, worker_matrix, worker_soak
else:
    import compare
    import mounted_storage
    import worker_matrix
    import worker_soak


WORLDS = ('overworld', 'the_nether', 'the_end')


def tickets(base, world):
    return base / 'world/dimensions/minecraft' / world / 'data/minecraft/chunk_tickets.dat'


def snapshot(server, base):
    server.command('save-all flush')
    server.wait('Saved the game', 60)
    files = {}
    for world in WORLDS:
        path = tickets(base, world)
        data = path.read_bytes()
        if not gzip.decompress(data) or data != path.read_bytes():
            raise ValueError('unstable or empty ticket snapshot')
        files[world] = data
    return files


def query(server, forced):
    for world in WORLDS:
        server.command(f'execute in minecraft:{world} run forceload query')
        line = server.wait(r'No force loaded chunks were found|A force loaded chunk was found|force loaded chunks were found', 30)
        expected = forced and world == 'overworld'
        if (f'minecraft:{world}' not in line
                or (expected and ('A force loaded chunk was found' not in line or '[0, 0]' not in line))
                or (not expected and 'No force loaded chunks were found' not in line)):
            raise ValueError('unexpected forced chunk state in ' + world)


def portal_seed(forced):
    # Use a real, single-ticket saved-data record to preserve the current codec and data version.
    raw = gzip.decompress(forced)
    key = b'\x08\x00\x04type\x00\x10minecraft:forced'
    if raw.count(key) != 1:
        raise ValueError('expected a single synthetic forced ticket')
    return gzip.compress(raw.replace(key, key[:-6] + b'portal'), mtime=0)


def ticks_remaining(data):
    raw = gzip.decompress(data)
    key = b'\x04\x00\x0aticks_left'
    if raw.count(key) != 1 or b'minecraft:portal' not in raw:
        raise ValueError('missing active portal ticket')
    start = raw.index(key) + len(key)
    return int.from_bytes(raw[start:start + 8], 'big', signed=True)


def expiry(seed, jar):
    compare.validate_seed(seed, require_native=False)
    hashes = worker_matrix.input_hashes(seed, jar)
    with tempfile.TemporaryDirectory(prefix='ticket-expiry-') as tmp:
        source = Path(tmp) / 'source'
        shutil.copytree(seed, source)
        server = compare.Server(jar, source, 'DEFAULT', workers=1)
        try:
            worker_soak.check_startup(server, 1)
            empty = snapshot(server, source)
            server.command('forceload add 0 0')
            server.wait('Marked chunk', 60)
            portal = portal_seed(snapshot(server, source)['overworld'])
        finally:
            server.stop()
        base = Path(tmp) / 'fixture'
        shutil.copytree(seed, base)
        target = tickets(base, 'the_nether')
        target.parent.mkdir(parents=True, exist_ok=True)
        target.write_bytes(portal)
        server = compare.Server(jar, base, 'DEFAULT', workers=1, ticket_policy='skip')
        try:
            worker_soak.check_startup(server, 1)
            before = worker_soak.autosave_status(server)
            first = ticks_remaining(snapshot(server, base)['the_nether'])
            time.sleep(1)
            second = ticks_remaining(snapshot(server, base)['the_nether'])
            if not 0 < second < first <= 300:
                raise ValueError('the saved portal timer did not advance')
            deadline = time.monotonic() + 45
            while time.monotonic() < deadline:
                time.sleep(2)
                if snapshot(server, base) == empty:
                    break
            else:
                raise ValueError('expired portal ticket still present')
            counts = mounted_storage.ticket_counts(before, worker_soak.autosave_status(server), 'skip')
            if counts['written'] < 3 or not counts['skipped']:
                raise ValueError('expected changed timers and unchanged files')
        finally:
            server.stop()
    if hashes != worker_matrix.input_hashes(seed, jar):
        raise ValueError('input changed')
    return dict(schema='armoramc.ticket-expiry.v1', sha256=hashes, remaining=[first, second],
                counters=counts, expired=True)


def run(seed, jar):
    compare.validate_seed(seed, require_native=False)
    hashes = worker_matrix.input_hashes(seed, jar)
    captures = {}
    counters = []
    for stage, previous in [('add', None), ('remove', 'forced'), ('verify', 'removed')]:
        with tempfile.TemporaryDirectory(prefix='ticket-test-') as tmp:
            base = Path(tmp) / 'fixture'
            shutil.copytree(seed, base)
            if previous:
                for world, data in captures[previous].items():
                    path = tickets(base, world)
                    path.parent.mkdir(parents=True, exist_ok=True)
                    path.write_bytes(data)
            server = compare.Server(jar, base, 'DEFAULT', workers=1,
                                    ticket_policy='skip' if stage != 'verify' else None)
            try:
                worker_soak.check_startup(server, 1)
                query(server, stage == 'remove')
                if stage == 'verify':
                    continue
                before = worker_soak.autosave_status(server)
                initial = snapshot(server, base)
                if stage == 'add':
                    captures['empty'] = initial
                elif initial != captures['forced']:
                    raise ValueError('forced state changed on reload')
                server.command(f'forceload {stage} 0 0')
                server.wait('Marked chunk' if stage == 'add' else 'Unmarked chunk', 60)
                query(server, stage == 'add')
                changed = snapshot(server, base)
                if changed['overworld'] == initial['overworld'] or any(
                        changed[w] != initial[w] for w in WORLDS[1:]):
                    raise ValueError('unexpected ticket file changes')
                if snapshot(server, base) != changed:
                    raise ValueError('unstable repeated flush')
                captures['forced' if stage == 'add' else 'removed'] = changed
                after = worker_soak.autosave_status(server)
                counts = mounted_storage.ticket_counts(before, after, 'skip')
                if counts['written'] < 1 or counts['skipped'] < 1:
                    raise ValueError('missing changed write or repeated save')
                counters.append(counts)
            finally:
                server.stop()
    if captures['empty'] != captures['removed'] or hashes != worker_matrix.input_hashes(seed, jar):
        raise ValueError('ticket removal or input integrity check failed')
    return dict(schema='armoramc.ticket-recovery.v1', sha256=hashes, counters=counters,
                snapshots={key: {world: hashlib.sha256(data).hexdigest() for world, data in files.items()}
                           for key, files in captures.items()})


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--expiry', action='store_true', help='check a synthetic portal ticket in the Nether')
    args = parser.parse_args()
    print(json.dumps((expiry if args.expiry else run)(args.seed, args.jar), indent=2))
