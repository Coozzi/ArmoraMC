"""Save diagnostic checks. Waiting and GC intervals may overlap."""
import unittest
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import mock

import compare
import trace_saves
import paired


class TraceTests(unittest.TestCase):
    def setUp(self):
        self.trace = {'saves': [dict(wallNs=100, serverCpuNs=10, waitNs=90, flushWaitNs=50,
                                     monitorNs=0, gcPauseNs=30) for _ in range(12)]}

    def test_overlapping_durations_are_reported_separately(self):
        totals = trace_saves.summarize(self.trace, 1200)
        self.assertEqual(totals['flushWaitNs'], 600)
        self.assertEqual(totals['gcPauseNs'], 360)
        self.assertEqual(totals['wallNs'], 1200)

    def test_reject_inconsistent_windows(self):
        with self.assertRaisesRegex(ValueError, 'durations'):
            trace_saves.summarize(self.trace, 1201)
        for field, value in [('wallNs', 0), ('waitNs', -1), ('flushWaitNs', 91), ('monitorNs', True)]:
            with self.subTest(field=field):
                self.trace['saves'][0] = dict(self.trace['saves'][1], **{field: value})
                with self.assertRaises(ValueError):
                    trace_saves.summarize(self.trace, 1200)
        self.trace['saves'].pop(0)
        with self.assertRaisesRegex(ValueError, '12'):
            trace_saves.summarize(self.trace, 1100)

    def test_profile_cannot_enter_performance_gate(self):
        with self.assertRaisesRegex(ValueError, 'unknown comparison'):
            paired.analyze({'schema': 'armoramc.save-trace.v1'})

    def test_restart_checks_all_positions_and_stops_the_server_on_failure(self):
        for result in ['RELOAD blocks=384', 'RELOAD blocks=382', 'RELOAD failed: incorrect blocks']:
            with self.subTest(result=result), TemporaryDirectory() as tmp, mock.patch.object(compare, 'Server') as start:
                server = start.return_value
                server.wait.side_effect = ['MCProbe enabled', 'Done', result]
                args = (Path('server.jar'), Path(tmp), 'SIGNAL')
                if result == 'RELOAD blocks=384':
                    self.assertEqual(compare.verify_reload(*args), 384)
                else:
                    with self.assertRaisesRegex(ValueError, 'world reload'):
                        compare.verify_reload(*args)
                self.assertEqual((Path(tmp) / 'server.properties').read_bytes(), compare.PROPERTIES.read_bytes())
                server.command.assert_called_once_with('mcprobe verify-storage')
                server.stop.assert_called_once()
