"""Check Moonrise worker selection and sustained workload accounting without a running server."""
from copy import deepcopy
import json
from pathlib import Path
import unittest
from unittest import mock

import compare
import worker_soak
import worker_summary


class WorkerTests(unittest.TestCase):
    def test_thread_setting_and_runtime_confirmation(self):
        for workers in (1, 2):
            with mock.patch.object(compare.subprocess, 'Popen') as launch, mock.patch.object(compare.threading, 'Thread'):
                compare.Server(Path('server.jar'), Path('.'), 'DEFAULT', workers=workers)
            args = launch.call_args[0][0]
            flags = args[:args.index('-jar')]
            self.assertIn(f'-DPaper.WorkerThreadCount={workers}', flags)
            self.assertIn('-Darmoramc.fastRegionDeflate=false', flags)
            self.assertIn('-XX:ActiveProcessorCount=1', flags)
            self.assertNotIn('-Darmoramc.profileSaveStages=true', flags)
        with self.assertRaises(ValueError):
            compare.Server(Path('server.jar'), Path('.'), 'DEFAULT', workers=0)
        server = mock.Mock()
        server.all_lines = ['Paper is using 1 worker threads, 1 I/O threads']
        with self.assertRaisesRegex(ValueError, 'thread settings'):
            worker_soak.check_startup(server, 2)
        server.command.assert_not_called()

    @staticmethod
    def reports():
        # Adapt a real older trace to exercise validation independently of host speed.
        path = Path(__file__).resolve().parents[2] / 'docs/results/arm64-stages-1.json'
        data = json.loads(path.read_text(encoding='utf-8'))
        original = data['sample']
        hashes = dict(server=data['serverSha256'], probe=data['probeSha256'])
        reports = []
        for workers in (1, 2):
            sample = dict(workers=workers, status=original['status'],
                          statusBeforeStorage=original['statusBeforeStorage'], windows=[original['metrics']])
            diagnostic = dict(sample, trace=original['trace'])
            reports.append(dict(schema='armoramc.worker-trace.v1', sample=diagnostic, sha256=hashes))
            times = dict(count=240, p95Ns=20, p99Ns=40, maxNs=original['metrics']['tickMaxNs'], overBudget=2)
            soak = dict(sample, windows=[deepcopy(original['metrics']) for _ in range(2)],
                        ticks=times, reloadedBlocks=98688)
            reports.append(dict(schema='armoramc.worker-soak.v1', sample=soak, sha256=hashes))
        return reports

    def test_summarize_whole_run_and_trace_separately(self):
        reports = self.reports()
        result = worker_summary.summarize(reports)
        self.assertEqual(result[1]['saves'], 24)
        self.assertEqual(result[2]['tickP99Ms'], 40 / 1e6)
        self.assertEqual(result[2]['diagnosticTasks'], 412)
        with self.assertRaises(ValueError):
            worker_summary.summarize(reports[:3])
        with self.assertRaises(ValueError):
            worker_summary.summarize(reports + reports)
        reports[0]['sha256'] = dict(reports[0]['sha256'], server='f' * 64)
        with self.assertRaisesRegex(ValueError, 'different artifacts'):
            worker_summary.summarize(reports)

    def test_reject_contaminated_incomplete_and_invalid_reports(self):
        for field, value in [('trace', {}), ('reloadedBlocks', 384), ('workers', True), ('windows', [])]:
            report = self.reports()[1]
            report['sample'][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                worker_summary.validate_report(report)
        for field, value in [('count', 120), ('overBudget', 241), ('p99Ns', 10), ('maxNs', 42)]:
            report = self.reports()[1]
            report['sample']['ticks'][field] = value
            with self.subTest(field=field), self.assertRaisesRegex(ValueError, 'tick counters'):
                worker_summary.validate_report(report)
        report = self.reports()[1]
        report['sample']['windows'][0]['saves'] = 11
        with self.assertRaisesRegex(ValueError, 'storage window'):
            worker_summary.validate_report(report)

    def test_gc_counters_are_cumulative_across_windows(self):
        reports = self.reports()
        first, last = reports[1]['sample']['windows']
        first.update(gcCount=1, gcMs=14)
        last.update(gcCount=2, gcMs=23)
        summary = worker_summary.summarize(reports)[1]
        self.assertEqual((summary['gcCount'], summary['gcMs']), (2, 23))
        last['gcMs'] = 12
        with self.assertRaisesRegex(ValueError, 'cumulative GC'):
            worker_summary.validate_report(reports[1])
