# Paired compression tests on Windows NVMe

**Keep level 1 opt-in.** The shorter storage windows in the [ARM64 VM comparison](arm64-worker-matrix.md) used tmpfs. These local measurements use a different processor architecture, operating system, storage path and workload duration. They cannot isolate an effect from NVMe or establish a speedup on ARM64.

## Setup

On Windows x64, Temurin 25.0.3 ran the published v0.4.0-alpha server JAR with one JVM processor, a 512–2,150 MiB heap, one Moonrise worker and one I/O thread. Each JVM used a fresh copy of a synthetic flat world on a local NTFS volume backed by NVMe. The machine was shared with development and test processes. The operating system's file cache was active. The measured time includes the synchronous save command and scheduling delays. It does not measure physical device latency directly.

The [paired runner](benchmarking.md#compare-compression-under-sustained-saves) used three windows per run. Each window measured 120 ticks and 12 forced saves on 16 varied chunks. The same JVM ran all three windows, then stopped. A separate JVM reopened that world under default compression. All eight restarts verified 98,688 positions each. No players connected. MCProbe was the sole plugin. Native acceleration, flush signaling and JFR stage recording were off.

These short runs test the procedure. A sustained trial with 50 windows per JVM on a dedicated ARM64 system would be more informative for production. Keep the workload and storage mount consistent across all pairs.

## Results

Rows appear in execution order. Save time covers 36 saves. The p99 and maximum refer to the 360 measured ticks per run. The last two columns cover the 16 edited region slots after shutdown.

| Round | Compression | Save time (ms) | Tick p99 (ms) | Max tick (ms) | Ticks over 50 ms | Payload bytes | Sectors |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | DEFAULT | 2152.21 | 78.04 | 90.08 | 34 | 57,383 | 24 |
| 1 | FAST | 2066.96 | 82.42 | 84.73 | 25 | 66,038 | 24 |
| 2 | FAST | 3548.28 | 134.61 | 157.77 | 36 | 66,038 | 24 |
| 2 | DEFAULT | 3292.64 | 134.40 | 166.28 | 36 | 57,388 | 24 |
| 3 | DEFAULT | 3355.09 | 136.01 | 167.40 | 35 | 57,388 | 24 |
| 3 | FAST | 2414.23 | 87.49 | 112.37 | 34 | 66,038 | 24 |
| 4 | FAST | 2435.06 | 88.53 | 109.88 | 30 | 66,043 | 24 |
| 4 | DEFAULT | 2690.09 | 100.28 | 127.20 | 36 | 57,383 | 24 |

Only rounds 3 and 4 passed both timing conditions. In round 1 level 1 reduced total save time but increased tick p99 by 5.61%. In round 2 saves took 7.76% longer. The median of the within-pair changes was −6.72% for saves and −5.78% for tick p99. Two passes out of four fall short of the required three. Host activity varied during these runs, so these percentages are descriptive only.

Across the eight runs, all 288 measured saves completed. The median compressed payload across 16 edited slots grew from 57,385.5 to 66,038 bytes (15.1%). The slots used 24 sectors in every run. NTFS filesystem allocation was unavailable to the Python collector. No server defaults were changed.

## Offline storage estimate

Before the benchmark workload, four region files copied from the flat overworld contained 933 chunks. Recompressing those bytes produced 369,824 payload bytes at the default level and 383,784 at level 1. Both estimates used 933 sectors. In a separate synthetic boundary test, a 4,086-byte payload grew to 4,252 bytes at level 1, increasing its allocation from one sector to two. Other worlds can have very different sector costs.

## Recompute

[Round 1](results/windows-compression-round1.json) · [Round 2](results/windows-compression-round2.json) · [Round 3](results/windows-compression-round3.json) · [Round 4](results/windows-compression-round4.json)

```sh
python3 tools/benchmark/compression_summary.py docs/results/windows-compression-round*.json
```
