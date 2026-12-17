# Tick latency immediately after forced saves

**Keep normal priority.** Promoting only the first half of the holder traversal reduced post-save tick p99 by 28.54% relative to promoting every write. Normal priority still had the lowest pooled post-save p99. The new policy had the longest single post-save tick in every round. It remains an experiment.

[Reproduction](benchmarking.md#replay-the-same-world-after-a-blocking-save) · [Earlier priority trials](arm64-flush-priority.md)

## Change and controls

Patch 0035 bounds promotion using the size of the existing holder list. With both `-Darmoramc.prioritizeFlush=true` and `-Darmoramc.taperFlushPriority=true`, indices below `floor(size / 2)` use HIGH during a live blocking flush. Later entries use NORMAL so that ordinary terrain work can compete for the shared worker before the command returns. Actual dirty counts vary. The patch introduces no scan, sort, sleep or extra barrier. Entity, POI, unload, shutdown and emergency priorities are unchanged. Both switches default to false. The taper flag alone has no effect. Removing both flags at restart restores the default.

One generation JVM wrote 96 markers in a synthetic normal Overworld. The runner restored the matching pre-shutdown region capture into the stopped fixture, then ran nine fresh reload JVMs on independent copies. All copies matched the SHA-256 of the whole world and the target MCA file. The server, seed and probe were also identical. All 864 marker checks succeeded and the block and biome sample CRC32 remained `ef9fd94b`. The sample does not establish full post-save world equality.

## First 240 ticks after the command

Each mode ran once per position over three rounds. Pooled p99 is the eighth slowest of 720 ticks. An individual run's p99 is its third slowest tick. The previous study used independently generated worlds and a different probe. Compare modes within this replay.

| Policy | Round 1 p99 (ms) | Round 2 | Round 3 | Pooled p99 | Over 50 ms | Max (ms) | Pooled p99 excluding first tick (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Normal | 52.24 | 7.81 | 22.65 | 10.21 | 6 | 190.66 | 9.30 |
| High | 34.58 | 38.41 | 47.60 | 38.41 | 6 | 177.47 | 35.81 |
| First half high | 8.78 | 27.44 | 44.47 | 27.44 | 5 | 205.01 | 15.46 |

The first-half policy beat high on p99 three times and normal once. All 17 ticks over 50 ms were within the first 14 ticks. The first tick was the slowest in every run and included 18.65–101.10 ms spent sampling and reporting. The primary metric retains that work. The sensitivity column drops one whole tick from each run. It preserves the ranking. No run exceeded 50 ms in ticks 21–240.

The Overworld generation queue's scheduled minus executed snapshots at return were 0/0/0 for normal, 17/75/17 for high and 7/17/23 for the first-half policy. Follow-up load completions totaled 0, 84 and 8 respectively. Independent counters include background work. They suggest that promoting fewer writes can leave less load work for later. They cannot prove the cause of any individual stall.

## End-to-end checks

| Policy | Mean save (s) | Partial / final drains (s) | Mean serialization wait (ms) | Promoted / serializations | Chunk p99 (ms) | Requests/s through save |
|---|---:|---:|---:|---:|---:|---:|
| Normal | 11.656 | 10.392 / 0.345 | 664.90 | 0 / 2,850 | 1,692 | 3.840 |
| High | 10.342 | 8.812 / 0.573 | 157.53 | 2,848 / 2,848 | 1,847 | 4.148 |
| First half high | 11.557 | 9.979 / 0.538 | 433.83 | 1,433 / 2,848 | 1,714 | 3.939 |

All nine saves triggered watchdog reports. The first-half mode took 10.525, 10.905 and 13.240 seconds. Its average was 11.74% slower than high. All 96 requests finish before the measured flush, so differences in request latency cannot be attributed to the subsequent promotion.

| Policy | Combined TPS | Ticks over 50 ms | Tick p99 (ms) | Max tick (s) | CPU incl. follow-up (s) | Follow-up CPU (s) | Heap / RSS (MiB) | Writes (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 13.29 | 42 / 1,469 | 103.76 | 12.325 | 80.26 | 9.50 | 464 / 898 | 23.14 |
| High | 13.66 | 36 / 1,434 | 79.93 | 10.444 | 76.47 | 11.57 | 499 / 894 | 23.15 |
| First half high | 13.23 | 56 / 1,437 | 102.83 | 13.359 | 80.05 | 10.70 | 496 / 908 | 23.15 |

Combined windows cover the requests, blocking save and 240 subsequent ticks. CPU and Linux process I/O are totals over three windows. Physical reads were zero in all cache-warm reloads. Heap is the maximum sample, RSS the maximum process high-water mark. Of the combined over-budget ticks, 33, 27 and 48 respectively occurred before the flush tick. Shared host variability limits inference.

The AArch64 KVM guest ran OpenJDK 25.0.5.1 on virtual ext4 with one CPU of quota, idle CPU and I/O priority, one Moonrise worker, 512–2,150 MiB heap, 3 GB memory cap, zero swap and private loopback. Peak cgroup memory was 1,340,338,176 bytes including generation, with no OOM kills. Native acceleration was off. No gameplay clients or production plugins were present. Physical ARM64 and real player gains remain unverified.

The next test should separate probe overhead from the first live tick by retaining samples in memory and exporting them after the window, then exercise continuing movement and chunk requests. Keep the original save tick, completion checks and an inclusive follow-up window.

## Reports in run order

[Capture](results/arm64-flush-replay/freeze.json) · [Normal 1](results/arm64-flush-replay/normal1.json) · [High 1](results/arm64-flush-replay/high1.json) · [First half 1](results/arm64-flush-replay/taper1.json) · [High 2](results/arm64-flush-replay/high2.json) · [First half 2](results/arm64-flush-replay/taper2.json) · [Normal 2](results/arm64-flush-replay/normal2.json) · [First half 3](results/arm64-flush-replay/taper3.json) · [Normal 3](results/arm64-flush-replay/normal3.json) · [High 3](results/arm64-flush-replay/high3.json)
