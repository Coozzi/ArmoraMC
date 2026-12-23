import itertools
import math
import tempfile
import unittest
from pathlib import Path

import release_soak as rs


class ReleaseSoakTest(unittest.TestCase):
    def test_properties_use_normal_terrain(self):
        text = rs.properties(8)
        self.assertNotIn('level-type=', text)
        self.assertNotIn('generator-settings=', text)
        self.assertIn('view-distance=8\n', text)
        self.assertIn('simulation-distance=6\n', text)
        self.assertIn('generate-structures=true\n', text)
        self.assertIn('server-ip=127.0.0.1', text)
        self.assertIn('online-mode=false', text)
        self.assertEqual(rs.properties(4).count('simulation-distance=4'), 1)

    def test_spiral_moves_at_constant_speed_and_widens(self):
        points = list(rs.spiral(600))
        self.assertEqual(len(points), 12000)
        previous = (0.5, 0.5)
        for point in points:
            self.assertAlmostEqual(math.dist(previous, point), rs.SPEED, places=6)
            previous = point
        reach = max(max(abs(x), abs(z)) for x, z in points)
        # The spiral keeps reaching new chunks instead of circling one area.
        self.assertGreater(reach, 200)
        self.assertLess(reach, 2000)

    def test_failed_run_keeps_its_logs(self):
        with tempfile.TemporaryDirectory() as tmp:
            keep = Path(tmp) / 'kept'
            with self.assertRaisesRegex(RuntimeError, 'boom'):
                with rs.workspace(keep) as root:
                    (root / 'logs').mkdir()
                    (root / 'logs/latest.log').write_text('the cause')
                    raise RuntimeError('boom')
            self.assertEqual((keep / 'logs/latest.log').read_text(), 'the cause')
            self.assertFalse(root.exists())

    def test_spiral_is_lazy(self):
        self.assertEqual(len(list(itertools.islice(rs.spiral(10 ** 9), 5))), 5)

    def test_log_classification(self):
        lines = ['[02:25:06 WARN]: MCTest moved too quickly! 23.5,0.0,0.0',
                 "[02:25:07 WARN]: Can't keep up! Is the server overloaded?",
                 '[02:25:08 ERROR]: Failed to save chunk (1,2)',
                 'java.lang.IllegalStateException: boom',
                 '[02:25:09 INFO]: Saved the game']
        self.assertEqual(rs.bad_lines(lines), lines[2:4])
        self.assertEqual(rs.warn_lines(lines), lines[:2])

    def test_unsafe_property_rejected(self):
        for prop in ('-Darmoramc.x=true', '-DPaper.WorkerThreadCount=2', '-XX:+UseCompactObjectHeaders', '-XX:MaxTenuringThreshold=1'):
            self.assertTrue(rs.SAFE.match(prop))
        for prop in ('-Xmx1G', '-Darmoramc.x=a b', '-javaagent:x.jar', '-Dfoo.bar=1', '-XX:OnError=touch x'):
            self.assertFalse(rs.SAFE.match(prop))

    def test_finish_kills_without_stop_only_when_asked(self):
        from queue import Queue

        class Proc:
            def __init__(self):
                self.calls = []

            def poll(self):
                return None

            def kill(self):
                self.calls.append('kill')

            def wait(self):
                self.calls.append('wait')

        class Server:
            def __init__(self):
                self.proc, self.lines, self.all_lines, self.stopped = Proc(), Queue(), [], False

            def stop(self):
                self.stopped = True

        server = Server()
        server.lines.put('[INFO]: Saved the game')
        server.lines.put(None)
        rs.finish(server, 0)
        self.assertEqual((server.stopped, server.proc.calls), (False, ['kill', 'wait']))
        offline = ['com.mojang.authlib.exceptions.MinecraftClientException: Services are unavailable',
                   'Caused by: java.net.UnknownHostException: discovery.minecraftservices.com']
        self.assertEqual(rs.bad_lines(offline + ['java.net.UnknownHostException: other.example']),
                         ['java.net.UnknownHostException: other.example'])
        server = Server()
        for line in ('[INFO]: Stopping server', '[ERROR]: Failed to save chunk', None):
            server.lines.put(line)
        rs.finish(server, None)
        self.assertEqual((server.stopped, server.proc.calls), (True, []))
        self.assertEqual(rs.bad_lines(server.all_lines), ['[ERROR]: Failed to save chunk'])

    def test_host_load_separates_the_server_from_other_programs(self):
        samples = [(0.0, 100.0, 10.0), (0.1, 100.0, 10.0), (10.1, 150.0, 30.0)]
        self.assertEqual(rs.host_load(samples), [dict(server=2.0, other=3.0)])

    def test_summary(self):
        ms = 10 ** 6
        result = dict(soak=dict(ticks=3600, p50=2 * ms, p99=20 * ms, max=900 * ms, over50=3),
                      minutesStats=[dict(p99=30 * ms, max=900 * ms, heapUsed=2 ** 30),
                                    dict(p99=6 * ms, max=40 * ms, heapUsed=2 ** 29),
                                    dict(p99=7 * ms, max=45 * ms, heapUsed=2 ** 28)],
                      peakRss=3 * 2 ** 30, chunksReceived=900, verified='blocks=90 stands=4',
                      warnLines=['x'])
        s = rs.summary(result)
        self.assertEqual((s['p99'], s['max'], s['laterMaxP99'], s['laterMax']), (20.0, 900.0, 7.0, 45.0))
        self.assertEqual((s['peakHeapMiB'], s['peakRssMiB'], s['warnings']), (1024.0, 3072.0, 1))


if __name__ == '__main__':
    unittest.main()
