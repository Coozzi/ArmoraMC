# Saving chunks with spare tick time

Patch 0027 is experimental and **off by default**. To test on a disposable world, add `-Darmoramc.tickBudgetAutosave=true` before `-jar`. Omit it on restart to restore the normal path. This flag takes precedence over the earlier [adaptive cap](adaptive-autosave.md). The benchmark uses one policy at a time.

## Scheduling

During normal world ticks, Moonrise requests an incremental save after processing unloads. The scheduler records each participating world once. After `tickChildren` returns, the main thread visits those worlds in rotating order, before the player and global save phase and end-of-tick callbacks. It discards unloaded or replaced worlds and checks that saving is still enabled. It reads the current holder queue at that point. No chunk snapshots cross this scheduling boundary.

At 20 TPS the scheduler reserves 5 ms for later work and shares up to 5 ms between all worlds. Each limit scales down to 10% of a shorter tick period. The budget uses the server's scheduled deadline and clock. For example, 8 ms remaining leaves 3 ms for incremental saves. A late tick leaves zero.

- Check the clock before removing each due holder. Clean scans consume time too. Stop if the remaining slice cannot cover the estimated cost of one save.
- Start at 50 µs, then weight the latest successful submission by one quarter and keep the estimate between 10 µs and 1 ms. A snapshot already in progress can exceed the estimate.
- At 20 ticks overdue, let that holder proceed even without slack. This can exceed the slice under prolonged load. Paper's per-world save cap still applies. Holder age is measured from its scheduled due tick and does not guarantee disk durability.
- Keep serialization, compression and file I/O on the existing workers. Explicit flushes, shutdown, saves outside normal world processing and tick sprinting retain the original path. The change does move incremental snapshot timing relative to other tick work.

## Reading the counters

The console-only test plugin reads the shared scheduler before storage preparation and after the workload. Counts include warmup. The measurement windows used for tick, CPU and save timings exclude warmup.

| Counter | Meaning |
|---|---|
| `windows` | Ticks with at least one participating world, including ticks with no due holders |
| `deferred` | World visits stopped for lack of time |
| `catchup` | Overdue holders admitted with insufficient time |
| `scans` / `saves` | Holders processed / successful save submissions |
| `overruns` | Positive slices that finished past their allocated end, including catch-up work |
| `peakDelaySinceBoot` | Maximum observed overdue age in ticks, including startup |
| `workNs` | Main-thread elapsed time across all visits, including queue maintenance |

The [deterministic checks](../integration-tests/native/TickAutosaveChecks.java) cover three simulated worlds, duplicate requests, clock wraparound, exhausted budgets, overdue work and cleanup after an exception. See [reproduction instructions](benchmarking.md#compare-fixed-and-tick-budget-autosave) for the server comparison.

## Local results

The separate [ARM64 ext4 comparison](arm64-tick-autosave.md) used the same JAR, plugin and synthetic seed. Tick p99 increased in every ARM64 pair.

**Keep the fixed policy.** The candidate passed zero of three pairs. Every candidate spent longer inside the blocking save commands and used more JVM CPU time. Comparing group medians, total time inside the commands increased 7.27%, tick p99 rose 3.91% and JVM CPU time rose 17.35%. Across 1,080 measured ticks per policy, 104 fixed ticks and 105 candidate ticks exceeded 50 ms.

| Execution order | Save total (ms) | Tick p99 (ms) | Longest tick (ms) | Ticks over 50 ms | JVM CPU (ms) | Eligible repacks |
|---|---:|---:|---:|---:|---:|---:|
| [Fixed 1](results/tick-autosave/fixed1.json) | 2,250.67 | 79.15 | 101.15 | 33 | 4,610 | 8,882 |
| [Tick 1](results/tick-autosave/tick1.json) | 2,414.36 | 82.93 | 100.34 | 35 | 5,410 | 9,636 |
| [Tick 2](results/tick-autosave/tick2.json) | 2,587.05 | 82.24 | 129.89 | 36 | 5,130 | 9,619 |
| [Fixed 2](results/tick-autosave/fixed2.json) | 2,484.46 | 84.00 | 92.42 | 36 | 4,710 | 8,981 |
| [Fixed 3](results/tick-autosave/fixed3.json) | 2,246.87 | 72.73 | 85.06 | 35 | 4,370 | 8,977 |
| [Tick 3](results/tick-autosave/tick3.json) | 2,333.53 | 78.90 | 102.47 | 34 | 5,840 | 9,661 |

Each candidate registered 463 scheduler windows including preparation and warmup. The scheduler deferred work on 44, 42 and 42 world visits respectively. No positive slice overran after the initial status sample. Startup did record an overrun in each run. Peak observed overdue age since boot was 9, 8 and 8 ticks. No catch-up was necessary. The slice covers only incremental main-thread work. Explicit flushes can still stall a tick.

Each candidate also had more eligible palette repacks. The counter includes unrelated chunk activity and cannot identify duplicate snapshots of the same chunk. A useful next measurement is how often the same chunk becomes dirty again between an incremental submission and a flush. Compare work per edit and worker queue age before tuning the slice.

The test used x86-64 WSL2, Linux 6.18.58.1, Temurin 25.0.3+9, one JVM-visible processor, one Moonrise worker, a 512–2,150 MiB heap and a 6 GB cgroup with swap disabled. Each fresh JVM used an isolated loopback network, a separate Btrfs image with `compress=zstd:-1`, standard DEFLATE MCA files, a five-tick interval and a four-chunk cap. Native acceleration stayed OFF. Each trial ran 36 blocking saves over 360 measured ticks. Each save followed edits by nine ticks.

All six trials verified 98,688 positions after restart and again in a separate seed copy with the region captured before shutdown. All unmounted images passed read-only Btrfs checks and contained Zstd extents. This synthetic test did not measure physical ARM64 performance, multi-world player traffic, plugin event ordering, power loss or sustained worker queue depth.

```bash
python3 tools/benchmark/mounted_summary.py --tick-rounds \
  docs/results/tick-autosave/{fixed1,tick1,tick2,fixed2,fixed3,tick3}.json
```
