# ArmoraMC 26.3 on an ARM64 Linux VM

2026-12-14 · Purpur #2662-based development build · LuckPerms Bukkit 5.5.96 · OpenJDK 25.0.5 · Zig 0.15.2

**The decision is to keep the default OFF.** NEON reduced palette processing time by 14.6%, but forced-save time and tick p99 both failed the activation criteria.

## Test environment and isolation

- Ubuntu 24.04 LTS ARM64, KVM, 4 virtual CPUs, ASIMD support. The VM shares host CPUs with existing services.
- The test ran one container at a time. The total memory limit was 6,000,000,000 bytes; the actual limit read from cgroup was 5,999,996,928 bytes. The swap limit was 0, and the JVM maximum heap was 2,150MiB.
- CPU was limited to one core. CPU weight was 1, nice was 19, and I/O priority was idle. There was no external network or published port; connections used loopback inside the container.
- No production world or plugin data was used. Hashes for the locally prepared JAR, shared library, and LuckPerms from the [validation build](validation.md) were checked.

## Save and plugin validation

The [integration test](../integration-tests/smoke.py) used a new flat world with seed 2662 and one non-admin test account. View distance and simulation distance were 3. All three runs used SHADOW and saved the Java result.

| Stage | Server-reported startup time | Result |
|---|---:|---|
| New world | 35.717 seconds | Connection, group inheritance, explicit denial and removal, permission tracking, event cancellation, reconnect, and successful save |
| First restart | 30.974 seconds | Emerald block and permissions persisted; command blocked immediately after group removal |
| Second restart | 31.097 seconds | Block and permission-revocation state persisted |

Immediately after the first forced save, all 163 cumulative repack targets were compared with NEON. There were 0 mismatches and 0 exception fallbacks. No repack targets remained at the state checks after the two restarts. Peak container memory across these three stages was 858.4MiB; no process was terminated for memory exhaustion. These results do not estimate memory use in a world with many players.

## Palette processing time

The [Java FFM checks](../integration-tests/native/NativeChecks.java) passed for 10,000 fixed-seed cases each for scalar and NEON, boundary values, concurrent execution, and Java fallback on failure. The [benchmark tool](../tools/benchmark/run.py) compared each implementation in three independent JVMs. Run order was rotated each time; each JVM had five 1-second warmups followed by 10 measurements. Units are ns per 4,096 indices. Each run and the final value are medians.

| Implementation | Run 1 | Run 2 | Run 3 | Median |
|---|---:|---:|---:|---:|
| Java SimpleBitStorage | 1,785.1 | 1,788.4 | 1,771.5 | 1,785.1 |
| Zig scalar + FFM | 2,696.8 | 2,658.9 | 2,661.6 | 2,661.6 |
| Zig NEON + FFM | 1,529.8 | 1,517.0 | 1,523.6 | 1,523.6 |

Including buffer copies and output-array allocation, the NEON path took 14.6% less time than Java and 42.8% less than Zig scalar. All three runs met the target of a 10% reduction versus Java. On the [Galaxy A23](android-a23.md), the same method took 25.3% longer than Java, so measurements are needed for each device.

These benchmarks were performed on the MCServer v0.1.0-alpha codebase before the ArmoraMC rebrand.

## Repeated saves and tick latency

The [save comparison tool](../tools/benchmark/replay.py) opened a fresh copy of the stopped test world for each run. Copies were kept in container tmpfs to avoid repeated writes to the operating disk. Each run changed blocks every 10 ticks for 120 ticks with no players connected, and ran `save-all flush` 12 times. Save time is the total for the 12 commands. Tick p99 is the second-largest of the 120 tick processing times measured by the [test plugin](../integration-tests/plugins/Probe.java).

| Run | Mode | Repack targets | Total for 12 saves (ms) | Tick p99 (ms) |
|---:|---|---:|---:|---:|
| 1 | OFF | 1,336 | 902.31 | 388.23 |
| 2 | NATIVE | 1,336 | 904.37 | 403.70 |
| 3 | NATIVE | 1,336 | 1,117.72 | 416.61 |
| 4 | OFF | 1,336 | 1,096.88 | 398.90 |
| 5 | OFF | 1,354 | 786.75 | 311.06 |
| 6 | NATIVE | 1,336 | 969.04 | 456.95 |

- Median total save time was 902.31ms for OFF and 969.04ms for NATIVE, an increase of 7.4%. The target is a reduction.
- Median tick p99 was 388.23ms for OFF and 416.61ms for NATIVE, an increase of 7.3%. The allowed limit is 2%.
- NATIVE made 4,008 calls with no exception fallback. This mode does not compare output with Java. Correctness was checked separately in SHADOW and FFM tests.
- Maximum memory use across the three tests was 1,109,254,144 bytes (about 1.03GiB) during the save comparison. No process was terminated for memory exhaustion.

Run-to-run variation was high, and run 5 had a different target count. Leave acceleration off on this shared VM. Whether NEON caused the latency increase is unconfirmed. Actual disk-write performance, TPS under normal load, and long-term stability require separate measurement.
