# Tick budget autosave on ARM64

**Keep the fixed cap on ARM64.** The tick budget policy passed zero of three pairs. Its per-run median tick p99 rose from 37.40 to 40.91 ms (+9.39%). JVM CPU time fell from 5,130 to 4,860 ms (−5.26%), and time spent in 36 blocking save commands rose from 1,102.63 to 1,120.03 ms (+1.58%). CPU time fell in two pairs and rose in one.

## Results in execution order

| Trial | Save total (ms) | Tick p99 (ms) | Longest tick (ms) | Ticks over 50 ms | JVM CPU (ms) | Max sampled heap (MiB) |
|---|---:|---:|---:|---:|---:|---:|
| [Fixed 1](results/arm64-tick-autosave/fixed1.json) | 1,069.60 | 35.26 | 54.57 | 1 | 5,130 | 400.94 |
| [Tick 1](results/arm64-tick-autosave/tick1.json) | 1,056.89 | 37.04 | 45.84 | 0 | 4,860 | 398.59 |
| [Tick 2](results/arm64-tick-autosave/tick2.json) | 1,120.03 | 40.91 | 78.53 | 1 | 5,080 | 388.44 |
| [Fixed 2](results/arm64-tick-autosave/fixed2.json) | 1,102.63 | 37.40 | 72.28 | 1 | 4,540 | 387.02 |
| [Fixed 3](results/arm64-tick-autosave/fixed3.json) | 1,116.98 | 37.81 | 64.42 | 1 | 5,210 | 376.08 |
| [Tick 3](results/arm64-tick-autosave/tick3.json) | 1,143.87 | 43.48 | 51.09 | 1 | 4,650 | 386.59 |

The candidate exceeded the 2% p99 regression limit in all three pairs (+5.07%, +9.39%, +15.00%). It saved faster only in the first. Across 1,080 measured ticks per policy, two candidate ticks and three fixed ticks exceeded 50 ms. That one-tick difference is too small to establish fewer stalls. The longest observed tick was 78.53 ms with the candidate and 72.28 ms with the fixed cap.

In 463 scheduler windows per candidate including warmup, the number of deferrals was 9, 7 and 10. Positive slices overran 1, 1 and 0 times. No holder needed the overdue path. Peak observed overdue age including startup was 12, 8 and 10 ticks. The test rarely exhausted the budget. A sustained workload with concurrent chunk changes across worlds would provide stronger evidence for this policy.

Every trial checked 98,688 positions after a normal restart and again on a separate seed copy with the region captured before shutdown. All checks passed. The maximum observed cgroup memory was 1,118,416,896 bytes with zero OOM kills. No production worlds or live players participated. The test cannot establish bare-metal or power-loss behavior.

```bash
python3 tools/benchmark/mounted_summary.py --tick-rounds \
  docs/results/arm64-tick-autosave/{fixed1,tick1,tick2,fixed2,fixed3,tick3}.json
```

## Test environment

The [tick budget scheduler](tick-autosave.md) ran on a shared AArch64 KVM guest with four virtual CPUs, virtual block storage, Linux 7.0 and OpenJDK 25.0.5.1. The benchmark used a private ext4 directory and standard MCA files with DEFLATE. It did not mount a new filesystem. The server JAR, MCProbe and synthetic seed had the same SHA-256 digests as the x86-64 WSL2 test. The storage stack, JVM build, CPU scheduling and host differed. Compare policies within each environment.

Each test process ran unprivileged with loopback networking only, an idle CPU weight, a one-CPU quota, idle I/O priority, a 6 GB memory cap and swap disabled. The harness ran one JVM at a time with a 512–2,150 MiB heap, one JVM-visible processor and one Moonrise worker. Native acceleration stayed OFF. This measures Java scheduling on ARM64. It does not measure NEON throughput.

The first trial completed and the load check paused the series before the next trial. Subsequent trials ran individually after CPU, I/O and memory pressure dropped. No partial timing result was used. The [reproduction procedure](benchmarking.md#repeat-the-tick-budget-comparison-on-ext4) uses three pairs in alternating order. Each trial covers 360 measured ticks and 36 blocking saves, each nine ticks after edits. Both policies use the same test-only interval of five ticks and cap of four chunks per tick.
