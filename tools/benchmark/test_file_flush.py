import unittest

from file_flush import player_json_metrics


class PlayerJsonMetricsTests(unittest.TestCase):
    def setUp(self):
        self.commands = [[60, 40, 8, 3, 12, 0, 0] for _ in range(25)]
        self.rows = [[3, 10, 1, 1, 4, 8, int(i not in (0, 6, 12, 18)), 1] for i in range(25)]

    def test_warm_window(self):
        result = player_json_metrics(self.rows, self.commands, [100, 20, 40])
        self.assertEqual(sum(row[6] for row in result['jsonSamples'][5:]), 17)

    def test_missing_or_impossible_counters(self):
        for row in (None, [], [0]*8, [3, 10, -1, 1, 4, 8, 0, 1], [3, 10, 0, 1, 4, 80, 0, 1],
                    [3, 10, 2, 1, 4, 8, 0, 1], [3, 10, 1, 1, 4, 8, 1, 1]):
            self.rows[12] = row
            with self.assertRaises(ValueError):
                player_json_metrics(self.rows, self.commands, [100, 20, 40])
