# Deferred post-save ticks and live-flush DEFLATE

**Keep `prioritizeFlush` and `flushDeflate` off by default.** Raising chunk write priority and switching live blocking flushes to DEFLATE level 1 cut mean flush time from 11.621 to 8.898 seconds (−23.43%) and eliminated watchdog alerts across all three rounds. However, follow-up tick p99 over the next 240 ticks rose from 19.36 to 41.47 ms and compressed region payloads grew 20.52%. Both switches remain opt-in experiments.

[Reproduction](benchmarking.md#measure-save-stalls-without-reporting-in-the-first-tick) · [Earlier fixed-world replay](arm64-flush-replay.md) · [Priority trials](arm64-flush-priority.md)

## Change and verification

Patch `0036-ArmoraMC-live-flush-deflate.patch` passes an explicit per-write `fastFlush` flag from `ChunkHolderManager.saveAllChunks` to `MoonriseRegionFileIO.ChunkIOTask.InProgressWrite` when `-Darmoramc.flushDeflate=true` is set during a live blocking flush (`flush && !shutdown && !emergency`). Ordinary autosaves, entity/POI writes, unloads, shutdowns and emergency saves stay on the default compression level. Removing the flag restores default behavior.

In this series, reporting was deferred until after all 240 follow-up ticks (`reportMaxMs = 0.00` in every run), while keeping the blocking save tick and all 240 follow-up ticks in the metrics. After reload, the probe also overwrote each of the 96 marker blocks with the opposite block (`marker(i ^ 1)`). Before shutdown, the runner captured two matching reads of `r.50.50.mca` and verified those bytes in a separate JVM (`TerrainRecovery`). All 1,440 reload edits (15 × 96) and all 96 capture markers (1,536 total) matched, with expected zlib `FLEVEL` header flags (`0` for fast level 1, `2` for default compression). The block and biome sample CRC32 remained `ef9fd94b` in every run.

## First 240 ticks after the command

Each mode ran once per position across three rotated rounds on independent copies of the same frozen world (matching SHA-256 across server, probe, seed, world and target region). Pooled p99 is the eighth slowest of 720 ticks; each run's p99 is its third slowest tick.

| Policy | Round 1 p99 (ms) | Round 2 | Round 3 | Pooled p99 | Over 50 ms | Max (ms) | Pooled p99 excluding first tick (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Normal | 12.80 | 8.77 | 24.00 | **19.36** | **3** | 164.25 | **12.80** |
| High | 7.49 | 44.25 | 65.59 | 46.14 | 6 | 173.64 | 44.25 |
| First half high | 30.23 | 26.16 | 75.87 | 31.75 | 7 | **113.36** | 27.99 |
| Fast deflate (`fast`) | 29.95 | 28.50 | 29.60 | 29.60 | 6 | 172.98 | 27.77 |
| High + fast (`boost`) | 9.08 | 42.39 | 29.09 | 41.47 | 4 | 205.83 | 40.95 |

All 26 follow-up ticks over 50 ms occurred in the first 20 ticks except 1 tick in `high3`. Even with reporting deferred until after the 240-tick window, the first post-save tick reached 164.25 ms (`normal1`), 173.64 ms (`high1`) and 205.83 ms (`boost1`), confirming that first-tick stalls were not caused solely by probe formatting and logging. The `afterFirstP99Ms` column is secondary sensitivity analysis and preserves normal priority as the lowest p99.

Round-by-round wins: `fast` beat `normal` on mean flush time and total CPU in 3/3 rounds, combined ticks >50 ms in 2/3, and follow-up p99 in 0/3. `boost` beat `normal` on mean flush time, combined ticks >50 ms and total CPU in 3/3 rounds, follow-up max in 2/3, and follow-up p99 in 1/3. `boost` beat `high` on mean flush time, combined ticks >50 ms and total CPU in 3/3 rounds, and follow-up p99 in 2/3.

## End-to-end checks

| Policy | Mean flush (s) | Partial / final drains (s) | Mean serialize wait (ms) | Watchdogs (partial runs) | Promoted / serializations | Fast streams | Payload bytes (96×3) | Sectors (96×3) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 11.621 | 10.540 / 0.359 | 653.36 | 3 (3) | 0 / 2,841 | 0 | 1,559,337 | 564 |
| High | 10.749 | 9.121 / 0.767 | 160.13 | 3 (2) | 2,846 / 2,846 | 0 | 1,559,163 | 564 |
| First half high | 11.191 | 9.827 / 0.518 | 456.28 | 3 (3) | 1,432 / 2,844 | 0 | 1,559,589 | 564 |
| Fast deflate (`fast`) | 10.250 | 9.187 / 0.235 | 552.95 | 2 (1) | 0 / 2,847 | 2,847 | 1,879,372 | 597 |
| High + fast (`boost`) | **8.898** | **7.150** / 0.730 | **101.44** | **0 (0)** | 2,845 / 2,845 | 2,845 | 1,879,294 | 597 |

In `normal`, intermediate `partialFlush` waits accounted for 90.7% of total flush time, and all three watchdog stacks sampled the server thread inside `partialFlush` (one stack each). `fast` cut flush time by 11.80% (−1.371 s) and `boost` by 23.43% (−2.723 s), at the cost of +20.52% payload bytes across the 288 verified marker slots (188 → 199 sectors per run, 564 → 597 pooled).

| Policy | Combined TPS | Combined >50 ms | Tick p99 (ms) | Max tick (s) | Total CPU (s) | Follow CPU (s) | Peak Heap / RSS (MiB) | Writes (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 13.18 | 43 / 1,431 | **81.69** | 12.207 | 80.45 | 10.99 | 497.8 / 895.9 | 23.11 |
| High | 13.47 | 64 / 1,426 | 85.12 | 11.214 | 80.23 | 13.32 | 500.7 / 914.2 | 23.11 |
| First half high | 13.23 | 40 / 1,401 | 98.17 | 11.601 | 77.92 | 11.37 | 501.4 / 899.2 | 23.11 |
| Fast deflate (`fast`) | 13.70 | 38 / 1,421 | 100.85 | 10.799 | 75.63 | **10.88** | 563.8 / 999.6 | 25.06 |
| High + fast (`boost`) | **14.35** | **30** / 1,446 | 93.27 | **9.244** | **72.99** | 12.06 | 499.2 / 891.3 | 25.06 |

Combined windows cover requests, the blocking save and 240 subsequent ticks. Totals sum all three rounds per mode; physical reads were zero on these cache-warm reloads. Write bytes grew from 23.11 to 25.06 MiB with fast DEFLATE. Peak `fast` RSS rose to 999.6 MiB (versus 895.9 MiB for `normal`).

## Root cause of the remaining stall

Even though each reload modified only 96 marker blocks, every mode serialized ~948 block chunks (2,841–2,847 across three rounds) and scheduled ~948 empty `ENTITY_DATA` (`null`) saves at `NORMAL` priority, competing with neighbor `parallelGenExecutor` work triggered by the 96 level-31 plugin tickets on the single Moonrise worker. Source inspection traced both causes: `SerializableChunkData.read` unconditionally marks disk-loaded `LevelChunk`s unsaved via `setLightCorrect`, `setAllStarts` and `setAllReferences`, and `NewChunkHolder.lastEntitySaveNull` starts `false` even when no entity chunk exists on disk. The next experiment should test safe clean-load tracking and entity-absent initialization while keeping both `0034` and `0036` off by default.

## Environment and limits

The AArch64 KVM guest ran OpenJDK 25.0.5.1 on virtual ext4 with one CPU of quota, idle CPU and I/O priority, one Moonrise worker, 512–2,150 MiB heap, 3 GB cgroup memory cap, zero swap and private loopback. Peak cgroup memory was 1,263,607,808 bytes (`fast1`) with zero OOM kills. Native acceleration stayed off. No players or production plugins were attached. Shared host variability and KVM virtualization limit conclusions; physical ARM64 performance remains unverified.

## Reports in run order

[Capture](results/arm64-flush-stalls/freeze.json) · [Normal 1](results/arm64-flush-stalls/normal1.json) · [High 1](results/arm64-flush-stalls/high1.json) · [First half 1](results/arm64-flush-stalls/taper1.json) · [Fast 1](results/arm64-flush-stalls/fast1.json) · [Boost 1](results/arm64-flush-stalls/boost1.json) · [Boost 2](results/arm64-flush-stalls/boost2.json) · [Fast 2](results/arm64-flush-stalls/fast2.json) · [First half 2](results/arm64-flush-stalls/taper2.json) · [High 2](results/arm64-flush-stalls/high2.json) · [Normal 2](results/arm64-flush-stalls/normal2.json) · [First half 3](results/arm64-flush-stalls/taper3.json) · [Boost 3](results/arm64-flush-stalls/boost3.json) · [Normal 3](results/arm64-flush-stalls/normal3.json) · [High 3](results/arm64-flush-stalls/high3.json) · [Fast 3](results/arm64-flush-stalls/fast3.json)
