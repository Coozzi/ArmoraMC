# Stage 3 · Block-edit palette growth

**Decision: keep both candidates off.** Full four-bit palettes occurred in 227 of 6,791 four-bit sections (3.34%) in the 889-chunk [Stage 2 corpus](arm64-chunk-load.md). That describes the data on disk. It cannot tell us how often an edit introduces a new state into a full section. The next server test must measure that frequency and the time spent in normal edits before drawing conclusions about tick latency.

## What changed

[Patch 0039](../purpur-server/minecraft-patches/features/0039-ArmoraMC-palette-growth.patch) adds a guarded branch at the existing synchronized resize. Java still owns block state and writes the triggering block after the new data is published. The Java candidate caches the first-seen remap in a single long. The Zig candidate remaps IDs with the existing scalar or NEON readout, then packs the 5-bit words. See [ABI and flags](native-abi.md#experimental-four-to-five-bit-palette-growth) and [reproduction steps](benchmarking.md#replay-block-edits-that-expand-four-bit-palettes).

The test replays one insertion of a distinct 17th identity at local (15,15,15) through `PalettedContainer.getAndSet` for each pattern. It includes synchronization, the new palette and storage, ID resolution, FFM copies and the edit. It excludes construction of the starting section, hashing and verification. Each fork warms up for 128 batches of 64 edits and measures 256 more. Checks include a reference copy, every packed word, reload, the old snapshot, and 1,000 seeded random sections. Each native measurement fork makes 24,576 successful growth calls including warmup. The separate buffer exhaustion check deliberately falls back once. No world or region I/O occurs inside the timed loop.

## Windows x64 development measurements

[Raw results](results/palette-growth/windows-x64.json) from JDK 25.0.3, Zig 0.15.2 ReleaseFast, one JVM-visible processor, 128–512 MiB heap. Values are medians across three rotated JVMs except the worst single batch. CPU and allocation are for the calling thread. Allocation excludes native memory, JVM overhead and setup. The process RSS and disk I/O were not sampled. The native pool reserved 18,432 bytes per engine. The x64 auto kernel uses the same scalar readout. Its variation from explicit scalar shows why the results should remain exploratory.

| Path | Median µs/edit | CPU µs/edit | Allocated B/edit | 64-edit p99 ms | Worst batch ms |
|---|---:|---:|---:|---:|---:|
| Original Java | 21.30 | 23.84 | 3,568 | 3.304 | 6.515 |
| Java remap | 5.13 | 6.68 | 3,568 | 1.085 | 5.520 |
| Zig scalar | 3.51 | 4.77 | 3,568 | 0.688 | 6.087 |
| Zig auto | 4.57 | 4.77 | 3,568 | 0.794 | 7.740 |

All forks produced the same checksum. A separate test on real decoded block states placed one diamond block at (15,15,15) via `LevelChunkSection.setBlockState` in each of the 6,791 four-bit sections. Both SHADOW and NATIVE observed 227 eligible edits and 227 successful calls. Both checked the previous block and all 4,096 identities before and after in-memory pack/unpack on every edited section. This did not write a region file or involve a live client. Local checks also exercised an ABI 1 library without the optional symbols, a missing file, and a temporary fault-injection build that changed a packed bit after startup. SHADOW retained the reference output and disabled further native calls on the injected mismatch.

## ARM64 Linux screening

[Raw results](results/palette-growth/arm64-kvm.json) from a shared AArch64 KVM guest, OpenJDK 25.0.5.1, one JVM-visible processor, 128–512 MiB heap, a one-core quota at idle priority, private networking and a 3,000,000,000-byte cgroup limit. The initial attempt stopped at the load check before starting any measurements. The second run waited for host headroom between JVMs. It used the same pattern digest, SHADOW check and three rotated orders as the local test. Disassembly showed `mc_grow_palette4` calling the readout routine containing `tbl`. All 13 JVMs returned checksum `9008398294027087280`.

| Path | Median µs/edit | CPU µs/edit | Allocated B/edit | 64-edit p99 ms | Worst batch ms |
|---|---:|---:|---:|---:|---:|
| Original Java | 34.33 | 33.80 | 3,568 | 4.806 | 14.592 |
| Java remap | 8.30 | 8.38 | 3,568 | 3.188 | 42.384 |
| Zig scalar | 5.35 | 5.37 | 3,568 | 3.786 | 51.033 |
| Zig NEON | 4.92 | 5.01 | 3,568 | 0.904 | 44.034 |

The median elapsed time for this forced edit fell 85.7% from original Java to NEON and 8.0% from scalar to NEON. NEON beat scalar on median time in all three rounds. Calling-thread CPU fell 85.2% versus original Java, with similar measured heap allocation. The successful cgroup reported 47.11 CPU seconds, 118.55 MiB peak memory, 8.23 MiB of reads and 2.07 MiB of writes across test compilation, JVMs and load checks. These totals exclude the earlier Paperclip extraction and cannot establish per-mode I/O savings.

A single NEON batch reached 44.03 ms versus 14.59 ms for the slowest original Java batch. The worst scalar batch exceeded 50 ms. The shared host and synthetic bursts limit interpretation of these stalls. Batch timings do not measure TPS or tick p99. No physical ARM server, live players, plugin cancellation, lighting, chunk save, or on-disk reload was exercised here. Require a paired physical ARM64 replay of ordinary and bulk edits with the same plugins, world and resource limits before changing defaults. Measure actual growth counts, ticks over 50 ms, p99, worst stalls, CPU, memory, I/O, final flush and restart integrity.
