# Live chunk snapshots and save queue latency

Patch 0045 adds an opt-in snapshot path for explicit live flushes. The server still owns the world and takes each snapshot on the main thread before calling the save hook and queuing serialization. No save is deferred beyond the original completion barrier.

**Keep both options off for normal play.** Lean reduced main-thread allocation in all three rounds, but the command finished later than Base in every round. Both reduced mean queue age in all three rounds compared with either control. Its median command took 24.5% longer than Base. Median partial drain time rose from 27.68 to 53.00 ms. The earlier waits more than offset the shorter final drain. Neither candidate established a repeatable reduction in snapshot latency. Every command tick exceeded 50 ms.

## Scope and controls

- **Base** uses the [compact NBT experiment](windows-compact-nbt.md) with block data warmup and live-flush palette reuse.
- **Lean** adds `-Darmoramc.leanSnapshot=true`. The detached section still copies both palettes and the usual counters. It defers the empty ticking-block list and its index until first use. Live sections and ordinary copies keep eager lists. Section subclasses keep their own copy behavior. The snapshot reserves section capacity, enumerates block entity positions once and copies nonempty post-processing lists directly.
- **Both** adds the existing `-Darmoramc.shortFlushWindow=true` to Lean. The existing partial drain policy checks after more than 32 additional saves and drains toward 32 outstanding tasks instead of using 100. This is not a hard limit on queue depth. Shutdown, emergency, unload and ordinary autosave paths retain their previous policies.

The extra nullable reference on each section and the list accessor branch are present in all three arms of this binary. A separate Java agent measured a 40-byte shallow section size with `Instrumentation.getObjectSize` on both the previous compact NBT build and this build on this JVM. This excludes referenced objects and does not measure accessor cost. Since patch 0070 every section creates its list of ticking blocks with the first entry, so the extra reference and the branch are gone. [LiveSnapshotChecks](../integration-tests/native/LiveSnapshotChecks.java) covers deferred list creation, mutation, recalculation, singleton and mixed sections, biome changes and offset isolation.

## Execution order

Each run delivered 72 chunks and recorded 198 snapshots, serializations and encodes, with zero fast streams and zero shared palette hits. Lean2 reused 8,182 palettes, all others 8,118. Independent pre-stop region checks verified 1,152 edited positions across nine captures.

The separate [LuckPerms 5.5.96 integration fixture](../integration-tests/smoke.py) passed all three permission, reconnect and restart stages with both options enabled on this binary and native mode OFF.

| Run | Snapshots | Main MiB allocated | Snapshot ms | Queue ms/task | Drains ms | Flush ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/windows-live-snapshot/base1.json) | 198 | 8.447 | 13.28 | 21.32 | 65.24 | 205.56 | 1 |
| [lean1](results/windows-live-snapshot/lean1.json) | 198 | 7.714 | 11.29 | 19.44 | 63.96 | 217.15 | 1 |
| [both1](results/windows-live-snapshot/both1.json) | 198 | 7.715 | 7.85 | 6.69 | 60.05 | 165.71 | 1 |
| [lean2](results/windows-live-snapshot/lean2.json) | 198 | 7.488 | 5.25 | 14.41 | 49.32 | 142.86 | 1 |
| [both2](results/windows-live-snapshot/both2.json) | 198 | 7.717 | 11.39 | 6.01 | 58.53 | 170.28 | 2 |
| [base2](results/windows-live-snapshot/base2.json) | 198 | 8.441 | 8.36 | 12.42 | 42.75 | 131.48 | 2 |
| [both3](results/windows-live-snapshot/both3.json) | 198 | 7.709 | 9.87 | 5.96 | 57.55 | 174.36 | 2 |
| [base3](results/windows-live-snapshot/base3.json) | 198 | 8.446 | 7.03 | 14.80 | 51.80 | 136.81 | 1 |
| [lean3](results/windows-live-snapshot/lean3.json) | 198 | 7.711 | 11.93 | 32.55 | 93.04 | 253.77 | 1 |

| Metric | Base | Lean | Both |
|---|---:|---:|---:|
| Main thread allocation, MiB | 8.446 | 7.711 | 7.715 |
| JVM allocation, MiB | 19.812 | 19.139 | 19.175 |
| Snapshot construction, ms | 8.36 | 11.29 | 9.87 |
| Summed serialization, ms | 13.95 | 24.77 | 16.73 |
| Mean serialization queue age, ms | 14.80 | 19.44 | 6.01 |
| Partial drains, ms | 27.68 | 37.85 | 53.00 |
| Final drain, ms | 24.12 | 26.11 | 6.43 |
| Partial + final drain, ms | 51.80 | 63.96 | 58.53 |
| Chunk phase, ms | 68.36 | 86.70 | 78.76 |
| Blocking command, ms | 136.81 | 217.15 | 170.28 |
| Chunks per command second | 1447.3 | 911.8 | 1162.8 |
| Route TPS | 19.995 | 19.997 | 19.994 |
| Tick p99, ms | 7.46 | 10.21 | 6.64 |
| Worst tick, ms | 215.51 | 264.54 | 182.25 |
| Ticks >50 ms | 4/1140 | 3/1141 | 5/1140 |
| Post-save p99, ms | 3.22 | 7.49 | 3.29 |
| Worst post-save tick, ms | 4.18 | 42.10 | 108.01 |
| Post-save ticks >50 ms | 0/360 | 0/360 | 1/360 |
| JVM CPU, s | 8.75 | 9.64 | 8.83 |
| Sampled peak heap, MiB | 471.91 | 479.80 | 455.40 |
| End RSS, MiB | 657.91 | 335.50 | 536.99 |
| Process read, MiB | 0.042 | 0.028 | 0.042 |
| Process write, MiB | 8.934 | 8.934 | 8.945 |

All figures are three-run medians except pooled nearest-rank percentiles, worst ticks, counts and TPS (total ticks divided by elapsed time). Snapshot time sums completed copies before the synchronous save hook. Queue age divides summed serialization wait by task count. Queued tasks overlap. The timed command includes work outside the chunk phase. JVM allocation includes other concurrent Java activity. Process I/O includes buffered operations. Windows working-set trimming and background load can affect RSS and timing.

## Reproduction

Use a fresh disposable loopback world for every [connected route](player-route.md#workload) and follow the [pre-stop recovery procedure](arm64-route-flush.md#test-design). The runner checks for two identical region reads before stopping the server. Verify each capture with TerrainRecovery in route mode. Run the same server and probe in all arms with Temurin 25.0.3 on Windows x64, one Moonrise worker, below-normal launcher priority and native mode OFF. Change only the final two properties as described above.

```text
-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true
-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true
-Darmoramc.trackFlushWork=true -Darmoramc.trackFlushAllocations=true
-Darmoramc.shareFlushPalettes=false -Darmoramc.compactNbt=true
-Darmoramc.leanSnapshot=false -Darmoramc.shortFlushWindow=false
```

For an activation decision repeat on isolated physical ARM64 Linux hardware with multiple players, mixed palettes, block entities, a pre-patch control and sustained load. Both switches stay off by default.
