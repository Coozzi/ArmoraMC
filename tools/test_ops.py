"""Linux CLI regression tests. Uses only temporary releases."""
import fcntl
from pathlib import Path
import runpy
import subprocess
import sys
import tempfile
import unittest
import zipfile

cli = Path(__file__).with_name('mcserver')
ops = runpy.run_path(str(cli))


class Releases(unittest.TestCase):
    def setUp(self):
        folder = tempfile.TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.root = Path(folder.name)
        (self.root / 'state').mkdir()
        for name, target in [('current', 'v2'), ('previous', 'v1')]:
            release = self.root / 'releases' / target
            (release / 'plugins').mkdir(parents=True)
            (self.root / name).symlink_to(release)
            for file in ('jdk/bin/java', 'jdk/lib/modules', 'server.jar'):
                path = release / file
                path.parent.mkdir(parents=True, exist_ok=True)
                path.write_text(target)
            (release / 'mcserver.yml').write_text('plugins: {required: [Test]}')
            (release / 'world').mkdir()
            (release / 'world/marker').write_text(target)
            with zipfile.ZipFile(release / 'plugins/Test.jar', 'w') as plugin:
                plugin.writestr('plugin.yml', 'name: Test\nmain: dev.Test\nversion: 1')
                plugin.writestr('dev/Test.class', b'org/bukkit/Absent')
            ops['version'](self.root, release, 'lock')
            (release / 'verified.sha256').write_text(ops['digest'](release / 'release.lock'))

    def invoke(self, *args, ok=True):
        proc = subprocess.run([sys.executable, str(cli), '--root', str(self.root), *args],
                              capture_output=True, text=True)
        self.assertEqual(proc.returncode == 0, ok, proc.stderr)
        return proc.stdout + proc.stderr

    def test_verify(self):
        self.invoke('version', 'verify')
        (self.root / 'current/server.jar').write_bytes(b'changed')
        self.assertIn('server.jar', self.invoke('version', 'verify', ok=False))

    def test_inventory_symlinks(self):
        release = self.root / 'current'
        # Portable JDK layouts may link within their own release tree.
        java = release / 'jdk/bin/java'
        real_java = release / 'jdk/bin/java.real'
        java.rename(real_java)
        java.symlink_to(real_java.name)
        self.assertIn('jdk/bin/java', ops['inventory'](release))
        outside = self.root / 'outside.jar'
        outside.write_bytes(b'untrusted')
        (release / 'plugins/Escape.jar').symlink_to(outside)
        with self.assertRaisesRegex(ValueError, 'code outside release'):
            ops['inventory'](release)

    def test_rollback(self):
        with (self.root / 'state/server.lock').open('a') as lock:
            fcntl.flock(lock, fcntl.LOCK_EX)
            self.invoke('version', 'rollback', ok=False)
        self.invoke('version', 'rollback')
        self.assertEqual((self.root / 'current/world/marker').read_text(), 'v1')
        self.assertEqual((self.root / 'releases/v2/world/marker').read_text(), 'v2')

    def test_bad_rollback(self):
        (self.root / 'previous/verified.sha256').write_text('wrong')
        self.invoke('version', 'rollback', ok=False)
        self.assertEqual((self.root / 'current').resolve().name, 'v2')

    def test_jar(self):
        self.assertIn('org/bukkit/Absent', self.invoke('doctor'))
        with zipfile.ZipFile(self.root / 'current/plugins/More.jar', 'w') as jar:
            jar.writestr('paper-plugin.yml', 'name: More\nmain: d.M\nversion: 1\ndependencies: {server: {Gone: {required: true}}}')
            jar.writestr('d/M.class', b'')
        self.assertIn('requires Gone', self.invoke('doctor', ok=False))
        self.invoke('version', 'verify', ok=False)
        (self.root / 'current/plugins/More.jar').write_bytes(b'corrupt')
        self.invoke('doctor', ok=False)

    def test_missing(self):
        (self.root / 'current/plugins/Test.jar').unlink()
        self.assertIn('required plugin missing', self.invoke('doctor', ok=False))

    def test_optional_required_plugins(self):
        config = self.root / 'current/mcserver.yml'
        config.write_text('plugins: {}')
        self.assertIn('No required plugins configured', self.invoke('doctor'))
        config.write_text('plugins: {required: []}')
        self.assertIn('No required plugins configured', self.invoke('doctor'))
        config.write_text('plugins: {required: [LuckPerms]}')
        self.assertIn('required plugin missing: LuckPerms', self.invoke('doctor', ok=False))

    def test_invalid_required_plugins(self):
        config = self.root / 'current/mcserver.yml'
        for value in ('required: LuckPerms', 'required: [1]', 'required: ["  "]'):
            with self.subTest(value=value):
                config.write_text('plugins: {' + value + '}')
                self.assertIn('plugins.required must be a list of non-blank plugin names',
                              self.invoke('doctor', ok=False))

    def test_crash(self):
        from unittest.mock import patch
        invocations = []
        def simulate(args, cwd, pass_fds):
            invocations.append(args)
            self.assertTrue(pass_fds)
            return subprocess.CompletedProcess(args, -11 if len(invocations) == 1 else 0)
        with patch('subprocess.run', simulate):
            for rc in (1, 0):
                with (self.root / 'state/server.lock').open('a') as lock:
                    self.assertEqual(rc, ops['serve'](self.root, (self.root / 'current').resolve(), lock.fileno()))
        self.assertIn('-Dmcserver.forceJava=true', invocations[1])


if __name__ == '__main__':
    unittest.main()
