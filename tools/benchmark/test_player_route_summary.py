import json
from pathlib import Path
import tempfile
import unittest

import player_route
import player_route_summary as summary


class RouteComparisonTests(unittest.TestCase):
    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.root = Path(tmp.name)
        servers = {name: str(i) * 64 for i, name in enumerate(summary.BUILDS)}
        self.meta = dict(serverSha256=servers, probeSha256='a' * 64, cacheSha256='b' * 64,
                         memoryLimitBytes=3000000000, runs=[])
        for name in summary.ORDER:
            i = int(name[-1])
            lines = ['ROUTE_VISIT ' + str(k) for k in range(1, 9)]
            ticks = [50000000] * i + [90000000] + [1000000] * 120
            row = player_route.parse(lines + ['Saved the game', 'ROUTE_TICKS ' + str(ticks),
                                              f'ROUTE_DONE {i} 80000000 {i * 6000000000} 4000000 4096'])
            row.update(chunksReceived=10, teleports=1,
                       sha256=dict(server=servers[name[:-1]], probe='a' * 64, cache='b' * 64))
            (self.root / (name + '.json')).write_text(json.dumps(row))
            self.meta['runs'].append(dict(name=name, memoryPeakBytes=8192, cpuUsec=8000,
                                          readBytes=0, writeBytes=1024, oomKills=0))

    def summarize(self):
        (self.root / 'trials.json').write_text(json.dumps(self.meta))
        return summary.summarize(self.root)

    def test_pooled_ticks_and_weighted_tps(self):
        result = self.summarize()['candidate']
        self.assertAlmostEqual(result['tps'], 369 / 36)
        self.assertEqual(result['active']['over50'], 0)
        self.assertEqual(result['worstTickIndices'], [1, 2, 3])
        self.assertEqual(result['flushIndices'], [1, 2, 3])
        self.assertEqual(result['flushTicks']['over50'], 3)
        self.assertEqual(result['post']['count'], 360)
        self.assertEqual(result['post']['worstMs'], 1)
        self.assertEqual(result['allTicks']['over50'], 3)
        self.assertEqual(result['medianFlushMs'], 80)

    def test_reject_mixed_inputs_or_missing_trial(self):
        self.meta['probeSha256'] = 'c' * 64
        with self.assertRaises(ValueError):
            self.summarize()
        self.meta['probeSha256'] = 'a' * 64
        self.meta['runs'].pop()
        with self.assertRaises(ValueError):
            self.summarize()

    def test_reject_oom_and_stale_timing(self):
        self.meta['runs'][0]['oomKills'] = 1
        with self.assertRaises(ValueError):
            self.summarize()
        self.meta['runs'][0]['oomKills'] = 0
        path = self.root / 'previous3.json'
        row = json.loads(path.read_text())
        row['tickNs'][-1] += 1
        path.write_text(json.dumps(row))
        with self.assertRaises(ValueError):
            self.summarize()
