"""Replay identity, priority coverage and first-tick accounting."""
from copy import deepcopy
import json
from pathlib import Path
import tempfile
import unittest

import flush_replay
import replay_summary
import terrain


class ReplayTests(unittest.TestCase):
    def test_world_identity_includes_relative_paths(self):
        with tempfile.TemporaryDirectory() as tmp:
            world = Path(tmp)
            file = world / 'test'
            file.write_bytes(b'x')
            before = flush_replay.world_hash(world)
            file.write_bytes(b'y')
            self.assertNotEqual(flush_replay.world_hash(world), before)
            file.write_bytes(b'x')
            file.rename(world / 'other')
            self.assertNotEqual(flush_replay.world_hash(world), before)

    def test_probe_fields(self):
        status = 'default ' + ' '.join(key + '=0' for key in sorted(terrain.QUEUE_KEYS))
        fields = ['TERRAIN_FOLLOW true 10 20 30 [5, 2, 3]', status, status, '[]', '[]', '[20]', 'true', '17']
        row = terrain.parse_follow('|'.join(fields))
        self.assertEqual((row['taper'], row['reportNs']), (True, 17))
        fields[-2] = 'maybe'
        self.assertRaises(ValueError, terrain.parse_follow, '|'.join(fields))

    def test_recorded_replays(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-flush-replay'
        reports = [json.loads((root / (name + '.json')).read_bytes()) for name in flush_replay.ORDER]
        summary = replay_summary.summarize(reports)
        self.assertFalse(summary['automaticEnable'])
        self.assertNotIn('freeze', summary['runs'])
        for mode in replay_summary.MODES:
            actual = summary['pooled'][mode]
            ticks = sorted(t for r in reports if r['name'].startswith(mode) for t in r['row']['follow']['tickNs'])
            self.assertEqual(len(ticks), 720)
            self.assertEqual(actual['followP99Ms'], ticks[-8] / 1e6)
            self.assertEqual(actual['followOver50'], actual['first20Over50'] + actual['laterOver50'])
            self.assertEqual(actual['totalTicks'], actual['ticks'] + 720)
        self.assertRaises(ValueError, replay_summary.summarize, reports[::-1])
        for key in ('world', 'region', 'server', 'seed', 'probe'):
            bad = deepcopy(reports)
            bad[1]['sha256'][key] = '0'*64
            self.assertRaises(ValueError, replay_summary.summarize, bad)
        taper = reports[3]
        for key, value in [('taper', False), ('high', False), ('reportNs', 0), ('promoted', 0),
                           ('promoted', taper['row']['follow']['queue']['serializations'])]:
            bad = deepcopy(taper)
            bad['row']['follow'][key] = value
            self.assertRaises(ValueError, flush_replay.validate, bad)
