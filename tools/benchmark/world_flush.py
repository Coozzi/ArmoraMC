"""Pair each measured flush with its enclosing tick and verify plugin data at the return boundary."""
import hashlib
import json
from pathlib import Path
import re


MODES = ('serial', 'parallel')
WORLDS = ('overworld', 'the_nether', 'the_end')
COLUMNS = ('parallel', 'worlds', 'overlap', 'totalNs', 'globalNs', 'dataNs', 'chunksNs', 'waitNs',
           'order', 'dispatchNs', 'tickNs')


def marker_path(world):
    return Path('dimensions/minecraft') / world / 'data/paper/persistent_data_container.dat'


def capture(server, world, sample):
    windows = [json.loads(line.split('WORLD_FLUSH ', 1)[1]) for line in server.all_lines if 'WORLD_FLUSH ' in line]
    server.command('mcprobe flush-marker')
    result = re.search(r'FLUSH_MARKER saved=true order=(\d+)$', server.wait('FLUSH_MARKER ', 60))
    if not result:
        raise ValueError('missing WorldSaveEvent markers')
    files = {}
    for name in WORLDS:
        path = world / marker_path(name)
        if path.is_symlink() or not path.is_file() or not 0 < path.stat().st_size <= 1048576:
            raise ValueError('missing saved plugin data in ' + name)
        files[name] = path.read_bytes()
        if files[name] != path.read_bytes():
            raise ValueError('unstable plugin data')
    sample['autosave'] = dict(columns=list(COLUMNS), rows=windows, order=int(result[1]),
                              markers={k: hashlib.sha256(v).hexdigest() for k, v in files.items()})
    return files


def commands(sample, mode):
    evidence = sample['autosave']
    order = evidence['order']
    digests = evidence['markers']
    if (mode not in MODES or evidence['columns'] != list(COLUMNS) or sorted(str(order)) != list('123')
            or len(evidence['rows']) != len(sample['windows']) or set(digests) != set(WORLDS)
            or any(not re.fullmatch('[a-f0-9]{64}', d) for d in digests.values())
            or len(set(digests.values())) != 3):
        raise ValueError('invalid world flush evidence')
    for index, (rows, window) in enumerate(zip(evidence['rows'], sample['windows'])):
        if len(rows) != 12:
            raise ValueError('expected twelve flushes')
        total = 0
        for number, values in enumerate(rows, 1):
            if len(values) != len(COLUMNS) or any(type(v) is not int or v < 0 for v in values):
                raise ValueError('invalid flush row')
            r = dict(zip(COLUMNS, values))
            if (r['parallel'] != int(mode == 'parallel') or r['worlds'] != 3 or r['order'] != order
                    or r['overlap'] > 2 * r['parallel'] or not 0 < r['tickNs'] <= window['tickMaxNs']
                    or not 0 < r['totalNs'] <= r['dispatchNs']
                    or sum(r[k] for k in ('globalNs', 'dataNs', 'chunksNs', 'waitNs')) > r['totalNs']):
                raise ValueError('inconsistent phases, mode or event order')
            total += r['dispatchNs']
            yield dict(r, tick=index * 120 + number * 10)
        if total != window['saveNs']:
            raise ValueError('flush durations do not match command times')


def counts(sample, mode):
    rows = list(commands(sample, mode))
    fields = ('worlds', 'overlap', 'totalNs', 'globalNs', 'dataNs', 'chunksNs', 'waitNs')
    return {key: sum(r[key] for r in rows) for key in fields}
