"""Test mount checks and report validation without mounting a filesystem."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import mounted_storage as storage
import mounted_summary
import worker_soak


class MountedTests(unittest.TestCase):
    def test_ext4_only_uses_empty_private_directories_and_file_blocks(self):
        with tempfile.TemporaryDirectory() as folder, mock.patch.object(storage, 'command') as command:
            world = Path(folder) / 'world'
            world.mkdir()
            with mock.patch.object(type(world), 'is_mount', return_value=True):
                with self.assertRaises(ValueError):
                    storage.check_ext4(world)
            with mock.patch.object(type(world), 'is_mount', return_value=False):
                command.return_value = 'btrfs\n'
                with self.assertRaises(ValueError):
                    storage.check_ext4(world)
                command.return_value = 'ext4\n'
                storage.check_ext4(world)
                command.assert_called_with('findmnt', '-n', '-o', 'FSTYPE', '-T', world)
                payload = world / 'chunk'
                payload.write_bytes(b'abc')
                with self.assertRaises(ValueError):
                    storage.check_ext4(world)
                if hasattr(payload.stat(), 'st_blocks'):
                    with mock.patch.object(storage.subprocess, 'run', side_effect=AssertionError('unexpected sync')):
                        self.assertEqual(storage.ext4_allocation(world), payload.stat().st_blocks * 512)
        with self.assertRaisesRegex(ValueError, 'ext4'):
            storage.run(None, None, None, 'deflate', 'off', 3, ext4=True)
        with self.assertRaisesRegex(ValueError, 'ext4'):
            storage.run(None, None, None, 'deflate', 'zstd:-1', 3, checkpoint='spread', autosave='tick', ext4=True)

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

    def test_codec_rounds_count_jvms_and_pair_within_each_round(self):
        source = self.sample()
        data = []
        for n, order in enumerate(mounted_summary.ORDER, 1):
            for codec in order:
                report = deepcopy(source)
                report.update(codec=codec, filesystemCompression='zstd:-1')
                if codec == 'lz4' and n != 2:
                    for window in report['sample']['windows']:
                        window['saveNs'] //= 2
                data.append(report)
        result = mounted_summary.codec_rounds(data)
        self.assertFalse(result['automaticEnable'])
        self.assertEqual(len(result['runs']), 9)
        lz4, raw = result['comparisons']
        self.assertEqual([p['bothPassed'] for p in lz4['pairs']], [True, False, True])
        self.assertEqual(raw['pairsPassed'], 0)
        self.assertEqual(result['medians']['none']['dataKiB'], 12)
        with self.assertRaisesRegex(ValueError, 'complete'):
            mounted_summary.codec_rounds(data[:-1])
        with self.assertRaisesRegex(ValueError, 'order'):
            mounted_summary.codec_rounds(data[3:6] + data[:3] + data[6:])
        for row in data[-3:]:
            row['sha256']['probe'] = 'a' * 64
        with self.assertRaisesRegex(ValueError, 'artifacts'):
            mounted_summary.codec_rounds(data)

    def test_checkpoint_marker_requires_effective_settings_and_every_flush(self):
        lines = ['[MCProbe] CHECKPOINT interval=5 cap=4 lead=9',
                 '[MCProbe] CHECKPOINT_DONE saves=36 before=5000 during=200']
        counts = worker_soak.checkpoint_counts(lines, (5, 4), 3)
        self.assertEqual((counts['eligibleBefore'], counts['eligibleDuring']), (5000, 200))
        for bad in [lines[:1], lines + lines, lines[1:], [lines[0].replace('lead=9', 'lead=0'), lines[1]]]:
            with self.assertRaises(ValueError):
                worker_soak.checkpoint_counts(bad, (5, 4), 3)
        with self.assertRaises(ValueError):
            worker_soak.checkpoint_counts(lines, (6000, 24), 3)
        with self.assertRaises(ValueError):
            worker_soak.checkpoint_counts(lines, (5, 4), 2)

    def test_checkpoint_data_cannot_enter_normal_summary(self):
        reports = []
        for interval, cap in storage.CHECKPOINTS.values():
            report = self.sample()
            report['schema'] = storage.CHECKPOINT_SCHEMA
            report['sample'].update(checkpointBlocks=98688, checkpointRegionSha256='f' * 64,
                                    checkpointRegionBytes=214803)
            report['sample']['checkpoint'] = dict(interval=interval, cap=cap, leadTicks=9,
                                                 eligibleBefore=10, eligibleDuring=50)
            reports.append(report)
        result = mounted_summary.summarize(reports, checkpoints=True)
        self.assertEqual(len(result['runs']), 2)
        with self.assertRaises(ValueError):
            mounted_summary.summarize(reports)
        with self.assertRaises(ValueError):
            mounted_summary.summarize(reports[::-1], checkpoints=True)
        with self.assertRaises(ValueError):
            mounted_summary.summarize(reports[:1], checkpoints=True)
        reports[1]['sample']['checkpoint']['eligibleDuring'] = 10**9
        with self.assertRaisesRegex(ValueError, 'exceed'):
            mounted_summary.summarize(reports, checkpoints=True)
        reports[1]['sample']['checkpointBlocks'] = 0
        with self.assertRaisesRegex(ValueError, 'pre-shutdown'):
            mounted_summary.summarize(reports, checkpoints=True)

    def fixed_report(self):
        fixed = self.sample()
        fixed['schema'] = storage.AUTOSAVE_SCHEMA
        fixed['sample'].update(checkpointBlocks=98688, checkpointRegionSha256='e' * 64,
                               checkpointRegionBytes=214803, autosave=['OFF', 'OFF'], policy='fixed',
                               checkpoint=dict(interval=5, cap=4, leadTicks=9, eligibleBefore=10, eligibleDuring=50))
        return fixed

    def test_tick_budget_comparison_checks_actual_work_and_order(self):
        fixed = self.fixed_report()
        tick = deepcopy(fixed)
        baseline = 'windows=2 deferred=1 catchup=0 scans=2 saves=1 overruns=1 peakDelay=1 workNs=100'
        final = 'windows=8 deferred=2 catchup=1 scans=7 saves=4 overruns=2 peakDelay=20 workNs=500'
        tick['sample'].update(autosave=[baseline, final], policy='tick')
        trials = [fixed, tick, tick, fixed, fixed, tick]
        summary = mounted_summary.autosave_rounds(trials)
        self.assertEqual(summary['filesystem'], 'btrfs')
        ext4 = deepcopy(trials)
        for report in ext4:
            report['schema'] = storage.EXT4_AUTOSAVE_SCHEMA
        self.assertEqual(mounted_summary.autosave_rounds(ext4)['filesystem'], 'ext4')
        with self.assertRaisesRegex(ValueError, 'schema'):
            mounted_summary.summarize([fixed, ext4[1]], autosave=True)
        with self.assertRaisesRegex(ValueError, 'mixed inputs'):
            mounted_summary.autosave_rounds(ext4[:2] + trials[2:])
        ext4[0]['filesystemCompression'] = 'zstd:-1'
        with self.assertRaisesRegex(ValueError, 'ext4 compression'):
            mounted_summary.autosave_rounds(ext4)
        self.assertFalse(summary['automaticEnable'])
        self.assertEqual(summary['comparison']['pairsPassed'], 0)
        self.assertEqual(summary['runs'][1]['counters'], dict(windows=6, deferred=1, catchup=1, scans=5,
                                                             saves=3, overruns=1, peakDelaySinceBoot=20, workNs=400))
        for bad in [trials[:4], [fixed, tick] * 3, trials[:-1] + [fixed]]:
            with self.assertRaises(ValueError):
                mounted_summary.autosave_rounds(bad)
        for invalid in ['OFF', baseline, final.replace('scans=7', 'scans=3'), final.replace('saves=4', 'saves=1'),
                        final.replace('peakDelay=20', 'peakDelay=19'), final.replace('workNs=500', 'workNs=5')]:
            tick['sample']['autosave'][1] = invalid
            with self.assertRaises(ValueError):
                mounted_summary.summarize([fixed, tick], autosave=True)
        with self.assertRaisesRegex(ValueError, 'choose one'):
            storage.compare.Server(None, None, 'DEFAULT', adaptive=True, tick_budget=True)

    def ticket_report(self, mode):
        report = self.fixed_report()
        report['schema'] = storage.EXT4_AUTOSAVE_SCHEMA
        first = mode + ' identical=1 skipped=0 written=3 failed=0 compareNs=1 writeNs=25'
        matched = 0 if mode == 'control' else 108
        skipped = matched if mode == 'skip' else 0
        last = (f'{mode} identical={1 + matched} skipped={skipped} written={111 - skipped} failed=0 '
                f'compareNs={1 + matched} writeNs={25 if skipped else 500}')
        report['sample'].update(policy='ticket-' + mode, autosave=[first, last])
        return report

    def test_ticket_comparison_separates_observation_and_skips(self):
        a, b, o = [self.ticket_report(m) for m in ('control', 'skip', 'observe')]
        trial = mounted_summary.summarize([a, o], autosave=True)
        self.assertEqual(trial['runs'][1]['counters']['written'], 108)
        summary = mounted_summary.autosave_rounds([a, b, b, a, a, b], tickets=True)
        self.assertEqual(summary['medians']['ticket-skip']['counters']['skipped'], 108)
        self.assertFalse(summary['automaticEnable'])
        for bad in ([a, o, o, a, a, o], [a, b] * 3, [a, b, b, a]):
            with self.assertRaises(ValueError):
                mounted_summary.autosave_rounds(bad, tickets=True)
        with self.assertRaises(ValueError):
            storage.compare.Server(None, None, 'DEFAULT', queue_policy='default', ticket_policy='skip')
        with self.assertRaises(ValueError):
            storage.run(None, None, None, 'lz4', 'off', 3, checkpoint='spread', ext4=True, autosave='ticket-skip')

    def test_ticket_comparison_rejects_missing_or_failed_writes(self):
        a = self.ticket_report('control')
        for old, new in (('failed=0', 'failed=1'), ('skipped=108', 'skipped=107'),
                         ('identical=109', 'identical=110'), ('compareNs=109', 'compareNs=1'),
                         ('skip ', 'observe '), ('writeNs=25', 'writeNs=26')):
            b = self.ticket_report('skip')
            lines = b['sample']['autosave']
            lines[1] = lines[1].replace(old, new)
            with self.assertRaises(ValueError):
                mounted_summary.summarize([a, b], autosave=True)

    def compression_report(self, mode, sustained=False):
        item = self.fixed_report()
        policy = 'queue' if mode == 'queue' else 'default'
        start, end = {'default': (0, 0), 'fast': (2, 9), 'queue': (0, 3)}[mode]
        first = f'{policy} serializations=2 serializeWaitNs=10 encodes=2 encodeWaitNs=5 busy=0 streams=2 fast={start} flushes=1 drainNs=7'
        last = f'{policy} serializations=9 serializeWaitNs=80 encodes=9 encodeWaitNs=30 busy=3 streams=9 fast={end} flushes=3 drainNs=77'
        sample = item['sample']
        if mode == 'queue':
            sample['regionUsage']['fastSlots'] = 4
        sample.update(autosave=[first, last], policy=mode)
        if sustained:
            sample['windows'].extend(deepcopy(sample['windows'][-1]) for _ in range(47))
            sample['ticks'].update(count=6000, overBudget=400)
        return item

    def test_recorded_arm64_compression_soak(self):
        path = Path(__file__).resolve().parents[2] / 'docs/results/arm64-compression-soak'
        reports = [json.loads((path / f'{mode}1.json').read_bytes()) for mode in storage.COMPRESSION_POLICIES]
        rows = mounted_summary.summarize(reports, compression_soak=True)['runs']
        self.assertEqual([r['ticksOver50ms'] for r in rows], [0, 1, 2])
        self.assertEqual([r['fastSlots'] for r in rows], [0, 16, 8])
        self.assertEqual([r['counters']['fast'] for r in rows], [0, 17598, 7557])
        self.assertEqual([r['gcMs'] for r in rows], [307, 308, 316])

    def test_three_way_soak_uses_whole_run_ticks_and_cumulative_gc(self):
        runs = [self.compression_report(mode, True) for mode in storage.COMPRESSION_POLICIES]
        for i, window in enumerate(runs[1]['sample']['windows']):
            window.update(gcMs=i, gcCount=i, saveNs=(i + 1) * 1000000)
        summary = mounted_summary.summarize(runs, compression_soak=True)
        self.assertFalse(summary['automaticEnable'])
        self.assertEqual(summary['ticksPerRun'], 6000)
        self.assertEqual([r['fastSlots'] for r in summary['runs']], [0, 16, 4])
        fast = summary['runs'][1]
        self.assertEqual((fast['saves'], fast['fastStreamPercent'], fast['gcMs']), (600, 100, 49))
        self.assertEqual((fast['initialWindowSaveMs'], fast['finalWindowSaveMs']), (5.5, 45.5))
        self.assertEqual(fast['tickP99Ms'], runs[1]['sample']['ticks']['p99Ns'] / 1e6)
        self.assertEqual(fast['meanSerializeWaitMs'], 10 / 1e6)
        self.assertEqual(fast['windowsOver50ms'], 50)
        with self.assertRaises(ValueError):
            mounted_summary.summarize(runs, autosave=True)

    def test_three_way_soak_rejects_unexercised_modes_and_invalid_comparisons(self):
        a, b, c = [self.compression_report(mode, True) for mode in storage.COMPRESSION_POLICIES]
        short = [self.compression_report(mode) for mode in storage.COMPRESSION_POLICIES]
        for runs in (short, [a, b], [a, b, b], [a, b, short[2]], [a, b, self.fixed_report()]):
            with self.assertRaises(ValueError):
                mounted_summary.summarize(runs, compression_soak=True)
        for i, old, new in ((1, 'fast=9', 'fast=8'), (2, 'busy=3 streams=9 fast=3', 'busy=0 streams=9 fast=0'),
                            (2, 'busy=3 streams=9 fast=3', 'busy=7 streams=9 fast=7')):
            runs = deepcopy([a, b, c])
            counters = runs[i]['sample']['autosave']
            counters[1] = counters[1].replace(old, new)
            with self.assertRaises(ValueError):
                mounted_summary.summarize(runs, compression_soak=True)
        with self.assertRaises(ValueError):
            storage.compare.Server(None, None, 'DEFAULT', queue_policy='fast')
        with self.assertRaises(ValueError):
            storage.run(None, None, None, 'lz4', 'off', 50, checkpoint='spread', autosave='fast')
        bad = deepcopy(b)
        bad['sample']['ticks']['overBudget'] = 0
        with self.assertRaisesRegex(ValueError, 'window maxima'):
            mounted_summary.summarize([a, bad, c], compression_soak=True)
        b['sha256']['seed'] = '0' * 64
        with self.assertRaises(ValueError):
            mounted_summary.summarize([a, b, c], compression_soak=True)

    def test_queue_rounds_require_observed_levels_and_a_matched_control(self):
        a, b = self.compression_report('default'), self.compression_report('queue')
        trials = [a, b, b, a, a, b]
        summary = mounted_summary.autosave_rounds(trials, queue=True)
        self.assertEqual(summary['medians']['queue']['counters']['fast'], 3)
        self.assertEqual(summary['medians']['default']['counters']['drainNs'], 70)
        self.assertFalse(summary['automaticEnable'])
        for key, val in [('fast=3', 'fast=1'), ('encodes=9', 'encodes=1'), ('queue', 'default')]:
            other = deepcopy(b)
            other['sample']['autosave'][1] = other['sample']['autosave'][1].replace(key, val)
            with self.assertRaises(ValueError):
                mounted_summary.summarize([a, other], autosave=True)
        with self.assertRaises(ValueError):
            storage.run(None, None, None, 'lz4', 'off', 3, checkpoint='spread', autosave='queue')
        with self.assertRaises(ValueError):
            storage.compare.Server(None, None, 'FAST', queue_policy='queue')
        for bad in (-1, 17, False):
            b['sample']['regionUsage']['fastSlots'] = bad
            with self.assertRaises(ValueError):
                mounted_summary.summarize([a, b], autosave=True)

    def test_chunk_save_rounds_require_matching_instrumentation(self):
        def report(mode):
            item = self.fixed_report()
            first = mode + ' snapshots=5 repeats=1 recent=0 delayed=0 encodes=5 writes=4'
            last = mode + ' snapshots=12 repeats=3 recent=3 delayed=' + ('3' if mode == 'batch' else '0')
            item['sample'].update(policy=mode, autosave=[first, last + ' encodes=12 writes=11'])
            return item

        a, b = report('observe'), report('batch')
        trials = [a, b, b, a, a, b]
        summary = mounted_summary.autosave_rounds(trials, batch=True)
        self.assertEqual(summary['medians']['batch']['counters'], dict(
            snapshots=7, repeats=2, recent=3, delayed=3, encodes=7, writes=7))
        self.assertFalse(summary['automaticEnable'])
        for wrong in ([self.fixed_report(), b], [a, a], [b, b]):
            with self.assertRaises(ValueError):
                mounted_summary.summarize(wrong, autosave=True)
        with self.assertRaises(ValueError):
            mounted_summary.autosave_rounds(trials)
        for old, new in [('batch', 'observe'), ('repeats=3', 'repeats=10'), ('encodes=12', 'encodes=0'),
                         ('delayed=3', 'delayed=1'), ('writes=11', 'writes=4')]:
            bad = deepcopy(b)
            bad['sample']['autosave'][1] = bad['sample']['autosave'][1].replace(old, new)
            with self.assertRaises(ValueError):
                mounted_summary.summarize([a, bad], autosave=True)

    def test_autosave_requires_effective_policy_and_consistent_counters(self):
        fixed = self.fixed_report()
        adaptive = deepcopy(fixed)
        baseline = 'decisions=3 limited=1 catchup=0 tickBusy=0 ioBusy=1 cpuBusy=0 peakTasks=5 peakDelay=0 cap=2'
        final = 'decisions=8 limited=3 catchup=1 tickBusy=1 ioBusy=2 cpuBusy=0 peakTasks=6 peakDelay=22 cap=4'
        adaptive['sample'].update(autosave=[baseline, final], policy='adaptive')
        for reports in ([fixed, adaptive], [adaptive, fixed]):
            result = mounted_summary.summarize(reports, autosave=True)
            self.assertFalse(result['automaticEnable'])
            counts = next(r['counters'] for r in result['runs'] if r['mode'] == 'adaptive')
            self.assertEqual((counts['limited'], counts['decisions']), (2, 5))
        for reports in ([fixed], [fixed, fixed], [adaptive, adaptive]):
            with self.assertRaises(ValueError):
                mounted_summary.summarize(reports, autosave=True)
        with self.assertRaises(ValueError):
            mounted_summary.summarize([fixed, adaptive], checkpoints=True)
        for status in ['OFF', baseline, final.replace('cap=4', 'cap=5'), final.replace('limited=3', 'limited=6'),
                       final.replace('ioBusy=2', 'ioBusy=0'), final.replace('peakTasks=6', 'peakTasks=1')]:
            adaptive['sample']['autosave'][1] = status
            with self.assertRaises(ValueError):
                mounted_summary.summarize([fixed, adaptive], autosave=True)
        with self.assertRaisesRegex(ValueError, 'spread'):
            storage.run(None, None, None, 'deflate', 'zstd:-1', 3, checkpoint='control', autosave='adaptive')

    def test_checkpoint_is_reopened_in_a_fresh_copy_without_shutdown_data(self):
        with tempfile.TemporaryDirectory() as folder:
            root = Path(folder)
            seed = root / 'seed'
            seed.mkdir()
            region = root / 'world' / storage.PROBE_REGION
            region.parent.mkdir(parents=True)
            # An inline chunk ending mid-sector before RegionFile.close() adds padding.
            data = b'\x00\x00\x02\x01' + bytes(8188) + b'\x00\x00\x00\x03\x03\x0a\x00'
            region.write_bytes(data[:-1])
            with self.assertRaisesRegex(ValueError, 'payload'):
                storage.capture_checkpoint(root / 'world')
            region.write_bytes(data)
            captured = storage.capture_checkpoint(root / 'world')
            region.write_bytes(b'y' * 8192)

            def verify(jar, fixture, mode, *, markers=False):
                self.assertEqual((fixture / 'world' / storage.PROBE_REGION).read_bytes(), data)
                self.assertEqual(mode, 'DEFAULT')
                if markers:
                    for world in storage.world_flush.WORLDS:
                        path = fixture / 'world' / storage.world_flush.marker_path(world)
                        self.assertEqual(path.read_bytes(), world.encode())
                return 98688

            with mock.patch.object(storage.compare, 'verify_reload', side_effect=verify):
                self.assertEqual(storage.verify_checkpoint(seed, Path('server.jar'), captured), 98688)
                files = {name: name.encode() for name in storage.world_flush.WORLDS}
                self.assertEqual(storage.verify_checkpoint(seed, Path('server.jar'), captured, files), 98688)
            self.assertEqual(list(seed.iterdir()), [])
            self.assertEqual(region.read_bytes(), b'y' * 8192)
