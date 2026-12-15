"""Focused safety tests for benchmark seed staging."""
import json
import multiprocessing
import os
from pathlib import Path
import sys
import tempfile
import unittest
import zipfile

sys.path.insert(0, str(Path(__file__).resolve().parent))
import prepare_compare


def _hold_world_lock(path, ready, release):
    import fcntl
    with open(path, 'r+b') as stream:
        fcntl.flock(stream.fileno(), fcntl.LOCK_EX)
        fcntl.lockf(stream.fileno(), fcntl.LOCK_EX, 0, 0)
        ready.set()
        release.wait(10)


class PrepareCompareTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.base = Path(self.temp.name)
        self.source = self.base / 'fixture'
        self.source.mkdir()
        (self.source / 'server.jar').write_bytes(b'server')
        (self.source / 'eula.txt').write_text('eula=true\n', encoding='utf8')
        (self.source / 'server.properties').write_bytes(b'loopback-template')
        (self.source / 'whitelist.json').write_text(
            json.dumps([{'uuid': 'test', 'name': 'MCTest'}]), encoding='utf8')
        (self.source / 'world').mkdir()
        (self.source / 'world' / 'level.dat').write_bytes(b'world')
        (self.source / 'cache').mkdir()
        (self.source / 'cache' / 'mojang_26.3.jar').write_bytes(b'cache')
        (self.source / 'plugins').mkdir()
        with zipfile.ZipFile(self.source / 'plugins' / 'MCProbe.jar', 'w') as jar:
            jar.writestr('plugin.yml', 'name: MCProbe\nmain: test.Probe\nversion: 1\n')
        self.properties = self.base / 'template.properties'
        self.properties.write_bytes(b'loopback-template')
        self.config = self.base / 'mcserver.yml'
        self.config.write_text(
            'native:\n  mode: "OFF"\n  library: libmc_native.so\n'
            'plugins:\n  required: []\n', encoding='utf8')
        self.library = self.base / 'libmc_native.so'
        self.library.write_bytes(b'native')
        self.output = self.base / 'seed'

    def stage(self):
        return prepare_compare.stage(self.source, self.output, self.library,
                                     self.properties, self.config)

    def test_stages_only_compare_seed_files(self):
        self.stage()
        self.assertEqual((self.output / 'world' / 'level.dat').read_bytes(), b'world')
        self.assertEqual((self.output / 'mcserver.yml').read_bytes(), self.config.read_bytes())
        self.assertEqual((self.output / 'libmc_native.so').read_bytes(), b'native')
        self.assertFalse((self.output / 'server.jar').exists())
        self.assertFalse((self.output / 'plugins' / 'LuckPerms.jar').exists())
        self.assertFalse((self.output / 'versions').exists())
        self.assertFalse((self.output / 'libraries').exists())

    def test_java_only_seed_omits_library(self):
        prepare_compare.stage(self.source, self.output, None, self.properties, self.config)
        self.assertFalse((self.output / 'libmc_native.so').exists())
        self.assertEqual((self.output / 'mcserver.yml').read_bytes(), self.config.read_bytes())

    def test_rejects_existing_output_and_preserves_input(self):
        original = (self.source / 'world' / 'level.dat').read_bytes()
        self.output.mkdir()
        with self.assertRaisesRegex(ValueError, 'overwrite'):
            self.stage()
        self.assertEqual((self.source / 'world' / 'level.dat').read_bytes(), original)

    def test_rejects_nested_output(self):
        nested = self.source / 'new-seed'
        with self.assertRaisesRegex(ValueError, 'nested'):
            prepare_compare.stage(self.source, nested, self.library,
                                  self.properties, self.config)
        self.assertFalse(nested.exists())

    def test_rejects_non_mctest_whitelist(self):
        (self.source / 'whitelist.json').write_text(
            json.dumps([{'uuid': 'other', 'name': 'Operator'}]), encoding='utf8')
        with self.assertRaisesRegex(ValueError, 'MCTest'):
            self.stage()
        self.assertFalse(self.output.exists())

    def test_rejects_wrong_properties(self):
        (self.source / 'server.properties').write_text('server-ip=0.0.0.0\n', encoding='utf8')
        with self.assertRaisesRegex(ValueError, 'server.properties'):
            self.stage()
        self.assertFalse(self.output.exists())

    def test_rejects_symlink_in_fixture(self):
        link = self.source / 'world' / 'linked.dat'
        try:
            link.symlink_to(self.source / 'world' / 'level.dat')
        except (OSError, NotImplementedError):
            self.skipTest('symlinks unavailable')
        with self.assertRaisesRegex(ValueError, 'symlink'):
            self.stage()
        self.assertFalse(self.output.exists())

    def test_rejects_fixture_world_locked_by_another_process(self):
        if os.name != 'posix':
            self.skipTest('POSIX session.lock byte-range locking unavailable')
        lock_path = self.source / 'world' / 'session.lock'
        lock_path.write_bytes(b'\0' * 16)
        context = multiprocessing.get_context('fork')
        ready = context.Event()
        release = context.Event()
        process = context.Process(target=_hold_world_lock,
                                  args=(str(lock_path), ready, release))
        process.start()
        try:
            if not ready.wait(5):
                self.fail('lock holder process did not acquire fixture lock')
            with self.assertRaisesRegex(ValueError, 'locked'):
                self.stage()
            self.assertFalse(self.output.exists())
        finally:
            release.set()
            process.join(5)
            if process.is_alive():
                process.terminate()
                process.join()


if __name__ == '__main__':
    unittest.main()
