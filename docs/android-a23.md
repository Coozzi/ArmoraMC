# ArmoraMC 26.3 measured on a Galaxy A23

2026-12-14 · Samsung SM-A235N · Android 14 ARM64 · Termux OpenJDK 25.0.5.1 · Purpur #2662-based development build · Zig 0.15.2

**Keep the default OFF.** On this device's Java call path, Zig NEON took 25.3% longer than Java to process one palette. It missed the target of a 10% reduction versus Java. These figures do not estimate overall server TPS or performance on physical Linux ARM64 servers.

## Java time to repack 4,096 4-bit indices

Units are µs/batch. Each run column is the median measured in an independent JVM. The final column is the median of the three runs.

| Implementation | Run 1 | Run 2 | Run 3 | Median |
|---|---:|---:|---:|---:|
| Java SimpleBitStorage | 5.473 | 5.470 | 5.554 | 5.473 |
| Zig scalar + FFM | 9.041 | 9.031 | 9.075 | 9.041 |
| Zig NEON + FFM | 6.871 | 6.790 | 6.856 | 6.856 |

[PaletteBench](../tools/benchmark/PaletteBench.java) cycles through 128 batches generated with seed 2662 and calls the actual dispatcher. The native path includes the FFM call, buffer copy, and output-array creation. File I/O is excluded. Each JVM had five 1-second warmups and 10 measurements. Run order started as Java → scalar → NEON, with the first implementation moved to the end on each subsequent run. JVM settings were Serial GC, 64–768 MiB heap, and 3 active processors.

These benchmarks were performed on the MCServer v0.1.0-alpha codebase before the ArmoraMC rebrand.

## Native functions and correctness

The [Android NDK probe](../integration-tests/native/android_probe.c) called the release `libmc_native.so` directly. Across three runs, each with three rounds and alternating implementation order, the median of nine values including checksum calculation was 5.058µs for scalar and 3.065µs for NEON. **The 39.4% reduction is relative to Zig scalar.** The Java-side test used a different input batch and measurement scope, so the difference between the two samples cannot be interpreted as FFM overhead.

- Confirmed ABI 1 and four public symbols. The first word for sequential input is `0xfedcba9876543210`.
- Passed comparison against the C reference implementation for 10,000 batches. Java FFM was also verified for 10,000 batches, boundary values, concurrent execution, and Java fallback on failure.
- Shared library SHA-256 is `f04bb96caa9962775aa716d3cab6c07880af6e4243b13418a7d03474e9ef59b7`.

## Real-world save and LuckPerms 5.5.96

The release server JAR ran on the phone, and the PC [test client](../integration-tests/client.py) connected through USB ADB forwarding. The server was bound only to 127.0.0.1. The test used preloaded dependencies, a flat world, one non-admin on the allowlist, and view and simulation distances of 3. The [integration test](../integration-tests/android/smoke_phone.py) passed these three stages in the same world.

| Stage | Startup time in server log | Verified behavior |
|---|---:|---|
| New world | 38.211 seconds | Default denial, group inheritance, explicit denial and removal, event cancellation, reconnect, emerald block write, and forced save |
| First restart | 32.828 seconds | Saved block and permissions persisted; command blocked immediately after group removal |
| Second restart | 31.547 seconds | Saved block and permission-revocation state persisted |

All three runs used SHADOW mode, with Java results used for saving. Immediately after the first forced save, the status command showed 171 cumulative targets, 171 NEON calls, 0 mismatches, and 0 exception fallbacks. No repack targets remained at the state checks after either restart.

## Scope

The temporary Android JDK trust store issue prevented importing the authentication public key. Testing was conducted in an isolated offline environment, and external account authentication remains unverified. OSHI's JNA hardware information lookup and spark's async-profiler initialization also failed on Android. MCServer's FFM calls worked as expected.

This test does not guarantee Android support or production performance. Validation of [actual save time and tick p99](native-abi.md) on the target server remains outstanding.
