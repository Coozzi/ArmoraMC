"""One loopback protocol-777 player. Only use disposable, trusted test inputs."""
import argparse
import gzip
import hashlib
import json
from pathlib import Path
import re
import shutil
import socket
import struct
import sys
import tempfile
import time

try:
    import psutil
except ImportError:
    psutil = None

if __package__:
    from . import compare, block_edits_summary
else:
    import compare
    import block_edits_summary

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'integration-tests'))
from client import Client


def diagnostics(lines, ticks, index, save):
    def records(label):
        return [line.split(label, 1)[1].strip() for line in lines if label in line]

    result = {}
    if allocations := records('ROUTE_ALLOC '):
        raw, = allocations
        total, server = map(int, raw.split())
        if not 0 < server <= total:
            raise ValueError('invalid flush allocation counters')
        result['flushAllocatedBytes'] = total
        result['flushServerAllocatedBytes'] = server
    if values := records('ROUTE_REUSED '):
        raw, = values
        result['paletteReuses'] = int(raw)
        if result['paletteReuses'] < 0:
            raise ValueError('invalid palette reuse count')
    for line in lines:
        if warm := re.search(r'ArmoraMC block data warmup completed in (\d+) ms', line):
            result['warmupMs'] = int(warm[1])
        if ready := re.search(r'Done \(([0-9.]+)s\)!', line):
            result['startupSeconds'] = float(ready[1])
    if edits := records('ROUTE_EDITS '):
        raw, = edits
        rows = json.loads(raw)
        previous = -1
        if len(rows) != 8:
            raise ValueError('missing waypoint timings')
        for row in rows:
            if (len(row) != 4 or any(type(t) is not int or t < 0 for t in row)
                    or not previous < row[0] < index or sum(row[1:]) > ticks[row[0]]):
                raise ValueError('invalid edit timing')
            previous = row[0]
        result['edits'] = rows
    if worlds := records('ROUTE_WORLDS '):
        raw, = worlds
        values = json.loads(raw)
        if (len(values) != 8 or any(type(t) is not int or t < 0 for t in values)
                or values[0] > 1 or values[1] != 3 or not sum(values[4:]) <= values[3] <= save):
            raise ValueError('invalid world flush timing')
        result['worlds'] = values
    if files := records('ROUTE_FILES '):
        raw, = files
        values = json.loads(raw)
        if not isinstance(values, list) or len(values) != 8 or any(type(t) is not int or t < 0 for t in values):
            raise ValueError('invalid file counters')
        players, player, level, force, channels, staged, joins, pairs = values
        if (player > players or players + level + force > save or joins > save or pairs * 2 > channels
                or (not staged and joins) or ('worlds' in result and force > result['worlds'][6])):
            raise ValueError('invalid file timings')
        result['files'] = dict(playersNs=players, playerDataNs=player, levelDataNs=level,
                               forceNs=force, channels=channels, staged=staged, joinNs=joins, pairs=pairs)
    if queue := records('ROUTE_QUEUE '):
        before, after = (dict(item.split('=') for item in s.split()[1:]) for s in queue)
        delta = {k: int(after[k]) - int(before[k]) for k in ('serializations', 'encodes', 'fast', 'flushes', 'drainNs')}
        snapshot_fields = ('snapshots', 'snapshotNs')
        if any(k in row for k in snapshot_fields for row in (before, after)):
            if not all(k in row for k in snapshot_fields for row in (before, after)):
                raise ValueError('incomplete snapshot counters')
            delta.update({k: int(after[k]) - int(before[k]) for k in snapshot_fields})
            if delta['snapshotNs'] > save or (delta['snapshots'] == 0 and delta['snapshotNs'] != 0):
                raise ValueError('invalid snapshot timing')
        if min(delta.values()) < 0 or delta['flushes'] != 3 or delta['drainNs'] > save:
            raise ValueError('invalid save queue delta')
        result['queue'] = delta
    if work := records('ROUTE_WORK '):
        raw, = work
        parsed = json.loads(raw)
        if not isinstance(parsed, list) or len(parsed) != 3:
            raise ValueError('invalid flush work counters')
        execution, partial, hits = parsed
        if not queue or any(type(x) is not int or x < 0 for x in (execution, partial, hits)):
            raise ValueError('invalid flush work counters')
        for field in ('serializeWaitNs', 'encodeWaitNs'):
            delta[field] = int(after[field]) - int(before[field])
        if (min(delta.values()) < 0 or partial + delta['drainNs'] > save
                or hits > result.get('paletteReuses', 0)):
            raise ValueError('inconsistent flush work counters')
        assistance = ('assisted', 'assistNs')
        if any(k in row for k in assistance for row in (before, after)):
            if not all(k in row for k in assistance for row in (before, after)):
                raise ValueError('incomplete partial flush counters')
            count, elapsed = (int(after[k]) - int(before[k]) for k in assistance)
            if (not 0 <= count <= delta['serializations'] or not 0 <= elapsed <= partial
                    or (not count and elapsed)):
                raise ValueError('inconsistent partial flush counters')
            delta.update(assisted=count, assistNs=elapsed)
        delta.update(serializeNs=execution, partialDrainNs=partial, sharedHits=hits)
    return result


def parse(lines):
    ticks = [n for line in lines if 'ROUTE_TICKS ' in line
             for n in json.loads(line.split('ROUTE_TICKS ', 1)[1])]
    done, = [line.split('ROUTE_DONE ', 1)[1] for line in lines if 'ROUTE_DONE ' in line]
    index, save, elapsed, cpu, heap = map(int, done.split())
    visits = [int(line.split('ROUTE_VISIT ', 1)[1]) for line in lines if 'ROUTE_VISIT ' in line]
    if (visits != list(range(1, 9)) or index < 1 or len(ticks) != index + 121
            or any(type(t) != int or t <= 0 for t in ticks) or not 0 < save <= ticks[index]
            or min(elapsed, cpu, heap) <= 0 or sum('Saved the game' in line for line in lines) != 1
            or any('Failed to save chunk' in line or 'Exception when flushing' in line for line in lines)):
        raise ValueError('incomplete movement or flush')
    stats = block_edits_summary.distribution
    return dict(tickNs=ticks, flushIndex=index, flushNs=save, elapsedNs=elapsed,
                cpuNs=cpu, peakHeap=heap, active=stats(ticks[:index]), post=stats(ticks[index+1:]),
                allTicks=stats(ticks), tps=len(ticks)*1e9/elapsed,
                **diagnostics(lines, ticks, index, save))


def run(jar, cache, probe, output, capture=None):
    if output.exists():
        raise FileExistsError(output)
    with tempfile.TemporaryDirectory(prefix='armora-route-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/MCProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        shutil.copyfile(ROOT / 'integration-tests/server.properties', root / 'server.properties')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text('[{"uuid":"deaea73f-02d3-37de-9848-1abaa24659e7","name":"MCTest"}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', 25598))
        server = compare.Server(jar, root, 'OFF', workers=1)
        client = None
        try:
            server.wait(r'Done \(', 300)
            compare.check_workers(server, 1)
            client = Client(route=True)
            server.wait('MCTest joined')
            server.command('mcroute')
            server.wait('ROUTE_READY')
            if client.teleports < 1:
                raise RuntimeError('missing initial teleport')
            process = psutil.Process(server.proc.pid) if psutil else None
            initial = process.io_counters() if process else None
            before = client.chunks
            for step in range(1, 257):
                client.send(30, struct.pack('>dddB', 512.5 + step / 2, 10, 512.5, 0))
                client.send(13)  # ServerboundClientTickEndPacket, one position per client tick
                if step % 32 == 0:
                    server.wait('ROUTE_VISIT ' + str(step // 32), 30)
                time.sleep(.05)
            server.wait('ROUTE_DONE ', 180)
            result = parse(server.all_lines)
            result.update(chunksReceived=client.chunks-before, teleports=client.teleports)
            if result['chunksReceived'] <= 0:
                raise RuntimeError('no chunk delivery')
            if process:
                io = process.io_counters()
                mem = process.memory_info()
                result.update(ioReadBytes=io.read_bytes-initial.read_bytes,
                              ioWriteBytes=io.write_bytes-initial.write_bytes, endRss=mem.rss)
            if capture is not None:
                region = root / 'world/dimensions/minecraft/overworld/region/r.1.1.mca'
                data = region.read_bytes()
                if not data or data != region.read_bytes():
                    raise ValueError('unstable pre-stop region')
                with capture.open('xb') as stream:
                    stream.write(data)
                result['regionSha256'] = hashlib.sha256(data).hexdigest()
                if 'files' in result:
                    for key, relative in [('level', 'level.dat'),
                                          ('player', 'players/data/deaea73f-02d3-37de-9848-1abaa24659e7.dat')]:
                        path = root / 'world' / relative
                        payload = path.read_bytes()
                        if path.read_bytes() != payload or not gzip.decompress(payload).startswith(b'\x0a\x00\x00'):
                            raise ValueError('unstable or invalid ' + key + ' snapshot')
                        with capture.with_suffix('.' + key + '.dat').open('xb') as stream:
                            stream.write(payload)
                        result[key + 'Sha256'] = hashlib.sha256(payload).hexdigest()
            client.close()
            client = None
            server.wait('MCTest left')
        except Exception:
            print('\n'.join(server.all_lines[-15:]), file=sys.stderr)
            raise
        finally:
            try:
                if client:
                    client.close()
            finally:
                server.stop()
    result['sha256'] = {k: compare.jar_hash(p) for k, p in
                        [('server', jar), ('probe', probe), ('cache', cache)]}
    with output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
    print('PASS route', result['chunksReceived'], result['allTicks'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--capture', type=Path, help='Save the route region before disconnect and shutdown')
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    run(**{k: v for k, v in vars(parser.parse_args()).items() if k != 'accept_eula'})
