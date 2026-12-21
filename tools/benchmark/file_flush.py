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


def player_json_metrics(rows, samples, window):
    if len(rows) != 25 or len(window) != 3 or any(v <= 0 for v in window):
        raise ValueError('invalid JSON window')
    for r, sample in zip(rows, samples):
        if (not isinstance(r, list) or len(r) != 8 or any(type(v) is not int or v < 0 for v in r)
                or r[3] != 1 or r[7] != 1 or r[2] > 1 or r[6] > 1 or r[0]+r[1]+r[4]+r[5] > sample[1]):
            raise ValueError('invalid JSON timing')
    if any(rows[i][6] for i in (0, 6, 12, 18)):
        raise ValueError('changed advancement skipped')
    return dict(jsonSamples=rows, elapsedNs=window[0], cpuNs=window[1], peakHeap=window[2])


WORLD_COLUMNS = ('parallel', 'worlds', 'overlap', 'total', 'global', 'data', 'chunks', 'wait', 'event', 'loop',
                 'drain', 'sync', 'holders', 'savedChunks', 'savedEntities', 'savedPoi', 'globalFiles',
                 'worldFiles', 'savedHolders', 'encode', 'dataCpu', 'loopCpu', 'saveEverything', 'disk')


def world_breakdown(rows, samples):
    """Validate per-command WorldFlush phases recorded with trackWorldFlush."""
    if len(rows) != len(samples):
        raise ValueError('invalid world breakdown length')
    for r, sample in zip(rows, samples):
        if (not isinstance(r, list) or len(r) != len(WORLD_COLUMNS)
                or any(type(v) is not int or v < 0 for v in r)):
            raise ValueError('invalid world breakdown row')
        w = dict(zip(WORLD_COLUMNS, r))
        if (w['worlds'] != 3 or w['global'] != sample[2] or w['chunks'] != sample[4]
                or w['loop'] + w['drain'] + w['sync'] > w['chunks'] or w['total'] > w['saveEverything']
                or w['savedHolders'] > w['loop'] or w['encode'] > w['data'] + w['global']
                or w['disk'] > w['saveEverything'] or w['saveEverything'] > sample[0]
                or w['global'] + w['event'] + w['data'] + w['wait'] + w['chunks'] > w['total']):
            raise ValueError('inconsistent world breakdown')
    return rows


UUID = 'deaea73f-02d3-37de-9848-1abaa24659e7'


def record(lines, key):
    line, = [s.split(key, 1)[1] for s in lines if key in s]
    return json.loads(line)


def check_window(lines):
    """Validate the 25 command rows and 200 measured ticks printed by MCProbe."""
    samples, ticks = record(lines, 'FILE_SAMPLES '), record(lines, 'FILE_TICKS ')
    if (len(samples) != 25 or len(ticks) != 200
            or any(type(t) is not int or t <= 0 for t in ticks)
            or any(len(row) != 7 or any(type(x) is not int or x < 0 for x in row)
                   or row[0] <= 0 or row[3] > row[4] or sum(row[1:3]) + row[4] > row[0]
                   for row in samples)
            or any(row[0] > ticks[i * 10] for i, row in enumerate(samples[5:]))
            or sum('Saved the game' in s for s in lines) != 25
            or any('Failed to save' in s or 'Exception when flushing' in s or 'Could not save data' in s
                   for s in lines)):
        raise ValueError('invalid repeated save window')
    return samples, ticks


def check_metadata(read):
    """read(path relative to the world folder) returns bytes captured before disconnect."""
    for suffix, expected in [('', 25), ('_old', 24)]:
        player = gzip.decompress(read('players/data/' + UUID + '.dat' + suffix))
        level = gzip.decompress(read('level.dat' + suffix))
        if (b'\x03\x00\x07XpLevel' + struct.pack('>i', expected) not in player
                or not level.startswith(b'\x0a\0\0\x0a\0\x04Data')):
            raise ValueError('unexpected current or backup metadata')


def check_player_json(stats_bytes, advancement_bytes):
    stats, advancements = json.loads(stats_bytes), json.loads(advancement_bytes)
    progress = advancements['minecraft:story/mine_stone']
    if (stats['stats']['minecraft:custom']['minecraft:jump'] != 125
            or not progress['done'] or not progress['criteria']['get_stone']
            or stats['DataVersion'] != advancements['DataVersion']):
        raise ValueError('invalid pre-disconnect player JSON')


GAME_TIME = b'\x04\x00\x09game_time'


def check_world_times(lines, overrides):
    """Each world's level_overrides file must hold the game time of the final flush.

    overrides maps a path relative to the world folder to the captured gzip bytes.
    """
    times = dict(item.split('=') for item in record_text(lines, 'WORLD_TIMES ').strip('{}').split(', '))
    if len(times) != 3 or len(overrides) != len(times):
        raise ValueError('expected three worlds and their level overrides')
    found = {}
    for path, payload in overrides.items():
        tag = gzip.decompress(payload)
        at = tag.find(GAME_TIME)
        if at < 0 or tag.find(GAME_TIME, at + 1) >= 0:
            raise ValueError('expected one game_time in ' + path)
        value, = struct.unpack('>q', tag[at + len(GAME_TIME):at + len(GAME_TIME) + 8])
        key, = [k for k in times if '/'.join(k.split(':')) in path.replace('\\', '/')]
        found[key] = value
    if any(found.get(k) != int(v) for k, v in times.items()):
        raise ValueError('level overrides do not match the final flush: %r %r' % (found, times))
    return {k: int(v) for k, v in times.items()}


FORCED = b'minecraft:forced'


def check_forced_tickets(lines, tickets):
    """The stored ticket lists must match the probe's final forced chunks.

    The probe forces an overworld chunk and releases it during the warm-up, then forces another one for
    the last saves, so only the overworld list may hold a forced ticket, and exactly one. tickets maps a path relative to the world
    folder to the captured chunk_tickets.dat bytes. Returns the count of purges that left the data clean.
    """
    if len(tickets) != 3:
        raise ValueError('expected three chunk ticket files')
    for path, payload in tickets.items():
        expected = 0 if 'the_nether' in path or 'the_end' in path else 1
        if gzip.decompress(payload).count(FORCED) != expected:
            raise ValueError('stored forced tickets wrong in ' + path)
    return int(record_text(lines, 'IDLE_TICKETS '))


def record_text(lines, key):
    line, = [s.split(key, 1)[1] for s in lines if key in s]
    return line


def world_result(lines, samples):
    if not any('WORLD_SAMPLES ' in line for line in lines):
        return {}
    result = dict(worldSamples=world_breakdown(record(lines, 'WORLD_SAMPLES '), samples),
                  worldColumns=list(WORLD_COLUMNS), worldWritten=record_text(lines, 'WORLD_WRITTEN '))
    if any('FILE_DETAIL ' in line for line in lines):
        # FileFlush: player pass, player NBT, level.dat, region force ns and count, staged, joins ns, pairs.
        detail = record(lines, 'FILE_DETAIL ')
        if (len(detail) != len(samples) or any(len(r) != 8 or r[0] != s[1] or r[3] != s[3]
                                               for r, s in zip(detail, samples))):
            raise ValueError('inconsistent file detail')
        result['fileDetail'] = detail
    for key, name in (('WORLD_ENCODED ', 'worldEncoded'), ('UNSAVED_SITES ', 'unsavedSites')):
        if any(key in line for line in lines):
            result[name] = record_text(lines, key)
    return result


def run(jar, cache, probe, player_json=False, restart=False):
    if restart and not player_json:
        raise ValueError('restart requires the player JSON workload')
    with tempfile.TemporaryDirectory(prefix='armora-files-') as tmp:
        root = Path(tmp)
        (root / 'plugins').mkdir()
        (root / 'cache').mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/MCProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        shutil.copyfile(ROOT / 'integration-tests/server.properties', root / 'server.properties')
        (root / 'eula.txt').write_text('eula=true\n')
        uuid = UUID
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
            if player_json:
                import psutil
                process = psutil.Process(server.proc.pid)
                initial = process.io_counters()
            server.command('mcfiles json' if player_json else 'mcfiles')
            server.wait('FILE_TICKS ', 180)
            lines = server.all_lines
            samples, ticks = check_window(lines)
            folder = root / 'world'
            check_metadata(lambda rel: (folder / rel).read_bytes())
            world = world_result(lines, samples)
            if world:
                world['worldTimes'] = check_world_times(lines, {
                    str(p.relative_to(folder)): p.read_bytes() for p in folder.rglob('level_overrides.dat')})
                if any('IDLE_TICKETS ' in line for line in lines):
                    world['idleTickets'] = check_forced_tickets(lines, {
                        str(p.relative_to(folder)): p.read_bytes() for p in folder.rglob('chunk_tickets.dat')})
            result = dict(samples=samples, tickNs=ticks, levels=[25, 24], **world,
                          sha256=dict(server=compare.jar_hash(jar), probe=compare.jar_hash(probe),
                                      cache=compare.jar_hash(cache)))
            if player_json:
                io = process.io_counters()
                result.update(endRss=process.memory_info().rss, ioReadBytes=io.read_bytes-initial.read_bytes,
                              ioWriteBytes=io.write_bytes-initial.write_bytes)
                window, = [line.split('JSON_WINDOW ', 1)[1] for line in server.all_lines if 'JSON_WINDOW ' in line]
                result.update(player_json_metrics(record(lines, 'JSON_SAMPLES '), samples,
                                                  list(map(int, window.split()))))
                paths = [folder / 'players' / k / (uuid + '.json') for k in ('stats', 'advancements')]
                captured = [path.read_bytes() for path in paths]
                check_player_json(*captured)
                result.update(jump=125, mineStone=True, reloaded=False)
        finally:
            try:
                if client:
                    client.close()
            finally:
                server.stop()
        if restart:
            # Logout can rewrite both files. Reload the exact pre-disconnect data in this disposable world.
            for path, payload in zip(paths, captured):
                path.write_bytes(payload)
            server = compare.Server(jar, root, 'OFF', workers=1)
            client = None
            try:
                server.wait(r'Done \(', 300)
                client = Client(route=True)
                server.wait('MCTest joined')
                server.command('mcfiles verify')
                server.wait('JSON_RELOADED', 30)
                result['reloaded'] = True
            finally:
                try:
                    if client:
                        client.close()
                finally:
                    server.stop()
        return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('server', 'cache', 'probe', 'output'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--accept-eula', required=True, action='store_true')
    parser.add_argument('--player-json', action='store_true')
    parser.add_argument('--restart', action='store_true')
    args = parser.parse_args()
    if args.output.exists():
        raise FileExistsError(args.output)
    result = run(args.server.resolve(), args.cache.resolve(), args.probe.resolve(), args.player_json, args.restart)
    with args.output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
