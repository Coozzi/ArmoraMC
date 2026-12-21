# Player and world metadata writes during forced saves

**Keep both options disabled by default.** The median first command was 325.30 ms with the control, 373.17 ms with staging and 339.37 ms with both options. The shorter foreground level.dat interval did not translate into a shorter global save once publication was included. Comparing Both with Stage, region sync time fell in two of three rounds. The difference between the medians was only 0.40 ms. All nine command ticks exceeded 50 ms.

The machine showed large run-to-run variation. Both2 recorded a 794 ms tick and Base1 alone accounted for eight over-budget post-save ticks. Each trial took 198 snapshots, serialized and encoded 198 chunks, and forced 15 open channels. Stage1 delivered 88 chunks to the client and the other runs delivered 72. All 1,152 block position checks and all nine pairs of pre-disconnect NBT checks passed. No trials were discarded.

## Scope

Patch 0047 adds two independent, default-off options. This experiment measures the second on top of the first. It leaves chunk serialization, compression format, ordinary autosaves and shutdown unchanged.

- **Base** uses the [compact NBT control](windows-compact-nbt.md) and file counters.
- **Stage** adds `-Darmoramc.stageFileFlush=true`. The server encodes player and level NBT to a private GZIP payload on the main thread. One temporary file at a time is written on the existing dimension data pool with synchronous writes. The main thread saves stats and advancements during the player write and processes global saved data during the level write. It joins the write and runs the existing backup and replacement routine before moving to the next player or firing world save events. This changes the visibility of player files during stats and advancement saving. Oversized compressed payloads (over 256 KiB) and executor rejection use the original synchronous writer. A failed temporary write cannot publish a replacement. Worker errors propagate at the join.
- **Both** adds `-Darmoramc.parallelRegionForce=true`. For a cache with multiple open files the main thread holds the cache lock and synchronizes alternate files on one virtual thread. Both lanes call the original `force(true)` per channel. The main thread waits for the second lane even on error. A failed sync does not skip the remaining channels. Existing outer error handling still applies.

[FileFlushChecks](../integration-tests/native/FileFlushChecks.java) exercises all eight combinations of the two options and tracking. It covers ownership, rejection, oversize fallback, error propagation, exceptional scope exit and completion of both lanes. The tests do not simulate a power loss.

The [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed all three permission, reconnect and restart stages on the same binary with both file options enabled and native mode OFF.

## Trials in execution order

| Trial | Player pass ms | Global ms | Join + replace ms | Region sync ms | Channels | Paired caches | Command ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/windows-file-flush/base1.json) | 117.76 | 12.73 | 0.00 | 9.39 | 15 | 0 | 325.30 | 10 |
| [stage1](results/windows-file-flush/stage1.json) | 184.46 | 14.23 | 17.56 | 10.34 | 15 | 0 | 448.34 | 2 |
| [both1](results/windows-file-flush/both1.json) | 96.91 | 13.55 | 13.12 | 11.79 | 15 | 3 | 339.37 | 3 |
| [stage2](results/windows-file-flush/stage2.json) | 102.42 | 23.01 | 26.09 | 11.77 | 15 | 0 | 373.17 | 3 |
| [both2](results/windows-file-flush/both2.json) | 205.15 | 15.35 | 16.83 | 9.94 | 15 | 3 | 766.69 | 5 |
| [base2](results/windows-file-flush/base2.json) | 55.05 | 6.83 | 0.00 | 6.94 | 15 | 0 | 266.81 | 1 |
| [both3](results/windows-file-flush/both3.json) | 30.24 | 6.01 | 7.13 | 5.98 | 15 | 3 | 137.29 | 1 |
| [base3](results/windows-file-flush/base3.json) | 218.60 | 16.15 | 0.00 | 8.88 | 15 | 0 | 523.55 | 1 |
| [stage3](results/windows-file-flush/stage3.json) | 117.01 | 13.31 | 14.51 | 9.82 | 15 | 0 | 334.91 | 1 |

| Metric | Base | Stage | Both |
|---|---:|---:|---:|
| Player pass including stats and advancements, ms | 117.76 | 117.01 | 96.91 |
| Player NBT foreground work, ms | 55.22 | 48.53 | 33.97 |
| Global save including level.dat, ms | 12.73 | 14.23 | 13.55 |
| Level NBT foreground work, ms | 11.67 | 3.19 | 3.05 |
| Staged joins and replacements, ms | 0.00 | 17.56 | 13.12 |
| Per-world saved-data wait, ms | 29.33 | 52.57 | 45.54 |
| Region channel syncs, ms | 8.88 | 10.34 | 9.94 |
| Chunk phase including region syncs, ms | 168.71 | 151.44 | 159.15 |
| Mean serialization queue age, ms | 40.86 | 30.62 | 36.08 |
| Blocking command, ms | 325.30 | 373.17 | 339.37 |
| Chunks per command second | 608.7 | 530.6 | 583.4 |
| Route TPS | 19.666 | 19.687 | 19.769 |
| Tick p99, ms | 52.23 | 33.50 | 38.81 |
| Worst tick, ms | 550.73 | 484.35 | 794.13 |
| Ticks >50 ms | 12/1153 | 6/1139 | 9/1144 |
| Post-save p99, ms | 57.04 | 48.68 | 60.02 |
| Worst post-save tick, ms | 127.38 | 57.12 | 111.26 |
| Post-save ticks >50 ms | 8/360 | 2/360 | 6/360 |
| JVM CPU, s | 12.91 | 14.33 | 13.66 |
| Main thread allocation, MiB | 8.440 | 8.501 | 8.562 |
| JVM allocation, MiB | 20.122 | 20.122 | 20.120 |
| Sampled peak heap, MiB | 478.55 | 482.97 | 480.09 |
| End RSS, MiB | 152.40 | 399.82 | 218.68 |
| Process read, MiB | 0.033 | 0.028 | 0.035 |
| Process write, MiB | 8.940 | 9.745 | 9.383 |

Durations and resources are three-run medians. Tick percentiles use pooled nearest rank, counts and worst ticks cover all runs per arm, and TPS divides total ticks by total elapsed time. Foreground NBT timings include synchronous I/O in Base and stop at submission in Stage and Both. Compare the full player pass and global save for end-to-end costs. Join and replacement times are already in those totals. Region time includes both lanes and their join, inside the chunk phase. Allocations cover the command and process I/O covers the route including buffered operations.

## Repeated forced saves

The [repeated save probe](../integration-tests/files/FileFlushProbe.java) ran once per arm in separate fresh worlds in Stage, Base, Both order. The [runner](../tools/benchmark/file_flush.py) uses the same JVM flags as the route. It changes a block and the connected player's XP level every ten ticks and dispatches a blocking save. Each trial excludes five warmups and records 20 commands over 200 ticks. Before disconnect it checks both GZIP streams for the current and previous level metadata and verifies XP levels 25 and 24 in the player file and backup. This is a short stress test rather than a representative autosave cadence.

| Run | Player median ms | Global median ms | Region sync median ms | Command median ms | Tick p99 ms | Worst tick ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| [base](results/windows-file-flush/warm-base.json) | 26.57 | 12.74 | 5.36 | 95.60 | 191.18 | 254.50 | 21 |
| [stage](results/windows-file-flush/warm-stage.json) | 17.73 | 11.19 | 5.42 | 91.18 | 122.04 | 332.27 | 20 |
| [both](results/windows-file-flush/warm-both.json) | 31.16 | 17.00 | 6.23 | 137.79 | 212.51 | 265.15 | 21 |

Raw sample columns are command, player pass, global save, region sync and chunk phase in nanoseconds, followed by staged file count and paired cache count. Build the plugin against the patched server classpath with the [plugin descriptor](../integration-tests/files/plugin.yml) at the JAR root and run `python tools/benchmark/file_flush.py SERVER CACHE PROBE OUTPUT --accept-eula` with the settings below. The first five command rows are retained. Each arm has only one JVM for this supplementary workload. Resource counters in the main table apply to the connected route only.

Staging alone reduced median player pass time by 33.3% and the full command by 4.6% in this window, but its worst tick was longer than Base. Pairing region forces produced a longer median command than either other mode. All 60 measured commands took more than 50 ms. The repeated result and the first-command result disagree on the benefit of staging. Retain the synchronous defaults.

## Reproduction

Use a fresh disposable loopback world per [connected route](player-route.md#workload) with Temurin 25.0.3 on Windows x64, one Moonrise worker, below-normal launcher priority and native mode OFF. The route captures two identical reads of the region, level.dat and the fixture player's data before disconnect or shutdown. Run TerrainRecovery in route mode on the region and [FileRecovery](../integration-tests/terrain/FileRecovery.java) with the captured level and player files in that order. Raw player data stays out of the repository. Change only the last two properties between arms.

```text
-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true
-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true
-Darmoramc.trackFlushWork=true -Darmoramc.trackFlushAllocations=true -Darmoramc.trackFileFlush=true
-Darmoramc.shareFlushPalettes=false -Darmoramc.compactNbt=true -Darmoramc.leanSnapshot=false
-Darmoramc.shortFlushWindow=false -Darmoramc.assistPartialFlush=false
-Darmoramc.stageFileFlush=false -Darmoramc.parallelRegionForce=false
```

A production decision requires repeated saves with multiple players, large inventories, plugins reading files, and the target physical ARM64 Linux storage stack. These timings include a cold first command and Windows working-set variation.
