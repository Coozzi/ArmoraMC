"""Chunk-load stage 2 parsing, recorded summary metrics and tamper rejection."""
from copy import deepcopy
import json
from pathlib import Path
import statistics
import tempfile
import unittest

import chunk_load
import chunk_load_summary


STAGE2 = ('TERRAIN_STAGE2 [1,2,3,4,5]|[6,7,8,9,10,11]|42|mode=NATIVE kernel=neon '
          'eligible=1 calls=1 nativeNs=10 fallback=0 mismatch=0 bufferBytes=18432 readouts=0')


def expect_reject(case: unittest.TestCase, root: Path, tamper) -> None:
    reports = {name: json.loads((root / f'{name}.json').read_text(encoding='utf-8')) for name in chunk_load.ORDER}
    tamper(reports)
    with tempfile.TemporaryDirectory() as tmp:
        directory = Path(tmp)
        for name, report in reports.items():
            (directory / f'{name}.json').write_text(json.dumps(report), encoding='utf-8')
        case.assertRaises(ValueError, chunk_load_summary.summarize, directory)


def recorded() -> dict:
    return chunk_load_summary.summarize(Path(__file__).resolve().parents[2] / 'docs/results/arm64-chunk-load')


class Stage2ParseTests(unittest.TestCase):
    def test_parses_valid_line(self):
        parsed = chunk_load.parse_stage2(STAGE2)
        self.assertEqual(parsed['blockCounting'], [1, 2, 3, 4, 5])
        self.assertEqual(parsed['directDecode'], [6, 7, 8, 9, 10, 11])
        self.assertEqual(parsed['nativeBlockCountCalls'], 42)
        self.assertTrue(parsed['nativeStatus'].startswith('mode=NATIVE kernel=neon '))

    def test_rejects_wrong_counter_lengths(self):
        for bc, dd in [('[1,2,3,4]', '[0,0,0,0,0,0]'), ('[1,2,3,4,5,6]', '[0,0,0,0,0,0]'),
                       ('[0,0,0,0,0]', '[6,7,8,9,10]'), ('[0,0,0,0,0]', '[6,7,8,9,10,11,12]')]:
            line = f'TERRAIN_STAGE2 {bc}|{dd}|0|mode=OFF kernel=none'
            self.assertRaises(ValueError, chunk_load.parse_stage2, line)

    def test_rejects_negative_or_non_integer_values(self):
        for bad in ('-1', '1.5', 'true', '"3"'):
            bc = f'[1,2,3,4,{bad}]'
            self.assertRaises(ValueError, chunk_load.parse_stage2, f'TERRAIN_STAGE2 {bc}|[0,0,0,0,0,0]|0|mode=OFF')
            dd = f'[6,7,8,9,10,{bad}]'
            self.assertRaises(ValueError, chunk_load.parse_stage2, f'TERRAIN_STAGE2 [0,0,0,0,0]|{dd}|0|mode=OFF')

    def test_rejects_bad_call_count(self):
        for nbc in ('-1', '1.5', 'true', '"3"'):
            self.assertRaises(ValueError, chunk_load.parse_stage2, f'TERRAIN_STAGE2 [0,0,0,0,0]|[0,0,0,0,0,0]|{nbc}|mode=OFF')

    def test_rejects_status_without_mode(self):
        line = STAGE2.rsplit('|', 1)[0] + '|kernel=neon eligible=1'
        self.assertRaises(ValueError, chunk_load.parse_stage2, line)


class RecordedSummaryTests(unittest.TestCase):
    def test_recorded_summary(self):
        summary = recorded()
        self.assertEqual(summary['schema'], 'armoramc.chunk-load-summary.v1')
        self.assertEqual(summary['fingerprint'], 'ef9fd94b')
        self.assertEqual(summary['totalMarkers'], 1344)
        self.assertEqual(summary['totalNeighbors'], 11102)
        self.assertEqual(summary['shadow']['stage2']['directDecode'], [42000, 0, 42000, 0, 84000, 0])
        self.assertEqual(summary['shadow']['stage2']['nativeBlockCountCalls'], 7773)
        self.assertEqual(summary['modes']['direct']['stage2Totals']['directDecode'], [126000, 0, 126000, 0, 0, 0])
        self.assertEqual(summary['modes']['combo']['stage2Totals']['directDecode'], [126000, 0, 126000, 0, 0, 0])
        self.assertEqual(summary['modes']['neon']['stage2Totals']['nativeBlockCountCalls'], 23319)
        self.assertEqual(summary['modes']['combo']['stage2Totals']['nativeBlockCountCalls'], 23319)

    def test_recorded_metrics_recomputed(self):
        summary = recorded()
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-chunk-load'
        reports = {name: json.loads((root / f'{name}.json').read_text(encoding='utf-8')) for name in chunk_load.ORDER}
        for mode in chunk_load_summary.MODES:
            items = [reports[f'{mode}{r}'] for r in (1, 2, 3)]
            walls = [(x['row']['elapsedNs'] - x['row']['flushNs']) / 1e6 for x in items]
            chunks = [n for x in items for n in x['row']['chunkNs']]
            ticks = [n for x in items for n in x['row']['tickNs'][:-1]]
            metrics = summary['modes'][mode]
            self.assertEqual(metrics['loadWallMsMean'], round(statistics.mean(walls), 3))
            self.assertEqual(metrics['chunkP99Ms'], round(chunk_load_summary.pct(chunks, 99), 3))
            self.assertEqual(metrics['loadTickP99Ms'], round(chunk_load_summary.pct(ticks, 99), 3))


class TamperTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-chunk-load'
        cls.reports = {name: json.loads((root / f'{name}.json').read_text(encoding='utf-8'))
                       for name in chunk_load.ORDER}
        for report in cls.reports.values():
            chunk_load.validate(report)

    def validate_direct(self, report):
        self.assertRaises(ValueError, chunk_load.validate, report)

    def summarize_all(self, report):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-chunk-load'
        expect_reject(self, root, lambda reports: reports['base1'].update(report))

    def test_wrong_schema(self):
        bad = deepcopy(self.reports['base1'])
        bad['schema'] = 'armoramc.other.v1'
        self.validate_direct(bad)

    def test_unknown_name(self):
        bad = deepcopy(self.reports['base1'])
        bad['name'] = 'mystery'
        self.validate_direct(bad)

    def test_missing_or_malformed_sha256(self):
        for mutate in (lambda h: h.pop('server'),
                       lambda h: h.update(server='0' * 63),
                       lambda h: h.update(extra='0' * 64)):
            bad = deepcopy(self.reports['base1'])
            mutate(bad['sha256'])
            self.validate_direct(bad)

    def test_cross_trial_sha256_mismatch(self):
        bad = deepcopy(self.reports['base1'])
        bad['sha256']['server'] = '0' * 64
        self.summarize_all(bad)

    def test_cross_trial_fingerprint_mismatch(self):
        bad = deepcopy(self.reports['base1'])
        bad['row']['fingerprint'] = 'aabbccdd'
        self.summarize_all(bad)

    def test_nonzero_report_ns(self):
        bad = deepcopy(self.reports['base1'])
        bad['row']['follow']['reportNs'] = 1
        self.validate_direct(bad)

    def test_recovery_fast(self):
        bad = deepcopy(self.reports['base1'])
        bad['recovery']['fast'] = 1
        self.validate_direct(bad)

    def test_recovery_markers(self):
        bad = deepcopy(self.reports['base1'])
        bad['recovery']['markers'] = 95
        self.validate_direct(bad)

    def test_recovery_neighbors(self):
        bad = deepcopy(self.reports['base1'])
        bad['recovery']['neighbors'] = 699
        self.validate_direct(bad)

    def test_follow_queue_fast(self):
        bad = deepcopy(self.reports['base1'])
        bad['row']['follow']['queue']['fast'] = 1
        self.validate_direct(bad)

    def test_shadow_state(self):
        for index, value in ((5, 1), (4, 29999)):
            bad = deepcopy(self.reports['shadow'])
            bad['stage2']['directDecode'][index] = value
            self.validate_direct(bad)
        bad = deepcopy(self.reports['shadow'])
        bad['stage2']['nativeStatus'] = ('mode=OFF kernel=none eligible=98 calls=0 nativeNs=0 fallback=0 '
                                         'mismatch=0 bufferBytes=0 readouts=0')
        self.validate_direct(bad)

    def test_baseline_state(self):
        bad = deepcopy(self.reports['base1'])
        bad['stage2']['directDecode'][0] = 1
        self.validate_direct(bad)
        bad = deepcopy(self.reports['base1'])
        bad['stage2']['nativeBlockCountCalls'] = 1
        bad['stage2']['nativeStatus'] = ('mode=OFF kernel=none eligible=98 calls=0 nativeNs=0 fallback=0 '
                                         'mismatch=0 bufferBytes=0 readouts=0')
        self.validate_direct(bad)

    def test_direct_state(self):
        bad = deepcopy(self.reports['direct1'])
        bad['stage2']['directDecode'][1] = 1
        self.validate_direct(bad)
        bad = deepcopy(self.reports['direct1'])
        bad['stage2']['directDecode'][3] = 1
        self.validate_direct(bad)
        bad = deepcopy(self.reports['direct1'])
        bad['stage2']['nativeStatus'] = ('mode=NATIVE kernel=neon eligible=98 calls=98 nativeNs=1 fallback=0 '
                                         'mismatch=0 bufferBytes=18432 readouts=0')
        self.validate_direct(bad)

    def test_neon_and_combo_state(self):
        for name in ('neon1', 'combo1'):
            for old, new in (('fallback=0', 'fallback=1'), ('mismatch=0', 'mismatch=1')):
                bad = deepcopy(self.reports[name])
                bad['stage2']['nativeStatus'] = bad['stage2']['nativeStatus'].replace(old, new, 1)
                self.validate_direct(bad)
            bad = deepcopy(self.reports[name])
            bad['stage2']['nativeBlockCountCalls'] = 4999
            self.validate_direct(bad)


if __name__ == '__main__':
    unittest.main()
