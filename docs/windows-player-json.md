# Player statistics and advancement saves

**Keep the feature off.** In this Windows x64 screen the two JSON paths together took less time in all three pairs. Median combined time fell 26.1% and the player pass fell 11.9%. The full command took 3.5% longer at the median, with higher pooled p99 and worst ticks. Two fewer ticks exceeded 50 ms, but the results do not justify activation.

The advancement path skipped 51 of 60 measured writes, with no skip at a grant or revoke. Its median time fell 63.5%. Statistics encoding fell 21.9%, but statistics file work rose and total statistics time increased 24.5%. The workload changed the jump count on every save and required a statistics write each time. Only the combined switch was tested, so its effect on command time cannot be assigned to either change alone.

## What changes

Patch 0048 adds `-Darmoramc.fastPlayerJson=true` to the player pass of explicit live forced flushes. It is off by default. Incremental, individual and shutdown saves retain the upstream writers. The two Spigot save-disable settings are checked before either optimization.

- The statistics path writes a JSON tree of registry type names, registry value names and integer counts, retaining DataVersion and the original pretty-printing policy. It falls back to the stock codec on a missing, noncanonical or duplicate key. Object member order can differ. Subclasses keep the original virtual serializer.
- The advancement path keeps a per-player snapshot of the data version, time zone, advancement IDs, completion flags, awarded criteria and timestamps. It reuses the result only after checking the existing file byte for byte. A missing file, differing bytes or changed progress requires the original advancement codec. Only snapshots within 256 fields and 16 KiB of encoded bytes are retained. Reload clears the cache. Network dirty sets are never consumed.
- Both paths are synchronous and use standard JSON files. The optimization can change the modification time observed by plugins because an unchanged file is no longer rewritten. As with the original writer, a concurrent external file editor can race a save.

## Repeated saves in execution order

Each fresh JVM uses one loopback client in a disposable flat world. The [probe](../integration-tests/files/FileFlushProbe.java) changes XP, one block and the jump statistic on each save. It grants, revokes and grants the mine-stone criterion at zero-based saves 6, 12 and 18. It runs five warmups and 20 measured commands ten ticks apart. The same server, plugin and Mojang cache hashes appear in all six records.

| Run | Stats ms | Advancements ms | Combined JSON ms | Player pass ms | Command ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|
| [fast1](results/windows-player-json/fast1.json) | 3.680 | 1.546 | 5.207 | 16.14 | 72.25 | 20 |
| [base1](results/windows-player-json/base1.json) | 2.765 | 2.973 | 5.720 | 18.32 | 56.12 | 19 |
| [base2](results/windows-player-json/base2.json) | 2.038 | 2.832 | 5.090 | 19.15 | 54.91 | 19 |
| [fast2](results/windows-player-json/fast2.json) | 2.544 | 1.035 | 3.762 | 19.24 | 56.82 | 17 |
| [fast3](results/windows-player-json/fast3.json) | 2.401 | 0.957 | 3.594 | 14.17 | 49.87 | 15 |
| [base3](results/windows-player-json/base3.json) | 2.044 | 2.584 | 4.766 | 18.33 | 50.46 | 16 |

| Metric | Instrumented control | Fast JSON |
|---|---:|---:|
| Statistics encoding, ms | 0.201 | 0.157 |
| Statistics file work, ms | 1.806 | 2.398 |
| Total statistics, ms | 2.044 | 2.544 |
| Advancement encoding and change detection, ms | 0.579 | 0.455 |
| Advancement file work, ms | 2.131 | 0.647 |
| Total advancements, ms | 2.832 | 1.035 |
| Combined JSON work, ms | 5.090 | 3.762 |
| Player pass including NBT, ms | 18.33 | 16.14 |
| Blocking command, ms | 54.91 | 56.82 |
| Commands >50 ms | 46/60 | 45/60 |
| TPS | 19.999 | 19.998 |
| Tick p99, ms | 74.90 | 84.95 |
| Worst tick, ms | 102.12 | 107.61 |
| Ticks >50 ms | 54/600 | 52/600 |
| JVM CPU, s | 5.39 | 5.47 |
| Sampled peak heap, MiB | 436.38 | 441.76 |
| End process RSS, MiB | 647.18 | 562.64 |
| Process read, MiB | 0.237 | 0.233 |
| Process write, MiB | 3.415 | 3.283 |

Times are medians of per-run medians. Totals are formed before taking medians. Counts, worst ticks, nearest-rank p99 and TPS pool three 200-tick windows per arm. Heap is sampled at save boundaries. CPU covers the measured window. Process I/O includes the five warmups, buffers and other server activity. End RSS is a single working-set sample. Encoding includes rendering, so large writes that overflow the buffered writer can include I/O. File work includes directory checks, opening, comparing, writing and closing as applicable.

## Verification and reproduction

[PlayerJsonChecks](../integration-tests/native/PlayerJsonChecks.java) compared JSON trees and decoded values against the stock statistics codec for 9,976 registry entries, including zero and signed integer limits. It checked partial and full advancement progress, revocation, missing and corrupt files, time-zone changes and the encoded size limit. Run the standalone check with both JSON flags enabled against the patched server classpath.

All three stages of the separate [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed with fast player JSON enabled, JSON tracking disabled and native mode OFF on the same server binary.

The [runner](../tools/benchmark/file_flush.py) reads both JSON files before logout, checks a jump count of 125, a completed mine-stone criterion with a timestamp, matching data versions, and XP levels 25 and 24 in current and backup NBT. In the last run of each mode it restores the pre-logout JSON in the disposable fixture after shutdown and verifies both markers through Bukkit on a new connection after restart.

Use Temurin 25 on Windows x64, one Moonrise worker, below-normal launcher priority and native mode OFF. Build the probe against the patched classes with its [descriptor](../integration-tests/files/plugin.yml). Run `python tools/benchmark/file_flush.py SERVER CACHE PROBE OUTPUT --accept-eula --player-json` in a fresh test environment. Add `--restart` for the final pair. Toggle only the final property.

```text
-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC
-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true
-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true
-Darmoramc.trackFlushWork=true -Darmoramc.trackFlushAllocations=true -Darmoramc.trackFileFlush=true
-Darmoramc.shareFlushPalettes=false -Darmoramc.compactNbt=true -Darmoramc.leanSnapshot=false
-Darmoramc.shortFlushWindow=false -Darmoramc.assistPartialFlush=false
-Darmoramc.stageFileFlush=false -Darmoramc.parallelRegionForce=false
-Darmoramc.trackPlayerJson=true -Darmoramc.fastPlayerJson=false
```

Each jsonSamples row contains encoding nanoseconds, file work nanoseconds, optimized count and successful save count for statistics, then those four fields for advancements. The latter optimized count means a verified skipped write. The first five rows are warmups. See the [file flush benchmark](windows-file-flush.md) for the original command sample schema. These tests cover a short Windows workload with one player, not sustained physical ARM64 Linux or multiplayer capacity.
