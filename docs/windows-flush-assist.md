# Assisting chunk serialization during partial drains

**Keep assistance off.** At each threshold the partial drain finished sooner in two of three pairs. The median fell by 70.4% at 100 and 15.3% at 32. However, the full command took longer in five of six pairs. The medians increased by 13.4% and 12.7% respectively. Every command tick exceeded 50 ms.

The main thread claimed 131–163 of 198 serialization tasks per assisted run. Main-thread allocation rose by about 68%, while JVM-wide allocation rose by less than 1% at both thresholds. Compression queue age, final drain time and time outside the chunk phase also increased at the median. The parts of the command outside the chunk phase include work before assistance starts. This screen cannot attribute their variation to the new option.

All runs are included. Base3 recorded a 966 ms tick. Both3 spent 287 ms in assisted execution alone. Each arm had slow ticks before the command in at least one trial. The only over-budget tick in the post-save windows was 68 ticks after the command in Both1. These short, noisy Windows trials cannot establish sustained ARM64 performance.

## Design

Patch 0046 adds `-Darmoramc.assistPartialFlush=true` for explicit live flushes. When the region task count exceeds the current partial drain target, the main thread tries to claim one already scheduled serialization task from the same world and flush. It rechecks the region task count after each success. When the queue offers no more work the original backoff applies. No threshold is raised. The main thread never polls the shared executor for arbitrary work.

The bounded [handle queue](../purpur-server/src/main/java/org/mcserver/acceleration/FlushAssist.java) remembers at most threshold + 1 tasks in submission order. Discarding a handle never cancels the scheduled task. Execution uses concurrentutil's task claim so a worker that won the race keeps the task. Only copied snapshots are eligible. Compression, region writes, final drain and storage flush retain their existing paths. Unload, autosave, shutdown and emergency saves do not create this queue.

[FlushAssistChecks](../integration-tests/native/FlushAssistChecks.java) covers enablement, eviction, unrelated work, cancellation, concurrent claims of 10,000 tasks and executor totals. Run against concurrentutil 1.3.3 with assistance and priority tracking independently on and off.

## Execution order

Base and Assist use the existing 100-task threshold. Short and Both use 32. Assist and Both enable the new option. Compare within each threshold. The controls use the same binary with assistance disabled. The [earlier live snapshot experiment](windows-live-snapshot.md) used a different set of switches.

Each run delivered 72 chunks, recorded 198 snapshots, serializations and encodes, reused 8,118 singleton palettes and used neither fast compression nor shared templates. Independent pre-stop region checks passed at all 1,536 positions across the twelve captures.

A separate loopback [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) on this binary passed all three permission, reconnect and restart stages with assistance and the 32-task window enabled, native mode OFF.

| Run | Claimed | Assist ms | Partial ms | Final ms | Drains ms | Command ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/windows-flush-assist/base1.json) | 0 | 0.00 | 119.00 | 14.40 | 133.40 | 239.83 | 1 |
| [assist1](results/windows-flush-assist/assist1.json) | 146 | 41.19 | 68.93 | 46.69 | 115.63 | 342.29 | 1 |
| [short1](results/windows-flush-assist/short1.json) | 0 | 0.00 | 63.25 | 6.37 | 69.61 | 192.06 | 2 |
| [both1](results/windows-flush-assist/both1.json) | 150 | 11.07 | 47.78 | 9.84 | 57.62 | 216.52 | 3 |
| [both2](results/windows-flush-assist/both2.json) | 163 | 19.12 | 47.96 | 5.07 | 53.03 | 212.86 | 1 |
| [short2](results/windows-flush-assist/short2.json) | 0 | 0.00 | 51.18 | 6.44 | 57.62 | 168.86 | 1 |
| [assist2](results/windows-flush-assist/assist2.json) | 152 | 16.97 | 35.24 | 26.61 | 61.85 | 207.21 | 4 |
| [base2](results/windows-flush-assist/base2.json) | 0 | 0.00 | 23.59 | 31.60 | 55.19 | 153.38 | 1 |
| [short3](results/windows-flush-assist/short3.json) | 0 | 0.00 | 56.64 | 7.94 | 64.58 | 236.80 | 2 |
| [base3](results/windows-flush-assist/base3.json) | 0 | 0.00 | 244.93 | 41.95 | 286.88 | 925.55 | 2 |
| [both3](results/windows-flush-assist/both3.json) | 131 | 287.10 | 324.34 | 11.27 | 335.61 | 606.81 | 1 |
| [assist3](results/windows-flush-assist/assist3.json) | 151 | 14.64 | 28.25 | 114.31 | 142.56 | 271.99 | 2 |

| Metric | Base | Assist | Short | Both |
|---|---:|---:|---:|---:|
| Claimed tasks | 0 | 151 | 0 | 150 |
| Assist time, ms | 0.00 | 16.97 | 0.00 | 19.12 |
| Partial drains including assists, ms | 119.00 | 35.24 | 56.64 | 47.96 |
| Partial drains excluding successful assists, ms | 119.00 | 18.27 | 56.64 | 36.71 |
| Final drain, ms | 31.60 | 46.69 | 6.44 | 9.84 |
| Partial + final drain, ms | 133.40 | 115.63 | 64.58 | 57.62 |
| Chunk phase, ms | 155.21 | 157.51 | 87.75 | 81.89 |
| Command outside chunk phase, ms | 84.62 | 123.78 | 104.30 | 135.49 |
| World saved-data wait, ms | 23.28 | 36.51 | 23.07 | 34.61 |
| Command outside timed world scope, ms | 55.15 | 75.02 | 68.32 | 93.09 |
| Blocking command, ms | 239.83 | 271.99 | 192.06 | 216.52 |
| Chunks per command second | 825.6 | 728.0 | 1031.0 | 914.5 |
| Snapshot construction, ms | 11.05 | 12.72 | 7.78 | 12.73 |
| Summed serialization, ms | 16.12 | 21.93 | 25.69 | 27.50 |
| Mean serialization queue age, ms | 44.27 | 15.06 | 6.65 | 1.40 |
| Mean compression queue age, ms | 0.00 | 5.33 | 0.00 | 1.44 |
| Route TPS | 19.748 | 19.964 | 19.908 | 19.878 |
| Tick p99, ms | 11.01 | 8.90 | 14.57 | 17.54 |
| Worst tick, ms | 966.20 | 355.76 | 429.88 | 630.51 |
| Ticks >50 ms | 4/1144 | 7/1162 | 5/1150 | 5/1148 |
| Post-save p99, ms | 6.92 | 5.44 | 7.98 | 19.12 |
| Worst post-save tick, ms | 13.86 | 6.08 | 34.80 | 200.81 |
| Post-save ticks >50 ms | 0/360 | 0/360 | 0/360 | 1/360 |
| JVM CPU, s | 10.58 | 10.30 | 11.09 | 11.91 |
| Main thread allocation, MiB | 8.439 | 14.188 | 8.440 | 14.125 |
| JVM allocation, MiB | 19.906 | 20.079 | 19.878 | 20.028 |
| Sampled peak heap, MiB | 471.05 | 486.69 | 481.37 | 477.53 |
| End RSS, MiB | 421.63 | 377.14 | 428.98 | 428.39 |
| Process read, MiB | 0.042 | 0.042 | 0.042 | 0.028 |
| Process write, MiB | 9.747 | 8.968 | 8.986 | 8.982 |

Values are medians of three trials except pooled nearest-rank percentiles, worst ticks, counts and TPS (total ticks divided by total elapsed time). Partial timing includes the successful task executions. Subtracting those executions still leaves failed claims, polling and backoff. Each combined drain is calculated before taking the median. Summed serialization spans concurrent tasks. Allocation covers the command, CPU and process I/O cover the route. The saved-data wait and command time outside the timed world scope are components of non-chunk time. Windows process I/O includes buffered operations and working-set trimming affects RSS.

## Reproduction

Use a fresh disposable loopback world for every [connected route](player-route.md#workload) and follow the [pre-stop recovery procedure](arm64-route-flush.md#test-design). Verify each region capture with TerrainRecovery in route mode after two identical pre-stop reads. Run the same server and probe with Temurin 25.0.3 on Windows x64, one Moonrise worker, below-normal launcher priority and native mode OFF. Change only the last two properties.

```text
-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true
-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true
-Darmoramc.trackFlushWork=true -Darmoramc.trackFlushAllocations=true
-Darmoramc.shareFlushPalettes=false -Darmoramc.compactNbt=true -Darmoramc.leanSnapshot=false
-Darmoramc.shortFlushWindow=false -Darmoramc.assistPartialFlush=false
```

Before activation, repeat with multiple players, mixed terrain, block entities and sustained load on isolated physical ARM64 Linux hardware. The number of workers changes how much serialization work remains available to claim.
