"""Reproduce historical verdicts and check pairing independently of row order."""
import json
import unittest
from pathlib import Path

import compare
import paired


def history(minor):
    path = Path(__file__).resolve().parents[2] / 'docs' / 'results'
    return json.loads((path / f'v0.{minor}.0-alpha-comparison.json').read_text(encoding='utf-8'))


def samples(saves, ticks):
    def row(label, i, saved, p99):
        return {'round': i, 'variant': label, 'metrics': {'saveNs': saved, 'tickP99Ns': p99}}
    return {'OFF': [row('OFF', i, 100, 100) for i in range(1, len(saves) + 1)],
            'NATIVE': [row('NATIVE', i, s, t) for i, (s, t) in enumerate(zip(saves, ticks), 1)]}


class PairedTests(unittest.TestCase):
    def test_published_results_are_recomputed(self):
        old = history(3)
        self.assertTrue(old['nativeActivation']['eligibleForManualReview'])
        old['samples']['NATIVE'].reverse()
        verdict = paired.analyze(old)
        self.assertTrue(verdict['saveImproved'])
        self.assertTrue(verdict['p99Within2Percent'])
        self.assertEqual([p['bothPassed'] for p in verdict['pairs']], [False, True, False])
        self.assertAlmostEqual(verdict['medianPairedSaveChangePct'], 7.88816, places=4)
        self.assertFalse(verdict['consistentImprovement'])
        revised = compare.activation_verdict(old['samples'])
        self.assertFalse(revised['eligibleForManualReview'])
        self.assertFalse(revised['automaticEnable'])
        self.assertEqual(paired.analyze(history(2))['pairsPassed'], 0)

    def test_require_joint_majority_with_strict_save_and_inclusive_p99(self):
        # Three wins per metric, but just two joint wins in four rounds.
        rows = samples([80, 90, 95, 100], [102, 99, 103, 101])
        verdict = compare.activation_verdict(rows)
        self.assertEqual(verdict['pairsPassed'], 2)
        self.assertFalse(verdict['eligibleForManualReview'])
        rows['NATIVE'][2]['metrics']['tickP99Ns'] = 102
        verdict = compare.activation_verdict(rows)
        self.assertEqual(verdict['pairsPassed'], 3)
        self.assertTrue(verdict['eligibleForManualReview'])
        self.assertFalse(verdict['automaticEnable'])

    def test_majority_does_not_override_regressed_median(self):
        rows = samples([95, 110, 190], [100] * 3)
        rows['OFF'][2]['metrics']['saveNs'] = 200
        verdict = compare.activation_verdict(rows)
        self.assertEqual(verdict['pairsPassed'], 2)
        self.assertFalse(verdict['eligibleForManualReview'])

    def test_incomplete_or_malformed_pairs_fail_closed(self):
        for field, value in [('round', 2), ('round', 4), ('round', True), ('variant', 'OFF'),
                             ('saveNs', 0), ('tickP99Ns', -1), ('saveNs', float('nan'))]:
            rows = samples([70] * 3, [100] * 3)
            row = rows['NATIVE'][0]
            (row if field in row else row['metrics'])[field] = value
            with self.subTest(field=field, value=value), self.assertRaises(ValueError):
                compare.activation_verdict(rows)

    def test_wrong_workload_and_partial_coverage_are_rejected(self):
        for problem in ['storage', 'fallback', 'missing', 'partial', 'schema', 'mixed']:
            report = history(3)
            row = report['samples']['NATIVE'][0]
            if problem == 'storage':
                row['metrics']['tickP99Ns'] += 1
            elif problem == 'fallback':
                row['statusBeforeStorage']['fallback'] = 1
            elif problem == 'missing':
                report['rounds'] += 1
            elif problem == 'partial':
                row['statusBeforeStorage']['calls'] += 1
            elif problem == 'schema':
                report['schema'] = 'unknown'
            elif problem == 'mixed':
                report['schema'] = 'mcserver.compare.v0.2.0-alpha'
            with self.subTest(problem=problem), self.assertRaises(ValueError):
                paired.analyze(report)
