"""Guard deferred reporting, codec coverage and recovery across the same world."""
from copy import deepcopy
import json
from pathlib import Path
import unittest

import flush_replay
import replay_summary


class FlushStallTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-stalls'
        cls.reports = [json.loads((root / (n + '.json')).read_bytes()) for n in flush_replay.STALL_ORDER]

    def test_inclusive_follow_window(self):
        result = replay_summary.summarize(self.reports, deferred=True)
        self.assertFalse(result['automaticEnable'])
        self.assertNotIn('freeze', result['runs'])
        for mode in replay_summary.STALL_MODES:
            rows = [r['row'] for r in self.reports if r['name'].startswith(mode)]
            ticks = sorted(t for row in rows for t in row['follow']['tickNs'])
            data = result['pooled'][mode]
            self.assertEqual(len(ticks), 720)
            self.assertEqual(data['reportMaxMs'], 0)
            self.assertEqual(data['totalTicks'], data['ticks'] + len(ticks))
            self.assertEqual(data['followP99Ms'], ticks[-8]/1e6)
            self.assertEqual(data['followMaxMs'], ticks[-1]/1e6)
            self.assertEqual(data['followOver50'], sum(t > 50_000_000 for t in ticks))
            self.assertEqual(data['recovered'], 288)
            self.assertEqual(data['fastStreams'] > 0, mode in ('fast', 'boost'))

    def test_fail_on_stale_or_unverified_edits(self):
        for field, value in [('markers', 95), ('fast', 95), ('bytes', 0), ('sectors', 95),
                             ('sha256', self.reports[0]['sha256']['region'])]:
            with self.subTest(field=field):
                bad = deepcopy(self.reports[flush_replay.STALL_ORDER.index('fast1')])
                bad['recovery'][field] = value
                self.assertRaises(ValueError, flush_replay.validate, bad, True)

    def test_modes_cannot_be_mixed(self):
        self.assertRaises(ValueError, replay_summary.summarize, self.reports)
        self.assertRaises(ValueError, replay_summary.summarize, self.reports[::-1], True)
        bad = deepcopy(self.reports)
        bad[1]['sha256']['world'] = '0'*64
        self.assertRaises(ValueError, replay_summary.summarize, bad, True)
        for field, value in [('reportNs', 1), ('tickNs', [1]*239)]:
            bad = deepcopy(self.reports[1])
            bad['row']['follow'][field] = value
            self.assertRaises(ValueError, flush_replay.validate, bad, True)
        bad = deepcopy(self.reports[1])
        bad['row']['follow']['queue']['fast'] = 1
        self.assertRaises(ValueError, flush_replay.validate, bad, True)
