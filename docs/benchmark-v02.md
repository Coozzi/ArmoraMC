# ArmoraMC v0.2.0-alpha on ARM64 Linux

**Keep acceleration OFF.** With the NEON path enabled, median save time fell 1.4% relative to ArmoraMC OFF and rose 3.4% relative to original Purpur. Effective TPS was 12.31 for both ArmoraMC modes and 12.83 for Purpur in this stress test. There is no demonstrated server-wide speedup.

[Trial data](results/v0.2.0-alpha-comparison.json) · [Reproduce the comparison](benchmarking.md) · [ABI and safety checks](native-abi.md)

## Test design

The control was Purpur 26.3 build 2662. Both ArmoraMC modes used the same JAR built from runtime commit `f53e86e`. Each variant ran in three independent JVMs. The order rotated every round. Every run started from a copy of the same stopped synthetic flat world. The only installed plugin was MCProbe. There were no connected players.

- Ubuntu ARM64 KVM host with four virtual CPUs and OpenJDK 25.0.5. A low-priority container had a one-CPU quota, a 6,000,000,000-byte memory limit, no swap, and loopback networking only. Its peak memory across all nine trials was 921.7 MiB. No OOM kills occurred.
- Each JVM used a 512 MiB initial heap and 2,150 MiB maximum heap. World copies were on tmpfs to avoid repeated writes to the shared disk.
- After 100 warm-up ticks, the first measured tick generated a 4 × 4 area of previously untouched chunks. The plugin changed blocks and forced a save every ten ticks, starting in that same tick. The test ended after 120 measured ticks. Generation time includes checking that the target chunks were new.
- Each cell is the median of the three run-level values. Effective TPS is 120 divided by elapsed seconds. Tick p99 is the second-slowest measured tick in each run. Peak RSS includes startup. CPU and GC measurements cover the timed interval only.

| Metric | Purpur | ArmoraMC OFF | ArmoraMC NATIVE |
|---|---:|---:|---:|
| Effective TPS | 12.83 | 12.31 | 12.31 |
| Mean processing time per tick (ms) | 37.46 | 41.81 | 42.99 |
| Tick p95 (ms) | 41.70 | 44.02 | 51.24 |
| Tick p99 (ms) | 613.55 | 632.59 | 636.95 |
| Slowest tick (ms) | 3229.85 | 3638.82 | 3530.84 |
| 16 fresh chunks (ms) | 2030.39 | 2085.31 | 2247.45 |
| Block edits (ms) | 937.92 | 1059.59 | 905.90 |
| 12 save commands (ms) | 1152.95 | 1209.37 | 1192.70 |
| Process CPU (% of one core) | 64.17 | 66.74 | 64.92 |
| Heap used at end (MiB) | 369.40 | 375.77 | 374.91 |
| Peak process RSS (MiB) | 748.49 | 749.83 | 741.89 |
| GC collections | 2.00 | 2.00 | 2.00 |
| GC time (ms) | 196.00 | 231.00 | 185.00 |

## Interpretation

The measured storage criteria for a manual review were a shorter save total and at most a 2% increase in p99 relative to OFF. NATIVE met both, with a 0.7% increase in p99. However, it beat OFF on saves in only one of three paired rounds. The median difference was 16.7 ms, while NATIVE save totals ranged from 1,066 to 1,267 ms. More runs and a representative load are needed before attributing the difference to the code change.

The longest tick exceeded three seconds in every mode. The workload deliberately put synchronous chunk generation, edits, and the first save into one tick. A useful next test would separate generation from saving and use an already generated world to isolate storage costs. Do not use these values as normal gameplay TPS or disk throughput.

Each NATIVE trial recorded 1,488 calls and zero exception fallbacks. The server used the single-section kernel. NATIVE does not compare every result with Java. The ARM64 validation suite checked the scalar and NEON paths separately against 10,000 seeded inputs each, boundary cases, concurrency, and injected failures.

The [first alpha](arm64-vm.md) used a different workload and included LuckPerms. Its results are not directly comparable with this run.

## Palette microbenchmarks

The same VM ran [two independent experiments](results/v0.2.0-alpha-palette.json) after the server trials. Each implementation ran in three fresh JVMs with five one-second warm-up intervals and ten one-second measurement intervals. Times are medians of the three JVM medians.

| Experiment | Variant | Nanoseconds per section |
|---|---|---:|
| Single section, server dispatcher | Java | 1,747.95 |
| Single section, server dispatcher | Zig scalar | 2,705.73 |
| Single section, server dispatcher | Zig NEON | 1,499.94 |
| 16 sections, standalone FFM test | 16 separate calls | 1,993.35 |
| 16 sections, standalone FFM test | 1 batch call | 1,972.72 |

For one section, NEON took 14.2% less time than Java, including buffer transfers. In the separate experiment, batching reduced the number of FFM calls from 16 to one and reduced median time per section by 1.0%. The latter measurement includes 16 array copies in each direction, output allocation, and buffer guard checks. The test harnesses use different input layouts. Compare variants within each experiment only.

The batch result is too small to justify delaying synchronous world saves to gather sections. Batching remains an opt-in benchmark experiment. The single-section path uses a bounded pool and falls back to Java if all slots are busy.
