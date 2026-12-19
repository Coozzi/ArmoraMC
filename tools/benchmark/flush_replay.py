"""Freeze one synthetic terrain world and replay the same reload in fresh JVMs."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

if __package__:
    from . import compare, mixed, terrain, worker_matrix
else:
    import compare, mixed, terrain, worker_matrix


ORDER = ('freeze', 'normal1', 'high1', 'taper1', 'high2', 'taper2', 'normal2', 'taper3', 'normal3', 'high3')
SCHEMA = 'armoramc.flush-replay.v1'
STALL_SCHEMA = 'armoramc.flush-stalls.v1'
STALL_ORDER = ('freeze', 'normal1', 'high1', 'taper1', 'fast1', 'boost1',
               'boost2', 'fast2', 'taper2', 'high2', 'normal2', 'taper3', 'boost3', 'normal3', 'high3', 'fast3')


def recover(fixture, captured, phase):
    # Run only after stop, using the immutable bytes from before shutdown.
    snapshot = fixture / 'before-stop.mca'
    with snapshot.open('xb') as stream:
        stream.write(captured)
    jars = [fixture / 'plugins/MCProbe.jar']
    for directory in ('versions', 'libraries'):
        jars.extend(sorted((fixture / directory).rglob('*.jar')))
    result = subprocess.run(['java', '-Xmx256M', '-XX:ActiveProcessorCount=1',
                             '-cp', os.pathsep.join(str(p.resolve()) for p in jars),
                             'org.mcserver.test.TerrainRecovery', str(snapshot.resolve()), phase],
                            cwd=fixture, text=True, stdout=subprocess.PIPE, check=True, timeout=90)
    line, = (line for line in result.stdout.splitlines() if line.startswith('TERRAIN_RECOVERED '))
    count, fast, payload, sectors = map(int, line.split()[1:])
    return dict(markers=count, fast=fast, bytes=payload, sectors=sectors, sha256=hashlib.sha256(captured).hexdigest())


def validate(report, deferred=False):
    name = report['name']
    hashes = report['sha256']
    if (report['schema'] != (STALL_SCHEMA if deferred else SCHEMA) or name not in (STALL_ORDER if deferred else ORDER)
            or set(hashes) != {'server', 'probe', 'seed', 'world', 'region'}
            or any(not re.fullmatch('[0-9a-f]{64}', v) for v in hashes.values())):
        raise ValueError('invalid replay identity')
    row = report['row']
    terrain.validate_row(row, False)
    fast = name.startswith(('fast', 'boost'))
    terrain.validate_follow(row, name.startswith(('high', 'taper', 'boost')), name.startswith('taper'), fast)
    follow = row['follow']
    if (not re.fullmatch('[0-9a-f]{1,8}', row['fingerprint'])
            or 'taper' not in follow or not 0 <= follow['reportNs'] <= follow['tickNs'][0]
            or (follow['reportNs'] == 0) != deferred):
        raise ValueError('missing sample or first-tick reporting time')

    if deferred:
        check = report['recovery']
        if (check['markers'] != 96 or check['fast'] != (96 if fast else 0)
                or not 0 < check['bytes'] <= check['sectors'] * 4096 or check['sectors'] < 96
                or not re.fullmatch('[0-9a-f]{64}', check['sha256'])
                or (check['sha256'] == hashes['region']) != (name == 'freeze')
                or follow['queue']['fast'] < check['fast']
                or set(row['watchdogFrames']) != {'partial', 'full', 'force'}):
            raise ValueError('pre-shutdown recovery, watchdog or codec mismatch')


def world_hash(world):
    digest = hashlib.sha256()
    for path in sorted(world.rglob('*')):
        if path.is_symlink():
            raise ValueError('unexpected world link')
        if path.is_file():
            digest.update(path.relative_to(world).as_posix().encode() + b'\0')
            digest.update(bytes.fromhex(compare.jar_hash(path)))
    return digest.hexdigest()


def run(seed, jar, frozen, name, output, deferred=False):
    compare.validate_seed(seed, require_native=False, new_world=True)
    freeze = name == 'freeze'
    if (name not in (STALL_ORDER if deferred else ORDER) or output.exists() or frozen.is_symlink()
            or (frozen.exists() if freeze else not (frozen / 'level.dat').is_file())):
        raise ValueError('expected a fresh report and appropriate frozen world')
    hashes = worker_matrix.input_hashes(seed, jar)
    high = name.startswith(('high', 'taper', 'boost'))
    fast = name.startswith(('fast', 'boost'))
    taper = name.startswith('taper')
    options = os.environ.get('JAVA_TOOL_OPTIONS', '') + ' -Darmoramc.trackSectionNbt=true'
    options += ' -Darmoramc.trackFlushPriority=true -Darmoramc.trackSaveQueue=true'
    options += ' -Darmoramc.prioritizeFlush=' + str(high).lower()
    options += ' -Darmoramc.taperFlushPriority=' + str(taper).lower()
    if deferred:
        options += ' -Darmoramc.deferTerrainReport=true -Darmoramc.flushDeflate=' + str(fast).lower()
    with tempfile.TemporaryDirectory(prefix='replay-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        world = fixture / 'world'
        region = world / mixed.REGION
        if not freeze:
            shutil.copytree(frozen, world, symlinks=True)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        row, captured = terrain.measure(fixture, jar, 'generate' if freeze else 'load',
                                        options, high=high, taper=taper, deferred=deferred, fast=fast)
        if freeze:
            if len(captured) <= 8192:
                raise ValueError('no target region captured')
            # The server has stopped. Restore only the target region from before shutdown.
            region.write_bytes(captured)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        report = dict(schema=STALL_SCHEMA if deferred else SCHEMA, name=name, sha256=hashes, row=row)
        if deferred:
            report['recovery'] = recover(fixture, captured, 'generate' if freeze else 'load')
        validate(report, deferred)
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
    parser.add_argument('--deferred', action='store_true', help='record 240 ticks before reporting and verify edits')
    parser.add_argument('name', choices=sorted(set(ORDER + STALL_ORDER)))
    parser.add_argument('output', type=Path)
    run(**vars(parser.parse_args()))
