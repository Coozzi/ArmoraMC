"""Focused parser, decision gate, and fixture safety checks for compare.py."""
import contextlib
import io
import json
import re
import tempfile
import unittest
from pathlib import Path
from collections import deque
from unittest import mock

import compare
import paired


class CompareTests(unittest.TestCase):
    def profile_line(self, *, saves=12, gen=100, edit=200, save=300):
        values = dict(zip(compare.METRIC_NAMES, [120, saves, 16, gen, edit, save, 400, 500,
                                                600, 700, 800, 900, 1000, 2, 3]))
        return 'MCProbe PROFILE ' + ' '.join(f'{k}={v}' for k, v in values.items())

    def test_split_profiles_enforce_phase_workloads(self):
        generated = self.profile_line(saves=0, gen=100, edit=0, save=0)
        stored = self.profile_line(gen=0, edit=200, save=300)
        self.assertEqual(compare.parse_split_profile(generated, 'generate')['saves'], 0)
        self.assertEqual(compare.parse_split_profile(stored, 'storage')['saveNs'], 300)
        with self.assertRaises(ValueError):
            compare.parse_split_profile(self.profile_line(), 'generate')
        with self.assertRaises(ValueError):
            compare.parse_split_profile(self.profile_line(gen=0, save=0), 'storage')

    def test_split_collector_counts_only_phase_lines(self):
        class FakeServer:
            all_lines = ['Saved the game (setup flush)'] + [f'Saved the game ({i}/12)' for i in range(1, 13)]
            def wait(self, pattern, timeout):
                return 'PROFILE ' + ' '.join(f'{k}={v}' for k, v in zip(
                    compare.METRIC_NAMES, [120, 12, 16, 0, 200, 300, 400, 500, 600, 700, 800, 900, 1000, 2, 3]))
        self.assertEqual(compare.collect_split_profile(FakeServer(), 'storage', 1)['saves'], 12)
        with self.assertRaisesRegex(ValueError, 'exactly 12'):
            compare.collect_split_profile(FakeServer(), 'storage', 0)

    def test_status_parser_includes_calls(self):
        line = 'mode=OFF kernel=none eligible=1488 calls=0 nativeNs=0 fallback=0 mismatch=0 bufferBytes=0'
        self.assertEqual(paired.status_counts(line),
                         {'mode': 'OFF', 'kernel': 'none', 'eligible': 1488, 'calls': 0,
                          'nativeNs': 0, 'fallback': 0, 'mismatch': 0, 'bufferBytes': 0})
        with self.assertRaises(ValueError):
            paired.status_counts('eligible=8 fallback=0 mismatch=0')

    def test_split_trial_runs_storage_once_and_checks_status_delta(self):
        generated = self.profile_line(saves=0, edit=0, save=0)
        stored = self.profile_line(gen=0)

        class FakeProc:
            pid = 123
            returncode = 0
            def poll(self): return None

        class FakeServer:
            instance = None
            setup_saves = 1
            eligible_delta = 5
            call_delta = 5
            fallback = 0

            def __init__(self, jar, cwd, mode, *, stages=False):
                if stages:
                    raise AssertionError('unexpected instrumentation in a timing trial')
                self.mode = mode
                self.proc = FakeProc()
                self.all_lines = []
                self.pending = deque()
                self.commands = []
                FakeServer.instance = self
            def emit(self, line): self.pending.append(line)
            def command(self, command):
                self.commands.append(command)
                if command == 'mcprobe generate':
                    self.emit(generated)
                elif command == 'mcprobe storage':
                    for _ in range(self.setup_saves):
                        self.emit('Saved the game (setup)')
                    self.emit('STORAGE_READY')
                elif command == 'mcserver native status':
                    before = self.commands.count(command) == 1
                    count = 100 if before else 100 + self.eligible_delta
                    kernel = 'none' if self.mode == 'OFF' else 'neon'
                    calls = 0 if self.mode == 'OFF' else (100 if before else 100 + self.call_delta)
                    self.emit(f'mode={self.mode} kernel={kernel} eligible={count} calls={calls} '
                              f'nativeNs=0 fallback={self.fallback} mismatch=0 bufferBytes=0')
                    if before:
                        for i in range(1, 13):
                            self.emit(f'Saved the game ({i}/12)')
                        self.emit(stored)
            def wait(self, pattern, timeout=180):
                if 'bootstrap' in pattern: return '[bootstrap] Loading ArmoraMC 26.3-DEV-test'
                if 'Enabling MCProbe' in pattern: return 'Enabling MCProbe v1.0'
                if 'Done' in pattern: return 'Done (1s)'
                while self.pending:
                    item = self.pending.popleft()
                    self.all_lines.append(item)
                    if re.search(pattern, item): return item
                raise AssertionError('missing fake output for ' + pattern)
            def stop(self): pass

        with tempfile.TemporaryDirectory() as tmp:
            seed = Path(tmp) / 'seed'
            seed.mkdir()
            jar = Path(tmp) / 'armora.jar'
            jar.touch()
            (seed / 'mcserver.yml').write_text('mode: "OFF"')
            with mock.patch.object(compare, 'Server', FakeServer), mock.patch.object(compare, 'rss_hwm', return_value=1):
                for attr, value, reason in [('setup_saves', 0, 'one setup'), ('setup_saves', 2, 'one setup'),
                                            ('eligible_delta', 0, 'eligible counter'), ('call_delta', 0, 'native calls'),
                                            ('fallback', 1, 'fallback')]:
                    with self.subTest(attr=attr, value=value), mock.patch.object(FakeServer, attr, value):
                        with self.assertRaisesRegex(ValueError, reason):
                            compare.trial('NATIVE', jar, seed, 'NATIVE', 1, split=True)
                compare.trial('NATIVE', jar, seed, 'NATIVE', 1, split=True)
                sample = compare.trial('OFF', jar, seed, 'OFF', 1, split=True)
            self.assertEqual((seed / 'mcserver.yml').read_text(), 'mode: "OFF"')
            fake = FakeServer.instance
            self.assertEqual(fake.commands, ['mcprobe generate', 'mcprobe storage',
                                             'mcserver native status', 'mcserver native status'])
            self.assertNotIn('mcprobe profile', fake.commands)
            self.assertEqual(sample['phaseMetrics']['storage']['saves'], 12)
            self.assertGreater(paired.status_counts(sample['status'])['eligible'], sample['statusBeforeStorage']['eligible'])

    def test_split_review_uses_storage_and_rotates_order(self):
        labels = []

        def trial(label, jar, seed, expected, round_no, split):
            self.assertTrue(split)
            labels.append(label)
            storage = compare.parse_split_profile(self.profile_line(gen=0, save=round_no * 100), 'storage')
            generate = compare.parse_split_profile(self.profile_line(saves=0, edit=0, save=0), 'generate')
            generate['tickP99Ns'] = 9000
            return dict(round=round_no, variant=label, metrics=storage, phaseMetrics=dict(generate=generate, storage=storage),
                        effectiveTps=20, cpuPercentOfOneCore=50)

        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(compare, 'validate_seed'), \
                mock.patch.object(compare, 'trial', trial), contextlib.redirect_stdout(io.StringIO()):
            seed = Path(tmp)
            jar = seed / 'dummy.jar'
            jar.touch()
            out = seed / 'report.json'
            compare.run(seed, jar, jar, 6, out, split=True)
            report = json.loads(out.read_text())
            self.assertEqual(labels[:9], 'PURPUR OFF NATIVE OFF NATIVE PURPUR NATIVE PURPUR OFF'.split())
            self.assertEqual(len(set(tuple(labels[i:i+3]) for i in range(0, 18, 3))), 6)
            self.assertEqual(report['workload'], 'split')
            self.assertEqual(sorted(r['position'] for r in report['samples']['OFF']), [1, 1, 2, 2, 3, 3])
            self.assertEqual(report['phaseMedians']['OFF']['generate']['tickP99Ns'], 9000)
            self.assertEqual(report['nativeActivation']['medians']['OFF'], {'saveNs': 350, 'tickP99Ns': 600})
            self.assertFalse(report['nativeActivation']['automaticEnable'])
            self.assertFalse(report['nativeActivation']['eligibleForManualReview'])
            with self.assertRaisesRegex(ValueError, 'overwrite'):
                compare.run(seed, jar, jar, 3, out, split=True)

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
        def rows(label, save, p99):
            return [{'variant': label, 'round': i, 'metrics': {'saveNs': save, 'tickP99Ns': p99}}
                    for i in range(1, 4)]
        good = {'OFF': rows('OFF', 100, 100), 'NATIVE': rows('NATIVE', 90, 102)}
        self.assertTrue(compare.activation_verdict(good)['eligibleForManualReview'])
        bad = {'OFF': rows('OFF', 100, 100), 'NATIVE': rows('NATIVE', 90, 103)}
        self.assertFalse(compare.activation_verdict(bad)['eligibleForManualReview'])
        with self.assertRaises(ValueError):
            compare.activation_verdict({'OFF': good['OFF'][:1], 'NATIVE': good['NATIVE']})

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
        match = paired.STATUS_RE.search('mode=OFF kernel=none eligible=4 calls=0 nativeNs=0 fallback=0 mismatch=0 bufferBytes=0')
        self.assertEqual(match.groups(), ('OFF', 'none', '4', '0', '0', '0', '0', '0'))
        self.assertIsNone(paired.STATUS_RE.search('mode=OFF kernel=none eligible=4 fallback=0 calls=0 mismatch=0'))


if __name__ == '__main__':
    unittest.main()
