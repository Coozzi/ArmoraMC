import unittest
from copy import deepcopy

from deflate_summary import summarize


class DeflateTests(unittest.TestCase):
    def setUp(self):
        modes = {}
        for name in ('DEFAULT', 'RESET', 'FAST', 'FAST_RESET'):
            fast = name.startswith('FAST')
            modes[name] = dict(bytes=1500 if fast else 1000, sectors=16,
                               ns=[8_000_000 if fast else 16_000_000] * 8)
        report = dict(schema='armoramc.deflate.v1', inputSha256='a' * 64, inputBytes=50000,
                      chunks=16, repeats=16, modes=modes)
        self.runs = [deepcopy(report) for _ in range(3)]

    def test_median_ratio_and_sizes(self):
        self.runs[0]['modes']['FAST']['ns'] = [32_000_000] * 8
        result = summarize(self.runs)
        self.assertEqual(result['FAST']['timeChangePercent'], -50)
        self.assertEqual(result['FAST']['sizeChangePercent'], 50)
        self.assertEqual(result['DEFAULT']['msPer16Chunks'], 1)

    def test_reject_different_inputs_and_partial_results(self):
        for field, value in [('inputSha256', 'b' * 64), ('chunks', 15), ('repeats', 2)]:
            with self.subTest(field=field), self.assertRaises(ValueError):
                summarize(self.runs[:2] + [dict(self.runs[2], **{field: value})])
        with self.assertRaises(ValueError):
            summarize(self.runs[:2])

    def test_reject_inconsistent_outputs_and_bad_timings(self):
        for field, value in [('bytes', 1111), ('sectors', 17), ('ns', [True] * 8),
                             ('ns', [0] * 8), ('ns', [1] * 7)]:
            reports = deepcopy(self.runs)
            reports[0]['modes']['RESET'][field] = value
            with self.subTest(field=field), self.assertRaises(ValueError):
                summarize(reports)
