"""Regression checks for the isolated save-all flush profiler."""
import json
from pathlib import Path
import unittest

import flush_summary
import mounted_storage
import mounted_summary


class FlushSummaryTests(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-phases'
        self.report = json.loads((root / 'phase1.json').read_bytes())
        self.sample = self.report['sample']

    def test_nested_times_partition_wall_clock(self):
        result = flush_summary.summarize([self.report])
        self.assertFalse(result['automaticEnable'])
        run = result['runs'][0]
        self.assertEqual(run['saves'], 120)
        phases = run['phases']
        self.assertEqual(phases['world']['calls'], 360)
        self.assertEqual(phases['cache']['calls'], 1080)
        self.assertEqual(run['slowCommandCount'], 6)
        self.assertGreater(phases['drain']['slowCommandMeanMs'], phases['drain']['meanMs'])
        self.assertAlmostEqual(sum(p['exclusivePercent'] for p in phases.values()), 100)
        self.assertLessEqual(phases['dispatch']['totalMs'], run['probeSaveMs'])
        self.assertAlmostEqual(phases['dispatch']['maxMs'], run['worstCommand']['dispatchNs'] / 1e6)

    def test_saved_data_waits_are_separate_from_collection(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-phases'
        reports = [json.loads((root / f'detail{i}.json').read_bytes()) for i in (1, 2)]
        for report in reports:
            phases = flush_summary.analyze(report)['phases']
            self.assertEqual(phases['join']['calls'], 360)
            self.assertAlmostEqual(sum(p['exclusivePercent'] for p in phases.values()), 100)
            self.assertLessEqual(phases['schedule']['totalMs'] + phases['join']['totalMs'],
                                 phases['worldData']['totalMs'])
        self.assertEqual(phases['tickets']['calls'], 360)
        self.assertEqual(phases['overrides']['calls'], 360)
        with self.assertRaises(ValueError):
            flush_summary.summarize(reports)
        sample = reports[-1]['sample']
        sample['phaseRows'][0][sample['phaseColumns'].index('joinCalls')] = 2
        with self.assertRaisesRegex(ValueError, 'unexpected calls'):
            flush_summary.analyze(reports[-1])

    def test_invalid_or_incomplete_profile(self):
        rows = self.sample['phaseRows']
        for key, value in [('save', 2), ('globalCalls', 0), ('worldCalls', 2), ('cacheCalls', 8),
                           ('chunkForceNs', 10**12), ('storageNs', -1), ('dispatchNs', 10**12)]:
            with self.subTest(key=key):
                index = self.sample['phaseColumns'].index(key)
                old = rows[0][index]
                rows[0][index] = value
                with self.assertRaises(ValueError):
                    flush_summary.analyze(self.report)
                rows[0][index] = old
        rows.pop()
        with self.assertRaises(ValueError):
            flush_summary.analyze(self.report)

    def test_separate_from_timing_and_wrong_configuration(self):
        with self.assertRaises(ValueError):
            mounted_summary.summarize([self.report, self.report], autosave=True)
        with self.assertRaises(ValueError):
            mounted_storage.run(None, None, None, 'deflate', 'off', 3, ext4=True, checkpoint='spread',
                                autosave='queue', flush_agent=Path('unused'))
        self.report['schema'] = mounted_storage.EXT4_AUTOSAVE_SCHEMA
        with self.assertRaises(ValueError):
            flush_summary.analyze(self.report)

    def test_missing_reload_or_agent_digest(self):
        self.sample['checkpointBlocks'] = 0
        with self.assertRaises(ValueError):
            flush_summary.analyze(self.report)
        self.sample['checkpointBlocks'] = 98688
        del self.report['sha256']['agent']
        with self.assertRaises(ValueError):
            flush_summary.analyze(self.report)
