# Overlapping chunk I/O with the player pass on Galaxy A23 ARM64

2026-12-22 · SM-A235N · Android 14 · Termux OpenJDK 25.0.5.1 · ArmoraMC 26.3 · patch 0050

**Keep `chunksBeforePlayers` opt-in. Make it the lead candidate for a physical ARM64 Linux trial.** On the phone it cut the median blocking `save-all flush` by 48.3% against the control and lowered pooled tick p99 by 38.6%. The final chunk queue drain fell from 23.30 ms to 1.20 ms. Adding the existing `stageFileFlush` and `fastPlayerJson` options did not move the median. It did lower the slowest commands: the 60-command maximum fell from 173.97 ms to 94.03 ms and p90 from 84.10 ms to 78.17 ms. Every save tick still exceeded 50 ms in every arm (59 or 60 of 60), so a forced save remains over budget.

This is one client on a phone. The shared ARM64 Linux KVM was not loaded. Dedicated ARM64 Linux and multiplayer behavior remain unverified.

## What changes

[Patch 0050](../purpur-server/minecraft-patches/features/0050-ArmoraMC-chunks-before-players.patch) adds `-Darmoramc.chunksBeforePlayers=true`. It applies only to explicit forced flushes outside shutdown, such as `save-all flush`. Autosave, single-world saves and closing saves keep their existing paths, and without the switch the existing order runs.

| Step | Existing order | `chunksBeforePlayers` |
|---|---|---|
| 1 | Player pass | Every world's `WorldSaveEvent` and saved-data submission |
| 2 | Global data and `level.dat` | Every world's chunk pass, submitting chunk writes without waiting |
| 3 | Per world: event, saved data, chunk pass, drain, region sync | Player pass |
| 4 | | Global data and `level.dat` |
| 5 | | Per world: chunk queue drain and region sync, then saved-data wait |

The I/O worker serializes, compresses and writes chunks while the server thread saves players and global data. Each world's event still precedes its saved-data snapshot and chunk pass. Players are still saved before `level.dat`, and region files are still synced last. The command returns only after all writes, drains and syncs finish. If a step throws, the batch still runs every deferred drain and waits for saved-data writes before propagating the error.

Two behavior differences matter for plugins. `WorldSaveEvent` now fires before the player and global passes instead of after them. Player changes a plugin makes in that event are therefore saved in this flush rather than the next one. The opt-in `PostFlushBudget` measures elapsed time from the chunk pass, so with this switch its window also includes the player and global passes.

## Paired runs in execution order

| Trial | Command ms | Player pass ms | Chunk loop ms | Queue drain ms | Region sync ms | Tick p99 ms | Worst ms | Ticks over 50 ms / 200 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/android-chunks-first/base1.json) | 118.90 | 34.86 | 6.62 | 24.20 | 8.45 | 182.49 | 216.49 | 22 |
| [early1](results/android-chunks-first/early1.json) | 103.81 | 35.49 | 7.35 | 22.85 | 7.46 | 149.50 | 184.13 | 22 |
| [chunks1](results/android-chunks-first/chunks1.json) | 68.94 | 11.87 | 22.93 | 1.51 | 5.17 | 115.04 | 193.90 | 23 |
| [full1](results/android-chunks-first/full1.json) | 70.76 | 14.01 | 12.16 | 0.10 | 3.38 | 104.38 | 186.38 | 23 |
| [full2](results/android-chunks-first/full2.json) | 69.34 | 12.16 | 15.11 | 0.50 | 3.68 | 106.28 | 172.46 | 22 |
| [chunks2](results/android-chunks-first/chunks2.json) | 66.59 | 12.92 | 16.49 | 1.20 | 3.80 | 96.58 | 153.26 | 22 |
| [early2](results/android-chunks-first/early2.json) | 101.50 | 31.13 | 9.56 | 24.79 | 7.47 | 139.48 | 171.61 | 23 |
| [base2](results/android-chunks-first/base2.json) | 133.38 | 36.86 | 7.18 | 22.18 | 11.31 | 169.44 | 208.61 | 23 |
| [chunks3](results/android-chunks-first/chunks3.json) | 72.34 | 16.14 | 12.55 | 0.07 | 3.79 | 111.45 | 173.56 | 22 |
| [full3](results/android-chunks-first/full3.json) | 70.02 | 11.92 | 14.49 | 3.87 | 3.97 | 103.82 | 159.91 | 23 |
| [base3](results/android-chunks-first/base3.json) | 133.81 | 37.04 | 8.74 | 23.30 | 12.41 | 191.16 | 194.69 | 22 |
| [early3](results/android-chunks-first/early3.json) | 104.35 | 33.38 | 5.90 | 27.18 | 8.87 | 145.21 | 160.21 | 23 |

Arms: control has every switch off. Early is `earlyWorldData` and `cacheDiskStore` from [patch 0049](android-world-data.md). Chunks is `chunksBeforePlayers` and `cacheDiskStore`. Full adds `stageFileFlush` and `fastPlayerJson` to Chunks. Within each round, Chunks cut command time by 42.0%, 50.1% and 45.9%, Full by 40.5%, 48.0% and 47.7%, and Early by 12.7%, 23.9% and 22.0%.

| Arm median | Control | Early | Chunks | Full |
|---|---:|---:|---:|---:|
| Blocking command, ms | 133.38 | 103.81 | 68.94 | 70.02 |
| Command p90 / max over 60, ms | 151.06 / 169.61 | 120.78 / 135.14 | 84.10 / 173.97 | 78.17 / 94.03 |
| Player pass, ms | 36.86 | 33.38 | 12.92 | 12.16 |
| Player NBT write within it, ms | 22.54 | 21.29 | 6.67 | 3.83 |
| Global save, ms | 8.19 | 7.77 | 4.54 | 6.58 |
| World data preparation, ms | 7.70 | 7.61 | 14.45 | 15.74 |
| World data wait, ms | 17.92 | 0.01 | 0.01 | 0.01 |
| Chunk loop, ms | 7.18 | 7.35 | 16.49 | 14.49 |
| Chunk queue drain, ms | 23.30 | 24.79 | 1.20 | 0.50 |
| Region sync, ms | 11.31 | 7.47 | 3.80 | 3.68 |
| Low disk space check, ms | 5.64 | 0.11 | 0.08 | 0.07 |
| Ticks over 50 ms / 600 | 67 | 68 | 67 | 68 |
| Save ticks over 50 ms / 60 | 60 | 60 | 60 | 59 |
| Tick p99, ms | 182.83 | 149.50 | 112.26 | 105.72 |
| Worst tick, ms | 216.49 | 184.13 | 193.90 | 186.38 |
| TPS | 19.957 | 19.986 | 19.987 | 19.988 |
| JVM CPU, s | 15.19 | 16.85 | 16.24 | 16.18 |
| Sampled peak heap, MiB | 366.15 | 367.13 | 394.86 | 358.87 |
| End RSS, MiB | 863.32 | 863.99 | 850.00 | 861.71 |
| Process write, MiB | 5.95 | 6.35 | 6.06 | 5.73 |

Timing rows use medians of three per-run medians over 20 measured saves. Command percentiles pool all 60 measured commands per arm. Tick rows pool three 200-tick windows. Player NBT comes from `FileFlush` and covers encoding, compression and the write, or its staging. The chunk phase row in the raw records adds the deferred drains to the loop.

### Reading the player pass

The player pass shrank by about 24 ms in the reordered arms, but the work moved ahead of it slowed down. The chunk loop rose by about 9 ms and world data preparation by about 7 ms. Even the unchanged JSON writers took about half as long once they ran later in the command. Whatever runs first in the command appears to pay a start-up cost on this phone. CPU frequency ramp and cold caches are plausible causes, but neither was measured. Do not read the player pass drop as a cheaper player save. The overlap gain shows in the drain, which fell by about 22 ms, and in the 64 ms shorter command.

Staging the player NBT write cut that step from 6.67 ms to 3.83 ms in this order. It did not lower the median command, but it removed the slow outliers above. JVM CPU rose by about 1 s per 20-save window in all optimized arms. CPU time is measured only across that window and includes the whole process. RSS and write volume did not change materially. Battery temperature rose from 29.2 °C to 30.2 °C across the series. Each round rotated the arm order.

## Integrity

- All 12 runs checked current and backup `level.dat` and player data (XP 25 and 24), the jump statistic, the mine-stone criterion and per-world `level_overrides` game time over ADB before disconnect. No save or flush errors were logged.
- `fileDetail` matched the player and region-force columns of every command, and all 25 commands logged `Saved the game`.
- The third run of each arm restarted the same world, reconnected and passed `mcfiles verify`.
- The [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed its permission, reconnect and restart stages on Windows x64. It used the same binary with the Full switch set and native mode off.
- `WorldFlushChecks` passed all 16 combinations of `parallelWorldFlush`, `earlyWorldData`, `chunksBeforePlayers` and `trackWorldFlush`. These include deferred drains running in order, running once, surviving an earlier failure and running after an exception. `FileFlushChecks` passed all eight combinations, and the Python suite passed.
- A single Windows x64 run with the Full switch set measured a 19.48 ms median command against 52.57 ms for Early in the previous session's run. It had no tick over 50 ms. It is a smoke check, not a paired result.

## Reproduction

Build Paperclip with patches 0049 and 0050. This run used SHA-256 `47693d6bbe5f309b8d146e191e760456c8a13f9d1117dab4150cd19244a49195`. Rebuild the [file probe](../integration-tests/files/FileFlushProbe.java), which now also logs `FILE_DETAIL`. Every record stores the server, probe and cache hashes. Follow the [phone procedure](android-world-data.md#reproduction) with `file_flush_phone.py`, a new `--name` per trial and `--restart` in round three. The common properties omit `stageFileFlush` and `fastPlayerJson`, and each arm sets them explicitly with `parallelWorldFlush=false`:

| Arm | `earlyWorldData` | `chunksBeforePlayers` | `cacheDiskStore` | `stageFileFlush` | `fastPlayerJson` |
|---|---|---|---|---|---|
| Control | false | false | false | false | false |
| Early | true | false | true | false | false |
| Chunks | false | true | true | false | false |
| Full | false | true | true | true | true |

Summarize with [`world_phase_summary.py`](../tools/benchmark/world_phase_summary.py).

## Next

A forced save still blocks the server thread for about 70 ms on this phone. Most of the remainder is serial server-thread work: about 15 ms of world data preparation and 15 ms of chunk loop before the player pass, 12 ms of players, 5–7 ms of global data and 7 ms of command dispatch and messages. Measure CPU frequency alongside the next run to separate start-up cost from work. Then try splitting the saved-data encoding off the server thread. Repeat Chunks and Full on dedicated ARM64 Linux with several players and plugins before considering any default.
