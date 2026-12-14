# ArmoraMC v0.3.0-alpha on ARM64 Linux

**Keep native acceleration OFF.** With NEON enabled, median time for 12 forced saves was 7.9% lower than ArmoraMC OFF and 14.8% lower than upstream Purpur. Storage tick p99 was 21.1% lower than OFF. Both storage thresholds passed in this sample. They qualify the result for manual review only. Three samples per variant on a shared VM cannot establish a production throughput gain.

[Server trials](results/v0.3.0-alpha-comparison.json) · [Java readout data](results/v0.3.0-alpha-readout.json) · [Reproduction steps](benchmarking.md) · [Validation record](validation.md)

## Generation

After 100 warm-up ticks, MCProbe requested the 16 chunks of a previously untouched 4 × 4 area. It made one synchronous request every seven ticks and held the chunks with plugin tickets. Chunk request time includes waiting for generation and loading. Neighboring chunks may be prepared by earlier requests. This window contained no explicit saves.

| Metric | Purpur | ArmoraMC OFF | ArmoraMC NATIVE |
|---|---:|---:|---:|
| Effective TPS | 17.04 | 17.25 | 17.17 |
| 16 chunk requests (ms) | 1520.97 | 1545.98 | 1559.51 |
| Mean tick (ms) | 16.30 | 15.05 | 16.16 |
| Tick p95 (ms) | 12.99 | 8.51 | 18.84 |
| Tick p99 (ms) | 185.54 | 204.76 | 214.38 |
| Slowest tick (ms) | 1287.39 | 1225.72 | 1284.33 |

## Storage with loaded chunks

The same JVM performed an untimed setup flush, waited 100 ticks, then edited one new layer across the 16 pinned chunks every ten ticks. The table reports elapsed time in 12 synchronous `save-all flush` commands. This includes server coordination, chunk serialization and other world-save work. Tick metrics also include edits.

| Metric | Purpur | ArmoraMC OFF | ArmoraMC NATIVE |
|---|---:|---:|---:|
| Effective TPS | 17.91 | 18.32 | 18.46 |
| Edits (ms) | 836.32 | 742.02 | 707.73 |
| 12 forced saves (ms) | 736.17 | 681.29 | 627.25 |
| Mean tick (ms) | 13.47 | 13.09 | 11.61 |
| Tick p95 (ms) | 59.12 | 46.31 | 50.65 |
| Tick p99 (ms) | 104.63 | 93.26 | 73.60 |
| Slowest tick (ms) | 956.88 | 809.96 | 775.41 |

The three NATIVE storage windows recorded 5,016 NEON calls in total and a median of 28.01 ms inside the native dispatch timer per trial. OFF recorded zero native calls. All six ArmoraMC trials reported zero fallbacks and zero mismatches. NATIVE does not compare each output with Java. Differential tests run separately.

| Variant | Round | Save total (ms) | Tick p99 (ms) | GC time (ms) |
|---|---:|---:|---:|---:|
| PURPUR | 1 | 736.17 | 104.63 | 129 |
| PURPUR | 2 | 743.50 | 138.19 | 140 |
| PURPUR | 3 | 712.24 | 73.77 | 96 |
| OFF | 1 | 575.80 | 63.49 | 113 |
| OFF | 2 | 681.29 | 93.26 | 134 |
| OFF | 3 | 761.50 | 120.88 | 130 |
| NATIVE | 1 | 621.21 | 73.60 | 141 |
| NATIVE | 2 | 627.25 | 73.22 | 115 |
| NATIVE | 3 | 890.54 | 99.22 | 105 |

NEON took longer than OFF in rounds 1 and 3. The difference between the two medians therefore overstates the consistency of the improvement. Generation also took longer with NATIVE than with OFF, and none of the modes sustained 20 TPS in this workload.

The storage gate requires a decrease in median save time and a p99 increase no greater than 2% relative to OFF. No measurement enables acceleration automatically. See the [additional activation requirements](native-abi.md).

## Java palette readout

The Java specialization is active in OFF and NATIVE. To isolate it, each pair of runs used the same JAR and changed only `-Darmoramc.disableUniformReadout`. Setting it to `true` selects the general loop. The server comparison above cannot isolate this change from other differences between Purpur and ArmoraMC.

The microbenchmark checks every re-encoded index, active palette entry, and copied word against a reference before timing. Each of six JVMs checked 25,412 cases across multiple widths. Another six checked only 25,000 full four-bit sections per JVM to measure sensitivity to earlier JIT compilation. Both groups then timed identical four-bit sections with a reusable cache and a proxy palette. All checks passed. Times are medians of three JVMs per setting, in microseconds per 4,096-entry section. Negative changes indicate lower elapsed time.

| Earlier checks | Timed input | General (µs) | Specialized (µs) | Change |
|---|---|---:|---:|---:|
| Mixed widths | Sparse | 12.725 | 4.194 | -67.0% |
| Mixed widths | Uniform runs | 11.948 | 2.374 | -80.1% |
| Mixed widths | Dense random | 12.172 | 6.605 | -45.7% |
| Four-bit only | Sparse | 8.677 | 3.173 | -63.4% |
| Four-bit only | Uniform runs | 7.904 | 3.235 | -59.1% |
| Four-bit only | Dense random | 8.034 | 7.009 | -12.8% |

Sparse sections receive 24 random nonzero writes. Uniform runs choose a value every 256 entries. Dense sections use independent random indices in the range 0–15. These measurements cover Java readout only. They exclude native packing, disk I/O and client activity.

## Environment and interpretation

- Purpur 26.3 build 2662 and ArmoraMC runtime `04940e8`, OpenJDK 25 on an ARM64 Linux KVM VM. Each trial started a fresh JVM on a fresh copy of the same stopped flat world, with MCProbe as the sole plugin and no connected players. The order rotated over three rounds.
- One CPU quota, low scheduling priority, 6,000,000,000-byte cgroup limit, no swap, loopback networking only, heap range 512–2,150 MiB for server trials. The container peaked at 1115.8 MiB across the checks and nine trials with zero OOM kills. World copies lived on tmpfs. Physical ARM hardware, persistent disk latency and live player load remain untested here.
- Each table cell summarizes three runs using the median. Each phase lasts 120 measured ticks. Effective TPS is 120 divided by elapsed seconds. Tick p99 is the second-slowest tick per run, which can miss a single large stall. Inspect the slowest tick alongside p99.
- The [v0.2.0-alpha workload](benchmark-v02.md) generated every chunk on the first measured tick and saved during that tick. Its combined TPS is not directly comparable with these two windows.
