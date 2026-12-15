"""Offline layout checks using only small, generated regions."""
from pathlib import Path
import struct
import sys
import tempfile
import unittest
from unittest import mock
import zlib

if sys.version_info >= (3, 14):
    import region_layout as layout


def fixture(slots=(0, 1023)):
    data = bytearray(8192)
    for slot in slots:
        struct.pack_into('>I', data, slot * 4, len(data) // 4096 * 256 + 1)
        struct.pack_into('>I', data, 4096 + slot * 4, 0xffffffff - slot)
        body = zlib.compress(bytes([slot % 256]) * 5000)
        data.extend(struct.pack('>IB', len(body) + 1, 2) + body)
        data.extend(bytes(-len(data) % 4096))
    return data


@unittest.skipUnless(sys.version_info >= (3, 14), 'offline Zstd comparison needs Python 3.14')
class LayoutTests(unittest.TestCase):
    def test_linear_envelope_and_sparse_slots(self):
        chunks = layout.decode_mca(fixture())
        data = layout.linear_v1(chunks)
        self.assertEqual(struct.unpack('>QBQbhIQ', data[:32]),
                         (0xc3ff13183cca9d9a, 1, 0xffffffff, 1, 2, len(data) - 40, 0))
        self.assertEqual(data[-8:], data[:8])
        decoded = layout.zstd.decompress(data[32:-8])
        self.assertEqual(struct.unpack_from('>II', decoded, 8184), (5000, 0xffffffff - 1023))
        self.assertEqual(decoded[8:8184], bytes(8176))
        self.assertEqual(decoded[8192:], bytes(5000) + b'\xff' * 5000)
        layout.verify_linear(data, chunks)
        with self.assertRaises(ValueError):
            layout.verify_linear(data[:-1] + b'\0', chunks)
        chunks[0] = (0xffffffff, b'x' * 5000)
        with self.assertRaises(ValueError):
            layout.verify_linear(data, chunks)

    def test_invalid_inputs(self):
        for position, patch in [(4, b'\x00\x00\x02\x01'), (4, b'\x00\x00\x04\x01'),
                                (8196, b'\x82'), (8192, b'\0\0\0\x05')]:
            data = fixture()
            data[position:position + len(patch)] = patch
            with self.subTest(position=position), self.assertRaises(ValueError):
                layout.decode_mca(data)
        with self.assertRaisesRegex(ValueError, 'external'):
            layout.packed_slots({0: (1, bytes(255 * 4096))}, zstd_model=False)

    def test_probe_projection_preserves_payload_and_omits_background(self):
        slots = [z * 32 + x for x in range(4) for z in range(4)]
        data = fixture([10, *slots])
        chunks = layout.decode_mca(data)
        projected = layout.edited_region(data, chunks)
        self.assertEqual(len(projected), 18 * 4096)
        self.assertEqual(layout.decode_mca(projected), {n: chunks[n] for n in slots})
        with self.assertRaisesRegex(ValueError, 'missing'):
            layout.edited_region(fixture(), layout.decode_mca(fixture()))

    def test_no_changes_or_mounts(self):
        with tempfile.TemporaryDirectory() as directory:
            source = Path(directory) / 'r.0.0.mca'
            source.write_bytes(fixture())
            with mock.patch.object(layout.subprocess, 'run') as run:
                report = layout.compare([source])
                run.assert_not_called()
            self.assertEqual(report['chunks'], 2)
            self.assertEqual(report['layouts']['none']['fileBytes'], 6 * 4096)
            with self.assertRaisesRegex(ValueError, 'distinct'):
                layout.compare([source, source])
            self.assertEqual(list(source.parent.iterdir()), [source])
            self.assertEqual(source.read_bytes(), fixture())

    def test_restored_bytes_are_required(self):
        def simulate(args, **kwargs):
            self.assertIn(args[0], ('btrfs', 'mkfs.btrfs'))
            if args[0] == 'mkfs.btrfs':
                self.assertTrue(args[-1].is_file())
                self.assertNotIn('-f', args)
            elif args[1] == 'restore':
                (args[-1] / 'region').write_bytes(b'wrong')
            return mock.Mock(stdout='found 163840 bytes used, no error found\nfile data blocks allocated: 4096\n')
        with tempfile.TemporaryDirectory() as directory:
            root = Path(directory)
            (root / 'region').write_bytes(b'original')
            with mock.patch.object(layout.subprocess, 'run', side_effect=simulate), \
                    self.assertRaisesRegex(ValueError, 'restored file mismatch'):
                layout.image_bytes(root, 'zstd:1')
