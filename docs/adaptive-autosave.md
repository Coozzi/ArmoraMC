# Adaptive autosave experiment

The default is **OFF**. Patch 0026 changes only the per-tick limit in Moonrise's incremental `ChunkHolderManager.autoSave()`. Paper still owns the interval, queue order, dirty state, chunk serialization and writes. Explicit saves, unloads, shutdown and region compression keep their existing paths. The experiment adds no executor and requires no native library.

To try it in an isolated copy, add `-Darmoramc.adaptiveAutosave=true` before `-jar`. Remove the flag and restart to restore the normal policy. No world conversion is needed.

## Decision rule

Each world evaluates the oldest scheduled holder when work is due and the configured cap exceeds one. The governor halves its current cap down to a minimum of one when any of these signals is busy.

| Signal | Threshold |
|---|---|
| Server tick time | Mean over up to 100 ticks reaches 80% of the current tick budget |
| World chunk I/O | In-progress chunk data tasks reach the configured cap clamped to 4–32 |
| JVM process CPU | CPU time divided by elapsed time and JVM-visible processor count reaches 80% |

The I/O signal includes reads and writes. It excludes POI and entity controllers. CPU is sampled per world at most once every 20 ticks with due work. Missing CPU data contributes no pressure. With `-XX:ActiveProcessorCount=1`, one CPU second per wall second saturates this signal even on a multicore host.

The cap recovers by one after five ticks without observed pressure. After 20 ticks without decisions it starts again from the configured maximum. An oldest holder at least 20 ticks overdue immediately gets the configured maximum even under pressure. This limit concerns scheduled holder age. It cannot bound time since a block edit, time on disk, or queue growth on overloaded storage. Paper counts successful save submissions against the budget, so scanning clean holders can still take time.

## Validation

The [reproduction steps](benchmarking.md#compare-fixed-and-adaptive-autosave) use the same test-only Paper settings for both policies. The [Java checks](../integration-tests/native/AdaptiveAutosaveChecks.java) exercise pressure signals independently, duplicate ticks, low caps, idle recovery, catch-up and 100,000 randomized decisions.

### Local comparison

The test used ArmoraMC 26.3, x86-64 Ubuntu on WSL2 (kernel 6.18.58.1), Temurin 25.0.3+9, one Moonrise worker and one JVM-visible CPU. Each run started a fresh JVM with a 512–2,150 MiB heap in a network namespace with only loopback. A 6 GB cgroup with swap disabled covered the sequential trials. Each world used a separate 512 MiB Btrfs image on ext4 with `compress=zstd:-1`. The MCA codec stayed DEFLATE and Zig stayed OFF.

Each trial measured 360 ticks with 36 blocking `save-all flush` commands nine ticks after edits. Save time is the sum of command durations. JVM CPU time includes background work during the measurement windows. Tick percentiles are computed per run.

| Run in execution order | Save time (ms) | Tick p99 (ms) | Longest tick (ms) | Ticks over 50 ms | JVM CPU (ms) | Max sampled heap (MiB) |
|---|---:|---:|---:|---:|---:|---:|
| [Fixed 1](results/adaptive-autosave/fixed1.json) | 2,490.40 | 83.51 | 104.32 | 34 | 4,760 | 383.04 |
| [Adaptive 1](results/adaptive-autosave/adaptive1.json) | 2,312.54 | 76.34 | 90.82 | 34 | 4,940 | 375.45 |
| [Adaptive 2](results/adaptive-autosave/adaptive2.json) | 2,425.03 | 83.21 | 105.33 | 35 | 5,500 | 370.64 |
| [Fixed 2](results/adaptive-autosave/fixed2.json) | 2,540.20 | 88.25 | 101.45 | 36 | 5,160 | 386.47 |

**Keep the feature off by default.** Comparing the two-run means, command time fell 5.83% and the mean of per-run p99 values fell 7.12%. JVM CPU time increased 5.24%. The second adaptive trial had a longer worst tick than its control. Both policies still exceeded the 50 ms tick budget frequently. Two pairs on WSL2 cannot establish an ARM64 performance gain or predict live gameplay.

Each of the four runs verified 98,688 positions after a clean restart and again in a separate seed copy using the region captured before shutdown. All four unmounted images passed read-only Btrfs checks and contained Zstd extents. The cgroup peaked at 1,843,982,336 bytes with zero OOM kills. These checks cover synthetic edits and orderly saves. No production world, power loss or physical ARM64 host was involved.

```bash
reports=docs/results/adaptive-autosave
python3 tools/benchmark/mounted_summary.py --autosave "$reports"/{fixed1,adaptive1}.json
python3 tools/benchmark/mounted_summary.py --autosave "$reports"/{adaptive2,fixed2}.json
```

Both adaptive runs limited the cap in 24 of 463 decisions each. CPU pressure was present at 20 decisions and chunk I/O pressure at two in each run. The moving mean never crossed the tick threshold, even though individual ticks exceeded 50 ms. Catch-up applied twice in the first run and once in the second. These counters cover the period from after chunk generation through the final status query, including preparation and warmup. They do not locate the individual limited ticks within the timed windows.

## Next experiment: use the current tick deadline

In the pinned server, `ChunkMap.processUnloads` calls `ChunkHolderManager.autoSave()` during world processing. Other worlds, player saves and end-of-tick callbacks can still be pending. `ServerLevel.saveIncrementally` explicitly leaves chunk autosaving to this earlier call. `NewChunkHolder.saveChunk` takes a snapshot before submitting serialization to the worker. Moving that snapshot to a background thread would change the ownership of live world data.

A proposed alternative would collect due work during world processing and spend a small **shared** slice of remaining tick time on the main thread after ordinary world work. Use the scheduled deadline from `MinecraftServer.getNextTickTime()` and its monotonic clock. Leave a reserve for later callbacks and scheduling jitter. Recheck time after each holder, count clean scans against the time budget, rotate worlds and keep each world's cap. Revalidate holder state after unloads. A single snapshot may overrun the deadline, so track actual overruns and estimate snapshot cost before admitting another. Maintain a separate overdue path even when consecutive ticks have no slack. Keep explicit flushes and shutdown unchanged.

This is a proposal. Measure time remaining at the existing save point and near tick end, snapshot cost, overdue age, I/O backlog and CPU under a multi-world workload before moving the call. Check plugin event order and that an end-of-tick measurement includes all extra work.
