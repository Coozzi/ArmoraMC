"""Read allocation and compression metadata from a stopped synthetic fixture."""
from pathlib import Path
import zlib


def measure(world: Path, fast: bool, *, codec=2, mixed=False):
    if codec not in (2, 3, 4) or (fast and codec != 2) or (mixed and (fast or codec != 2)):
        raise ValueError('unsupported region codec')
    region = world / 'dimensions/minecraft/overworld/region/r.50.50.mca'
    size = region.stat().st_size
    slots = set()
    payloads = []
    counts = []
    fast_slots = 0
    expected_flags = (0, 2) if mixed else ((0,) if fast else (2,))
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
            if not 3 <= length <= sectors * 4096 - 4 or stream.read(1) != bytes([codec]):
                raise ValueError('unexpected inline region codec or length')
            data = stream.read(length - 1)
            if codec == 2:
                # The JDK zlib header distinguishes BEST_SPEED from DEFAULT_COMPRESSION.
                flag = data[1] >> 6
                if flag not in expected_flags:
                    raise ValueError('unexpected zlib compression flags')
                fast_slots += flag == 0
                decoder = zlib.decompressobj()
                decoded = decoder.decompress(data, 2_097_153)
                if not decoded or len(decoded) > 2_097_152 or not decoder.eof or decoder.unused_data:
                    raise ValueError('invalid compressed chunk')
            elif not data.startswith(b'LZ4Block' if codec == 4 else b'\x0a'):
                raise ValueError('invalid LZ4 block or raw NBT header')
            payloads.append(len(data))
            counts.append(sectors)
    stats = [f.stat() for f in world.rglob('*') if f.is_file()]
    return {**({'fastSlots': fast_slots} if mixed else {}),
            'payloadBytes': sum(payloads), 'chunkSectors': counts, 'regionBytes': size,
            'worldBytes': sum(st.st_size for st in stats),
            'worldAllocatedBytes': (sum(st.st_blocks * 512 for st in stats)
                                    if all(hasattr(st, 'st_blocks') for st in stats) else None)}
