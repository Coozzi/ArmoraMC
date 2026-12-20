# Reducing chunk NBT allocations on Windows x64

**Keep `armoramc.compactNbt` off by default.** Patch 0044 is an experiment after v1.0.0-alpha. It targets transient heap allocation during chunk saves. This single-player test does not establish capacity or sustained performance on physical ARM64.

## What changes

- The singleton palette writer keeps an immutable string leaf and the shape of a previously encoded value. It builds a fresh list and small maps for each reuse, avoiding recursive NBT copies. This requires an active palette writer, here `armoramc.flushSectionNbt=true`. Complex entries still use the codec. No cross-chunk sharing is enabled by this switch.
- The chunk writer reserves space for section and post-processing lists. Mutable arrays and lists remain isolated.
- Moonrise already batches binary NBT writes. Inside its non-null chunk write scope the region DEFLATE stream skips a second 8 KiB buffer. Compression level, codec ID, close and save barriers stay unchanged. This and the list sizing also apply outside explicit flushes. Other region types and unscoped streams keep their buffering. Large writes could already bypass the extra buffer.

## Connected route

The same Paperclip JAR and probe ran in six fresh flat worlds, in the order below. Both arms used warm block data and live-flush palette reuse. Only `compactNbt` changed. Each [route](player-route.md#workload) delivered 72 chunks, serialized and encoded 198 chunks at flush and recorded no fast streams or shared hits. There were 8,118 palette reuses per run except for 8,182 in base3. Two identical reads captured the region before shutdown. All 768 edited positions passed independent recovery across six captures.

| Run | JVM MiB allocated | Main MiB allocated | Flush ms | Serialization sum ms | Mean queue age ms | Final drain ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/windows-compact-nbt/base1.json) | 22.535 | 8.441 | 358.12 | 31.92 | 59.97 | 158.36 | 2 |
| [compact1](results/windows-compact-nbt/compact1.json) | 19.836 | 8.449 | 191.75 | 20.05 | 20.40 | 29.11 | 1 |
| [compact2](results/windows-compact-nbt/compact2.json) | 19.756 | 8.439 | 145.10 | 13.60 | 15.96 | 25.30 | 1 |
| [base2](results/windows-compact-nbt/base2.json) | 22.818 | 8.445 | 488.77 | 24.08 | 24.02 | 28.91 | 1 |
| [base3](results/windows-compact-nbt/base3.json) | 22.340 | 8.215 | 316.26 | 25.67 | 18.38 | 24.83 | 3 |
| [compact3](results/windows-compact-nbt/compact3.json) | 19.981 | 8.446 | 238.31 | 18.76 | 15.65 | 28.04 | 3 |

| Metric | Base | Compact |
|---|---:|---:|
| JVM allocated during flush, MiB | 22.535 | 19.836 |
| Server thread allocated during flush, MiB | 8.441 | 8.446 |
| Blocking command, ms | 358.12 | 191.75 |
| Chunks per command second | 552.9 | 1032.6 |
| Chunk phase, ms | 101.67 | 85.97 |
| Summed serialization, ms | 25.67 | 18.76 |
| Mean serialization queue age, ms | 24.02 | 15.96 |
| Final drain, ms | 28.91 | 28.04 |
| Partial + final drain, ms | 71.30 | 63.67 |
| Route TPS | 19.856 | 20.003 |
| Tick p99, ms | 14.17 | 10.20 |
| Worst tick, ms | 505.80 | 249.98 |
| Ticks >50 ms | 6/1149 | 5/1144 |
| Post-save p99, ms | 8.66 | 5.07 |
| Post-save ticks >50 ms | 1/360 | 1/360 |
| Route JVM CPU, s | 12.95 | 9.67 |
| Sampled peak heap, MiB | 494.44 | 489.92 |
| End process RSS, MiB | 413.88 | 455.01 |
| Process read, MiB | 0.033 | 0.034 |
| Process write, MiB | 9.786 | 9.826 |

Values are medians of three runs except pooled nearest-rank percentiles, worst ticks, counts and TPS (total ticks divided by total elapsed time). The route includes the blocking tick and 120 following ticks. Queue age divides summed waiting by serialization count. Tasks may overlap. Chunks per command second includes command overhead. Process I/O includes buffered activity on Windows.

The optional [probe](../integration-tests/route/RouteProbe.java) samples JDK thread allocation counters around the console command. The server thread is included in the JVM total. Concurrent Java work contributes to that total. Neither counter measures retained memory or native allocation. Background load, compilation and working-set trimming varied across runs.

## Interpretation

All three pairs allocated less during the command. The median reduction was 2.70 MiB (12.0%) across Java threads, with nearly unchanged main-thread allocation. The command and summed serialization also took less time in every pair. The command still exceeded 50 ms in all six runs. Even with lower pooled post-save p99, both arms had one over-budget follow-up tick. End RSS rose by 41 MiB at the median. Base1 had an unusually low end RSS of 107 MiB. The variation in host load and the small sample make the observed 46.5% reduction in command time a poor predictor of production speedup.

- [SectionPaletteBench](../integration-tests/native/SectionPaletteBench.java) encoded 198 synthetic chunks with 24 singleton sections each. Without sharing between chunks, median thread allocation fell from 5,607,360 to 4,422,528 bytes per batch. With sharing it fell from 5,587,320 to 3,990,760 bytes. Each JVM alternated sharing modes, warmed up for 40 rounds and measured 20 rounds of ten batches.
- The region writer produced identical compressed bytes and decoded NBT for eight chunks from base1, nine boundary payloads and one small tag, in both modes. In the compact JVM the unscoped writer allocated 13,901 bytes per chunk and the scoped writer 5,701 (400 samples each after warmup). The intermediate buffer copied **zero** payload bytes on the eight large chunks even in the original path. The small tag containing a 1,024-byte array took 1,045 bytes of intermediate copies in the buffered path. Removing the buffer saves allocation even when writes already bypass it.
- The [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed all three stages in a separate loopback world using the same server binary with compact NBT, warm block data and live-flush palette reuse enabled, and native mode OFF. This covered permissions, reconnects and restarts.

Before enabling this by default, repeat on an isolated physical ARM64 host with multiple players, mixed palettes, ordinary autosaves and live flushes. Include an unmodified control and check recovery after restarting.

## Reproduce

Follow the [route and pre-stop recovery procedure](arm64-route-flush.md#test-design) on a disposable loopback fixture with Temurin 25.0.3, Windows x64, one Moonrise worker, below-normal launcher priority and native mode OFF. Set these JVM options for the test process only, toggling the last property.

```text
-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true
-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true
-Darmoramc.trackFlushWork=true -Darmoramc.trackFlushAllocations=true
-Darmoramc.shareFlushPalettes=false -Darmoramc.shortFlushWindow=false -Darmoramc.compactNbt=false
```

Run [CompactNbtChecks](../integration-tests/terrain/CompactNbtChecks.java) with a captured route region path and the server classpath, once per flag value. It compares the actual region writer inside and outside a chunk task for identical input, tests readback, and samples thread allocations after warmup. Independent routes can produce different region hashes and payload lengths.
