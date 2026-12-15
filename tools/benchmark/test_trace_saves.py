"""Save diagnostic checks. Waiting and GC intervals may overlap."""
import unittest
from copy import deepcopy
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest import mock

import compare
import trace_saves
import paired
import stage_summary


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
        with self.assertRaisesRegex(ValueError, 'center edits'):
            compare.trial('POLL', Path('server.jar'), Path('seed'), 'OFF', 1, split=True, center=True)
        with self.assertRaisesRegex(ValueError, 'diagnostic trace'):
            compare.trial('POLL', Path('server.jar'), Path('seed'), 'OFF', 1, split=True, stages=True)
        for version in ('v1', 'v2'):
            with self.assertRaisesRegex(ValueError, 'unknown comparison'):
                paired.analyze({'schema': 'armoramc.save-trace.' + version})

    @staticmethod
    def stages():
        def times(n):
            return dict(p50Ns=n, p95Ns=n, maxNs=n, sumNs=192 * n)
        return {name: dict(perSave=[16] * 12, queue=times(0 if name == 'snapshot' else 1),
                           work=times(2), inputBytes=4096 if name == 'encode' else 0,
                           deflateNs=192 if name == 'encode' else 0)
                for name in ('snapshot', 'serialize', 'encode', 'write')}

    def test_stage_execution_counts_are_complete_or_absent(self):
        stages = self.stages()
        trace_saves.check_stages({'stages': stages})
        for stage in stages.values():
            stage['execution'] = dict(server=0, other=190, unknown=2)
        trace_saves.check_stages({'stages': stages})
        for bad in (dict(server=0, other=191, unknown=0), dict(server=0, other=193, unknown=-1),
                    dict(server=False, other=192, unknown=0), dict(server=0, other=192)):
            stages['encode']['execution'] = bad
            with self.assertRaisesRegex(ValueError, 'execution counts'):
                trace_saves.check_stages({'stages': stages})
        del stages['encode']['execution']
        with self.assertRaisesRegex(ValueError, 'execution counts'):
            trace_saves.check_stages({'stages': stages})

    def test_stage_coverage(self):
        stages = self.stages()
        trace_saves.check_stages({'stages': stages})
        for key in stages:
            with self.subTest(missing=key), self.assertRaises(ValueError):
                trace_saves.check_stages({'stages': {k: v for k, v in stages.items() if k != key}})
            for value in (15, 16.0, 17):
                bad = self.stages()
                bad[key]['perSave'][0] = value
                with self.subTest(stage=key, count=value), self.assertRaises(ValueError):
                    trace_saves.check_stages({'stages': bad})

    def test_invalid_stage_times_and_compressor_counters(self):
        for stage, timer, key, value in [
                ('write', 'work', 'p95Ns', 3), ('serialize', 'queue', 'p50Ns', -1),
                ('snapshot', 'work', 'maxNs', True), ('encode', 'queue', 'sumNs', 193),
                ('write', None, 'inputBytes', 1), ('serialize', None, 'deflateNs', 1),
                ('encode', None, 'inputBytes', 0), ('encode', None, 'deflateNs', 385)]:
            stages = self.stages()
            data = stages[stage]
            (data[timer] if timer else data)[key] = value
            with self.subTest(stage=stage, field=key), self.assertRaises(ValueError):
                trace_saves.check_stages({'stages': stages})

    def test_stage_summary_checks_artifacts_and_workload(self):
        self.trace['stages'] = self.stages()
        status = 'mode=OFF kernel=none eligible=10 calls=0 nativeNs=0 fallback=0 mismatch=0 bufferBytes=0'
        sample = dict(trace=self.trace, variant='POLL', metrics=dict(saveNs=1200), status=status,
                      statusBeforeStorage=paired.status_counts(status.replace('eligible=10', 'eligible=0')))
        run = dict(schema='armoramc.save-trace.v2', sample=sample, serverSha256='f' * 64, probeSha256='0' * 64,
                   totals=trace_saves.summarize(self.trace, 1200))
        other = deepcopy(run)
        other['sample']['trace']['stages']['encode']['deflateNs'] = 96
        result = stage_summary.summarize_runs([run, other])
        self.assertEqual(result['deflatePercentOfEncode'], 37.5)
        self.assertEqual(result['tasksPerStage'], 192)
        for bad in [dict(run, probeSha256='1' * 64), dict(run, serverSha256='2' * 64),
                    dict(run, sample=dict(sample, variant='SIGNAL')), dict(run, totals={}),
                    dict(run, sample=dict(sample, editPosition='center')),
                    dict(run, sample=dict(sample, editPosition='unknown'))]:
            with self.assertRaises(ValueError):
                stage_summary.summarize_runs([run, bad])

    def test_center_restart_checks_the_requested_positions(self):
        with TemporaryDirectory() as tmp, mock.patch.object(compare, 'Server') as start:
            server = start.return_value
            server.wait.side_effect = ['MCProbe enabled', 'Done', 'RELOAD blocks=384']
            self.assertEqual(compare.verify_reload(Path('server.jar'), Path(tmp), 'POLL', center=True), 384)
            server.command.assert_called_once_with('mcprobe verify-storage center')
            server.stop.assert_called_once()

    def test_capture_requires_verified_restart_and_separate_new_destination(self):
        with TemporaryDirectory() as tmp:
            root = Path(tmp)
            dest = root / 'region.mca'
            args = ('POLL', root / 'server.jar', root, 'OFF', 1)
            with self.assertRaisesRegex(ValueError, 'region capture'):
                compare.trial(*args, split=True, trace_saves=True, stages=True, capture_region=dest)
            with self.assertRaisesRegex(ValueError, 'different files'):
                trace_saves.run(root, root / 'server.jar', dest, stages=True, reload_world=True, capture_region=dest)
            dest.write_bytes(b'preserve')
            with self.assertRaisesRegex(ValueError, 'region capture'):
                compare.trial(*args, split=True, trace_saves=True, stages=True, reload_world=True, capture_region=dest)
            self.assertEqual(dest.read_bytes(), b'preserve')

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
