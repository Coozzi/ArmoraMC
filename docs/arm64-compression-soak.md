# Sustained DEFLATE comparison on ARM64

**Keep the current compression default.** All three policies sustained 20 TPS. Forcing level 1 used 11.54% less JVM CPU time, but neither candidate reduced blocking save time by even 1%. Only the default completed all 6,000 ticks within 50 ms. With one JVM per policy, the three slow ticks across the experiment are too few to establish a difference in stall rates.

[Run the comparison](benchmarking.md#compare-three-deflate-policies-under-sustained-load) · [Earlier short pairs](arm64-save-queue.md) · [Validation record](validation.md)

## Player-facing timings

| Policy and raw report | TPS | Tick p95 (ms) | Tick p99 (ms) | Max tick (ms) | Ticks over 50 ms | 600 saves (s) | JVM CPU (s) |
|---|---:|---:|---:|---:|---:|---:|---:|
| [Default](results/arm64-compression-soak/default1.json) | 20.00 | 25.74 | 30.66 | 47.09 | 0 | 15.505 | 36.30 |
| [Always level 1](results/arm64-compression-soak/fast1.json) | 20.00 | 25.66 | 30.46 | 52.05 | 1 | 15.439 | 32.11 |
| [Queue pressure](results/arm64-compression-soak/queue1.json) | 20.00 | 25.28 | 30.87 | 70.67 | 2 | 15.382 | 35.58 |

The queue policy saved 123 ms across 600 commands, about 0.20 ms per command. Its p99 rose 0.67% relative to the default. The larger p99 improvement seen in the short pairs did not recur here. The two slow ticks in the queue run occurred in separate 120-tick windows.

Median time per 12-save window fell from 339.21 to 293.63 ms for default, 329.17 to 301.25 ms for always level 1 and 340.00 to 291.85 ms for queue pressure. These are the first and last ten windows in the same JVM. Percentiles in the table use all 6,000 ticks.

## Where the time went

| Policy | Level 1 streams | Mean serialization wait (ms) | Mean encode wait (ms) | Total drain (ms) | Peak sampled heap (MiB) | GC time (ms) |
|---|---:|---:|---:|---:|---:|---:|
| Default | 0 / 17,411 | 1.570 | 0.023 | 522.75 | 413.65 | 307 |
| Always level 1 | 17,598 / 17,598 | 0.852 | 0.031 | 108.31 | 412.53 | 308 |
| Queue pressure | 7,557 / 17,397 | 0.929 | 0.011 | 107.15 | 412.88 | 316 |

The queue policy selected level 1 for 43.44% of tracked streams. Mean serialization wait fell 40.84%, yet the server still spent about 25.64 ms in each blocking save. The [queue counters](arm64-save-queue.md#measurement) include setup and warmup, with 1,803 world flush calls per run. Timed saves and JVM CPU exclude warmup. Worker waits can overlap. Subtracting these counters from command time would give a misleading breakdown.

The next profiling target is the main thread inside `save-all flush`. Time the other phases separately, including the file storage flush after the Moonrise drain. Use separate trace runs and repeat the timing comparison in rotated order before considering a change to defaults.

## Storage and recovery

| Policy | Fast headers in 16 slots | Compressed bytes | Change | Allocated sectors |
|---|---:|---:|---:|---:|
| Default | 0 | 57,395 | — | 24 |
| Always level 1 | 16 | 66,053 | +15.08% | 24 |
| Queue pressure | 8 | 61,634 | +7.39% | 24 |

The reader inflated all 16 edited slots and verified their zlib flags. Each world occupied 11,948 KiB on ext4 after shutdown. These figures describe the final files. Total device writes and write amplification were not measured.

All three runs verified 98,688 block positions on a normal restart and again in a fresh fixture using the region captured before shutdown. Both checks used the default compression path. The highest cgroup memory peak was 1,113,481,216 bytes. No OOM kills occurred.

## Scope and reproduction

The runs used the same server, MCProbe and synthetic seed hashes, in table order, on a shared AArch64 KVM guest with OpenJDK 25.0.5.1 and virtual ext4 storage. Each isolated test used private loopback, a one-CPU quota, idle CPU and I/O priority, one Moonrise worker, a 512–2,150 MiB heap, a 6 GB cgroup limit and no swap. Native acceleration and stage tracing stayed off.

Each JVM measured 50 consecutive windows of 120 ticks, about five minutes. After each edit the probe allowed nine ticks before forcing a save. The autosave interval was five ticks with a cap of four chunks per tick. The three runs used fresh worlds. This experiment does not establish performance on physical hardware, with connected players or during chunk loading. It also does not test power loss.

```bash
python3 tools/benchmark/mounted_summary.py --compression-soak \
  docs/results/arm64-compression-soak/{default1,fast1,queue1}.json
```
