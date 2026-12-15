"""Java A/B fixture and JVM flag regression tests."""
import contextlib
import io
import json
import tempfile
import unittest
from pathlib import Path
from unittest import mock

import compare
import paired
import readout_compare


class ReadoutComparisonTests(unittest.TestCase):
    def test_jvm_switches_keep_native_off(self):
        for label in ['GENERAL', 'SPECIALIZED', 'POLL', 'SIGNAL', 'DEFAULT', 'FAST']:
            with mock.patch.object(compare.subprocess, 'Popen') as launch, mock.patch.object(compare.threading, 'Thread'):
                compare.Server(Path('armora.jar'), Path('.'), label)
            args = launch.call_args[0][0]
            flags = args[:args.index('-jar')]
            self.assertIn('-Darmoramc.disableUniformReadout=' + str(label == 'GENERAL').lower(), flags)
            self.assertIn('-Darmoramc.signalRegionFlush=' + str(label == 'SIGNAL').lower(), flags)
            self.assertIn('-Darmoramc.fastRegionDeflate=' + str(label == 'FAST').lower(), flags)
            self.assertNotIn('-Dmcserver.approved=true', args)

    def test_unconfirmed_server_setting_aborts_before_measurement(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(compare, 'Server') as server:
            proc = server.return_value
            proc.wait.side_effect = ['bootstrap', 'MCProbe', 'Done', 'READOUT specialized=false']
            proc.proc.poll.return_value = None
            with self.assertRaisesRegex(ValueError, 'not confirmed'):
                compare.trial('SPECIALIZED', Path('armora.jar'), Path(tmp), 'OFF', 1, split=True)
            proc.command.assert_called_once_with('mcprobe readout')
            proc.stop.assert_called_once()

    def test_flush_comparison_requires_both_settings(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(compare, 'Server') as server:
            proc = server.return_value
            proc.wait.side_effect = ['bootstrap', 'enabled', 'Done', 'READOUT specialized=true',
                                     'FLUSH_MODE signal=false']
            proc.proc.poll.return_value = None
            with self.assertRaisesRegex(ValueError, 'flush setting'):
                compare.trial('SIGNAL', Path('armora.jar'), Path(tmp), 'OFF', 1, split=True)
            self.assertEqual(proc.command.call_args_list, [mock.call('mcprobe readout'), mock.call('mcprobe flushmode')])
            proc.stop.assert_called_once()

    def test_balanced_runs_and_offline_verification(self):
        path = Path(__file__).resolve().parents[2] / 'docs/results/v0.3.0-alpha-comparison.json'
        fixture = json.loads(path.read_text(encoding='utf-8'))['samples']['OFF'][0]
        labels = []

        def trial(label, jar, seed, mode, index, split):
            self.assertEqual((mode, split), ('OFF', True))
            labels.append(label)
            return dict(fixture, round=index, variant=label)

        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(compare, 'trial', trial), \
                mock.patch.object(compare, 'validate_seed') as validate, contextlib.redirect_stdout(io.StringIO()):
            root = Path(tmp)
            (root / 'plugins').mkdir()
            (root / 'plugins/MCProbe.jar').write_bytes(b'probe')
            jar = root / 'armora.jar'
            jar.write_bytes(b'jar')
            out = root / 'report.json'
            with self.assertRaisesRegex(ValueError, 'even'):
                readout_compare.run(root, jar, 5, out)
            readout_compare.run(root, jar, 4, out)
            validate.assert_called_once_with(root, require_native=False)
            self.assertEqual(labels, ['GENERAL', 'SPECIALIZED', 'SPECIALIZED', 'GENERAL'] * 2)
            with self.assertRaisesRegex(ValueError, 'overwrite'):
                readout_compare.run(root, jar, 4, out)
            report = json.loads(out.read_text())
            self.assertEqual(paired.analyze(report)['pairsPassed'], 0)
            report['samples']['GENERAL'][1]['position'] = 1
            with self.assertRaisesRegex(ValueError, 'order'):
                paired.analyze(report)
            labels.clear()
            flush_output = root / 'flush.json'
            readout_compare.run(root, jar, 4, flush_output, flush=True)
            self.assertEqual(labels, ['POLL', 'SIGNAL', 'SIGNAL', 'POLL'] * 2)
            verdict = paired.analyze(json.loads(flush_output.read_text()))
            self.assertEqual((verdict['baseline'], verdict['candidate']), ('POLL', 'SIGNAL'))

    def test_input_change_rejects_results(self):
        with tempfile.TemporaryDirectory() as tmp, mock.patch.object(compare, 'validate_seed'), \
                mock.patch.object(readout_compare, 'input_hashes', side_effect=[{'server': 'a'}, {'server': 'b'}]), \
                mock.patch.object(compare, 'trial', return_value={}), contextlib.redirect_stdout(io.StringIO()):
            out = Path(tmp) / 'results.json'
            with self.assertRaisesRegex(ValueError, 'changed'):
                readout_compare.run(Path(tmp), Path('jar'), 4, out)
            self.assertFalse(out.exists())
