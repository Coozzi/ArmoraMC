import unittest

from world_phase_summary import MS, arm_summary, render, run_metrics

COLUMNS = ['parallel', 'worlds', 'overlap', 'total', 'global', 'data', 'chunks', 'wait', 'event', 'loop',
           'drain', 'sync', 'holders', 'savedChunks', 'savedEntities', 'savedPoi', 'globalFiles',
           'worldFiles', 'saveEverything', 'disk']


def make_result(scale=1, ticks=None, elapsed=4 * 10 ** 9):
    samples, worlds = [], []
    for i in range(25):
        k = 50 if i < 5 else 1  # warmup rows are 50x larger so they show up if they are not dropped
        s = scale * k
        samples.append([20 * MS * s, 4 * MS * s, 2 * MS * s, MS * s, 6 * MS * s, 0, 0])
        row = {'parallel': 1, 'worlds': 3, 'overlap': 0, 'total': 12 * MS * s, 'global': 2 * MS * s,
               'data': MS * s, 'chunks': 6 * MS * s, 'wait': MS * s, 'event': MS * s, 'loop': 3 * MS * s,
               'drain': MS * s, 'sync': MS * s, 'holders': 0, 'savedChunks': 1, 'savedEntities': 1,
               'savedPoi': 1, 'globalFiles': 1, 'worldFiles': 3 * k, 'saveEverything': 15 * MS * s,
               'disk': MS * s}
        worlds.append([row[c] for c in COLUMNS])
    return dict(samples=samples, worldSamples=worlds, worldColumns=COLUMNS,
                tickNs=ticks or [10 * MS] * 200, elapsedNs=elapsed, cpuNs=2 * 10 ** 9 * scale,
                peakHeap=100 * 2 ** 20, endRss=200 * 2 ** 20, ioWriteBytes=50 * 2 ** 20)


class WorldPhaseSummaryTests(unittest.TestCase):
    def test_warmups_excluded(self):
        m = run_metrics(make_result())
        self.assertEqual(m['command'], 20.0)
        self.assertEqual(m['saveEverything'], 15.0)
        self.assertEqual(m['worldFiles'], 3)

    def test_dispatch_chunk_other_and_player_pass(self):
        m = run_metrics(make_result())
        self.assertEqual(m['dispatch'], 5.0)
        self.assertEqual(m['chunkOther'], 1.0)
        self.assertEqual(m['players'], 4.0)
        self.assertEqual(m['total'], 12.0)

    def test_pooled_p99_and_over50(self):
        a = make_result(ticks=[10 * MS] * 197 + [50 * MS, 51 * MS, 60 * MS])
        b = make_result(ticks=[10 * MS] * 197 + [70 * MS, 80 * MS, 200 * MS])
        s = arm_summary([a, b])
        self.assertEqual(s['over50'], 5)  # 50 ms itself is not above 50 ms
        self.assertEqual(s['ticks'], 400)
        self.assertEqual(s['p99'], 51.0)  # nearest rank: index ceil(0.99 * 400) - 1 = 395
        self.assertEqual(s['worst'], 200.0)

    def test_tps(self):
        s = arm_summary([make_result(), make_result()])
        self.assertAlmostEqual(s['tps'], 400 / 8)

    def test_arm_median_over_three_runs(self):
        s = arm_summary([make_result(scale=k) for k in (1, 2, 3)])
        self.assertEqual(s['command'], 40.0)
        self.assertEqual(s['cpuS'], 4.0)
        self.assertEqual(s['runs'], 3)

    def test_render_delta_line(self):
        text = render({'A': arm_summary([make_result()]), 'B': arm_summary([make_result(scale=2)])})
        self.assertIn('B vs A: command +100.0%, wait +100.0%, p99 +0.0%', text)


if __name__ == '__main__':
    unittest.main()
