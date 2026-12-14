# Reproducing the ArmoraMC comparison

The [v0.2.0-alpha report](benchmark-v02.md) compares an unmodified Purpur server with the same ArmoraMC build in two configurations. The test measures a short, deliberately heavy workload. Never point the runner at a production directory.

## Build a disposable seed

Use the tagged source checkout on Linux ARM64 with JDK 25, Python 3.10 or later, and Zig 0.15.2. Build the [ARM64 package](architecture.md). Obtain the exact Purpur 26.3 build 2662 Paperclip JAR from the upstream project. Confirm its SHA-256 matches `7de4b76859d6611764c250833d5f658166f8a756440c01a27904d2400cf7a1d3`. Keep it outside the seed directory.

Follow the [compatibility test instructions](compatibility.md) in a new directory. Use the test fixture only if you have accepted the Minecraft EULA. Finish all three smoke stages and check that the server has stopped. This creates the synthetic flat world with seed 2662. The preparation tool copies its world, Minecraft cache, loopback settings, test whitelist, and MCProbe into a new seed. It excludes LuckPerms and resets native mode to OFF.

```sh
python3 tools/benchmark/prepare_compare.py /srv/mcserver-tests/shadow /srv/mcserver-tests/comparison \
  --library build/mcserver/libmc_native.so
```

Use a **fresh output path** for every new seed and report. The stop check is an additional safeguard on Linux. It cannot prove that a directory is safe to use. The fixture uses offline authentication and must stay isolated.

## Run all three modes

Use a private test environment with loopback only, no published ports, a separate temporary directory, and adequate resources. The JVM heap is limited to 2,150 MiB. Apply any overall CPU and memory limits outside the JVM. To reproduce the storage conditions in the report, set `TMPDIR` to a private, writable tmpfs with at least 768 MiB available.

```sh
python3 tools/benchmark/compare.py /srv/mcserver-tests/comparison \
  /srv/mcserver-tests/purpur.jar build/mcserver/server.jar \
  --rounds 3 --output comparison.json
```

The runner starts one JVM at a time. It uses fresh copies of the template for every trial and rotates the order across three rounds. Only the temporary NATIVE copy receives the test approval flag. The runner checks bootstrap identity, save count, mode, native calls, fallbacks, and mismatches. It refuses to overwrite a report.

After 100 warm-up ticks, the test generates 16 chunks in a 4 × 4 area starting at chunk (1600, 1600). Each of 12 saves modifies a different layer in those chunks. The test runs for 120 ticks and records process CPU time, heap use, GC counts and time, and tick durations. Reported RSS is the Linux process high-water mark before shutdown. All world copies are disposable.

## Isolated batch experiment

```sh
mkdir -p build/batch
javac -d build/batch tools/benchmark/BatchBench.java
java --enable-native-access=ALL-UNNAMED -cp build/batch \
  org.mcserver.acceleration.BatchBench build/mcserver/libmc_native.so
```

Run in three fresh JVMs for the full comparison. The `--quick` option is for correctness checks in CI. Each pair of measurements uses the same 16 sections, copies inputs to native buffers, and allocates and fills Java output arrays. The difference is the number of FFM calls. The benchmark verifies the output against an independent Java reference and checks invalid lengths and guard words.

The separate [native validation procedure](native-abi.md) covers Java, scalar Zig, and NEON for single-section calls. Any failed check or missing performance evidence keeps acceleration OFF. No benchmark enables acceleration in a deployed server.
