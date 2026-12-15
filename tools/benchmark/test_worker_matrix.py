"""The four treatments must stay balanced and trace data must never enter timing results."""
from copy import deepcopy
import json
from pathlib import Path
import unittest

import matrix_summary
import tick_summary
import worker_matrix
import worker_summary


RESULTS = Path(__file__).resolve().parents[2] / 'docs/results'


def reports():
    fixture = json.loads((RESULTS / 'arm64-deflate-server.json').read_bytes())
    hashes = dict(fixture['sha256'], seed='a' * 64)
    result = []
    for n, order in enumerate(worker_matrix.ORDER, 1):
        rows = []
        for position, key in enumerate(order, 1):
            mode = 'DEFAULT' if key[0] == 'D' else 'FAST'
            row = deepcopy(fixture['samples'][mode][n - 1])
            row.update(position=position, workers=int(key[1]))
            rows.append(row)
        result.append(dict(schema=worker_matrix.SCHEMA, sha256=dict(hashes), round=n, samples=rows))
    return result


class MatrixTests(unittest.TestCase):
    def test_balanced_order(self):
        labels = set(worker_matrix.ORDER[0])
        self.assertEqual(len(labels), 4)
        for order in worker_matrix.ORDER:
            self.assertEqual(set(order), labels)
        for position in zip(*worker_matrix.ORDER):
            self.assertEqual(set(position), labels)
        neighbors = [(a, b) for order in worker_matrix.ORDER for a, b in zip(order, order[1:])]
        self.assertEqual(len(set(neighbors)), 12)

    def test_direction_and_denominator(self):
        result = matrix_summary.analyze(reports()[::-1])
        self.assertFalse(result['automaticEnable'])
        self.assertEqual(len(result['comparisons']), 5)
        # Identical fixtures on both worker settings must not show a gain.
        one, _, fast, _, combined = result['comparisons']
        self.assertEqual(one['pairsPassed'], 0)
        self.assertEqual(fast['pairsPassed'], 2)
        self.assertEqual(fast['medianPairedSaveChangePct'], combined['medianPairedSaveChangePct'])

    def test_reject_mixed_or_contaminated_rounds(self):
        for field, value in [('position', 2), ('workers', 2), ('variant', 'FAST'), ('trace', {}),
                             ('reloadedBlocks', 384), ('statusBeforeStorage', None)]:
            data = reports()
            data[0]['samples'][0][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                matrix_summary.analyze(data)
        data = reports()
        with self.assertRaises(ValueError):
            matrix_summary.analyze(data[:3])
        with self.assertRaises(ValueError):
            matrix_summary.analyze(data[:3] + [data[1]])
        data[0]['sha256']['seed'] = 'b' * 64
        with self.assertRaisesRegex(ValueError, 'seeds'):
            matrix_summary.analyze(data)


class TickTests(unittest.TestCase):
    def trace(self):
        report = json.loads((RESULTS / 'arm64-worker-trace1.json').read_bytes())
        sample = report['sample']
        sample['compression'] = 'DEFAULT'
        trace = sample['trace']
        trace['tickNs'] = [1_000_000] * 120
        trace['tickGcNs'] = [0] * 120
        for i, save in enumerate(trace['saves']):
            trace['tickNs'][10 * i] = save['wallNs'] + 500_000
        trace['tickNs'][3] = 101_000_000
        trace['tickGcNs'][3] = 32_000_000
        ordered = sorted(trace['tickNs'])
        sample['windows'][0].update(tickP95Ns=ordered[113], tickP99Ns=ordered[118], tickMaxNs=ordered[119])
        return report

    def test_match_by_tick_and_keep_non_save_pauses(self):
        data = self.trace()
        result = tick_summary.details(data)
        row = next(t for t in result['over100ms'] if t['tick'] == 4)
        self.assertEqual((row['saveMs'], row['tickGcMs']), (0, 32))
        data['sample']['compression'] = 'FAST'
        data['schema'] = 'armoramc.fast-worker-trace.v1'
        self.assertEqual(tick_summary.details(data)['compression'], 'FAST')
        with self.assertRaises(ValueError):
            worker_summary.validate_report(data)

    def test_bad_tick_timeline(self):
        for key, index, value in [('tickNs', 0, 1), ('tickGcNs', 2, 10**9), ('tickNs', 4, 10**10)]:
            data = self.trace()
            data['sample']['trace'][key][index] = value
            with self.subTest(index=index), self.assertRaises(ValueError):
                tick_summary.details(data)
        data = self.trace()
        data['sample']['trace']['tickNs'].pop()
        with self.assertRaisesRegex(ValueError, 'missing tick'):
            tick_summary.details(data)
