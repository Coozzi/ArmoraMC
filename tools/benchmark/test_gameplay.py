import copy
import tempfile
import unittest
from pathlib import Path

import gameplay
import slow_ticks
import gameplay_summary as summary
from client import Client


def made_up(name, slow=0, mean=20.0, ahead=6, **changes):
    """A run of 1,200 ticks where `slow` ticks take 60 ms and the others `mean` ms."""
    ns = [60_000_000] * slow + [int(mean * 1e6)] * (1200 - slow)
    result = dict(ns=ns, intervalNs=[50_000_000] * 1200, ahead=[ahead] * 60, population=[[900, 300, 70]] * 60, gcMs=100, chunks=500,
                  teleports=0, flown=1.0, badLines=[], threadCpuMs={'Server thread': [mean * 1200, 1], 'Paper Common Worker #N': [40000, 1]})
    result.update(name=name, flags=[], sha256=name * 8, **changes)
    result['summary'] = gameplay.summary(result)
    return result


def report(*runs):
    return dict(settings=dict(residents=7, explorers=3, warmup=90, seconds=60, view=8, heap='2G'), probe='p', runs=list(runs))


class GameplayTests(unittest.TestCase):
    def test_summary_counts_slow_ticks(self):
        row = made_up('a', slow=24)['summary']
        self.assertEqual((row['over50'], row['p50'], row['p99'], row['tps']), (24, 20.0, 60.0, 20.0))

    def test_replies_are_matched_to_their_questions(self):
        client = Client.__new__(Client)
        packets = iter([(4, b'\x02'), (4, b'\x01'), (4, b'\x04')])
        client.route, client.asked, client.waiting, client.replies, sent = False, 0, {}, [], []
        client.send = lambda packet, data: sent.append((packet, data))
        for _ in range(5):
            client.ask()
        client.read = lambda: next(packets, None) or (_ for _ in ()).throw(EOFError())
        client.listen()
        # An answer covers all questions up to its number, and a late one covers nothing.
        self.assertEqual((len(client.replies), list(client.waiting)), (4, [5]))
        self.assertEqual({len(data) for _, data in sent}, {11})

    def test_summary_of_reply_times(self):
        row = gameplay.summary(made_up('a', replyMs=[10.0] * 98 + [90.0] * 2))
        self.assertEqual((row['replyMean'], row['replyP99']), (11.6, 90.0))
        self.assertIsNone(made_up('a')['summary']['replyMean'])

    def test_pauses_come_from_the_collector_log(self):
        log = ('[2.5s] GC(0) Pause Young (Normal) (G1 Evacuation Pause) 627M->167M(1024M) 21.532ms\n[3.0s] GC(1) Concurrent Mark Cycle 99.1ms\n'
               '[9.25s] GC(2) Pause Full (G1 Compaction Pause) 1500M->900M(1536M) 667.102ms\n[9.3s] GC(3) Garbage Collection (Warmup) 160M(10%)\n')
        self.assertEqual(gameplay.pauses(log), [[2.5, 21.532, 'Young (Normal) (G1 Evacuation Pause) 627M->167M(1024M)'],
                                                [9.25, 667.102, 'Full (G1 Compaction Pause) 1500M->900M(1536M)']])

    def test_rewind_finds_the_step_near_the_position(self):
        path = lambda n: (n * 0.5, 100.0, 0.0)
        self.assertEqual(gameplay.rewind(path, 400, (150.1, 100.0, 0.0)), 300)

    def test_kernel_thread_times_add_up_by_name(self):
        with tempfile.TemporaryDirectory() as proc:
            for tid, name, times in ((1, 'Server thread', '5000000 2000000 7'), (2, 'GC Thread#0', '1000000 0 1'), (3, 'GC Thread#1', '3000000 500000 1')):
                task = Path(proc, '9/task', str(tid))
                task.mkdir(parents=True)
                (task / 'comm').write_text(name + '\n')
                (task / 'schedstat').write_text(times + '\n')
            first = gameplay.kernel_threads(9, Path(proc))
            self.assertEqual(first, {'Server thread': [5.0, 2.0], 'GC Thread#N': [4.0, 0.5]})
            (Path(proc) / '9/task/1/schedstat').write_text('9000000 2500000 8\n')
            self.assertEqual(gameplay.spent(first, gameplay.kernel_threads(9, Path(proc))), {'Server thread': [4.0, 0.5]})
            self.assertIsNone(gameplay.kernel_threads(10, Path(proc)))
            # The process total also holds the threads that have ended. The name in brackets may contain anything.
            (Path(proc) / '9/stat').write_text('9 (a ) b) S 1 9 9 0 -1 4194560 1 0 0 0 250 50 0 0 20 0 40 0 1 1 1\n')
            self.assertEqual(gameplay.kernel_threads(9, Path(proc), hertz=100)[gameplay.TOTAL], [3000.0, 0])
        self.assertIsNone(gameplay.spent(None, first))

    def test_load_of_the_computer(self):
        with tempfile.TemporaryDirectory() as folder:
            proc, groups = Path(folder, 'proc'), Path(folder, 'groups')
            (proc / 'self').mkdir(parents=True)
            self.assertIsNone(gameplay.host_load(proc, groups))
            (proc / 'self/cgroup').write_text('0::/a.slice/b.service\n')
            (proc / 'stat').write_text('cpu  10 20 30 4000 500 6 7 8 90 9\ncpu0 1 1 1 1 1 1 1 1 1 1\n')
            self.assertIsNone(gameplay.host_load(proc, groups))
            (groups / 'a.slice/b.service').mkdir(parents=True)
            (groups / 'a.slice/b.service/cpu.stat').write_text('usage_usec 123456\nuser_usec 1\n')
            # Idle time and waiting for a disk do not count. Time for guests is a part of the first two numbers.
            self.assertEqual(gameplay.host_load(proc, groups, hertz=100)[1:], [810, 123])

    def test_causes_of_slow_ticks(self):
        load = [[1000 + 50 * i, 1000 + 150 * i, 500 + 50 * i] for i in range(10)]
        self.assertEqual(slow_ticks.around(load, 1100, 1200), (2, 1))
        self.assertIsNone(slow_ticks.around([], 1100, 1200))
        run = dict(ns=[5e6, 100e6, 60e6, 70e6, 80e6], ranNs=[4e6, 8e6, 55e6, 10e6, 5e6], waitedNs=[0, 85e6, 1e6, 2e6, 4e6], hostLoad=load,
                   slow=[dict(tick=n + 1, gcMs=gc, endMs=1200) for n, gc in ((1, 0), (2, 0), (3, 50), (4, 0))])
        self.assertEqual([slow_ticks.cause(t) for t in slow_ticks.slow(run, 50)], ['waited for a CPU', 'work', 'collector', 'blocked'])


class VerdictTests(unittest.TestCase):
    def setUp(self):
        self.pairs = [made_up('a', slow=20, mean=22), made_up('b', slow=10, mean=20),
                      made_up('b', slow=12, mean=20), made_up('a', slow=24, mean=22)] * 2

    def judge(self, limits, runs=None):
        return summary.judge(summary.pairs([report(*(runs or self.pairs))], 'a', 'b'), limits)

    def test_pass_and_fail(self):
        self.assertEqual(self.judge(['mean<=-1', 'over50<=-10%', 'aheadMean>=-0.3']), [])
        self.assertEqual(self.judge(['mean<=-3']), ['mean -2.33, limit <=-3'])
        self.assertEqual(self.judge(['over50<=-60%']), ['over50 -50.0%, limit <=-60%'])

    def test_order_inside_a_pair_does_not_matter(self):
        rows = summary.pairs([report(*self.pairs)], 'a', 'b')
        self.assertEqual([(x['over50'], y['over50']) for x, y in rows], [(20, 10), (24, 12)] * 2)

    def test_several_reports_add_up(self):
        self.assertEqual(len(summary.pairs([report(*self.pairs[:2]), report(*self.pairs[2:])], 'a', 'b')), 4)

    def reject(self, text, change):
        runs = copy.deepcopy(self.pairs)
        runs = change(runs) or runs
        with self.assertRaisesRegex(ValueError, text):
            summary.pairs([report(*runs)], 'a', 'b')

    def test_reject_runs_that_prove_nothing(self):
        self.reject('missing', lambda runs: runs[:3])
        self.reject('same arm', lambda runs: [runs[0], runs[3], runs[1], runs[2]])
        self.reject('nothing to compare', lambda runs: [dict(r, sha256='x') for r in runs])
        self.reject('throttled', lambda runs: runs[1].update(throttled=0.4))
        self.reject('log', lambda runs: runs[1].update(badLines=['[x ERROR]: Could not save']))
        self.reject('another JAR', lambda runs: runs[2].update(sha256='other'))
        self.reject('other flags', lambda runs: runs[2].update(flags=['-XX:+UseZGC']))
        self.reject('flown', lambda runs: runs[2].update(flown=0.7))
        self.reject('ticks', lambda runs: runs[2].update(ns=runs[2]['ns'][:900]))

    def test_reject_a_report_that_ended_early(self):
        # The third pair of the plan crashed, so the runs that are there look complete.
        cut = dict(report(*self.pairs), planned=['a', 'b', 'b', 'a'] * 2 + ['a', 'b'])
        with self.assertRaisesRegex(ValueError, '4 runs of a instead of 5'):
            summary.pairs([cut], 'a', 'b')
        other = dict(report(*self.pairs), planned=['a', 'b', 'b', 'a'] * 2 + ['c'])
        self.assertEqual(len(summary.pairs([other], 'a', 'b')), 4, 'c is not compared')

    def test_reject_reports_with_other_settings(self):
        other = report(*self.pairs[2:])
        other['settings']['view'] = 10
        with self.assertRaisesRegex(ValueError, 'settings'):
            summary.pairs([report(*self.pairs[:2]), other], 'a', 'b')

    def test_peak_memory_counts_when_every_run_has_it(self):
        self.assertNotIn('peakRssMiB', summary.pairs([report(*self.pairs)], 'a', 'b')[0][0])
        for run in self.pairs:
            run['peakRssMiB'] = 2000 if run['name'] == 'a' else 2300
        self.assertEqual(self.judge(['peakRssMiB<=10%']), ['peakRssMiB +15.0%, limit <=10%'])
        self.pairs[1] = dict(self.pairs[1], peakRssMiB=None)
        with self.assertRaisesRegex(ValueError, 'unknown limit'):
            self.judge(['peakRssMiB<=10%'])

    def test_kernel_times_count_per_tick(self):
        for run in self.pairs:
            run['kernelThreadMs'] = {'Server thread': [24000.0, 1200.0 if run['name'] == 'a' else 2400.0], 'C2 CompilerThre': [12000.0, 0.0]}
        rows = summary.pairs([report(*self.pairs)], 'a', 'b')
        self.assertEqual((rows[0][0]['processCpuPerTick'], rows[0][0]['mainWaitPerTick'], rows[0][1]['mainWaitPerTick']), (30, 1, 2))
        for run in self.pairs:
            run['kernelThreadMs'][gameplay.TOTAL] = [42000.0, 0]
        self.assertEqual(summary.pairs([report(*self.pairs)], 'a', 'b')[0][0]['processCpuPerTick'], 35)

    def test_monsters_and_time_between_ticks_count(self):
        for run in self.pairs:
            if run['name'] == 'b':
                run.update(population=[[900, 300, 50]] * 60, intervalNs=[50_000_000] * 1199 + [400_000_000])
        found = self.judge(['entities>=-5%', 'monsters>=-10%', 'intervalMax<=+50'])
        self.assertEqual(found, ['monsters -28.6%, limit >=-10%', 'intervalMax +350.00, limit <=+50'])

    def test_known_log_lines_are_no_fault(self):
        self.pairs[0]['badLines'] = ['[14:36:32 ERROR]: [oshi.software] Did not JNA classes.', 'Caused by: java.lang.Error: jna.tmp']
        rows = summary.pairs([report(*self.pairs)], 'a', 'b', ['oshi', r'jna\.tmp'])
        self.assertEqual(len(rows), 4)
        with self.assertRaisesRegex(ValueError, 'log: Caused'):
            summary.pairs([report(*self.pairs)], 'a', 'b', ['oshi'])

    def test_same_jar_with_other_flags_is_another_server(self):
        for run in self.pairs:
            run.update(sha256='x', flags=['-Da=true'] if run['name'] == 'b' else [])
        self.assertEqual(self.judge(['mean<=-1']), [])

    def test_a_judgement_needs_enough_pairs(self):
        with self.assertRaisesRegex(ValueError, '3 pairs'):
            self.judge(['mean<=-1'], self.pairs[:6])

    def test_a_rise_from_zero_breaks_a_percent_limit(self):
        runs = [made_up('a'), made_up('b', slow=1)] * 4
        self.assertEqual(self.judge(['over50<=15%'], runs), ['over50 +inf%, limit <=15%'])
        self.assertEqual(self.judge(['over50<=15%'], [made_up('a'), made_up('b')] * 4), [])

    def test_a_gain_must_show_in_most_pairs(self):
        few = [made_up('a', slow=90), made_up('b', slow=0)] * 2 + [made_up('a', slow=10), made_up('b', slow=20)] * 2
        self.assertEqual(self.judge(['over50<=-20%'], few), ['over50 lower in only 2 of 4 pairs'])
        self.assertEqual(self.judge(['over50<=15%'], few), [], 'no harm needs no majority')
        far = [made_up('a', ahead=2), made_up('b', ahead=6)] * 2 + [made_up('a', ahead=6), made_up('b', ahead=5.9)] * 2
        self.assertEqual(self.judge(['aheadMean>=1'], far), ['aheadMean higher in only 2 of 4 pairs'])

    def test_reject_unknown_limit(self):
        for limit in ('mean', 'nothing<=1', 'mean<1'):
            with self.assertRaises(ValueError):
                self.judge([limit])


if __name__ == '__main__':
    unittest.main()
