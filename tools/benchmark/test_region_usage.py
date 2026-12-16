"""Regression checks for the paired compression control and stopped region measurements."""
import json
import tempfile
import unittest
import zlib
from pathlib import Path
from unittest import mock

import compare
import paired
import region_usage


class RegionTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        self.file = self.root / 'dimensions/minecraft/overworld/region/r.50.50.mca'
        self.file.parent.mkdir(parents=True)

    def write_region(self, level):
        region = bytearray(18 * 4096)
        for i in range(16):
            offset = 4 * (i % 4 + 32 * (i // 4))
            region[offset:offset+4] = (((2 + i) << 8) + 1).to_bytes(4, 'big')
            data = zlib.compress(bytes([i]) * 3000, level)
            pos = (2 + i) * 4096
            region[pos:pos+4] = (len(data) + 1).to_bytes(4, 'big')
            region[pos+4] = 2
            region[pos+5:pos+5+len(data)] = data
        self.file.write_bytes(region)
        return region

    def test_measures_actual_level_and_allocation(self):
        for fast in (False, True):
            self.write_region(1 if fast else -1)
            usage = region_usage.measure(self.root, fast)
            self.assertEqual(usage['chunkSectors'], [1] * 16)
            self.assertEqual(usage['worldBytes'], 18 * 4096)
            with self.assertRaisesRegex(ValueError, 'flags'):
                region_usage.measure(self.root, not fast)

    def test_queue_accepts_only_default_and_fast_zlib_streams(self):
        normal = self.write_region(-1)
        fast = self.write_region(1)
        normal[8192:12288] = fast[8192:12288]
        self.file.write_bytes(normal)
        self.assertEqual(region_usage.measure(self.root, False, mixed=True)['fastSlots'], 1)
        for mode in (True, False):
            with self.assertRaisesRegex(ValueError, 'flags'):
                region_usage.measure(self.root, mode)
        self.write_region(9)
        with self.assertRaisesRegex(ValueError, 'flags'):
            region_usage.measure(self.root, False, mixed=True)

    def test_raw_and_lz4_require_all_sixteen_matching_slots(self):
        for codec, prefix in [(3, b'\x0a'), (4, b'LZ4Block')]:
            region = self.write_region(-1)
            for sector in range(2, 18):
                start = sector * 4096 + 4
                region[start:start + 1 + len(prefix)] = bytes([codec]) + prefix
            self.file.write_bytes(region)
            usage = region_usage.measure(self.root, False, codec=codec)
            self.assertEqual(usage['chunkSectors'], [1] * 16)
            with self.assertRaises(ValueError):
                region_usage.measure(self.root, True, codec=codec)
            region[start + 1] = 0
            self.file.write_bytes(region)
            with self.assertRaisesRegex(ValueError, 'header'):
                region_usage.measure(self.root, False, codec=codec)
            region[start] = 2
            self.file.write_bytes(region)
            with self.assertRaisesRegex(ValueError, 'codec'):
                region_usage.measure(self.root, False, codec=codec)

    def test_rejects_overlap_truncation_bad_codec_and_corrupt_data(self):
        region = self.write_region(1)
        for position, data in [(4, region[:4]), (0, bytes(4)), (8196, b'\x03'),
                               (8192, (4096).to_bytes(4, 'big')), (8199, bytes(10))]:
            damaged = region.copy()
            damaged[position:position+len(data)] = data
            self.file.write_bytes(damaged)
            with self.subTest(position=position), self.assertRaises((ValueError, zlib.error)):
                region_usage.measure(self.root, True)

    def test_fast_restart_is_read_with_default_settings(self):
        with mock.patch.object(compare, 'Server') as launch:
            proc = launch.return_value
            proc.wait.side_effect = ['probe', 'Done', 'DEFLATE_MODE fast=false', 'RELOAD blocks=98688']
            count = compare.verify_reload(Path('candidate.jar'), self.root, 'FAST')
            self.assertEqual(count, 98688)
            self.assertEqual(launch.call_args[0][2], 'DEFAULT')
            proc.command.assert_called_with('mcprobe verify-storage varied')
            proc.stop.assert_called_once()

    def test_wrong_compression_mode_aborts_before_generation(self):
        with mock.patch.object(compare, 'Server') as launch:
            proc = launch.return_value
            proc.wait.side_effect = ['boot', 'probe', 'Done', 'READOUT specialized=true',
                                     'FLUSH_MODE signal=false', 'DEFLATE_MODE fast=false']
            proc.proc.poll.return_value = None
            with self.assertRaisesRegex(ValueError, 'compression setting'):
                compare.trial('FAST', Path('candidate.jar'), self.root, 'OFF', 1, split=True)
            proc.command.assert_called_with('mcprobe deflatemode')
            proc.stop.assert_called_once()

    def test_wrong_preparation_count_aborts_before_measurement(self):
        with mock.patch.object(compare, 'Server') as launch, mock.patch.object(compare, 'collect_split_profile'):
            proc = launch.return_value
            proc.wait.side_effect = ['boot', 'probe', 'Done', 'READOUT specialized=true',
                                     'FLUSH_MODE signal=false', 'DEFLATE_MODE fast=true',
                                     'STORAGE_READY offset=0 varied=16384']
            proc.proc.poll.return_value = None
            with self.assertRaisesRegex(ValueError, 'varied workload'):
                compare.trial('FAST', Path('candidate.jar'), self.root, 'OFF', 1, split=True)
            proc.command.assert_called_with('mcprobe storage varied')
            proc.stop.assert_called_once()

    def test_report_requires_sizes_and_reloads(self):
        fixture = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-control.json'
        report = json.loads(fixture.read_text(encoding='utf-8'))
        report['schema'] = 'armoramc.deflate.server.v1'
        for old, new in [('POLL', 'DEFAULT'), ('SIGNAL', 'FAST')]:
            self.write_region(1 if new == 'FAST' else -1)
            rows = report['samples'][new] = report['samples'].pop(old)
            for row in rows:
                row.update(variant=new, preparedBlocks=98304, regionUsage=region_usage.measure(self.root, new == 'FAST'))
            rows[0]['reloadedBlocks'] = 98688
        summary = paired.analyze(report)
        self.assertFalse(summary['automaticEnable'])
        self.assertEqual(summary['sizeMedians']['DEFAULT']['chunkSectors'], 16)
        first = report['samples']['FAST'][0]
        first['regionUsage']['chunkSectors'][1] = 0
        with self.assertRaisesRegex(ValueError, 'sector'):
            paired.analyze(report)
        first['regionUsage']['chunkSectors'][1] = 1
        first['reloadedBlocks'] = 384
        with self.assertRaisesRegex(ValueError, 'restart'):
            paired.analyze(report)
