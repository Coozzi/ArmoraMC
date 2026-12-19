"""One fixed-world edit, blocking flush and tick recovery run per JVM."""
import argparse
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

if __package__:
    from . import compare, flush_replay, mixed, terrain, worker_matrix
else:
    import compare, flush_replay, mixed, terrain, worker_matrix


ORDER = ('base1', 'budget1', 'budget2', 'base2', 'base3', 'budget3')
SCHEMA = 'armoramc.block-edits.v1'


def observe(row, lines):
    edits, = [s.split('TERRAIN_EDITS ', 1)[1] for s in lines if 'TERRAIN_EDITS ' in s]
    growth, = [s.split('TERRAIN_GROWTH ', 1)[1] for s in lines if 'TERRAIN_GROWTH ' in s]
    durations, flag, counts = edits.split('|')
    match = re.fullmatch(r'eligible=(\d+) native=0 mode=OFF .*fallback=0 mismatch=0 .*', growth)
    if flag not in ('true', 'false') or match is None:
        raise ValueError('unexpected edit mode')
    row.update(editNs=json.loads(durations), budget=flag == 'true',
               postFlush=json.loads(counts), growth=int(match[1]))


def validate(report):
    r = report['row']
    terrain.validate_row(r, False)
    terrain.validate_follow(r, high=False, clean=False)
    if (report.get('schema') != SCHEMA or report['name'] not in ORDER
            or set(report['sha256']) != {'server', 'probe', 'seed', 'world', 'region'}
            or any(not re.fullmatch('[0-9a-f]{64}', h) for h in report['sha256'].values())):
        raise ValueError('invalid replay identity')
    if (r['budget'] is not report['name'].startswith('budget') or len(r['editNs']) != 96
            or any(type(n) is not int or n <= 0 for n in r['editNs'])
            or r['growth'] < 96 or r['follow']['reportNs'] != 0
            or len(r['postFlush']) != 7 or any(type(n) is not int or n < 0 for n in r['postFlush'])):
        raise ValueError('missing edit timing or counters')
    windows, ticks, ran, yields, duration, longest, pending = r['postFlush']
    if (windows != 1 or ticks != 20 or r['flushNs'] < 50_000_000 or yields > min(ticks, ran)
            or (not r['budget'] and yields) or not 0 < longest <= duration):
        raise ValueError(f"unexpected post-flush window: budget={r['budget']} postFlush={r['postFlush']}")
    recovery = report['recovery']
    if (recovery['markers'] != 96 or recovery['fast'] != 0 or recovery['neighbors'] < 700
            or not 0 < recovery['bytes'] <= recovery['sectors'] * 4096
            or not re.fullmatch('[0-9a-f]{64}', recovery['sha256'])
            or recovery['sha256'] == report['sha256']['region']):
        raise ValueError('post-flush recovery failed')


def run(seed, jar, frozen, name, output):
    if name == 'freeze':
        return flush_replay.run(seed, jar, frozen, name, output, clean=True)
    compare.validate_seed(seed, require_native=False, new_world=True)
    if name not in ORDER or output.exists() or frozen.is_symlink() or not (frozen / 'level.dat').is_file():
        raise ValueError('expected a new output and a frozen test world')
    hashes = worker_matrix.input_hashes(seed, jar)
    hashes.update(world=flush_replay.world_hash(frozen), region=compare.jar_hash(frozen / mixed.REGION))
    options = os.environ.get('JAVA_TOOL_OPTIONS', '')
    options += ' -Darmoramc.terrainEdits=true -Darmoramc.trackPaletteGrowth=true -Darmoramc.trackPostFlushBudget=true'
    options += ' -Darmoramc.deferTerrainReport=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackFlushPriority=true'
    options += ' -Darmoramc.trackCleanLoadedChunks=true -Darmoramc.cleanLoadedChunks=false -Darmoramc.trackSectionNbt=true'
    options += ' -Darmoramc.postFlushBudget=' + str(name.startswith('budget')).lower()
    options += ' -Darmoramc.javaPaletteGrowth=false -Darmoramc.nativePaletteGrowth=false'
    with tempfile.TemporaryDirectory(prefix='block-edits-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        world = fixture / 'world'
        shutil.copytree(frozen, world, symlinks=True)
        if hashes['world'] != flush_replay.world_hash(world):
            raise ValueError('mismatched replay world')
        row, captured = terrain.measure(fixture, jar, 'load', options, high=False, deferred=True,
                                        clean=False, observe=observe)
        recovery = flush_replay.recover(fixture, captured, 'edits', verify_neighbors=True)
        report = dict(schema=SCHEMA, name=name, sha256=hashes, row=row, recovery=recovery)
        print(f"block-edits-obs {name} flushMs={row['flushNs']/1e6:.2f} postFlush={row['postFlush']} growth={row['growth']} followLoad={row['follow']['settled'][3]-row['follow']['returned'][3]}", flush=True)
        validate(report)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('seed', 'jar', 'frozen'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('name', choices=('freeze', *ORDER))
    parser.add_argument('output', type=Path)
    run(**vars(parser.parse_args()))
