# Reproducing the ArmoraMC comparison

The [split comparison](benchmark-v03.md) measures generation and storage in separate windows. The [earlier combined comparison](benchmark-v02.md) uses a single window. Both compare upstream Purpur with ArmoraMC OFF and NATIVE. Never point the runner at a production directory.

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
  --rounds 3 --split --output comparison.json
```

The runner starts one JVM at a time. It uses fresh copies of the template for every trial and rotates the order across three rounds. Only the temporary NATIVE copy receives the test approval flag. The runner checks bootstrap identity, save count, mode, native calls, fallbacks, and mismatches. It refuses to overwrite a report.

Use the MCProbe built from this checkout. With `--split`, each phase has 100 warm-up ticks and 120 measured ticks in the same JVM.

1. `mcprobe generate` checks that the 4 × 4 target area starting at chunk (1600, 1600) is untouched. It requests one chunk every seven ticks until all 16 are pinned by plugin tickets. It issues no save commands.
2. `mcprobe storage` runs one unmeasured flush. After the warm-up it checks that all 16 chunks are still loaded. It edits a different layer every ten ticks and runs 12 measured `save-all flush` commands.

Use `phaseMetrics` and `phaseMedians` for separate timings. In split reports, `metrics`, `medians`, effective TPS, CPU percentage and the native review decision refer to storage. Subtract `statusBeforeStorage` from the final counters to exclude generation and the setup flush. RSS is the process high-water mark before shutdown. Without `--split`, the original test generates all 16 chunks on the first measured tick and includes generation in the save workload.

## Java readout comparison

Run in a fresh disposable directory on Linux with the tested JAR and its Minecraft cache. Set `REPO` to the absolute source checkout. Paperclip extracts the runtime classpath with the following commands.

```sh
java -Dpaperclip.patchonly=true -jar server.jar
mkdir -p classes
cp="classes:$(find versions libraries -name '*.jar' | tr '\n' :)"
javac -proc:none -cp "$cp" -d classes "$REPO/integration-tests/native/ReadoutChecks.java"
for mode in "" "--four-bit-only"
do
  for flag in true false false true true false
  do
    java -Darmoramc.disableUniformReadout="$flag" -cp "$cp" org.mcserver.acceleration.ReadoutChecks $mode
  done
done
```

Each JVM checks first-seen palette order, object identity, re-encoded indices and copied words against a reference implementation before timing. By default it covers full and partial sections and widths from 1 to 13 bits. The second set of JVMs uses `--four-bit-only` to check how earlier execution of other widths affects JIT compilation. Both sets time the same four-bit data.

Each input type uses eight sections, 6,000 warm-up calls and 20,000 timed calls. Compare medians across three JVMs per setting. The optional `--quick` argument runs shorter checks. This experiment excludes FFM, disk I/O and the rest of the tick.

## Isolated batch experiment

```sh
mkdir -p build/batch
javac -d build/batch tools/benchmark/BatchBench.java
java --enable-native-access=ALL-UNNAMED -cp build/batch \
  org.mcserver.acceleration.BatchBench build/mcserver/libmc_native.so
```

Run in three fresh JVMs for the full comparison. The `--quick` option is for correctness checks in CI. Each pair of measurements uses the same 16 sections, copies inputs to native buffers, and allocates and fills Java output arrays. The difference is the number of FFM calls. The benchmark verifies the output against an independent Java reference and checks invalid lengths and guard words.

The separate [native validation procedure](native-abi.md) covers Java, scalar Zig, and NEON for single-section calls. Any failed check or missing performance evidence keeps acceleration OFF. No benchmark enables acceleration in a deployed server.
