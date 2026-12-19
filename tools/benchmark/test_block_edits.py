from copy import deepcopy
import json
from pathlib import Path
import unittest

import block_edits
import block_edits_summary as summary


class EditReplayTests(unittest.TestCase):
    def setUp(self):
        # Retain a real queue/CPU/IO payload, replace only the Stage 4 observations.
        path = Path(__file__).resolve().parents[2] / 'docs/results/arm64-chunk-load/base1.json'
        template = json.loads(path.read_text(encoding='utf-8'))
        template['sha256'].pop('library')
        template['schema'] = block_edits.SCHEMA
        self.reports = {}
        for name in block_edits.ORDER:
            report = deepcopy(template)
            report['name'] = name
            enabled = name.startswith('budget')
            block_edits.observe(report['row'], [
                f'TERRAIN_EDITS {json.dumps([1234] * 96)}|{str(enabled).lower()}|[1,20,10,{int(enabled)},42,20,8]',
                'TERRAIN_GROWTH eligible=96 native=0 mode=OFF kernel=none fallback=0 mismatch=0 readouts=0',
            ])
            self.reports[name] = report

    def test_separate_flush_and_recovery(self):
        result = summary.summarize(self.reports)
        self.assertTrue(result['exercised'])
        self.assertFalse(result['automaticEnable'])
        for mode in ('base', 'budget'):
            group = result[mode]
            self.assertEqual(group['post20']['count'], 60)
            self.assertEqual(group['postRest']['count'], 660)
            self.assertEqual(group['flushTicks']['count'], 3)
            self.assertEqual(group['allTicks']['count'], group['active']['count'] + 723)
            self.assertEqual(group['edits']['count'], 288)
            self.assertEqual(group['post']['over50'], group['post20']['over50'] + group['postRest']['over50'])

    def test_per_run_wins_can_hide_pooled_regression(self):
        # Third slowest per run, eighth slowest across all 720 samples.
        for i in ('1', '2', '3'):
            for mode, tail in [('base', [49, 49, 49]), ('budget', [48, 48, 48])]:
                if i != '1':
                    tail = [49, 49, 10] if mode == 'base' else [48, 48, 9]
                ticks = [1_000_000] * 240
                ticks[:3] = [n * 1_000_000 for n in tail]
                if i == '1' and mode == 'budget':
                    ticks[3] = 48_000_000
                self.reports[mode + i]['row']['follow']['tickNs'] = ticks
        result = summary.summarize(self.reports)
        self.assertEqual(result['pairedPostWins'], 3)
        self.assertFalse(result['pooledPostImproved'])
        self.assertFalse(result['automaticEnable'])

    def test_no_work_is_not_a_win(self):
        for report in self.reports.values():
            report['row']['postFlush'][3] = 0
        self.assertFalse(summary.summarize(self.reports)['exercised'])

    def test_startup_flush_window(self):
        ok = deepcopy(self.reports['base1'])
        ok['row']['postFlush'] = [2, 40, 33, 0, 16970284, 16962444, 33]
        with self.assertRaises(ValueError):
            block_edits.validate(ok)
        short = deepcopy(self.reports['base1'])
        short['row']['flushNs'] = 49_999_999
        with self.assertRaises(ValueError):
            block_edits.validate(short)
        for bad_pf in ([2, 20, 33, 0, 16970284, 16962444, 33], [3, 60, 33, 0, 16970284, 16962444, 33]):
            bad = deepcopy(self.reports['base1'])
            bad['row']['postFlush'] = bad_pf
            with self.assertRaises(ValueError):
                block_edits.validate(bad)

    def test_reject_unmatched_trials(self):
        for section, key, value in [
            ('sha256', 'world', '0' * 64), ('recovery', 'markers', 95), ('recovery', 'neighbors', 0),
            ('row', 'growth', 95), ('row', 'budget', False), ('row', 'editNs', [1] * 95),
            ('row', 'postFlush', [1, 19, 1, 1, 10, 10, 2]), ('row', 'postFlush', [1, 20, 0, 1, 10, 10, 2])
        ]:
            with self.subTest(field=key):
                reports = deepcopy(self.reports)
                reports['budget2'][section][key] = value
                with self.assertRaises(ValueError):
                    summary.summarize(reports)

    def test_exact_boundary_and_nearest_rank(self):
        stats = summary.distribution([50_000_000] * 99 + [50_000_001])
        self.assertEqual(stats['p99Ms'], 50)
        self.assertEqual(stats['over50'], 1)

    def test_invalid_or_duplicate_probe_records(self):
        edits = 'TERRAIN_EDITS []|true|[]'
        growth = 'TERRAIN_GROWTH eligible=96 native=0 mode=OFF kernel=none fallback=0 mismatch=0 readouts=0'
        for lines in ([edits], [edits, edits, growth], [edits, growth.replace('native=0', 'native=1')]):
            with self.assertRaises(ValueError):
                block_edits.observe({}, lines)


if __name__ == '__main__':
    unittest.main()
