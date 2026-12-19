"""End-to-end ARM64 chunk-reload benchmark and live SHADOW verification for Stage 2."""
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


SCHEMA = 'armoramc.chunk-load.v1'
ORDER = (
    'freeze', 'shadow',
    'base1', 'direct1', 'neon1', 'combo1',
    'direct2', 'neon2', 'combo2', 'base2',
    'neon3', 'combo3', 'base3', 'direct3',
)


def mode_config(name: str) -> dict:
    if name == 'freeze':
        return dict(phase='generate', native_mode='OFF', direct=False, direct_shadow=False, native_bc=False)
    if name == 'shadow':
        return dict(phase='load', native_mode='SHADOW', direct=False, direct_shadow=True, native_bc=True)
    if name.startswith('base'):
        return dict(phase='load', native_mode='OFF', direct=False, direct_shadow=False, native_bc=False)
    if name.startswith('direct'):
        return dict(phase='load', native_mode='OFF', direct=True, direct_shadow=False, native_bc=False)
    if name.startswith('neon'):
        return dict(phase='load', native_mode='NATIVE', direct=False, direct_shadow=False, native_bc=True)
    if name.startswith('combo'):
        return dict(phase='load', native_mode='NATIVE', direct=True, direct_shadow=False, native_bc=True)
    raise ValueError('unknown chunk-load trial: ' + name)


def parse_stage2(line: str) -> dict:
    raw = line.split('TERRAIN_STAGE2 ', 1)[1]
    bc_raw, dd_raw, nbc_raw, status = raw.split('|', 3)
    bc = json.loads(bc_raw)
    dd = json.loads(dd_raw)
    if len(bc) != 5 or any(type(v) is not int or v < 0 for v in bc):
        raise ValueError('invalid blockCounting counters')
    if len(dd) != 6 or any(type(v) is not int or v < 0 for v in dd):
        raise ValueError('invalid directDecode counters')
    nbc = int(nbc_raw)
    if nbc < 0 or not status.startswith('mode='):
        raise ValueError('invalid native block count or status')
    return dict(blockCounting=bc, directDecode=dd, nativeBlockCountCalls=nbc, nativeStatus=status.strip())


def validate(report: dict) -> None:
    name = report['name']
    hashes = report['sha256']
    if (report.get('schema') != SCHEMA or name not in ORDER
            or set(hashes) != {'server', 'probe', 'seed', 'library', 'world', 'region'}
            or any(not re.fullmatch('[0-9a-f]{64}', v) for v in hashes.values())):
        raise ValueError('invalid chunk-load identity')
    row = report['row']
    terrain.validate_row(row, False)
    terrain.validate_follow(row, high=False, taper=False, fast=False, clean=False)
    follow = row['follow']
    if not re.fullmatch('[0-9a-f]{1,8}', row['fingerprint']) or follow.get('reportNs') != 0:
        raise ValueError('missing fingerprint or non-deferred reportNs')
    check = report['recovery']
    if (check['markers'] != 96 or check['fast'] != 0 or check.get('neighbors', 0) < 700
            or not 0 < check['bytes'] <= check['sectors'] * 4096 or check['sectors'] < 96
            or not re.fullmatch('[0-9a-f]{64}', check['sha256'])
            or (check['sha256'] == hashes['region']) != (name == 'freeze')
            or follow['queue']['fast'] != 0):
        raise ValueError('invalid recovery or standard deflate check')

    s2 = report['stage2']
    _sections, native_hits, _java_hits, _fallbacks, _rt = s2['blockCounting']
    block_hits, block_fb, biome_hits, biome_fb, shadow_checks, shadow_mm = s2['directDecode']
    nbc = s2['nativeBlockCountCalls']
    status = s2['nativeStatus']

    if name == 'freeze' or name.startswith('base'):
        if block_hits != 0 or biome_hits != 0 or native_hits != 0 or nbc != 0 or not status.startswith('mode=OFF '):
            raise ValueError(f'unexpected baseline stage2 state for {name}: {s2}')
    elif name.startswith('direct'):
        if (block_hits < 15000 or biome_hits < 15000 or block_fb != 0 or biome_fb != 0
                or native_hits != 0 or nbc != 0 or not status.startswith('mode=OFF ')):
            raise ValueError(f'unexpected direct stage2 state for {name}: {s2}')
    elif name.startswith('neon'):
        if (block_hits != 0 or biome_hits != 0 or native_hits < 5000 or nbc < 5000
                or not status.startswith('mode=NATIVE kernel=neon ') or 'fallback=0 mismatch=0 ' not in status):
            raise ValueError(f'unexpected neon stage2 state for {name}: {s2}')
    elif name.startswith('combo'):
        if (block_hits < 15000 or biome_hits < 15000 or block_fb != 0 or biome_fb != 0
                or native_hits < 5000 or nbc < 5000
                or not status.startswith('mode=NATIVE kernel=neon ') or 'fallback=0 mismatch=0 ' not in status):
            raise ValueError(f'unexpected combo stage2 state for {name}: {s2}')
    elif name == 'shadow':
        if (shadow_checks < 30000 or shadow_mm != 0 or nbc < 5000
                or not status.startswith('mode=SHADOW kernel=neon ') or 'fallback=0 mismatch=0 ' not in status):
            raise ValueError(f'unexpected shadow stage2 state for {name}: {s2}')


def measure_one(fixture: Path, jar: Path, cfg: dict, options: str):
    region = fixture / 'world' / mixed.REGION
    (fixture / 'server.properties').write_text(terrain.properties())
    server = compare.Server(jar, fixture, cfg['native_mode'], workers=1, env=dict(os.environ, JAVA_TOOL_OPTIONS=options))
    try:
        server.wait(r'Done \(', 300)
        compare.check_workers(server, 1)
        offset = len(server.all_lines)
        pid = server.proc.pid
        server.command('mcprobe ' + cfg['phase'])
        terrain.wait(server, 'TERRAIN_START', 60)
        initial = mixed.io(pid)
        print(cfg['phase'], 'ready', flush=True)
        terrain.wait(server, 'Saved the game', 360)
        after = mixed.io(pid)
        primary_rss = compare.rss_hwm(pid)
        terrain.wait(server, 'TERRAIN_DONE ', 80)
        row = terrain.parse(server.all_lines[offset:], cfg['phase'], False)
        lines = server.all_lines[offset:]
        row['watchdogFrames'] = {key: sum(token in line for line in lines) for key, token in (
            ('partial', 'MoonriseRegionFileIO.partialFlush('), ('full', 'MoonriseRegionFileIO.flush('),
            ('force', 'MoonriseRegionFileIO.flushRegionStorages('))}
        if any('Failed to save chunk' in line or 'Exception when flushing' in line
               or 'Serialization task for chunk data failed' in line for line in lines):
            raise ValueError('server reported a failed save')
        stage2_line = terrain.wait(server, 'TERRAIN_STAGE2 ', 80)
        stage2 = parse_stage2(stage2_line)
        follow = terrain.parse_follow(terrain.wait(server, 'TERRAIN_FOLLOW ', 80))
        final = mixed.io(pid)
        follow.update(io={k: final[k] - v for k, v in initial.items()}, rssBytes=compare.rss_hwm(pid))
        row.update(io={k: after[k] - v for k, v in initial.items()}, rssBytes=primary_rss, follow=follow)
        terrain.validate_follow(row, False, False, False, False)
        captured = region.read_bytes()
        if captured != region.read_bytes():
            raise ValueError('region still changing after observation')
        print(cfg['phase'], 'complete', row['fingerprint'], flush=True)
    finally:
        server.stop()
    return row, stage2, captured


def run(seed: Path, jar: Path, library: Path, frozen: Path, name: str, output: Path) -> None:
    compare.validate_seed(seed, require_native=False, new_world=True)
    if not jar.is_file() or not library.is_file():
        raise ValueError('missing server jar or native library')
    cfg = mode_config(name)
    freeze = name == 'freeze'
    if (output.exists() or frozen.is_symlink()
            or (frozen.exists() if freeze else not (frozen / 'level.dat').is_file())):
        raise ValueError('expected fresh output and appropriate frozen world')

    hashes = worker_matrix.input_hashes(seed, jar)
    hashes['library'] = compare.jar_hash(library)
    options = os.environ.get('JAVA_TOOL_OPTIONS', '')
    options += ' -Darmoramc.deferTerrainReport=true -Darmoramc.trackFlushPriority=true -Darmoramc.trackSaveQueue=true'
    options += ' -Darmoramc.trackSectionNbt=true -Darmoramc.trackCleanLoadedChunks=true -Darmoramc.cleanLoadedChunks=false'
    options += ' -Darmoramc.trackBlockCount=true -Darmoramc.trackDirectSectionDecode=true'
    options += ' -Darmoramc.directSectionDecode=' + str(cfg['direct']).lower()
    options += ' -Darmoramc.directSectionDecodeShadow=' + str(cfg['direct_shadow']).lower()
    options += ' -Darmoramc.nativeBlockCount=' + str(cfg['native_bc']).lower()
    options += ' -Darmoramc.javaBlockCount=false'

    with tempfile.TemporaryDirectory(prefix='chunkload-') as tmp:
        fixture = Path(tmp) / 'server'
        shutil.copytree(seed, fixture)
        if cfg['native_mode'] != 'OFF':
            shutil.copy2(library, fixture / 'libmc_native.so')
            config = (fixture / 'mcserver.yml').read_text()
            updated = re.sub(r'mode:\s*["\']OFF["\']', f'mode: "{cfg["native_mode"]}"', config, count=1)
            if updated == config:
                raise ValueError('failed to update mcserver.yml native mode')
            (fixture / 'mcserver.yml').write_text(updated)
        world = fixture / 'world'
        region = world / mixed.REGION
        if not freeze:
            shutil.copytree(frozen, world, symlinks=True)
            hashes.update(world=flush_replay.world_hash(world), region=compare.jar_hash(region))
        row, stage2, captured = measure_one(fixture, jar, cfg, options)
        if freeze:
            if len(captured) <= 8192:
                raise ValueError('no target region captured')
            region.write_bytes(captured)
            hashes.update(world=flush_replay.world_hash(world), region=compare.jar_hash(region))
        recovery = flush_replay.recover(fixture, captured, cfg['phase'], verify_neighbors=True)
        report = dict(schema=SCHEMA, name=name, sha256=hashes, row=row, stage2=stage2, recovery=recovery)
        validate(report)
        if freeze:
            shutil.copytree(world, frozen)
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('library', type=Path)
    parser.add_argument('frozen', type=Path)
    parser.add_argument('name', choices=ORDER)
    parser.add_argument('output', type=Path)
    run(**vars(parser.parse_args()))
