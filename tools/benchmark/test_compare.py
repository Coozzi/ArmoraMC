"""Focused parser, decision gate, and fixture safety checks for compare.py."""
import tempfile
import unittest
from pathlib import Path
from collections import deque

import compare


class CompareTests(unittest.TestCase):
    def test_fake_server_saved_lines_precede_profile(self):
        values = dict(zip(compare.METRIC_NAMES, [120, 12, 16, 100, 200, 300, 400, 500,
                                                600, 700, 800, 900, 1000, 2, 3]))
        class FakeServer:
            def __init__(self):
                self.all_lines = [f'Saved the game ({i}/12)' for i in range(12)]
                self.lines = deque(self.all_lines + ['MCProbe PROFILE ' + ' '.join(
                    f'{k}={v}' for k, v in values.items())])

            def wait(self, pattern, timeout):
                import re
                while self.lines:
                    line = self.lines.popleft()
                    if re.search(pattern, line):
                        return line
                raise AssertionError('expected log line missing')

        result = compare.collect_profile(FakeServer())
        self.assertEqual(result['ticks'], 120)

    def test_profile_parser_accepts_exact_workload(self):
        fields = dict(zip(compare.METRIC_NAMES, [120, 12, 16, 100, 200, 300, 400, 500,
                                                 600, 700, 800, 900, 1000, 2, 3]))
        line = 'INFO PROFILE ' + ' '.join(f'{k}={v}' for k, v in fields.items())
        self.assertEqual(compare.parse_profile(line), fields)

    def test_profile_parser_rejects_missing_or_wrong_counts(self):
        with self.assertRaises(ValueError):
            compare.parse_profile('PROFILE ticks=120')
        fields = 'ticks=119 saves=12 chunks=16 genNs=1 editNs=1 saveNs=1 tickMeanNs=1 tickP95Ns=1 tickP99Ns=1 tickMaxNs=1 elapsedNs=1 cpuNs=1 heapUsedBytes=1 gcCount=0 gcMs=0'
        with self.assertRaises(ValueError):
            compare.parse_profile('PROFILE ' + fields)

    def test_activation_requires_save_gain_and_bounded_p99(self):
        def row(save, p99):
            return {'metrics': {'saveNs': save, 'tickP99Ns': p99}}
        good = {'OFF': [row(100, 100)] * 3, 'NATIVE': [row(90, 102)] * 3}
        self.assertTrue(compare.activation_verdict(good)['eligibleForManualReview'])
        bad = {'OFF': [row(100, 100)] * 3, 'NATIVE': [row(90, 103)] * 3}
        self.assertFalse(compare.activation_verdict(bad)['eligibleForManualReview'])
        with self.assertRaises(ValueError):
            compare.activation_verdict({'OFF': [row(1, 1)], 'NATIVE': [row(1, 1)] * 3})

    def test_seed_validation_requires_exact_properties_and_no_lp(self):
        with tempfile.TemporaryDirectory() as tmp:
            seed = Path(tmp)
            for item in ('plugins/MCProbe.jar', 'cache/mojang_26.3.jar', 'world/level.dat',
                         'eula.txt', 'whitelist.json', 'mcserver.yml', 'libmc_native.so'):
                path = seed / item
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_bytes(b'x')
            (seed / 'eula.txt').write_text('eula=true')
            (seed / 'server.properties').write_bytes(compare.PROPERTIES.read_bytes())
            deployment_config = Path(__file__).resolve().parents[2] / 'deployment' / 'mcserver.yml'
            (seed / 'mcserver.yml').write_bytes(deployment_config.read_bytes())
            compare.validate_seed(seed)
            (seed / 'plugins/LuckPerms.jar').write_bytes(b'x')
            with self.assertRaises(ValueError):
                compare.validate_seed(seed)

    def test_status_gate_pattern_requires_all_counts(self):
        match = compare.STATUS_RE.search('eligible=4 fallback=0 mismatch=0')
        self.assertEqual(match.groups(), ('4', '0', '0'))
        self.assertIsNone(compare.STATUS_RE.search('eligible=4 fallback=0'))


if __name__ == '__main__':
    unittest.main()
