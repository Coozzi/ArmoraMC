"""Regression coverage for mixed I/O measurement boundaries and the trial matrix."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock

import compare
import mixed
import mixed_summary


class MixedTests(unittest.TestCase):
    def setUp(self):
        ticks = json.dumps([10] * 9 + [100])
        self.lines = [f'log MIX_ROW {i} {i*200} 90 40 50 {ticks}' for i in range(240)]
        self.tasks = [f'{i*200+j} {i*200+j+2} {i*200+j+37}' for i in range(240) for j in range(3)]

    def test_only_counts_tasks_submitted_inside_command(self):
        self.tasks.extend(['-10 -9 -8', '90 91 92', '300 320 350'])
        result = mixed.parse(self.lines, reversed(self.tasks))
        self.assertEqual(result['rows'][0][4:], [3, 2, 35, 39])
        self.assertEqual(result['queueNs']['max'], 2)
        self.assertEqual(result['workerNs']['p99'], 35)

    def test_rejects_detached_or_missing_work(self):
        for tasks in (self.tasks[:-1], self.tasks + ['1 50 91'], self.tasks + ['0 20 19']):
            with self.assertRaises(ValueError):
                mixed.parse(self.lines, tasks)
        with self.assertRaises(ValueError):
            mixed.parse(self.lines[1:], self.tasks)

    def test_control_excludes_other_tuning(self):
        with tempfile.TemporaryDirectory() as tmp:
            jar = Path(tmp) / 'fixture.jar'
            jar.touch()
            for settings in (dict(stages=True), dict(world_flush='parallel'), dict(queue_policy='queue')):
                with self.assertRaises(ValueError):
                    compare.Server(jar, Path(tmp), 'OFF', workers=1, mixed='default', queue_agent=jar, **settings)

    def test_native_shadow_requires_observed_neon_calls_and_clean_counters(self):
        server = Mock()
        status = ('mode=SHADOW kernel=neon eligible=13 calls=13 nativeNs=100 '
                  'fallback=0 mismatch=0 bufferBytes=18432 readouts=42')
        server.wait.return_value = status
        self.assertEqual(mixed.shadow_status(server)['readoutCalls'], 42)
        server.command.assert_called_once_with('mcserver native status')
        for field, value in [('SHADOW', 'OFF'), ('neon', 'scalar'), ('fallback=0', 'fallback=1'),
                             ('mismatch=0', 'mismatch=1'), ('readouts=42', 'readouts=0')]:
            server.wait.return_value = status.replace(field, value)
            with self.assertRaises(ValueError):
                mixed.shadow_status(server)

    def test_cold_start_is_retained_in_primary_metrics(self):
        data = mixed.parse(self.lines, self.tasks)
        data.update(elapsedNs=120_000_000_000, cpuNs=1, maxPending=1, drainNs=0,
                    peakHeap=2**20, peakRss=2**21, io={'write_bytes': 1})
        data['rows'][0][3][0] = 51_000_000
        data['rows'][12][3][-1] = 52_000_000
        data['rows'][13][3][1] = 50_000_000
        result = mixed_summary.metrics([data, data])
        self.assertEqual((result['over50'], result['slowSaves']), (4, 2))
        self.assertEqual(result['after120']['over50'], 2)
        self.assertEqual(result['tps'], 20)
        self.assertEqual(result['peakRssMiB'], 2)
        self.assertEqual(result['after120']['ticks'], 4560)

    def test_recorded_inputs_and_recovery(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-mixed'
        data = [json.loads((root / (name+'.json')).read_bytes()) for name in mixed.ORDER]
        summary = mixed_summary.summarize(data)
        self.assertFalse(summary['automaticEnable'])
        for result in summary['pooled'].values():
            self.assertEqual(result['ticks'], 7200)
            self.assertEqual(result['after120']['ticks'], 6840)
        with self.assertRaises(ValueError):
            mixed_summary.summarize(data[::-1])
        for field in ('seed', 'probe', 'agent', 'server'):
            bad = deepcopy(data[1])
            bad['sha256'][field] = '0' * 64
            with self.assertRaises(ValueError):
                mixed_summary.summarize([data[0], bad] + data[2:])
        for field in ('verifiedMarkers', 'verifiedEdits', 'peakHeap'):
            with self.assertRaises(ValueError):
                mixed_summary.validate(dict(data[0], **{field: 0}))
        bad = deepcopy(data[0])
        bad['rows'][0][0] = bad['rows'][0][3][-1] + 1
        with self.assertRaises(ValueError):
            mixed_summary.validate(bad)
