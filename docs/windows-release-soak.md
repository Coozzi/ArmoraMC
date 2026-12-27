# Release soak against Purpur 2662 on Windows x64

2026-12-22 · Windows 11 x64 · OpenJDK 25 · ArmoraMC 26.3 with every `armoramc.*` switch unset · Purpur 2662

**With its defaults, ArmoraMC matched Purpur over two paired 30-minute soaks, and every restart check passed.** Each run generated fresh terrain under a moving player, edited 900 block positions, kept 55 named armor stands, saved the world 10 times and restarted it. After the restart every recorded block and armor stand matched the ledger. No run logged a failed save, an exception or a lag warning. Tick times, the `save-all` stalls and CPU time differed between rounds by more than they differed between servers.

This is one Windows x64 machine with one client. ARM64 Linux, Linux memory accounting and multiplayer load remain unverified.

## Workload

[release_soak.py](../tools/benchmark/release_soak.py) starts the server in a fresh temporary directory with a 4 GiB heap, using the [test properties](../integration-tests/server.properties) except for three changes: normal terrain with seed 2662 and structures, view distance 8 and simulation distance 6. One loopback client joins without operator rights. It waits 15 s, then moves at 8 blocks per second along a widening square spiral, so the server keeps generating and lighting new chunks. The client acknowledges chunk batches and receives 8,127 chunks per run.

[SoakProbe](../integration-tests/soak/SoakProbe.java) runs inside the server:

- Every 2 s it rewrites one of nine block positions around the player at y=200 with stone, glass, planks or air.
- Every 30 s it spawns a named, persistent armor stand next to the player. Every third spawn removes the oldest stand if its chunk is still loaded.
- Every 3 minutes it runs `save-all`, on top of the normal autosave. It logs each minute's tick distribution and heap use. For every tick over 50 ms it also logs the garbage collection time that elapsed during that tick.
- At the end it writes the ledger. The server then stops normally and restarts on the same world. `mcsoak verify` loads every recorded chunk and compares all 900 block positions and the set of armor stands, rejecting duplicates.

The driver fails the run on any log line reporting a failed save, an exception or chunk corruption.

## Paired runs

Round 1 ran Purpur first, and round 2 ran ArmoraMC first.

| Run | Tick p50 ms | Tick p99 ms | Worst ms | Ticks over 50 ms / 36,000 | Median `save-all` stall ms | Process CPU s | Process write MiB | Restart s | Ledger |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---|
| [Purpur, round 1](results/release-soak/pair-purpur.json) | 1.59 | 9.87 | 971 | 42 | 342 | 569 | 442 | 16.6 | 900 blocks, 55 stands |
| [ArmoraMC, round 1](results/release-soak/pair-armora.json) | 1.71 | 10.23 | 630 | 38 | 330 | 649 | 449 | 15.2 | 900 blocks, 55 stands |
| [ArmoraMC, round 2](results/release-soak/pair2-armora.json) | 1.58 | 10.11 | 616 | 34 | 250 | 595 | 448 | 15.9 | 900 blocks, 55 stands |
| [Purpur, round 2](results/release-soak/pair2-purpur.json) | 1.78 | 10.54 | 686 | 29 | 220 | 616 | 448 | 17.3 | 900 blocks, 55 stands |

In both rounds the second run used more CPU, by 80 s and 21 s, whichever server it was. Tick p50 and p99 favored Purpur in round 1 and ArmoraMC in round 2. Neither difference repeated, so this soak shows no default-path regression and no gain. The finished worlds were 61.4 MiB with Purpur and 61.6 MiB with ArmoraMC.

The probe sampled Windows working-set memory once a minute. It swung between about 300 and 1,500 MiB in every run with no upward trend. Peak used heap was 2.76 to 2.95 GiB in all four runs. Windows trims working sets on its own schedule, so these samples cannot compare resident memory between the servers.

## Where the long ticks came from

| Run | Long ticks | At a `save-all` | Other, mostly garbage collection | Other |
|---|---:|---:|---:|---:|
| Purpur, round 1 | 42 | 9 | 10 | 23 |
| ArmoraMC, round 1 | 38 | 9 | 9 | 20 |
| ArmoraMC, round 2 | 34 | 9 | 7 | 18 |
| Purpur, round 2 | 29 | 9 | 7 | 13 |

Every periodic `save-all` produced one of the longest ticks, 89 to 971 ms in both servers, and garbage collection accounted for at most three of the 36. The command snapshots every unsaved loaded chunk on the server thread, and in this workload most loaded chunks are newly generated. This is upstream behavior. It matters for servers whose backup tools run `save-all` while players are online.

A tick counts as mostly garbage collection when the collectors reported at least half the tick's duration during it. The remaining long ticks came with terrain generation as the player moved. They peaked at 494 ms in Purpur's first round and stayed at or below 192 ms in the other three runs. A [12-minute diagnostic run](results/release-soak/diag12.json) recorded a local spark profile of ticks over 100 ms. The profile stayed on disk and was not uploaded.

## Later changes

On 2026-12-23 a soak of the second v1.1.0-alpha candidate (JAR `4aef4c28…`) ran for its 30 minutes on this PC, but the restarted server stopped responding for more than ten seconds while `mcsoak verify` loaded chunks. The watchdog wrote a warning, the driver counted it as an error and the server ended with exit code 70. No block had been reported as different. Windows had logged low virtual memory ten minutes earlier, while other programs were running. That is the likely cause, but the full log was lost. A build with identical classes had passed the same soak on this PC earlier that day, and the JAR itself passed on ARM64 Linux with default JVM options. The third and fourth candidates passed there [with the new start options](results/v1.1.0-alpha/arm64-soak.json) on 2026-12-24 and 2026-12-26.

`mcsoak verify` used to check all 900 positions in one tick, which took 4–5 s on both servers even without other load. It now checks ten per tick and reports the same differences: a ledger with wrong entries still fails. `--keep` now also saves the logs of a failed run. `--prop` now takes `-XX` options as well, because the driver ignores `JDK_JAVA_OPTIONS`. Since 2026-12-26 the client tells the server its view distance, because ArmoraMC now sends a client only the chunks it asks for.

## Reproduction

Build the probe against the server API and run, for example:

```sh
python tools/benchmark/release_soak.py SERVER.jar cache/mojang_26.3.jar SoakProbe.jar out.json --minutes 30 --accept-eula
```

Use only a disposable machine with port 25598 free on loopback. `--prop -Darmoramc.NAME=true` tests a switch, `--spark` adds the local profile and `--keep DIR` keeps the server logs.
