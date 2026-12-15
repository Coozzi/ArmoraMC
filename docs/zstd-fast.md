# MCA codecs with Btrfs Zstd level −1

**Uncompressed MCA slots on Btrfs were the most consistent candidate in this test.** The filesystem stored fewer data bytes, but the world files grew. A copy on another filesystem can lose that space saving. Keep the server defaults until representative ARM64 testing and verification with backup tools and world editors.

[Reproduce the codec trials](benchmarking.md#rotate-mca-codecs-under-fast-zstd) · [Incremental save procedure](benchmarking.md#measure-incremental-saves-before-a-checkpoint) · [Earlier mounted results](mounted-storage.md)

## Three rounds, nine timing JVMs

Each round used all three MCA codecs. Each codec occupied each run position once. All trials used the v0.4.0-alpha runtime, the same flat seed and MCProbe, a new 512 MiB Btrfs loop image on WSL2 virtual ext4 storage, and `compress=zstd:-1`. Only the world directory was on Btrfs. Temurin 25.0.3+9 on x64 used one JVM processor, one Moonrise worker and one I/O thread. The group memory limit was 6 GB with swap disabled. The network was loopback only. No players connected. Native acceleration, the Java fast DEFLATE option, JFR and flush signaling stayed off.

Each JVM edited 16 varied chunks over 360 ticks and issued 36 blocking `save-all flush` commands. All nine JVMs reported 36 ticks over 50 ms. The table shows medians over three JVMs except for the worst tick. The two percentage columns use the median of changes relative to DEFLATE **within each round**.

| Codec | Save total (ms) | Save change | Tick p99 (ms) | p99 change | Worst tick (ms) | Data (KiB) | Pairs passed |
|---|---:|---:|---:|---:|---:|---:|---:|
| DEFLATE | 3,590.48 | — | 114.11 | — | 155.40 | 2,132 | — |
| LZ4 | 3,300.06 | −9.00% | 108.16 | −2.99% | 240.70 | 2,032 | 2/3 |
| None | 3,306.49 | −8.22% | 107.94 | −5.15% | 147.04 | 1,076 | 3/3 |

A passing pair requires faster saves and no more than 2% higher tick p99. LZ4 had the shortest median total but a 240.70 ms tick in round 1. With uncompressed slots, Btrfs data allocation was 49.5% lower than DEFLATE while median logical world size rose from 12,040,818 to 15,080,051 bytes (+25.2%). These totals include the unchanged part of the synthetic seed. They exclude Btrfs metadata. The small sample and shared host limit how far the percentages generalize.

Recalculate in Bash using the original execution order. The summary checks hashes, durations, order, codec and restart counts. The nine JSON reports contain the original samples and hashes.

```bash
python3 tools/benchmark/mounted_summary.py --codec-rounds \
  docs/results/zstd-fast/{d1,l1,n1,l2,n2,d2,n3,d3,l3}.json
```

## Incremental saves before a checkpoint

In a separate [control](results/zstd-fast/control.json) and [spread](results/zstd-fast/spread.json) pair, the updated probe edited the world nine ticks before each of 36 blocking saves. Both runs used DEFLATE with Zstd level −1. Paper's built-in incremental saver had time to work between edits and the checkpoint. The test kept the command on the server thread and waited for completion. The [procedure](benchmarking.md#measure-incremental-saves-before-a-checkpoint) describes the changed workload and test-only settings.

| Interval and cap (ticks, chunks per tick) | Save total (ms) | Tick p99 (ms) | Longest tick (ms) | JVM CPU (ms) | Eligible before / during commands |
|---|---:|---:|---:|---:|---:|
| Control (6,000, 24) | 2,957.81 | 99.63 | 136.57 | 4,400 | 0 / 7,776 |
| Spread (5, 4) | 2,537.95 | 89.32 | 210.02 | 5,030 | 8,617 / 269 |

The spread run spent 14.19% less time inside the save commands and had 10.34% lower p99. JVM CPU time rose 14.32% and the longest tick reached 210.02 ms. The counters track eligible palette repacks globally, including work on other chunks. They omit time outside the two sampling intervals. The overall count increased from 7,788 to 8,952. More frequent saves can create additional work. A single pair cannot establish a stable improvement and the test settings remain disabled outside the fixture.

Every timing world reopened under default settings and verified 98,688 positions. For the checkpoint pair, each region captured after the last flush and before shutdown also passed all 98,688 checks in an untouched copy of the seed. An initial control attempt was discarded because the checker expected an open region to have end-of-sector padding. The corrected checker verifies occupied slot boundaries and complete payloads without adding padding. All eleven reported images passed read-only Btrfs checks after unmount. These checks cover clean restarts and replay of the captured region. Power failure and live player traffic were not tested.

```bash
python3 tools/benchmark/mounted_summary.py --checkpoints docs/results/zstd-fast/{control,spread}.json
```

The [adaptive autosave experiment](adaptive-autosave.md) keeps the spread interval and configured cap constant while varying the scheduling policy.
