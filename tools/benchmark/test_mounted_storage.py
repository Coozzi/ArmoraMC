"""Test mount checks and report validation without mounting a filesystem."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import mounted_storage as storage
import mounted_summary


class MountedTests(unittest.TestCase):
    def test_check_actual_mount_and_level(self):
        with tempfile.TemporaryDirectory() as folder, \
                mock.patch.object(type(Path()), 'is_mount', return_value=True), \
                mock.patch.object(storage, 'command') as command:
            world = Path(folder)
            command.return_value = 'btrfs / rw,nodev,compress=zstd:1,subvolid=5'
            storage.check_mount(world, 'zstd:1')
            for level in ('off', 'zstd:3'):
                with self.assertRaises(ValueError):
                    storage.check_mount(world, level)
            for level in ('zstd:-1', 'zstd:-2', 'zstd:-3'):
                command.return_value = 'btrfs / rw,compress=' + level
                self.assertIn(level, storage.LEVELS)
                storage.check_mount(world, level)
                with self.assertRaises(ValueError):
                    storage.check_mount(world, 'zstd:1')
            for mount in ['ext4 / rw', 'btrfs /subvolume rw', 'btrfs / rw,compress-force=zstd:1',
                          'btrfs / rw,compress=zlib:1']:
                command.return_value = mount
                with self.assertRaises(ValueError):
                    storage.check_mount(world, 'off')
            command.return_value = 'btrfs / rw'
            storage.check_mount(world, 'off')
            (world / 'level.dat').touch()
            with self.assertRaisesRegex(ValueError, 'empty'):
                storage.check_mount(world, 'off')

    def test_reject_nonempty_allocation_before_copy(self):
        with tempfile.TemporaryDirectory() as folder, \
                mock.patch.object(storage, 'check_mount'), \
                mock.patch.object(storage, 'allocation', return_value=4096), \
                mock.patch.object(storage.shutil, 'copytree') as copy:
            fixture = Path(folder)
            (fixture / 'world').mkdir()
            with self.assertRaisesRegex(ValueError, 'contains data'):
                storage.run(Path('seed'), Path('jar'), fixture, 'deflate', 'off', 3)
            copy.assert_not_called()

    def test_count_only_data_and_sync_test_mount(self):
        with mock.patch.object(storage.subprocess, 'run') as sync, \
                mock.patch.object(storage, 'command') as command:
            command.return_value = ('Data, single: total=8388608, used=4096\n'
                                    'Metadata, DUP: total=33554432, used=131072\n')
            self.assertEqual(storage.allocation(Path('world')), 4096)
            sync.assert_called_once_with(['sync', '-f', Path('world')], check=True)
            for value in ('Data, RAID1: total=8388608, used=0', '', command.return_value * 2):
                command.return_value = value
                with self.assertRaisesRegex(ValueError, 'data profile'):
                    storage.allocation(Path('world'))

    @staticmethod
    def sample():
        results = Path(__file__).resolve().parents[2] / 'docs/results'
        source = json.loads((results / 'arm64-ext4-pair.json').read_bytes())
        sample = source['samples'][0]
        del sample['compression']
        return dict(schema=storage.SCHEMA, sha256=source['sha256'], sample=sample,
                    initialDataBytes=8192, finalDataBytes=12288, codec='deflate', filesystemCompression='off')

    def test_summary_uses_data_profile_and_whole_run_ticks(self):
        report = self.sample()
        summary = mounted_summary.summarize([report])
        self.assertFalse(summary['automaticEnable'])
        row = summary['runs'][0]
        self.assertEqual((row['saves'], row['dataKiB'], row['editedSectors']), (36, 12, 24))
        self.assertEqual(row['tickP99Ms'], report['sample']['ticks']['p99Ns'] / 1e6)
        self.assertEqual(row['jvmCpuMs'], sum(w['cpuNs'] for w in report['sample']['windows']) / 1e6)

    def test_reject_mixed_inputs_and_unverified_restarts(self):
        original = self.sample()
        with self.assertRaisesRegex(ValueError, 'schema'):
            mounted_summary.summarize([dict(original, schema=storage.TRACE_SCHEMA)])
        with self.assertRaisesRegex(ValueError, 'invalid trial settings'):
            storage.run(Path('seed'), Path('jar'), Path('fixture'), 'lz4', 'zstd:-1', 0, trace=True)
        for change in [dict(codec='zstd'), dict(filesystemCompression='zstd:5'), dict(finalDataBytes=4095),
                       dict(sha256=dict(original['sha256'], seed='b' * 64)), dict(filesystemCompression='off')]:
            other = dict(original, filesystemCompression='zstd:1')
            other.update(change)
            with self.subTest(change=change), self.assertRaises(ValueError):
                mounted_summary.summarize([original, other])
        for change in [dict(reloadedBlocks=0), dict(workers=2), dict(compression='FAST')]:
            other = deepcopy(original)
            other['sample'].update(change)
            with self.assertRaises(ValueError):
                mounted_summary.summarize([other])
