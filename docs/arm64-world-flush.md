# Waiting once for forced world saves

**Keep the change opt-in for a physical ARM64 trial.** All three pairs on a shared ARM64 VM improved both command time and tick p99. Over 3,600 ticks per mode the server sustained 20 TPS. The candidate spent 17.74% less time in 360 forced saves. Ticks over 50 ms fell from three to two. These small counts leave uncertainty about rare stalls.

[Reproduction steps](benchmarking.md#compare-forced-world-save-completion) · [Earlier profile](arm64-flush-phases.md) · [Ticket experiment](arm64-ticket-writes.md) · [Validation record](validation.md)

## What changes

Patch 0031 applies to forced flushes such as `save-all flush` outside shutdown. With both properties absent the original per-world writer runs. Incremental saves, individual world saves and closing saves retain their existing paths.

- `-Darmoramc.parallelWorldFlush=true` lets the server proceed to chunk work and subsequent worlds while saved-data writes are pending. The command waits for the entire group before returning. Removing the property and restarting restores serial waits.
- `-Darmoramc.trackWorldFlush=true` enables phase timings for MCProbe. Both arms used it. The instrumented serial control immediately waits for each world's latest write chain. Both arms include earlier pending writes even when the new snapshot is empty.

The server thread still visits worlds in order, fires each WorldSaveEvent, snapshots plugin and other dirty data and calls the existing chunk save and flush path. Each world retains its ordered write chain on the existing I/O executor. No new worker pool or storage format is required. The group waits for outstanding work even when one future fails or the world loop exits exceptionally. Existing handlers can still log I/O errors without failing a future. Completion does not guarantee recovery from power loss.

Plugins reading another world's files directly during an event may see an earlier snapshot while writes are pending. The event-order and plugin-data checks below cover MCProbe alone. Verify file-dependent plugins before wider use.

## Paired runs in execution order

Each fresh JVM used the same server, probe and seed hashes. Each run measured 1,200 ticks and 120 forced saves over a synthetic 16-chunk workload with three dimensions. The spread checkpoint policy and standard DEFLATE MCA files were identical. Ticket skipping, native acceleration and the separate profiling agent stayed off.

| Run | Save total (ms) | Tick p99 (ms) | Worst tick (ms) | Ticks over 50 ms | JVM CPU (s) | Peak sampled heap (MiB) | Overlaps |
|---|---:|---:|---:|---:|---:|---:|---:|
| [Serial 1](results/arm64-world-flush/serial1.json) | 3,308.86 | 36.09 | 50.82 | 1 | 10.79 | 390.18 | 0 |
| [Parallel 1](results/arm64-world-flush/parallel1.json) | 2,913.70 | 31.07 | 53.82 | 2 | 10.84 | 388.64 | 187 |
| [Parallel 2](results/arm64-world-flush/parallel2.json) | 2,746.34 | 29.15 | 48.13 | 0 | 10.90 | 390.37 | 183 |
| [Serial 2](results/arm64-world-flush/serial2.json) | 3,714.36 | 38.04 | 77.07 | 2 | 11.16 | 411.46 | 0 |
| [Serial 3](results/arm64-world-flush/serial3.json) | 3,327.69 | 34.67 | 43.91 | 0 | 10.78 | 403.38 | 0 |
| [Parallel 3](results/arm64-world-flush/parallel3.json) | 2,855.01 | 30.90 | 48.93 | 0 | 10.64 | 385.87 | 190 |

Median run save time fell 14.20%. Median run tick p99 fell 14.38% from 36.09 to 30.90 ms. Computing percentage changes within each pair first gives a median p99 change of −13.90%. Combined command time fell from 10.351 to 8.515 seconds. Across the 360 commands per arm, command p99 barely moved (47.78 to 47.19 ms). The worst tick increased in pairs 1 and 3. The aggregate improvement in the worst tick depends on serial run 2.

## Where the time went

| Mean main-thread time per command | Serial (ms) | Parallel (ms) |
|---|---:|---:|
| Global save | 4.37 | 4.42 |
| World data preparation and submission | 1.54 | 1.56 |
| Chunk save and flush | 5.15 | 6.24 |
| Waiting for saved data | 15.55 | 9.30 |
| Full command including events and other work | 28.75 | 23.65 |

Main-thread wait fell 40.18%. Chunk work took 1.09 ms longer on average. On 560 of 720 later-world submissions, both the newly submitted future and an earlier one were observed incomplete. This observation establishes overlapping lifetimes. Device concurrency and individual queue ages were unmeasured. All drains fell within command timing. The longest final parallel wait took 39.86 ms.

Every over-budget tick contained a measured save. Three occurred at the first measured command, with chunk work taking 24.31–29.85 ms. Serial 2 tick 230 took 77.07 ms including 30.87 ms waiting and 18.14 ms preparing and submitting world data. Parallel 1 tick 980 took 53.82 ms including 39.86 ms waiting. The previous 554.30 ms stall occurred under a different ticket policy and remains unexplained. Retain per-command timing and correlate future stalls with worker queue age and host scheduling.

## Recovery and resource limits

All 720 commands fired events on the main thread in Overworld, Nether, End order. After each run a separate flush wrote a distinct persistent plugin marker in each dimension. Both a normal restart and a fresh seed with the pre-shutdown region and marker files recovered all three markers and 98,688 block positions. All 12 checks passed with the experiment off on reload.

An initial probe check failed before the paired series. Nested command dispatch queued the marker save until after the check. A separate reproduction confirmed the ordering. The corrected probe dispatches from a scheduled main-thread task. All six recorded runs used the rebuilt probe and matching seed.

The AArch64 KVM guest used virtual ext4, OpenJDK 25.0.5.1, one CPU of quota, one Moonrise worker, idle CPU and I/O priority, private loopback, a 512–2,150 MiB heap, a 6 GB memory limit and no swap. Total JVM CPU time fell from 32.73 to 32.38 seconds. Median peak sampled heap fell from 403.38 to 388.64 MiB. Peak cgroup usage was 1,118,466,048 bytes with zero OOM kills. Each world finished at 11,948 KiB. Physical write traffic, chunk load latency and capacity under live traffic remain unmeasured.

Next, repeat longer paired runs on physical ARM64 with representative players and plugins, including independent chunk loads and a control with both flags absent. Check rare stalls and device I/O before considering any default change.
