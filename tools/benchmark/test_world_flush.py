"""Regression checks for world save order, timing boundaries and recovery evidence."""
from copy import deepcopy
import json
from pathlib import Path
import unittest

import mounted_storage
import mounted_summary
import world_flush


class WorldFlushTests(unittest.TestCase):
    def sample(self):
        # Parallel, three worlds, one overlapping submission, exclusive phase costs.
        row = [1, 3, 1, 100, 10, 20, 40, 25, 123, 110, 150]
        return dict(windows=[dict(saveNs=1320, tickMaxNs=151)],
                    autosave=dict(columns=list(world_flush.COLUMNS), order=123,
                                  markers={name: str(i) * 64 for i, name in enumerate(world_flush.WORLDS)},
                                  rows=[[row.copy() for _ in range(12)]]))

    def test_tick_alignment_and_phase_totals(self):
        sample = self.sample()
        rows = list(world_flush.commands(sample, 'parallel'))
        self.assertEqual([r['tick'] for r in rows], list(range(10, 121, 10)))
        counts = world_flush.counts(sample, 'parallel')
        self.assertEqual((counts['worlds'], counts['overlap'], counts['waitNs']), (36, 12, 300))

    def test_rejects_wrong_mode_incomplete_events_and_inconsistent_measurements(self):
        sample = self.sample()
        with self.assertRaises(ValueError):
            world_flush.counts(sample, 'serial')
        for i, value in ((0, 0), (1, 2), (2, 3), (3, 120), (4, -1), (5, 32), (6, True),
                         (7, 45), (8, 132), (9, 111), (10, 152)):
            bad = deepcopy(sample)
            bad['autosave']['rows'][0][4][i] = value
            with self.subTest(column=i), self.assertRaises(ValueError):
                world_flush.counts(bad, 'parallel')
        del sample['autosave']['markers']['the_end']
        with self.assertRaises(ValueError):
            world_flush.counts(sample, 'parallel')

    def test_isolation_from_other_variants(self):
        with self.assertRaises(ValueError):
            mounted_storage.run(None, None, None, 'lz4', 'off', 10,
                                checkpoint='spread', autosave='parallel', ext4=True)
        with self.assertRaises(ValueError):
            mounted_storage.compare.Server(None, None, 'DEFAULT', ticket_policy='skip', world_flush='parallel')

    def test_recorded_world_pairs_check_completion_and_preserve_outliers(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-world-flush'
        order = 'serial1 parallel1 parallel2 serial2 serial3 parallel3'.split()
        data = [json.loads((root / (name + '.json')).read_bytes()) for name in order]
        stats = mounted_summary.autosave_rounds(data, worlds=True)
        self.assertFalse(stats['automaticEnable'])
        self.assertEqual(stats['ticksPerRun'], 1200)
        totals = stats['comparison']['allRuns']
        self.assertEqual(totals['serial']['overlap'], 0)
        self.assertGreater(totals['parallel']['overlap'], 0)
        for row in stats['runs']:
            self.assertEqual(row['counters']['worlds'], 360)
            self.assertEqual(len(row['slowSaves']) + row['otherSlowTicks'], row['ticksOver50ms'])
        with self.assertRaises(ValueError):
            mounted_summary.autosave_rounds(data[::-1], worlds=True)
        data[0]['sample']['markerReloads'] = 1
        with self.assertRaises(ValueError):
            mounted_summary.autosave_rounds(data, worlds=True)
