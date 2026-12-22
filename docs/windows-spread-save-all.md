# Spreading `save-all` snapshots over ticks on Windows x64

2026-12-22 · Windows 11 x64 · OpenJDK 25 · ArmoraMC 26.3 · patch 0052

**Keep `spreadSaveAll` opt-in. It shortened the tick that runs `save-all`, but did not shorten the worst stall around a save.** Across 26 saves per arm, the median command tick fell from 240 ms to 61 ms, and its maximum fell from 1,006 to 191 ms. In the 200 ticks from each save the worst tick was still 990 ms with the switch and 1,006 ms without. Overall p99, long ticks and CPU were worse with the switch in three of four pairings. In the one series with host load records, the worse run coincided with other programs using twice as many cores. The two earlier pairs have no such record, so a cost of the switch cannot be ruled out there.

This is one busy Windows desktop with one client. ARM64 Linux and multiplayer behavior are unverified.

## What changes

`save-all` without `flush` copies every unsaved loaded chunk on the server thread in one tick, then writes the copies asynchronously. Purpur does the same. [Patch 0052](../purpur-server/minecraft-patches/features/0052-ArmoraMC-spread-save-all.patch) adds `-Darmoramc.spreadSaveAll=true`. With the switch on:

- Players and global data are still saved during the command. Each world's loaded chunks are queued.
- Each tick saves queued chunks for up to 4 ms across all worlds (`-Darmoramc.spreadSaveAllMicros`), and always enough of them to finish within 100 ticks (`-Darmoramc.spreadSaveAllTicks`). One chunk can overrun the budget.
- A chunk that unloads first is saved by its unload.
- `save-all flush`, shutdown, emergency saves and plugin calls to `World.save()` still save every chunk at once. `save-off` completes the queue on the next tick. Closing a world without saving completes it first.

The JSON-RPC save without flush and the save made when an empty server pauses use the same path. The console prints `Saved the game` before the queue is empty. A crash during those ticks loses the changes in chunks still queued. Backup scripts should use `save-all flush`.

Without the switch, each world adds one empty-queue check per tick.

## Runs in execution order

Every run used the [release soak](windows-release-soak.md) workload with one moving client on fresh terrain and a `save-all` every three minutes. The save after the last tick has no complete window and is excluded. "Other cores" is the average CPU use of all other programs on the 22-thread host, recorded from the third pair on.

| Run | Minutes | Command tick at each `save-all`, ms | Worst within 200 ticks, ms | Tick p99 ms | Ticks >50 ms | CPU s | Other cores, mean / max |
|---|---:|---|---:|---:|---:|---:|---:|
| [ON 1](results/spread-save-all/on1.json) | 30 | 151, 60, 72, 54, ≤50, 60, 51, 61, 66 | 254 | 11.3 | 29 | 638 | not recorded |
| [OFF 1](results/spread-save-all/off1.json) | 30 | 611, 236, 640, 125, 567, 220, 228, 185, 723 | 723 | 9.3 | 24 | 578 | not recorded |
| [OFF 2](results/spread-save-all/off2.json) | 30 | 231, 143, 175, 238, 914, 278, 218, 298, 241 | 914 | 8.7 | 18 | 578 | not recorded |
| [ON 2](results/spread-save-all/on2.json) | 30 | 130, 185, 191, 61, 51, 62, 51, 62, 55 | 990 | 13.5 | 72 | 692 | not recorded |
| [OFF 3](results/spread-save-all/off3.json) | 15 | 216, 201, 207, 342 | 342 | 11.7 | 10 | 323 | 2.7 / 4.2 |
| [ON 3](results/spread-save-all/on3.json) | 15 | 123, 82, 62, 117 | 714 | 19.6 | 34 | 426 | 4.0 / 6.3 |
| [ON 4](results/spread-save-all/on4.json) | 15 | 101, ≤50, 61, 53 | 426 | 10.6 | 12 | 333 | 2.4 / 3.1 |
| [OFF 4](results/spread-save-all/off4.json) | 15 | 516, 587, 686, 1,006 | 1,006 | 11.2 | 16 | 334 | 2.5 / 3.2 |

Long tick counts leave out the first 200 ticks, when the player arrives in new terrain. Process writes were 439–448 MiB in the 30-minute runs and 218–227 MiB in the others. Peak used heap was 1.6–2.6 GiB with the switch and 1.9–2.4 GiB without.

- ON 2 had 43 ticks over 50 ms in its tenth minute. They began before the save and continued after the 100-tick limit. Its p99 was already higher than OFF 2's in minutes two and three, before the first save. The cause is open.
- ON 3 slowed down in minutes 6 to 12, while other programs used 5 to 6 cores for most of that time. ON 4 ran under the same load as both OFF runs and matched their p99 and CPU time.
- CPU time varies by a similar amount without the switch. A later [30-minute default run](results/v1.1.0-alpha/windows-soak.json) of the same runtime sources used 678 s, against 578 s in OFF 1 and OFF 2.
- The 714 and 426 ms ticks in ON 3 and ON 4 were garbage collections during the spread. The switch copies as much data as before.

The first pair ran the build before a review. That review changed overlapping requests, `World.save()` calls from save event listeners, and closing a world without saving. The soak uses none of these.

## Checks

- All eight runs restarted and matched their ledger: 900 blocks and 55 armor stands after 30 minutes, 450 and 25 after 15. None logged a failed save or an exception.
- A normal stop saves every chunk again, so it cannot show that a spread save was complete. ON 2 was therefore killed 20 s after its last `save-all` without a stop. A separate [7-minute run](results/spread-save-all/profile.json) was killed the same way and matched 210 blocks and 11 stands.
- `SpreadSaveAllChecks` covers the per-tick minimum, the shared budget and suspension during listeners, and runs in CI.
- The [queued save server test](../integration-tests/spread-save.py) edits 400 chunks on a flat world without players, using a 250 µs budget and a 20-tick limit. It passed on the v1.1.0-alpha JAR with the switch off and on. It covers the three review changes and `save-off`. Most steps check when chunks are copied. The step that closes a world also reopens it and counts the blocks. A build with those three changes undone failed each matching step. Closing a world without saving then lost all 100 edits that a preceding `save-all` had accepted.
- An edit that changes light marks its chunk as unsaved again about one tick later, with or without the switch. The test therefore swaps one opaque block for another.

A profile of the 7-minute run placed most of the spread work in copying block sections. In the command tick, 9 of 14 samples were in the synchronous player save. That part is unchanged here. A [later switch](arm64-spread-player-saves.md) spreads player saves too.

## Reproduction

```sh
python tools/benchmark/release_soak.py SERVER.jar cache/mojang_26.3.jar SoakProbe.jar out.json --minutes 30 \
  --prop=-Darmoramc.spreadSaveAll=true --kill-after 20 --accept-eula
```

`--kill-after` replaces the normal stop with a kill. The output records host load per minute and server thread CPU time for each long tick.

For the server test, compile `integration-tests/spread/SpreadProbe.java` against the server classpath, package it with its `plugin.yml`, and run

```sh
python integration-tests/spread-save.py SERVER.jar cache/mojang_26.3.jar SpreadProbe.jar --accept-eula
```
