# Concurrent chunk reads and forced saves on ARM64

**Keep parallel world flushes opt-in.** The three mixed trials reduced ticks over 50 ms in every round. Across all runs the count fell 36.27% versus default ArmoraMC and 46.72% versus Purpur. The p99 of individual save commands increased 18.45% versus default ArmoraMC. Loading a chunk during a flush also took longer at p99. The first 120 ticks account for much of this trade-off.

[Reproduction steps](benchmarking.md#compare-concurrent-chunk-reads-and-forced-saves) · [Save-only comparison](arm64-world-flush.md) · [Validation record](validation.md)

## Full workload

Each column pools three fresh JVMs, 7,200 ticks, 720 forced saves and 1,440 async chunk reads. Each request targets a distinct pre-generated chunk with generation disabled. Each trial writes 3,840 distinct blocks across 16 other chunks. The only plugin is a dedicated MCProbe fixture. Both ArmoraMC modes leave the native engine OFF. Parallel adds only `-Darmoramc.parallelWorldFlush=true` to the default measured command line.

| Metric | Purpur #2662 | ArmoraMC default | ArmoraMC parallel |
|---|---:|---:|---:|
| Effective TPS including callback drain | 19.848 | 19.868 | 19.925 |
| Ticks over 50 ms | 122 | 102 | 65 |
| Of those, ticks with forced saves | 118 | 97 | 60 |
| Tick p99 (ms) | 53.76 | 53.01 | 48.71 |
| Worst tick (ms) | 994.66 | 1,333.75 | 939.19 |
| Total save time (s) | 31.019 | 30.008 | 26.343 |
| Save p99 (ms) | 93.92 | 67.60 | 80.07 |
| Read p99 between saves (ms) | 100.37 | 100.40 | 100.72 |
| Read p99 with a save (ms) | 102.84 | 95.91 | 102.02 |
| Longest queue wait per save, p99 (ms) | 10.67 | 10.13 | 18.04 |
| Longest worker task per save, p99 (ms) | 15.90 | 12.62 | 33.04 |
| JVM CPU (s) | 58.76 | 57.50 | 57.52 |
| Peak sampled heap (MiB) | 423.14 | 422.50 | 424.03 |
| Process RSS high water (MiB) | 807.07 | 811.71 | 813.24 |
| Linux write bytes (MiB) | 527.51 | 527.64 | 527.86 |

Each arm submitted 9,468 observed saved-data tasks within measured commands. The agent recorded every such task completing by command return. Parallel reduced total command time by 12.21% versus default despite longer worker waits. The maximum number of outstanding read requests was two. The last callback arrived at most 0.15 ms after the measured tick window. Callback times include main-thread scheduling. Linux reported 24 KiB of storage reads per arm and zero cancelled writes. Most reads hit cached files. These counters cannot establish physical device throughput.

## Trials in execution order

| Trial | Ticks over 50 ms | Tick p99 (ms) | Worst tick (ms) | Total saves (s) | Concurrent read p99 (ms) | Task queue p99 (ms) |
|---|---:|---:|---:|---:|---:|---:|
| [Purpur 1](results/arm64-mixed/purpur1.json) | 40 | 53.85 | 994.66 | 10.152 | 105.68 | 5.12 |
| [Default 1](results/arm64-mixed/default1.json) | 34 | 52.90 | 652.76 | 10.024 | 95.84 | 6.01 |
| [Parallel 1](results/arm64-mixed/parallel1.json) | 25 | 50.36 | 514.54 | 9.036 | 95.68 | 9.73 |
| [Parallel 2](results/arm64-mixed/parallel2.json) | 17 | 46.48 | 555.30 | 8.276 | 105.88 | 9.70 |
| [Purpur 2](results/arm64-mixed/purpur2.json) | 33 | 51.72 | 970.06 | 10.286 | 102.14 | 5.15 |
| [Default 2](results/arm64-mixed/default2.json) | 32 | 53.35 | 1,333.75 | 9.980 | 74.58 | 5.10 |
| [Default 3](results/arm64-mixed/default3.json) | 36 | 52.98 | 558.29 | 10.004 | 111.90 | 5.42 |
| [Parallel 3](results/arm64-mixed/parallel3.json) | 23 | 49.45 | 939.19 | 9.032 | 102.02 | 10.52 |
| [Purpur 3](results/arm64-mixed/purpur3.json) | 49 | 56.50 | 979.64 | 10.581 | 102.84 | 6.25 |

## First edit and later ticks

The worst tick in all nine runs was the first measured edit. The first read came on tick five and the first measured flush on tick ten. Separate diagnostic JVMs found `CraftBlockData.<clinit>` in 78 of 81 [ArmoraMC edit samples](results/arm64-mixed/armoraEdit.json) and 66 of 67 [Purpur edit samples](results/arm64-mixed/purpurEdit.json). The cache reload appeared in 57 and 45 samples respectively. This points to first-use initialization. Sampling includes only stacks inside the probe edit method and provides no attribution for the earlier ticket experiment's 554 ms stall.

After reviewing the pilots we added a secondary view excluding each run's first 120 ticks. Across the remaining 6,840 ticks per mode, **every over-budget tick included a forced save**. The concurrent read p99 and save p99 regressions reversed. The longer queue waits persisted.

| Later ticks | Purpur | Default | Parallel |
|---|---:|---:|---:|
| Ticks over 50 ms | 82 | 62 | 28 |
| Tick p99 (ms) | 50.81 | 49.32 | 45.25 |
| Worst tick (ms) | 129.97 | 94.34 | 93.83 |
| Save p99 (ms) | 61.47 | 60.33 | 53.82 |
| Read p99 with a save (ms) | 100.31 | 65.90 | 59.24 |
| Longest queue wait per save, p99 (ms) | 11.29 | 9.11 | 17.76 |

## Checks and limits

The shared AArch64 KVM guest used ext4, OpenJDK 25.0.5.1, one CPU of quota, one Moonrise worker, idle CPU and I/O priority, a private loopback namespace, a 512–2,150 MiB heap and no swap. When host headroom declined, the initial series stopped after two 6 GB pilots. We excluded both and restarted all nine trials at a 3 GB cap. Peak cgroup usage was 1,129,275,392 bytes, with zero OOM kills.

All 4,320 asynchronous reads returned the expected markers. The three world events followed the same order on 2,160 commands. All nine fresh JVMs recovered the 3,840 edits and three world data markers from each pre-shutdown capture with the experiment disabled. The short synthetic sessions do not measure live players, other plugins, physical ARM64 storage, long-term stability or saturation throughput.
