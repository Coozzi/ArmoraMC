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
CLEAN_SCHEMA = 'armoramc.flush-clean.v1'
CLEAN_ORDER = ('freeze', 'normal1', 'clean1', 'cleanhigh1',
               'cleanhigh2', 'clean2', 'normal2', 'clean3', 'normal3', 'cleanhigh3')


def recover(fixture, captured, phase, verify_neighbors=False):
    # Run only after stop, using the immutable bytes from before shutdown.
    snapshot = fixture / 'before-stop.mca'
    with snapshot.open('xb') as stream:
        stream.write(captured)
    jars = [fixture / 'plugins/MCProbe.jar']
    for directory in ('versions', 'libraries'):
        jars.extend(sorted((fixture / directory).rglob('*.jar')))
    cmd = ['java', '-Xmx256M', '-XX:ActiveProcessorCount=1',
           '-cp', os.pathsep.join(str(p.resolve()) for p in jars),
           'org.mcserver.test.TerrainRecovery', str(snapshot.resolve()), phase]
    if verify_neighbors:
        cmd.append('--verify-neighbors')
    result = subprocess.run(cmd, cwd=fixture, text=True, stdout=subprocess.PIPE, check=True, timeout=90)
    line, = (line for line in result.stdout.splitlines() if line.startswith('TERRAIN_RECOVERED '))
    values = list(map(int, line.split()[1:]))
    count, fast, payload, sectors = values[:4]
    report = dict(markers=count, fast=fast, bytes=payload, sectors=sectors, sha256=hashlib.sha256(captured).hexdigest())
    if verify_neighbors:
        if len(values) != 5:
            raise ValueError('missing neighbor recovery count')
        report['neighbors'] = values[4]
    return report


def validate(report, deferred=False, clean_mode=False):
    if deferred and clean_mode:
        raise ValueError('choose either deferred or clean mode')
    name = report['name']
    hashes = report['sha256']
    expected_schema = CLEAN_SCHEMA if clean_mode else (STALL_SCHEMA if deferred else SCHEMA)
    expected_order = CLEAN_ORDER if clean_mode else (STALL_ORDER if deferred else ORDER)
    if (report['schema'] != expected_schema or name not in expected_order
            or set(hashes) != {'server', 'probe', 'seed', 'world', 'region'}
            or any(not re.fullmatch('[0-9a-f]{64}', v) for v in hashes.values())):
        raise ValueError('invalid replay identity')
    row = report['row']
    terrain.validate_row(row, False)
    fast = not clean_mode and name.startswith(('fast', 'boost'))
    high = name.startswith(('high', 'taper', 'boost', 'cleanhigh'))
    taper = not clean_mode and name.startswith('taper')
    clean_flag = name.startswith('clean') if clean_mode else None
    terrain.validate_follow(row, high, taper, fast, clean_flag)
    follow = row['follow']
    strict_follow = deferred or clean_mode
    if (not re.fullmatch('[0-9a-f]{1,8}', row['fingerprint'])
            or 'taper' not in follow or not 0 <= follow['reportNs'] <= follow['tickNs'][0]
            or (follow['reportNs'] == 0) != strict_follow):
        raise ValueError('missing sample or first-tick reporting time')

    if strict_follow:
        check = report['recovery']
        if (check['markers'] != 96 or check['fast'] != (96 if fast else 0)
                or not 0 < check['bytes'] <= check['sectors'] * 4096 or check['sectors'] < 96
                or not re.fullmatch('[0-9a-f]{64}', check['sha256'])
                or (check['sha256'] == hashes['region']) != (name == 'freeze')
                or follow['queue']['fast'] < check['fast']
                or set(row['watchdogFrames']) != {'partial', 'full', 'force'}):
            raise ValueError('pre-shutdown recovery, watchdog or codec mismatch')
    if clean_mode:
        if check.get('neighbors', 0) < 96 or follow['queue']['fast'] != 0:
            raise ValueError('neighbor recovery or standard deflate mismatch')
        loaded, cleaned, kept, absent, skipped = follow['cleanCounts']
        ser = follow['queue']['serializations']
        if name.startswith('normal'):
            if ser < 900 or cleaned != 0 or absent != 0 or skipped != 0:
                raise ValueError('unexpected normal baseline serialization or clean-load count')
        elif name.startswith('clean'):
            if cleaned <= 0 or cleaned * 2 < loaded or absent <= 0 or skipped <= 0 or not 96 <= ser < 750:
                raise ValueError(f'unexpected clean-load counters or serialization count: cleanCounts={follow["cleanCounts"]} ser={ser} flushMs={row["flushNs"]/1e6:.1f}')
        elif name == 'freeze' and (cleaned != 0 or absent != 0 or skipped != 0):
            raise ValueError('freeze run must stay clean-load OFF')


def world_hash(world):
    digest = hashlib.sha256()
    for path in sorted(world.rglob('*')):
        if path.is_symlink():
            raise ValueError('unexpected world link')
        if path.is_file():
            digest.update(path.relative_to(world).as_posix().encode() + b'\0')
            digest.update(bytes.fromhex(compare.jar_hash(path)))
    return digest.hexdigest()


def run(seed, jar, frozen, name, output, deferred=False, clean=False):
    if deferred and clean:
        raise ValueError('choose either deferred or clean mode')
    compare.validate_seed(seed, require_native=False, new_world=True)
    freeze = name == 'freeze'
    expected_order = CLEAN_ORDER if clean else (STALL_ORDER if deferred else ORDER)
    if (name not in expected_order or output.exists() or frozen.is_symlink()
            or (frozen.exists() if freeze else not (frozen / 'level.dat').is_file())):
        raise ValueError('expected a fresh report and appropriate frozen world')
    hashes = worker_matrix.input_hashes(seed, jar)
    high = name.startswith(('high', 'taper', 'boost', 'cleanhigh'))
    fast = not clean and name.startswith(('fast', 'boost'))
    taper = not clean and name.startswith('taper')
    clean_flag = name.startswith('clean') if clean else None
    options = os.environ.get('JAVA_TOOL_OPTIONS', '') + ' -Darmoramc.trackSectionNbt=true'
    options += ' -Darmoramc.trackFlushPriority=true -Darmoramc.trackSaveQueue=true'
    options += ' -Darmoramc.prioritizeFlush=' + str(high).lower()
    options += ' -Darmoramc.taperFlushPriority=' + str(taper).lower()
    if deferred:
        options += ' -Darmoramc.deferTerrainReport=true -Darmoramc.flushDeflate=' + str(fast).lower()
    if clean:
        options += ' -Darmoramc.deferTerrainReport=true -Darmoramc.trackCleanLoadedChunks=true'
        options += ' -Darmoramc.cleanLoadedChunks=' + str(bool(clean_flag)).lower()
    strict = deferred or clean
    with tempfile.TemporaryDirectory(prefix='replay-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        world = fixture / 'world'
        region = world / mixed.REGION
        if not freeze:
            shutil.copytree(frozen, world, symlinks=True)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        row, captured = terrain.measure(fixture, jar, 'generate' if freeze else 'load',
                                        options, high=high, taper=taper, deferred=strict, fast=fast, clean=clean_flag)
        if freeze:
            if len(captured) <= 8192:
                raise ValueError('no target region captured')
            # The server has stopped. Restore only the target region from before shutdown.
            region.write_bytes(captured)
            hashes.update(world=world_hash(world), region=compare.jar_hash(region))
        schema = CLEAN_SCHEMA if clean else (STALL_SCHEMA if deferred else SCHEMA)
        report = dict(schema=schema, name=name, sha256=hashes, row=row)
        if strict:
            report['recovery'] = recover(fixture, captured, 'generate' if freeze else 'load', verify_neighbors=clean)
        if clean:
            print(f"clean-check {name} flushMs={row['flushNs']/1e6:.1f} ser={row['follow']['queue']['serializations']} cleanCounts={row['follow']['cleanCounts']} wd={row['watchdog']} neighbors={report['recovery']['neighbors']}", flush=True)
        validate(report, deferred, clean)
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
    group = parser.add_mutually_exclusive_group()
    group.add_argument('--deferred', action='store_true', help='record 240 ticks before reporting and verify edits')
    group.add_argument('--clean', action='store_true', help='compare clean-loaded-chunk tracking with standard deflate')
    parser.add_argument('name', choices=sorted(set(ORDER + STALL_ORDER + CLEAN_ORDER)))
    parser.add_argument('output', type=Path)
    run(**vars(parser.parse_args()))
