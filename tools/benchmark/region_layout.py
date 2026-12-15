"""Offline storage experiment on disposable inline DEFLATE region snapshots (Python 3.14)."""
import argparse
from compression import zstd
import hashlib
import json
import os
from pathlib import Path
import re
import struct
import subprocess
import tempfile
import zlib


SECTOR = 4096
MAX_REGION = 128 << 20
MAGIC = 0xc3ff13183cca9d9a
HEADER = struct.Struct('>QBQbhIQ')
OPTIONS = {zstd.CompressionParameter.compression_level: 1, zstd.CompressionParameter.checksum_flag: 1}


def decode_mca(data, codec_id=2):
    if not 8192 <= len(data) <= MAX_REGION or len(data) % SECTOR:
        raise ValueError('invalid region size or snapshot exceeds 128 MiB')
    occupied = {0, 1}
    chunks = {}
    total = 0
    for slot in range(1024):
        location = struct.unpack_from('>I', data, slot * 4)[0]
        if not location:
            continue
        start, count = location >> 8, location & 255
        sectors = range(start, start + count)
        if not count or (start + count) * SECTOR > len(data) or not occupied.isdisjoint(sectors):
            raise ValueError('invalid region allocation')
        occupied.update(sectors)
        pos = start * SECTOR
        length, codec = struct.unpack_from('>IB', data, pos)
        if codec != codec_id or not 2 <= length <= count * SECTOR - 4:
            raise ValueError('unexpected codec or chunk length')
        raw = data[pos + 5:pos + 4 + length]
        if codec == 2:
            decoder = zlib.decompressobj()
            raw = decoder.decompress(raw, (16 << 20) + 1)
            if not decoder.eof or decoder.unused_data:
                raise ValueError('incomplete or trailing DEFLATE stream')
        total += len(raw)
        if not raw or len(raw) > 16 << 20 or total > MAX_REGION:
            raise ValueError('invalid or oversized chunk stream')
        timestamp = struct.unpack_from('>I', data, SECTOR + slot * 4)[0]
        chunks[slot] = (timestamp, raw)
    if not chunks:
        raise ValueError('empty region')
    return chunks


def linear_v1(chunks):
    # LinearRegionFileFormatTools v1 stores one Zstd frame for all slots.
    table = bytearray(8192)
    body = bytearray()
    newest = 0
    for slot, (timestamp, raw) in sorted(chunks.items()):
        struct.pack_into('>II', table, slot * 8, len(raw), timestamp)
        newest = max(newest, timestamp)
        body.extend(raw)
    frame = zstd.compress(table + body, options=OPTIONS)
    return HEADER.pack(MAGIC, 1, newest, 1, len(chunks), len(frame), 0) + frame + struct.pack('>Q', MAGIC)


def verify_linear(encoded, chunks):
    # Only inspect the frame we just encoded. Never accept external .linear inputs.
    header = HEADER.unpack_from(encoded)
    newest = max(timestamp for timestamp, _ in chunks.values())
    if (header != (MAGIC, 1, newest, 1, len(chunks), len(encoded) - 40, 0)
            or struct.unpack_from('>Q', encoded, len(encoded) - 8)[0] != MAGIC):
        raise ValueError('invalid Linear v1 envelope')
    decoded = zstd.decompress(encoded[32:-8])
    offset = 8192
    for slot in range(1024):
        size, timestamp = struct.unpack_from('>II', decoded, slot * 8)
        if (timestamp, decoded[offset:offset + size]) != chunks.get(slot, (0, b'')):
            raise ValueError('Linear slot mismatch')
        offset += size
    if offset != len(decoded):
        raise ValueError('invalid Linear length')


def packed_slots(chunks, *, zstd_model):
    # The Zstd variant models only the byte budget. It has no registered MCA codec.
    data = bytearray(8192)
    for slot, (timestamp, raw) in sorted(chunks.items()):
        payload = zstd.compress(raw, options=OPTIONS) if zstd_model else raw
        if zstd_model and zstd.decompress(payload) != raw:
            raise ValueError('Zstd round trip failed')
        count = (len(payload) + 5 + SECTOR - 1) // SECTOR
        if count > 255:
            raise ValueError('external chunk required')
        struct.pack_into('>I', data, slot * 4, (len(data) // SECTOR << 8) | count)
        struct.pack_into('>I', data, SECTOR + slot * 4, timestamp)
        data.extend(struct.pack('>IB', len(payload) + 1, 0 if zstd_model else 3))
        data.extend(payload)
        data.extend(bytes(-len(data) % SECTOR))
    return data


def image_bytes(directory, codec):
    """Create only a new sparse regular file. Never mount or format a device."""
    def run(*args):
        return subprocess.run(args, check=True, capture_output=True, text=True,
                              env=dict(os.environ, LC_ALL='C')).stdout

    with tempfile.TemporaryDirectory(prefix='armora-btrfs-') as tmp:
        image = Path(tmp) / 'snapshot.img'
        restored = Path(tmp) / 'restored'
        restored.mkdir()
        with image.open('xb') as stream:
            stream.truncate((128 << 20) + sum(path.stat().st_size for path in directory.iterdir()) * 2)
        run('mkfs.btrfs', '-q', '--rootdir', directory, '--compress', codec, image)
        check = run('btrfs', 'check', '--readonly', image)
        match = re.search(r'^file data blocks allocated: (\d+)$', check, re.M)
        used = re.search(r'^found (\d+) bytes used, no error found', check, re.M)
        if not match or not used:
            raise ValueError('unsupported btrfs check output')
        # Small files may reside in filesystem tree leaves and have zero data extents.
        tree = run('btrfs', 'inspect-internal', 'dump-tree', '-t', 'fs', image)
        inline = sum(map(int, re.findall(r'inline extent data size (\d+)', tree)))
        if not inline and not int(match[1]):
            raise ValueError('could not account for file contents')
        run('btrfs', 'restore', image, restored)
        for source in directory.iterdir():
            if digest(source) != digest(restored / source.name):
                raise ValueError('restored file mismatch')
        return dict(dataExtents=int(match[1]), inlineBytes=inline, usedIncludingMetadata=int(used[1]))


def digest(path):
    with path.open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def edited_region(data, chunks):
    """Preserve the exact 16 MCProbe payloads and timestamps in a compact slot map."""
    compact = bytearray(8192)
    slots = [x + z * 32 for z in range(4) for x in range(4)]
    if not all(slot in chunks for slot in slots):
        raise ValueError('missing one of the 16 MCProbe slots')
    for slot in slots:
        pos = (struct.unpack_from('>I', data, slot * 4)[0] >> 8) * SECTOR
        length = struct.unpack_from('>I', data, pos)[0] + 4
        sectors = (length + SECTOR - 1) // SECTOR
        struct.pack_into('>I', compact, slot * 4, (len(compact) // SECTOR << 8) | sectors)
        struct.pack_into('>I', compact, SECTOR + slot * 4, chunks[slot][0])
        compact.extend(data[pos:pos + length])
        compact.extend(bytes(-len(compact) % SECTOR))
    return compact


def compare(paths, *, btrfs=False, probe_slots=False):
    if not paths or len({path.resolve() for path in paths}) != len(paths):
        raise ValueError('expected distinct region snapshots')
    result = dict(schema='armoramc.region-layout.v1', zstd=zstd.zstd_version,
                  regions=len(paths), chunks=0, probeSlotsOnly=probe_slots, inputSha256=[], layouts={})
    if btrfs:
        result['btrfsProgs'] = subprocess.check_output(['btrfs', 'version'], text=True).splitlines()[0]
    with tempfile.TemporaryDirectory(prefix='armora-layout-') as tmp:
        folders = {}
        for label in ('original', 'none', 'zstdModel', 'linearV1'):
            folders[label] = Path(tmp) / label
            folders[label].mkdir()
        for i, path in enumerate(paths):
            if path.is_symlink() or not path.is_file() or path.suffix != '.mca' or path.stat().st_size > MAX_REGION:
                raise ValueError('expected a regular .mca snapshot up to 128 MiB')
            data = path.read_bytes()
            chunks = decode_mca(data)
            result['inputSha256'].append(hashlib.sha256(data).hexdigest())
            if probe_slots:
                data = edited_region(data, chunks)
                chunks = decode_mca(data)
            result['chunks'] += len(chunks)
            (folders['original'] / f'r.{i}.0.mca').write_bytes(data)
            uncompressed = packed_slots(chunks, zstd_model=False)
            if decode_mca(uncompressed, 3) != chunks:
                raise ValueError('uncompressed MCA round trip failed')
            (folders['none'] / f'r.{i}.0.mca').write_bytes(uncompressed)
            del uncompressed
            (folders['zstdModel'] / f'{i}.bin').write_bytes(packed_slots(chunks, zstd_model=True))
            linear = linear_v1(chunks)
            verify_linear(linear, chunks)
            (folders['linearV1'] / f'r.{i}.0.linear').write_bytes(linear)
        for name, directory in folders.items():
            row = dict(fileBytes=sum(p.stat().st_size for p in directory.iterdir()))
            if btrfs:
                row['images'] = {c: image_bytes(directory, c) for c in ('no', 'zstd:1', 'zstd:3')}
            result['layouts'][name] = row
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('regions', nargs='+', type=Path)
    parser.add_argument('--btrfs', action='store_true', help='build and verify private Btrfs images with btrfs-progs')
    parser.add_argument('--probe-slots', action='store_true', help='keep only the 4x4 edited slots of MCProbe r.50.50.mca')
    args = parser.parse_args()
    print(json.dumps(compare(args.regions, btrfs=args.btrfs, probe_slots=args.probe_slots), indent=2))
