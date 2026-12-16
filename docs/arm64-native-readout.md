# Four-bit palette readout on ARM64

**Keep the native readout off by default.** Zig NEON reduced median time on sparse and dense random sections. Uniform runs were 16.06% slower than Java at the median. A player-facing benefit remains unproven.

[Raw results](results/arm64-native-readout.json) · [ABI and controls](native-abi.md#experimental-four-bit-readout) · [Earlier Java comparison](benchmark-v03.md)

## Time per section

| Input | Java (µs) | Zig scalar (µs) | Zig NEON (µs) | NEON vs Java |
|---|---:|---:|---:|---:|
| 24 scattered nonzero writes | 3.833 | 1.313 | 1.344 | −64.92% |
| Runs of 256 identical entries | 2.936 | 1.198 | 3.408 | +16.06% |
| Independent random indices | 6.683 | 4.124 | 1.906 | −71.47% |

Each cell is the median of three independent JVMs. Each JVM checked 25,412 cases before timing and measured eight sections per corpus over 2,500 iterations after 6,000 warmup calls per corpus. The timed path includes FFM, copying, remapping and resolving the test palette. It excludes chunk storage and the rest of the tick. All nine JVMs produced the same checksum. Uniform NEON results ranged from 1.215 to 3.416 µs. Sparse scalar results ranged from 1.281 to 3.719 µs. Treat short runs on a shared VM as exploratory.

The AArch64 KVM guest used OpenJDK 25.0.5.1, one CPU of quota, idle CPU and I/O priority, one JVM at a time, a 128–768 MiB heap, a 3 GB memory limit and zero swap. The test group peaked at 912,355,328 bytes with zero OOM kills. The comparison used the patched classes ahead of the extracted pre-readout server classpath. Separate Zig tests covered 10,003 readout inputs, including a new index in the final nibble. Java SHADOW checked 10,412 cases. Deliberately wrong ordering and index values each disabled acceleration while preserving Java results.

## Reproduction

Use a new disposable directory with the Paperclip JAR, the matching Minecraft cache and a JDK 25 toolchain. Set `REPO` to the checkout and `LIB` to the absolute path of the ARM64 library built using the [Zig instructions](native-abi.md#testing-and-measurements). Use the same private test limits throughout.

```bash
set -eu
java -Dpaperclip.patchonly=true -jar server.jar
cp="classes:$(find versions libraries -name '*.jar' | tr '\n' :)"
accel="$REPO/purpur-server/src/main/java/org/mcserver/acceleration"
src="$REPO/purpur-server/src/minecraft/java/ca/spottedleaf/moonrise/patches/bitstorage"
tests="$REPO/integration-tests/native"
mkdir classes
javac -proc:none -cp "$cp" -d classes "$accel"/{NativeEngine,NativeBufferPool,NativeLibrary}.java \
  "$src/PaletteReadoutCache.java" "$tests"/{NativeChecks,ReadoutChecks,NativeReadoutChecks}.java
run=(java -Xms128m -Xmx768m -XX:ActiveProcessorCount=1 --enable-native-access=ALL-UNNAMED \
  -Darmoramc.nativeReadout=true -cp "$cp")
for kernel in scalar neon; do
  "${run[@]}" org.mcserver.acceleration.NativeChecks "$LIB" "$kernel"
done
check=org.mcserver.acceleration.NativeReadoutChecks
"${run[@]}" "$check" SHADOW "$LIB" neon --quick
for name in java1 scalar1 neon1 neon2 java2 scalar2 scalar3 neon3 java3; do
  case "$name" in
    java*) mode=OFF; kernel=neon ;;
    scalar*) mode=NATIVE; kernel=scalar ;;
    neon*) mode=NATIVE; kernel=neon ;;
  esac
  "${run[@]}" "$check" "$mode" "$LIB" "$kernel" >"$name.json"
done
```

## Server SHADOW check

The [server report](results/arm64-readout-shadow.json) covers one independent JVM running the rebuilt Paperclip server on the [mixed workload](benchmarking.md#compare-concurrent-chunk-reads-and-forced-saves). The status query after measurement recorded **13,085 successful NEON readouts, zero packing calls, zero fallbacks and zero mismatches**. Counters span setup and measurement. This workload exercised the readout even though it never reached native repacking. The server retained Java results throughout. A fresh JVM with native mode OFF recovered all 3,840 edits and three markers from the pre-shutdown files.

During 2,400 ticks and 240 forced saves, this JVM recorded 19.94 TPS, 34 ticks over 50 ms, 51.55 ms tick p99, 616.45 ms worst tick, 18.67 CPU seconds, 418.49 MiB peak sampled heap, 800.26 MiB peak RSS and 175.79 MiB of Linux write bytes. The cgroup peaked at 1,126,313,984 bytes with zero OOM kills. This single SHADOW trial establishes exercised coverage. A production performance claim requires paired NATIVE and Java runs on physical ARM64 with representative players and plugins.

Use the prepared mixed fixture and queue agent from the mixed benchmark, leave the source seed in OFF mode and set `ARMORA` to the rebuilt Paperclip JAR. The runner sets SHADOW and the readout flag only on the disposable measurement instance.

```bash
python3 tools/benchmark/mixed.py run "$out/seed" "$PURPUR" "$ARMORA" \
  "$out/queue.jar" shadow "$out/verification.json" --shadow-lib "$LIB"
```
