"""Paired compression experiments must count JVMs, verify rollbacks and preserve the seed."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest import mock

import compression_soak
import compression_summary
import worker_soak


def reports():
    path = Path(__file__).resolve().parents[2] / 'docs/results/arm64-worker-soak1.json'
    source = json.loads(path.read_bytes())
    sample = source['sample']
    sample['windows'] = sample['windows'][:2]
    sample['ticks'].update(count=240, maxNs=max(w['tickMaxNs'] for w in sample['windows']))
    data = []
    for n in range(1, 5):
        samples = []
        for mode in compression_soak.order(n):
            row = deepcopy(sample)
            row['compression'] = mode
            # Keep per-window tick percentiles identical while varying the run percentile.
            if mode == 'FAST':
                for window in row['windows']:
                    window['saveNs'] //= 2
                row['ticks']['p99Ns'] += 1000
            samples.append(row)
        data.append(dict(schema=compression_soak.SCHEMA, system='Linux', machine='aarch64',
                         sha256=dict(source['sha256'], seed='a' * 64), round=n, samples=samples))
    return data


class CompressionTests(unittest.TestCase):
    def test_balanced_order_and_whole_run_metrics(self):
        data = reports()
        self.assertEqual([r['samples'][0]['compression'] for r in data], ['DEFAULT', 'FAST'] * 2)
        result = compression_summary.analyze(data[::-1])
        self.assertFalse(result['automaticEnable'])
        self.assertEqual(result['savesPerRun'], 24)
        comparison = result['comparison']
        self.assertEqual(len(comparison['pairs']), 4)
        self.assertEqual(comparison['pairsPassed'], 4)
        baseline = data[0]['samples'][0]
        self.assertEqual(comparison['medians']['DEFAULT']['saveNs'],
                         sum(w['saveNs'] for w in baseline['windows']))
        self.assertEqual(comparison['medians']['FAST']['tickP99Ns'], baseline['ticks']['p99Ns'] + 1000)
        self.assertEqual(result['stats']['FAST']['totalTicksOver50ms'], 4 * baseline['ticks']['overBudget'])

    def test_faster_saves_do_not_excuse_bad_tail_latency(self):
        data = reports()
        for pair in data:
            fast = next(s for s in pair['samples'] if s['compression'] == 'FAST')
            fast['ticks']['p99Ns'] = fast['ticks']['maxNs']
        self.assertFalse(compression_summary.analyze(data)['comparison']['consistentImprovement'])

    def test_reject_invalid_samples_including_later_rounds(self):
        for key, value in [('trace', {}), ('reloadedBlocks', 384), ('workers', 2),
                           ('statusBeforeStorage', None), ('compression', 'FAST')]:
            data = reports()
            data[-1]['samples'][-1][key] = value
            with self.subTest(key=key), self.assertRaises(ValueError):
                compression_summary.analyze(data)
        data = reports()
        data[-1]['samples'][-1]['regionUsage']['chunkSectors'][0] = 0
        with self.assertRaisesRegex(ValueError, 'sector'):
            compression_summary.analyze(data)
        data = reports()
        row = data[1]['samples'][0]
        row['windows'].append(row['windows'][-1])
        row['ticks']['count'] += 120
        with self.assertRaisesRegex(ValueError, 'durations'):
            compression_summary.analyze(data)

    def test_require_like_for_like_pairs(self):
        data = reports()
        for change in [dict(round=1), dict(system='Windows'), dict(machine='x86_64'),
                       dict(samples=[]), dict(sha256=dict(data[0]['sha256'], seed='b' * 64))]:
            with self.subTest(change=change), self.assertRaises(ValueError):
                compression_summary.analyze(data[:3] + [dict(data[3], **change)])
        with self.assertRaises(ValueError):
            compression_summary.analyze(data[:3])

    def test_no_report_on_seed_change(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)
            output = path / 'round.json'
            with mock.patch.object(compression_soak.compare, 'validate_seed'), \
                    mock.patch.object(compression_soak.worker_matrix, 'input_hashes', side_effect=['a', 'b']), \
                    mock.patch.object(worker_soak, 'measure') as measured:
                with self.assertRaisesRegex(ValueError, 'seed changed'):
                    compression_soak.run(path / 'seed', path / 'jar', output, 1, 50, 2)
                measured.assert_called_once_with(path / 'seed', path / 'jar', 1, 50, fast=True, scratch=None)
                self.assertFalse(output.exists())

    def test_protect_seed_and_existing_output(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)
            seed = path / 'seed'
            seed.mkdir()
            output = path / 'round.json'
            output.write_bytes(b'keep')
            for dest in (output, seed / 'report.json'):
                with self.assertRaises(ValueError):
                    compression_soak.run(seed, path / 'jar', dest, 1, 2, 1)
            self.assertEqual(output.read_bytes(), b'keep')
            with self.assertRaisesRegex(ValueError, 'outside the seed'):
                worker_soak.measure(seed, path / 'jar', 1, 2, scratch=seed)
            self.assertEqual(list(seed.iterdir()), [])

    def test_scratch_location_cleanup_and_default_restart(self):
        with tempfile.TemporaryDirectory() as root:
            seed = Path(root) / 'seed'
            scratch = Path(root) / 'disk'
            seed.mkdir()
            scratch.mkdir()
            jar = Path(root) / 'server.jar'
            with mock.patch.object(worker_soak.compare, 'Server') as server, \
                    mock.patch.object(worker_soak, 'record', return_value={}), \
                    mock.patch.object(worker_soak.region_usage, 'measure') as region, \
                    mock.patch.object(worker_soak.compare, 'verify_reload', return_value=98688) as reload:
                sample = worker_soak.measure(seed, jar, 1, 3, fast=True, scratch=scratch)
                fixture = server.call_args[0][1]
                self.assertEqual(fixture.parent.parent, scratch.resolve())
                server.assert_called_once_with(jar, fixture, 'FAST', workers=1, stages=False)
                server.return_value.stop.assert_called_once()
                region.assert_called_once_with(fixture / 'world', True)
                reload.assert_called_once_with(jar, fixture, 'DEFAULT')
                self.assertEqual(sample['reloadedBlocks'], 98688)
                self.assertEqual(list(scratch.iterdir()), [])

    def test_reject_invalid_parameters_before_starting(self):
        with tempfile.TemporaryDirectory() as root:
            path = Path(root)
            for workers, windows, number in [(1, 1, 1), (1, 101, 1), (True, 2, 1), (3, 2, 1),
                                             (1, 2, 0), (1, 2, 5)]:
                with self.subTest(workers=workers, windows=windows, number=number), \
                        self.assertRaisesRegex(ValueError, 'expected'):
                    compression_soak.run(path / 'seed', path / 'jar', path / 'out', workers, windows, number)
