# Early world data writes on Galaxy A23 ARM64

2026-12-21 · SM-A235N · Android 14 · Termux OpenJDK 25.0.5.1 · ArmoraMC 26.3 · patch 0049

**Keep both new switches opt-in and include them in the next physical ARM64 Linux trial.** On the phone, `earlyWorldData` removed the per-world saved-data wait from the forced save. It cut the median blocking command by 20.4%. Adding `cacheDiskStore` brought the reduction to 23.1% and lowered pooled tick p99 by 19.1%. All six early runs beat all three controls. Every measured save tick still exceeded 50 ms in every arm. The change shortens stalls but does not bring a forced save within the tick budget.

The shared ARM64 Linux KVM failed its headroom check in the previous session, so it received no load. This experiment covers one client on a phone and does not establish dedicated ARM64 Linux or multiplayer performance.

## Where the unexplained 41 ms went

[Patch 0049](../purpur-server/minecraft-patches/features/0049-ArmoraMC-early-world-data.patch) extends `-Darmoramc.trackWorldFlush=true` with per-command world event, chunk loop, final queue drain, region sync, saved-data file count and low disk space check timings. It also times the whole `saveEverything` call. On the phone control, the previously unmeasured time consisted of:

| Control median per command | ms |
|---|---:|
| Waiting for per-world saved data, serial | 17.97 |
| World event and saved-data snapshot on the server thread | 8.34 |
| Command dispatch and messages outside `saveEverything` | 9.06 |
| `Files.getFileStore` and usable space in the low disk space check | 6.25 |

Each save wrote ten world files: `chunk_tickets`, `world_clocks` and `paper:level_overrides` in all three dimensions, and `weather` in the Overworld. Game time and clocks change every tick, so skipping unchanged bytes would only help the ticket file, which [patch 0030](arm64-ticket-writes.md) already covers. The chunk phase took 45.72 ms. It split into a 10.73 ms holder loop over 1,089 holders that saved nine chunks, a 21.20 ms final queue drain and 11.17 ms of region syncs.

## What changes

Both switches apply only to explicit forced flushes outside shutdown, such as `save-all flush`. Autosave, single-world saves and closing saves keep their existing paths. With both switches absent, the server runs the existing code apart from timing guards.

- `-Darmoramc.earlyWorldData=true` fires every world's `WorldSaveEvent` and submits its saved-data snapshot before the first chunk pass. Chunk passes follow in the same world order. The batch waits for all saved-data futures before the command returns, as `parallelWorldFlush` does. Writes therefore overlap the Overworld chunk pass instead of trailing it. A plugin that edits another world from a later world's save event now has those blocks saved in the same flush. Previously they waited for the next save.
- `-Darmoramc.cacheDiskStore=true` keeps the level directory's `FileStore` for the low disk space check after each save. It still reads usable space every call, but no longer resolves the mount table each time. A lookup failure clears the cache and keeps the old "unknown means enough space" result.

## Paired runs in execution order

| Trial | Command ms | World data wait ms | Chunk phase ms | Disk check ms | Tick p99 ms | Worst ms | Ticks over 50 ms / 200 |
|---|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/android-world-data/base1.json) | 138.69 | 19.15 | 45.72 | 6.06 | 189.22 | 202.08 | 23 |
| [par1](results/android-world-data/par1.json) | 117.43 | 5.53 | 47.59 | 5.46 | 175.21 | 190.36 | 20 |
| [early1](results/android-world-data/early1.json) | 102.23 | 0.01 | 37.36 | 5.04 | 148.20 | 183.96 | 21 |
| [disk1](results/android-world-data/disk1.json) | 106.75 | 0.01 | 47.56 | 0.10 | 150.89 | 182.61 | 23 |
| [disk2](results/android-world-data/disk2.json) | 102.95 | 0.01 | 39.79 | 0.11 | 136.60 | 164.48 | 22 |
| [early2](results/android-world-data/early2.json) | 113.40 | 0.01 | 40.23 | 5.52 | 162.87 | 170.02 | 21 |
| [par2](results/android-world-data/par2.json) | 129.45 | 6.61 | 47.52 | 6.03 | 184.86 | 192.69 | 23 |
| [base2](results/android-world-data/base2.json) | 137.91 | 17.66 | 41.36 | 6.35 | 173.04 | 202.32 | 20 |
| [early3](results/android-world-data/early3.json) | 109.78 | 0.01 | 44.20 | 4.75 | 180.95 | 235.73 | 21 |
| [base3](results/android-world-data/base3.json) | 129.37 | 17.97 | 46.27 | 6.25 | 178.60 | 203.93 | 22 |
| [disk3](results/android-world-data/disk3.json) | 106.04 | 0.01 | 37.52 | 0.11 | 141.26 | 169.61 | 20 |
| [par3](results/android-world-data/par3.json) | 122.75 | 5.70 | 48.72 | 5.26 | 166.83 | 196.46 | 21 |

Within each round, early reduced command time by 26.3%, 17.8% and 15.1% relative to the control. Early with the cached store reduced it by 23.0%, 25.3% and 18.0%. The existing `parallelWorldFlush` reduced it by 15.3%, 6.1% and 5.1%.

| Arm median | Control | Parallel | Early | Early + disk store |
|---|---:|---:|---:|---:|
| Blocking command, ms | 137.91 | 122.75 | 109.78 | 106.04 |
| `saveEverything`, ms | 127.99 | 114.32 | 103.44 | 96.48 |
| Player pass, ms | 36.09 | 35.18 | 32.80 | 34.95 |
| Global save, ms | 8.50 | 7.76 | 7.65 | 7.90 |
| World data preparation, ms | 8.24 | 8.15 | 8.69 | 8.75 |
| World data wait, ms | 17.97 | 5.70 | 0.01 | 0.01 |
| Chunk phase, ms | 45.72 | 47.59 | 40.23 | 39.79 |
| Chunk loop / queue drain / region sync, ms | 10.73 / 21.20 / 11.17 | 6.89 / 26.61 / 11.16 | 7.97 / 21.15 / 5.86 | 7.11 / 22.99 / 9.29 |
| Low disk space check, ms | 6.25 | 5.46 | 5.04 | 0.11 |
| Command p90 / max over 60, ms | 156.71 / 177.16 | 143.59 / 172.74 | 130.60 / 185.39 | 120.44 / 139.12 |
| Ticks over 50 ms / 600 | 65 | 64 | 63 | 65 |
| Over 50 ms on the 60 save ticks | 60 | 60 | 60 | 60 |
| Tick p99, ms | 186.60 | 175.66 | 164.25 | 150.89 |
| Worst tick, ms | 203.93 | 196.46 | 235.73 | 182.61 |
| TPS | 19.992 | 19.992 | 19.994 | 19.989 |
| JVM CPU, s | 15.85 | 16.01 | 16.00 | 15.90 |
| Sampled peak heap, MiB | 364.66 | 363.08 | 367.57 | 367.22 |
| End RSS, MiB | 856.94 | 871.09 | 860.16 | 854.12 |
| Process write, MiB | 5.65 | 5.85 | 6.32 | 5.82 |

Timing rows use medians of three per-run medians over 20 measured saves. Ticks, p99 (nearest rank), the worst tick and TPS pool three 200-tick windows per arm. With early submission the final saved-data wait fell to about 10 µs, so the writes finished within the chunk pass. The early arm's region syncs were shorter, but the cached-store arm did not repeat this consistently, so this report does not attribute it. Early3 recorded the worst single tick, 235.73 ms. The cached-store arm had the lowest worst tick and command maximum. CPU, heap, RSS and write volume stayed within run-to-run variation. Battery temperature rose from 26.6 °C to 28.2 °C across the series. The order of arms was rotated each round.

## Integrity

- Every run checked current and backup `level.dat` headers, player XP 25 and 24, jump count 125 and the mine-stone criterion over ADB before disconnect. No `Failed to save`, `Could not save data` or flush exceptions were logged.
- After the final save, MCProbe logged each world's game time. The `paper:level_overrides` file captured before disconnect matched it in all three dimensions in all 12 runs. This confirms that every world's last flush completed with its newest snapshot before the command returned.
- The third run of each arm restarted the same world, reconnected and passed `mcfiles verify`.
- The [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed all three permission, reconnect and restart stages on Windows x64, using the same server binary with both switches enabled and native mode off.
- `WorldFlushChecks` passed for all eight combinations of `parallelWorldFlush`, `earlyWorldData` and `trackWorldFlush`. The Python benchmark suite passed.

## Reproduction

Build the Paperclip JAR with patch 0049. SHA-256 `b524afb33e6ccab50b4d9586d7b66f6e7c626e81cee7412c06e4f829b81e68f7` was used for all 12 runs. Build the [file probe](../integration-tests/files/FileFlushProbe.java) against the patched classes, using its [descriptor](../integration-tests/files/plugin.yml), and use the Mojang cache from the [player JSON experiment](windows-player-json.md#verification-and-reproduction). Every record stores all three hashes.

Push the Termux OpenJDK 25 layout to `/data/local/tmp/armora-wp/android` and preloaded libraries to `/data/local/tmp/armora-wp/libraries`. Then run [`file_flush_phone.py`](../tools/benchmark/file_flush_phone.py) once per trial with a new `--name`. It creates a fresh directory per JVM and binds only the phone's loopback. It forwards TCP 25598 without rebinding, runs `mcfiles json` and stores the JSON next to the console log. Add `--restart` for the third round. Pass each property as `--prop=-Darmoramc.NAME=VALUE`:

```text
trackWorldFlush=true trackSaveQueue=true trackSectionNbt=true warmBlockData=true flushSectionNbt=true
trackFlushPriority=true trackFlushWork=true trackFlushAllocations=true trackFileFlush=true
shareFlushPalettes=false compactNbt=true leanSnapshot=false shortFlushWindow=false assistPartialFlush=false
stageFileFlush=false parallelRegionForce=false trackPlayerJson=true fastPlayerJson=false
```

The arms set `parallelWorldFlush`, `earlyWorldData` and `cacheDiskStore` to false/false/false, true/false/false, false/true/false and false/true/true. The driver fixes Serial GC, two JVM-visible processors, a 64 MiB initial and 768 MiB maximum heap, one Moonrise worker and disabled perf data and container detection. Summarize with [`world_phase_summary.py`](../tools/benchmark/world_phase_summary.py). `worldSamples` columns are listed in each record. The first five rows of every array are warmups.

## Next

The largest remaining server-thread costs in a forced save are the player pass (33–36 ms) and the chunk queue drain (21–23 ms). The drain waits for the I/O worker to serialize, compress and write about ten chunk and entity records. Command dispatch outside the save takes 7–9 ms, and world data preparation takes about 8.5 ms. Repeat the early and cached-store arms with representative players and plugins on dedicated ARM64 Linux before considering a default.
