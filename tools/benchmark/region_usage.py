"""Read allocation and compression metadata from a stopped synthetic fixture."""
from pathlib import Path
import zlib


def measure(world: Path, fast: bool):
    region = world / 'dimensions/minecraft/overworld/region/r.50.50.mca'
    size = region.stat().st_size
    slots = set()
    payloads = []
    counts = []
    with region.open('rb') as stream:
        for i in range(16):
            stream.seek(4 * (i % 4 + 32 * (i // 4)))
            entry = int.from_bytes(stream.read(4), 'big')
            start, sectors = entry >> 8, entry & 255
            if start < 2 or not sectors or (start + sectors) * 4096 > size:
                raise ValueError('missing or out-of-bounds region slot')
            occupied = range(start, start + sectors)
            if not slots.isdisjoint(occupied):
                raise ValueError('overlapping chunk allocations')
            slots.update(occupied)
            stream.seek(start * 4096)
            length = int.from_bytes(stream.read(4), 'big')
            if not 3 <= length <= sectors * 4096 - 4 or stream.read(1) != b'\x02':
                raise ValueError('expected inline DEFLATE')
            data = stream.read(length - 1)
            # The JDK zlib header distinguishes BEST_SPEED from DEFAULT_COMPRESSION.
            if data[1] >> 6 != (0 if fast else 2):
                raise ValueError('unexpected zlib compression flags')
            decoder = zlib.decompressobj()
            decoded = decoder.decompress(data, 2_097_153)
            if not decoded or len(decoded) > 2_097_152 or not decoder.eof or decoder.unused_data:
                raise ValueError('invalid compressed chunk')
            payloads.append(len(data))
            counts.append(sectors)
    stats = [f.stat() for f in world.rglob('*') if f.is_file()]
    return {'payloadBytes': sum(payloads), 'chunkSectors': counts, 'regionBytes': size,
            'worldBytes': sum(st.st_size for st in stats),
            'worldAllocatedBytes': (sum(st.st_blocks * 512 for st in stats)
                                    if all(hasattr(st, 'st_blocks') for st in stats) else None)}
