"""Freeze one synthetic terrain world and replay the same reload in fresh JVMs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import tempfile

if __package__:
    from . import compare, mixed, terrain, worker_matrix
else:
    import compare, mixed, terrain, worker_matrix


ORDER = ('freeze', 'normal1', 'high1', 'taper1', 'high2', 'taper2', 'normal2', 'taper3', 'normal3', 'high3')
SCHEMA = 'armoramc.flush-replay.v1'


def validate(report):
    name = report['name']
    hashes = report['sha256']
    if (report['schema'] != SCHEMA or name not in ORDER
            or set(hashes) != {'server', 'probe', 'seed', 'world', 'region'}
            or any(not re.fullmatch('[0-9a-f]{64}', v) for v in hashes.values())):
        raise ValueError('invalid replay identity')
    row = report['row']
    terrain.validate_row(row, False)
    terrain.validate_follow(row, name.startswith(('high', 'taper')), name.startswith('taper'))
    follow = row['follow']
    if (not re.fullmatch('[0-9a-f]{1,8}', row['fingerprint'])
            or 'taper' not in follow or not 0 < follow['reportNs'] <= follow['tickNs'][0]):
        raise ValueError('missing sample or first-tick reporting time')


def world_hash(world):
    digest = hashlib.sha256()
    for path in sorted(world.rglob('*')):
        if path.is_symlink():
            raise ValueError('unexpected world link')
        if path.is_file():
            digest.update(path.relative_to(world).as_posix().encode() + b'\0')
            digest.update(bytes.fromhex(compare.jar_hash(path)))
    return digest.hexdigest()


def run(seed, jar, frozen, name, output):
    compare.validate_seed(seed, require_native=False, new_world=True)
    freeze = name == 'freeze'
    if (name not in ORDER or output.exists() or frozen.is_symlink()
            or (frozen.exists() if freeze else not (frozen / 'level.dat').is_file())):
        raise ValueError('expected a fresh report and appropriate frozen world')
    hashes = worker_matrix.input_hashes(seed, jar)
    high = name.startswith(('high', 'taper'))
    taper = name.startswith('taper')
    options = os.environ.get('JAVA_TOOL_OPTIONS', '') + ' -Darmoramc.trackSectionNbt=true'
    options += ' -Darmoramc.trackFlushPriority=true -Darmoramc.trackSaveQueue=true'
    options += ' -Darmoramc.prioritizeFlush=' + str(high).lower()
    options += ' -Darmoramc.taperFlushPriority=' + str(taper).lower()
    with tempfile.TemporaryDirectory(prefix='replay-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        world = fixture / 'world'
        region = world / mixed.REGION
        if not freeze:
            shutil.copytree(frozen, world, symlinks=True)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        row, captured = terrain.measure(fixture, jar, 'generate' if freeze else 'load',
                                        options, high=high, taper=taper)
        if freeze:
            if len(captured) <= 8192:
                raise ValueError('no target region captured')
            # The server has stopped. Restore only the target region from before shutdown.
            region.write_bytes(captured)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        report = dict(schema=SCHEMA, name=name, sha256=hashes, row=row)
        validate(report)
        if freeze:
            shutil.copytree(world, frozen)
    with output.open('x') as stream:
        json.dump(report, stream)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('frozen', type=Path)
    parser.add_argument('name', choices=ORDER)
    parser.add_argument('output', type=Path)
    run(**vars(parser.parse_args()))
