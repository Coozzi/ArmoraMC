"""Check fixture guards and the recorded ARM64 ticket experiment."""
import gzip
import json
from pathlib import Path
import unittest
from unittest.mock import Mock

import mounted_summary
import ticket_recovery


class TicketTests(unittest.TestCase):
    def test_portal_fixture_requires_one_forced_ticket(self):
        forced = b'\x08\x00\x04type\x00\x10minecraft:forced'
        for payload in (b'', forced + forced):
            with self.assertRaises(ValueError):
                ticket_recovery.portal_seed(gzip.compress(payload))
        portal = ticket_recovery.portal_seed(gzip.compress(forced))
        with self.assertRaises(ValueError):
            ticket_recovery.ticks_remaining(portal)
        countdown = b'\x04\x00\x0aticks_left' + (271).to_bytes(8, 'big')
        self.assertEqual(ticket_recovery.ticks_remaining(gzip.compress(gzip.decompress(portal) + countdown)), 271)

    def test_query_rejects_unexpected_dimension_and_chunk(self):
        server = Mock()
        for reply in ('No force loaded chunks were found in minecraft:the_nether',
                      'A force loaded chunk was found in minecraft:overworld at: [1, 0]'):
            server.wait.return_value = reply
            with self.assertRaises(ValueError):
                ticket_recovery.query(server, True)

    def test_arm64_ticket_evidence(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-ticket-writes'

        def load(name):
            return json.loads((root / (name + '.json')).read_bytes())

        trials = [load(name) for name in ('control1', 'skip1', 'skip2', 'control2', 'control3', 'skip3')]
        results = mounted_summary.autosave_rounds(trials, tickets=True)
        self.assertEqual(results['ticksPerRun'], 1200)
        self.assertFalse(results['automaticEnable'])
        self.assertTrue(results['comparison']['worstTickRegressed'])
        totals = results['comparison']['allRuns']
        self.assertEqual(totals['ticket-control']['written'], 1089)
        self.assertEqual(totals['ticket-skip']['skipped'], 1080)
        self.assertGreater(totals['ticket-skip']['saveMs'], totals['ticket-control']['saveMs'])
        self.assertEqual(results['runs'][-1]['slowWindows'][0]['window'], 6)
        observation = mounted_summary.summarize([trials[0], load('observe1')], autosave=True)
        self.assertEqual(observation['runs'][1]['counters']['skipped'], 0)
        recovery = load('recovery')
        self.assertEqual(recovery['sha256'], trials[0]['sha256'])
        snapshots = recovery['snapshots']
        self.assertEqual(snapshots['removed'], snapshots['empty'])
        self.assertEqual([w for w in ticket_recovery.WORLDS if snapshots['forced'][w] != snapshots['empty'][w]],
                         ['overworld'])
        for counts in recovery['counters']:
            self.assertGreater(min(counts['written'], counts['skipped']), 0)
            self.assertEqual(counts['failed'], 0)
        expiry = load('expiry')
        self.assertEqual(expiry['sha256'], recovery['sha256'])
        first, second = expiry['remaining']
        self.assertTrue(0 < second < first <= 300)
        self.assertTrue(expiry['expired'])
        self.assertEqual(expiry['counters']['failed'], 0)
