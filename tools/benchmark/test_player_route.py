import unittest

import player_route


class MovementTests(unittest.TestCase):
    def setUp(self):
        self.lines = ['ROUTE_VISIT ' + str(i) for i in range(1, 9)]
        self.lines += ['Saved the game', 'ROUTE_TICKS ' + str([2, 3, 100] + [4] * 120),
                       'ROUTE_DONE 2 90 1000 60 4000']

    def test_flush_is_not_in_recovery(self):
        r = player_route.parse(self.lines)
        self.assertEqual(r['active']['count'], 2)
        self.assertEqual(r['post']['count'], 120)
        self.assertEqual(r['post']['worstMs'], 4 / 1e6)
        self.assertEqual(r['allTicks']['count'], 123)

    def test_optional_allocation_counters(self):
        self.assertNotIn('flushAllocatedBytes', player_route.parse(self.lines))
        row = player_route.parse(self.lines + ['ROUTE_ALLOC 42000 1700'])
        self.assertEqual(row['flushAllocatedBytes'], 42000)
        self.assertEqual(row['flushServerAllocatedBytes'], 1700)
        for bad in ('1 2', '-1 0', '2 0', '42', '42 7 2'):
            with self.assertRaises(ValueError):
                player_route.parse(self.lines + ['ROUTE_ALLOC ' + bad])

    def test_incomplete_or_reordered(self):
        for lines in (self.lines[1:], self.lines[:2][::-1] + self.lines[2:],
                      self.lines + ['Saved the game'], self.lines + ['Failed to save chunk'],
                      self.lines[:-1] + ['ROUTE_DONE 3 90 1000 60 4000'],
                      self.lines[:-1] + ['ROUTE_DONE 2 101 1000 60 4000']):
            with self.assertRaises(ValueError):
                player_route.parse(lines)

    def test_route_diagnostics(self):
        edits = [[i, 1, 6, 3] for i in range(8)]
        lines = ['ROUTE_EDITS ' + str(edits), 'ROUTE_WORLDS [0,3,0,95,10,20,40,20]',
                 'ROUTE_QUEUE default serializations=11 encodes=9 fast=0 flushes=3 drainNs=100',
                 'ROUTE_QUEUE default serializations=19 encodes=17 fast=0 flushes=6 drainNs=125',
                 'ROUTE_REUSED 42', 'ArmoraMC block data warmup completed in 480 ms', 'Done (23.456s)!']
        def read(rows):
            return player_route.diagnostics(rows, [10] * 8 + [150], 8, 100)
        result = read(lines)
        self.assertEqual(result['edits'], edits)
        self.assertEqual(result['queue']['drainNs'], 25)
        files = read(lines + ['ROUTE_FILES [30,20,15,10,6,2,8,3]'])['files']
        self.assertEqual((files['levelDataNs'], files['pairs']), (15, 3))
        for bad in ('{}', '[1]', '[1,2,1,1,2,0,0,1]', '[5,3,0,45,2,0,0,0]',
                    '[10,5,2,0,1,0,0,1]', '[10,5,2,0,1,0,1,0]', '[10,5,2,0,1,1,1,-1]'):
            with self.assertRaises(ValueError):
                read(lines + ['ROUTE_FILES ' + bad])
        snapshots = lines.copy()
        snapshots[2] += ' snapshots=7 snapshotNs=21'
        snapshots[3] += ' snapshots=15 snapshotNs=41'
        self.assertEqual(read(snapshots)['queue']['snapshotNs'], 20)
        self.assertEqual(read(snapshots)['queue']['snapshots'], 8)
        for suffix in ('', ' snapshots=6 snapshotNs=41', ' snapshots=7 snapshotNs=41',
                       ' snapshots=15 snapshotNs=122', ' snapshots=15 snapshotNs=20'):
            snapshots[3] = lines[3] + suffix
            with self.assertRaises(ValueError):
                read(snapshots)
        self.assertEqual(result['paletteReuses'], 42)
        self.assertEqual(result['warmupMs'], 480)
        self.assertEqual(result['startupSeconds'], 23.456)
        tracked = [s + ' serializeWaitNs=9 encodeWaitNs=3' if 'ROUTE_QUEUE' in s else s for s in lines]
        tracked[3] = tracked[3].replace('Ns=9', 'Ns=900')
        measured = read(tracked + ['ROUTE_WORK [121,40,3]'])['queue']
        self.assertEqual(measured['serializeWaitNs'], 891)
        self.assertEqual(measured['serializeNs'], 121)  # summed across worker tasks
        self.assertEqual(measured['partialDrainNs'], 40)
        assisted = tracked + ['ROUTE_WORK [121,40,3]']
        assisted[2] += ' assisted=1 assistNs=11'
        for suffix in ('', ' assisted=2', ' assisted=10 assistNs=14', ' assisted=1 assistNs=12',
                       ' assisted=2 assistNs=52', ' assisted=0 assistNs=0', ' assisted=2 assistNs=10'):
            assisted[3] = tracked[3] + suffix
            with self.assertRaises(ValueError):
                read(assisted)
        assisted[3] = tracked[3] + ' assisted=4 assistNs=48'
        self.assertEqual(read(assisted)['queue']['assisted'], 3)
        self.assertEqual(read(assisted)['queue']['assistNs'], 37)
        for values in ('[0,76,0]', '[0,1,43]', '[-1,0,0]', '[0,0]', '{}'):
            with self.assertRaises(ValueError):
                read(tracked + ['ROUTE_WORK ' + values])
        for broken in (lines[:1] + [lines[1].replace('95', '101')], lines[:3],
                       lines[:2] + lines[3:1:-1], ['ROUTE_EDITS ' + str(edits[:-1])],
                       ['ROUTE_EDITS ' + str(edits[::-1])], ['ROUTE_EDITS ' + str(edits).replace('6', '7')]):
            with self.assertRaises(ValueError):
                read(broken)
