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

    def test_incomplete_or_reordered(self):
        for lines in (self.lines[1:], self.lines[:2][::-1] + self.lines[2:],
                      self.lines + ['Saved the game'], self.lines + ['Failed to save chunk'],
                      self.lines[:-1] + ['ROUTE_DONE 3 90 1000 60 4000'],
                      self.lines[:-1] + ['ROUTE_DONE 2 101 1000 60 4000']):
            with self.assertRaises(ValueError):
                player_route.parse(lines)
