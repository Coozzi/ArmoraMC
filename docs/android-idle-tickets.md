# Idle chunk ticket data and chunk loop costs on Galaxy A23 ARM64

2026-12-22 · SM-A235N · Android 14 · Termux OpenJDK 25.0.5.1 · ArmoraMC 26.3 · patch 0051

**Keep `idleChunkTickets` opt-in. It removes work but did not shorten the forced save on the phone.** With the switch on, each forced save wrote 7 world data files instead of 10. Median world data preparation fell from 12.43 ms to 10.57 ms, and its server thread CPU time fell from 8.53 ms to 6.50 ms. Process writes fell from 6.29 to 5.28 MiB per 20-save window, and pooled tick p99 fell from 109.00 ms to 95.94 ms. The median blocking `save-all flush` did not improve: it took 58.15 ms against 55.33 ms for Full. Within rounds the command changed by +1.6, +4.0 and +0.1 ms. The worst tick rose from 170.93 ms to 260.22 ms because of one 260 ms tick in idle2. That run's own p99 was 95.94 ms. Save ticks still exceeded 50 ms in 59 of 60 saves.

The chunk loop got no code change. The measurements below split its cost. Most of it is the snapshot of the chunks that really changed, and those saves are required.

This is one client on a phone. The shared ARM64 Linux KVM was not loaded. Dedicated ARM64 Linux and multiplayer behavior remain unverified.

## Where world data preparation went

A diagnostic run of the [Full arm](android-chunks-first.md) on the phone timed each saved-data encode on the server thread ([diag.json](results/android-idle-tickets/diag.json)). Each save writes 10 world files: `chunk_tickets`, `world_clocks` and `paper:level_overrides` in each of the three worlds, plus `weather`. Across the run, including warm-up saves, `chunk_tickets` took 1.96 ms per encode, `world_clocks` 0.98 ms and `level_overrides` 0.84 ms.

`world_clocks` and `level_overrides` hold the game time, so they change every tick and must be written. `chunk_tickets` changes only when a forced or portal ticket is added, removed or ticks down. The chunk system nevertheless marks it dirty every tick in `TicketStorage.purgeStaleTickets`. Each save then copies every ticket in the world through `getTicketsCopy`, keeps only the persistent ones, and writes the same empty list with a synchronous write.

## What changes

[Patch 0051](../purpur-server/minecraft-patches/features/0051-ArmoraMC-idle-chunk-tickets.patch) adds `-Darmoramc.idleChunkTickets=true`. With the switch on:

- Moonrise also counts registered persistent ticket types (`forced` and `portal`) per chunk, in counter 16. It already keeps counters for forced and dimension-keeping tickets.
- The per-tick purge marks the ticket data dirty only when one of three things holds: a persistent ticket is loaded, saved tickets are still waiting for activation, or the last encoded list was not empty. A list that has just become empty is therefore written once more.
- Adding or removing a ticket through `TicketStorage` still marks the data dirty, as before. A persistent ticket added directly through the chunk system raises the counter, so the purge keeps the data dirty.

Without the switch the counter type is not registered and the purge marks the data dirty every tick as before. The patch also adds timing that is active only with `trackWorldFlush`: server thread CPU time for data preparation and the chunk loop, time inside holder saves that wrote something, saved-data encode time by type, and the opt-in diagnostic `-Darmoramc.traceUnsaved=true`, which records the call paths that first mark a loaded chunk unsaved.

## Paired runs in execution order

Both arms use the Full set from patch 0050: `chunksBeforePlayers`, `cacheDiskStore`, `stageFileFlush` and `fastPlayerJson`. Idle adds `idleChunkTickets`. Each round rotated the arm order, and round 3 restarted each world.

| Trial | Command ms | Data prep ms | Data CPU ms | Encode ms | Chunk loop ms | Loop CPU ms | Region sync ms | Tick p99 ms | Worst ms | `chunk_tickets` writes |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| [full1](results/android-idle-tickets/full1.json) | 56.52 | 11.33 | 8.16 | 7.56 | 13.50 | 10.43 | 3.06 | 126.80 | 170.93 | 78 |
| [idle1](results/android-idle-tickets/idle1.json) | 58.15 | 10.57 | 6.50 | 5.37 | 19.94 | 11.90 | 4.67 | 125.06 | 183.83 | 11 |
| [idle2](results/android-idle-tickets/idle2.json) | 59.32 | 9.67 | 6.17 | 6.10 | 11.65 | 6.88 | 4.95 | 95.94 | 260.22 | 11 |
| [full2](results/android-idle-tickets/full2.json) | 55.33 | 12.43 | 8.53 | 7.15 | 10.73 | 8.58 | 3.66 | 79.77 | 105.94 | 78 |
| [full3](results/android-idle-tickets/full3.json) | 54.96 | 12.97 | 9.20 | 8.84 | 14.30 | 11.12 | 2.95 | 82.47 | 162.70 | 78 |
| [idle3](results/android-idle-tickets/idle3.json) | 55.03 | 12.64 | 8.96 | 7.69 | 12.48 | 9.96 | 3.08 | 76.50 | 99.21 | 11 |

Timing columns are medians over 20 measured saves. Write counts cover every save in the run, including warm-up.

| Arm median | Full | Idle |
|---|---:|---:|
| Blocking command, ms | 55.33 | 58.15 |
| Command p90 / max over 60, ms | 70.81 / 139.11 | 73.31 / 132.58 |
| Player pass, ms | 8.71 | 9.91 |
| Global save, ms | 5.53 | 6.07 |
| World data preparation, ms | 12.43 | 10.57 |
| Server thread CPU in it, ms | 8.53 | 6.50 |
| Saved-data encoding in it, ms | 7.56 | 6.10 |
| Chunk loop, ms | 13.50 | 12.48 |
| Server thread CPU in it, ms | 10.43 | 9.96 |
| Holder saves that wrote data, ms | 8.77 | 7.32 |
| Chunk queue drain, ms | 0.24 | 0.09 |
| Region sync, ms | 3.06 | 4.67 |
| World files per save | 10 | 7 |
| Ticks over 50 ms / 600 | 73 | 62 |
| Save ticks over 50 ms / 60 | 58 | 59 |
| Tick p99, ms | 109.00 | 95.94 |
| Worst tick, ms | 170.93 | 260.22 |
| TPS | 19.855 | 19.986 |
| JVM CPU, s | 13.10 | 12.77 |
| Sampled peak heap, MiB | 367.56 | 373.63 |
| End RSS, MiB | 788.98 | 823.70 |
| Process write, MiB | 6.29 | 5.28 |

Timing rows use medians of three per-run medians. Command percentiles pool all 60 measured commands per arm. Tick rows pool three 200-tick windows. Data preparation CPU fell in every round, by 1.66, 2.36 and 0.24 ms. The command did not follow. The data writes run in the background in this configuration, so removing three of them shortens no wait on the command path. The remaining preparation saving is about the size of the run-to-run spread of the chunk loop. Battery temperature rose from 32.4 °C to 33.3 °C across the series.

The first attempt at this series is not reported. Its probe forced an unloaded Nether chunk and a distant overworld chunk inside the measured window, so terrain generation stalled ticks for up to 4.2 s in both arms. The probe now forces only loaded chunks next to the player.

## Reading the chunk loop

Every save re-saved nine chunks. The diagnostic trace showed that all of them were first marked unsaved by `ChunkHolder.sectionLightChanged`, from the probe's block toggle changing sky light in the 3×3 neighborhood. These saves persist light data and are required.

On the phone the median loop took 13.50 ms, and the server thread used 10.43 ms of CPU in it. Holder saves that wrote something took 8.77 ms, about 1 ms per snapshot. That leaves about 1.7 ms of CPU for the other 1,080 holders and about 3 ms during which the server thread was off CPU. A garbage collection pause or preemption could account for that time, but neither was measured. The snapshot path was already tried as `leanSnapshot` in the [live snapshot experiment](windows-live-snapshot.md) and kept off. Skipping clean holders would need a dirty index covering chunk, POI and entity state, which this patch does not attempt.

## Integrity

- The probe forces a chunk next to the player during warm-up, releases it two saves later, and forces another for the last five saves. Every run checked over ADB that each `chunk_tickets.dat` held exactly the expected forced tickets: one in the overworld, none in the Nether and the End. This also covers writing the list once more after it becomes empty.
- All six runs checked current and backup `level.dat`, player data (XP 25 and 24), the jump statistic, the mine-stone criterion and per-world `level_overrides` game time. No save or flush errors were logged, and all 25 commands of each run logged `Saved the game`.
- The third run of each arm restarted the same world, reconnected and passed `mcfiles verify`, which also requires the released chunk to be unforced and the late chunk to be forced.
- [IdleTicketsChecks](../integration-tests/native/IdleTicketsChecks.java) covers the dirty decision with the switch on and off. [WorldFlushChecks](../integration-tests/native/WorldFlushChecks.java) passed all 16 switch combinations with the two CPU columns.
- A Windows x64 pair with restart passed the same checks: `chunk_tickets` writes fell from 78 to 11.
- The [LuckPerms 5.5.96 smoke test](../integration-tests/smoke.py) passed its permission, reconnect and restart stages on Windows x64. It used the same binary with the Full set plus `idleChunkTickets` and native mode off.

## Reproduction

The phone runs used [file_flush_phone.py](../tools/benchmark/file_flush_phone.py) with `trackWorldFlush`, `trackFileFlush` and `trackPlayerJson`. They also set the common properties listed in [the early world data report](android-world-data.md), with the arm switches set explicitly in each run. The summary table comes from [world_phase_summary.py](../tools/benchmark/world_phase_summary.py).
