"""Terrain report tests, including controls, load recovery and flush timing."""
from copy import deepcopy
import json
from pathlib import Path
import unittest
from unittest.mock import Mock

import terrain
import terrain_summary


class TerrainTests(unittest.TestCase):
    def sample(self, name):
        enabled = name.startswith('reuse')
        result = dict(schema=terrain.SCHEMA, name=name, capturedBytes=12000,
                      sha256={key: 'a'*64 for key in ('probe', 'server', 'seed')})
        for phase in ('generate', 'load'):
            lines = ['TERRAIN_LATENCY ' + json.dumps([18]*96),
                     'TERRAIN_TICKS ' + json.dumps([10]*100),
                     'TERRAIN_TICKS ' + json.dumps([50_000_000]*91 + [60_000_000]),
                     'Saved the game',
                     'TERRAIN_DONE ' + str(phase == 'generate').lower() + ' ' + str(enabled).lower()
                     + ' 9600000000 20000 512 59000000 ' + ('3 4' if enabled else '0 0') + ' c0de']
            row = terrain.parse(lines, phase, enabled)
            row.update(rssBytes=4096, io={k: 0 for k in ('rchar', 'wchar', 'read_bytes',
                                                        'write_bytes', 'cancelled_write_bytes')})
            result[phase] = row
        return result

    def test_aggregate_includes_final_flush(self):
        reports = [self.sample(n) for n in terrain.ORDER]
        summary = terrain_summary.summarize(reports)
        self.assertFalse(summary['automaticEnable'])
        load = summary['load']['pooled']['reuse']
        self.assertEqual((load['ticks'], load['over50'], load['decodeHits']), (576, 3, 9))
        self.assertEqual(load['maxTickMs'], 60)
        self.assertEqual(load['tps'], 20)
        self.assertRaises(ValueError, terrain_summary.summarize, reports[::-1])
        reports[1]['sha256']['probe'] = 'b'*64
        self.assertRaises(ValueError, terrain_summary.summarize, reports)

    def test_reject_mismatches_and_missing_work(self):
        report = self.sample('reuse1')
        for key, value in [('fingerprint', 'bad'), ('decodeHits', 0), ('tickNs', [0]*192),
                           ('chunkNs', [5]*95), ('flushNs', 60_000_001)]:
            with self.subTest(key=key):
                bad = deepcopy(report)
                bad['load'][key] = value
                self.assertRaises(ValueError, terrain.validate, bad)
        report['name'] = 'base1'
        self.assertRaises(ValueError, terrain.validate, report)

    def test_loopback_properties(self):
        properties = terrain.properties().splitlines()
        self.assertIn('server-ip=127.0.0.1', properties)
        self.assertIn('level-type=minecraft:normal', properties)
        self.assertFalse(any(s.startswith('generator-settings=') for s in properties))

    def test_only_recognized_watchdog_frame_can_continue(self):
        server = Mock()
        server.all_lines = ['The server has not responded for 10 seconds!',
                            'SaveAllCommand.saveAll(SaveAllCommand.java:27)',
                            '  MCProbe.jar//org.mcserver.test.TerrainProbe$1.run(TerrainProbe.java:120)']
        server.wait.side_effect = [RuntimeError('frame'), 'TERRAIN_DONE ']
        terrain.wait(server, 'TERRAIN_DONE ', 30)
        self.assertEqual(server.wait.call_count, 2)
        server.all_lines = ['MCProbe generated an exception']
        server.wait.side_effect = RuntimeError('plugin')
        self.assertRaises(RuntimeError, terrain.wait, server, 'TERRAIN_DONE ', 30)

    def test_recorded_pairs_retain_watchdog_stalls(self):
        root = Path(__file__).resolve().parents[2] / 'docs/results/arm64-section-nbt'
        reports = [json.loads((root / (name + '.json')).read_bytes()) for name in terrain.ORDER]
        summary = terrain_summary.summarize(reports)
        for row in summary['load']['pooled'].values():
            self.assertEqual(row['watchdog'], 3)
            self.assertGreater(row['meanFlushMs'], 10_000)
            self.assertEqual(row['over50'], row['preFlushOver50'] + 3)
        self.assertEqual(summary['load']['pairsLower']['chunkP99Ms'], 3)
        self.assertEqual(summary['generate']['pairsLower']['chunkP99Ms'], 0)
        reports[-1]['load']['fingerprint'] = reports[-1]['generate']['fingerprint'] = 'deadbeef'
        self.assertRaises(ValueError, terrain_summary.summarize, reports)
