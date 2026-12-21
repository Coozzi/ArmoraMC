# Player JSON saves on Galaxy A23 ARM64

2026-12-21 · SM-A235N · Android 14 · Termux OpenJDK 25.0.5.1 · ArmoraMC 26.3 · patch 0048

**Keep fastPlayerJson off.** Median combined JSON time fell 32.1% and the player pass took 11.9% less time. The blocking command took 3.7% less time overall. Fast JSON had a lower command median in all three pairs and lower tick p99 in two. Pooled p99 fell 2.9%. Every measured save exceeded the 50 ms tick budget in both arms. The server caught up between commands, so TPS alone hides the stalls.

The next measurement should separate per-world saved-data preparation and waiting using the existing WorldFlush counters. The probe currently groups these costs with other unmeasured work. This residual took about 41–43 ms, close to the 46 ms spent in the chunk phase.

The shared ARM64 Linux KVM failed its headroom check before any test upload or launch. Available memory was below the 5,500,000 KiB startup threshold and CPU pressure also exceeded the limit on some samples. The phone ran the entire workload independently. This short, single-client Android experiment leaves dedicated ARM64 Linux and sustained multiplayer performance unverified.

## Trials in execution order

| Trial | JSON ms | Player ms | Command ms | Tick p99 ms | Worst ms | Ticks over 50 ms / 200 |
|---|---:|---:|---:|---:|---:|---:|
| [base1](results/android-player-json/base1.json) | 9.83 | 30.98 | 132.86 | 176.95 | 187.53 | 21 |
| [fast1](results/android-player-json/fast1.json) | 7.11 | 28.51 | 121.43 | 166.78 | 174.74 | 23 |
| [fast2](results/android-player-json/fast2.json) | 8.87 | 30.08 | 127.51 | 174.87 | 198.83 | 21 |
| [base2](results/android-player-json/base2.json) | 12.25 | 33.54 | 128.83 | 179.96 | 246.71 | 22 |
| [base3](results/android-player-json/base3.json) | 11.66 | 32.37 | 132.37 | 174.40 | 201.10 | 23 |
| [fast3](results/android-player-json/fast3.json) | 7.92 | 28.42 | 129.31 | 174.80 | 202.89 | 22 |

| Metric | Control | Fast JSON |
|---|---:|---:|
| TPS | 19.993 | 19.994 |
| Ticks over 50 ms / 600 | 66 | 66 |
| Over 50 ms outside the 60 command ticks | 6 | 6 |
| Tick p99, ms | 179.96 | 174.74 |
| Worst tick, ms | 246.71 | 202.89 |
| Blocking command, ms | 132.37 | 127.51 |
| Player pass, ms | 32.37 | 28.51 |
| Combined player JSON, ms | 11.66 | 7.92 |
| Statistics, ms | 3.228 | 2.832 |
| Advancements, ms | 8.465 | 4.932 |
| Global save, ms | 7.52 | 7.10 |
| Chunk phase, ms | 46.46 | 45.78 |
| Region sync within chunk phase, ms | 12.30 | 11.22 |
| Time outside player, global and chunk phases, ms | 41.13 | 42.90 |
| JVM CPU, s | 17.22 | 16.16 |
| Sampled peak heap, MiB | 371.4 | 353.3 |
| End RSS, MiB | 867.2 | 869.5 |
| Process read, MiB | 0.004 | 0.004 |
| Process write, MiB | 6.031 | 5.895 |

Timing rows use medians of three per-run medians. Sum related operations per command before taking medians. The residual subtracts player, global and chunk durations from that same command and can include uninstrumented work. Counts, nearest-rank tick p99, worst tick and TPS pool the three 200-tick windows per arm. TPS divides the total ticks by the summed window time. CPU covers each measured window. Heap is sampled at save boundaries. RSS comes from VmRSS after reporting. Read and write deltas come from the JVM's /proc/PID/io read_bytes and write_bytes across all 25 saves including warmups. These counters include other process activity and cache effects. Battery temperatures in the records are tenths of a degree Celsius.

## Integrity and reproduction

- Use the [Windows experiment](windows-player-json.md#verification-and-reproduction) server, plugin and Mojang cache hashes. The JAR's embedded revision is 9073012 because it was packaged before the patch commit. All six records match those three SHA-256 values. The probe was the only Bukkit plugin. The two arms differ only in `-Darmoramc.fastPlayerJson`. Both use native mode OFF, one Paper worker and one I/O thread.
- Follow the [phone setup](android-a23.md#real-world-save-and-luckperms-5596) with a new disposable directory for each JVM, preloaded libraries and the [loopback fixture](../integration-tests/server.properties). Use the [file probe](../integration-tests/files/FileFlushProbe.java) in place of the earlier smoke plugin. Use the Windows experiment's ArmoraMC properties, Serial GC, two JVM-visible processors, a 64 MiB initial heap and a 768 MiB maximum. Disable JVM perf data and container detection on Android. Forward localhost TCP 25598 over USB without rebinding another forward.
- Connect the allowlisted MCTest client using route mode. Send `mcfiles json` to the test console. Apply the [file checks](../tools/benchmark/file_flush.py) to the console records and binary files captured over ADB before disconnect. Each run performs five warmups and 20 measured saves ten ticks apart in a fresh flat world. Use the same raw sample columns as the Windows experiment.
- All runs verified the current and backup level headers, player XP 25 and 24, jump count 125, matching data versions and the completed mine-stone criterion with a timestamp. Fast statistics ran on all 60 measured saves. Advancement writes were skipped on 51 unchanged saves and on none of the grants or revocations. After stopping base3 and fast3, restore their respective pre-logout JSON bytes in the disposable worlds, restart and reconnect. Both `mcfiles verify` checks passed.
- Android's JNA hardware lookup, spark async-profiler and service discovery TLS trust checks failed during startup. This offline test uses the probe, JVM counters and procfs. It does not validate online authentication or other plugins.
