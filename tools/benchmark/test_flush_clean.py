"""Guard clean-loaded-chunk tracking, neighbor recovery and standard DEFLATE across one frozen world."""
from copy import deepcopy
import json
from pathlib import Path
import unittest

import flush_replay
import replay_summary


class FlushCleanTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-clean'
        cls.reports = [json.loads((root / (n + '.json')).read_bytes()) for n in flush_replay.CLEAN_ORDER]

    def test_pooled_clean_window_and_invariants(self):
        result = replay_summary.summarize(self.reports, deferred=False, clean_mode=True)
        self.assertFalse(result['automaticEnable'])
        self.assertNotIn('freeze', result['runs'])
        normal = result['pooled']['normal']
        self.assertEqual(normal['chunksCleaned'], 0)
        self.assertEqual(normal['entitiesAbsent'], 0)
        self.assertEqual(normal['entityNullSkipped'], 0)
        self.assertGreaterEqual(normal['serializations'], 2700)
        for mode in replay_summary.CLEAN_MODES:
            rows = [r['row'] for r in self.reports if r['name'] in (mode + '1', mode + '2', mode + '3')]
            ticks = sorted(t for row in rows for t in row['follow']['tickNs'])
            data = result['pooled'][mode]
            self.assertEqual(len(ticks), 720)
            self.assertEqual(data['reportMaxMs'], 0)
            self.assertEqual(data['totalTicks'], data['ticks'] + len(ticks))
            self.assertEqual(data['followP99Ms'], ticks[-8] / 1e6)
            self.assertEqual(data['followMaxMs'], ticks[-1] / 1e6)
            self.assertEqual(data['followOver50'], sum(t > 50_000_000 for t in ticks))
            self.assertEqual(data['recovered'], 288)
            self.assertEqual(data['neighbors'], 2379)
            self.assertEqual(data['fastStreams'], 0)
            if mode in ('clean', 'cleanhigh'):
                self.assertGreater(data['chunksCleaned'], 0)
                self.assertGreaterEqual(data['chunksCleaned'] * 2, data['chunksLoaded'])
                self.assertGreater(data['entitiesAbsent'], 0)
                self.assertGreater(data['entityNullSkipped'], 0)
                self.assertLess(data['serializations'], normal['serializations'])

    def test_rejects_corrupt_recovery_fast_deflate_or_bad_counters(self):
        idx = flush_replay.CLEAN_ORDER.index('clean1')
        for field, value in [('markers', 95), ('fast', 1), ('neighbors', 95),
                             ('sha256', self.reports[0]['sha256']['region'])]:
            with self.subTest(recovery=field):
                bad = deepcopy(self.reports[idx])
                bad['recovery'][field] = value
                self.assertRaises(ValueError, flush_replay.validate, bad, False, True)
        bad = deepcopy(self.reports[idx])
        bad['row']['follow']['queue']['fast'] = 1
        self.assertRaises(ValueError, flush_replay.validate, bad, False, True)
        bad = deepcopy(self.reports[idx])
        bad['row']['follow']['cleanCounts'][1] = 0
        self.assertRaises(ValueError, flush_replay.validate, bad, False, True)
        bad = deepcopy(self.reports[flush_replay.CLEAN_ORDER.index('normal1')])
        bad['row']['follow']['cleanCounts'][4] = 1
        self.assertRaises(ValueError, flush_replay.validate, bad, False, True)

    def test_modes_cannot_be_mixed(self):
        self.assertRaises(ValueError, replay_summary.summarize, self.reports)
        self.assertRaises(ValueError, replay_summary.summarize, self.reports, True, False)
        self.assertRaises(ValueError, replay_summary.summarize, self.reports[::-1], False, True)
        self.assertRaises(ValueError, replay_summary.summarize, self.reports, True, True)
        bad = deepcopy(self.reports)
        bad[1]['sha256']['world'] = '0' * 64
        self.assertRaises(ValueError, replay_summary.summarize, bad, False, True)
        bad = deepcopy(self.reports[1])
        bad['row']['follow']['tickNs'] = [1] * 239
        self.assertRaises(ValueError, flush_replay.validate, bad, False, True)
