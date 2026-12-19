# Zig Acceleration Contract

The [public header](../native/include/mc_native.h) defines ABI 1. It uses ordinary Java FFM calls in a 64-bit little-endian process. The input is 4,096 aligned, non-overlapping `uint32_t` values; the output is 256 `uint64_t` values. Sixteen 4-bit indices are packed into each word, starting at the lowest position. For input values 0 through 15 in order, the first word is `0xfedcba9876543210`.

| Code | Meaning |
|---|---|
| 0 | Entire output is valid |
| -1 | Invalid input pointer or length |
| -2 | Invalid output pointer or length |
| -3 | Value outside the range 0–15 |
| -4 | Requested NEON implementation unavailable |

Discard the output buffer after a failure. Zig does not retain pointers after the call. Since v0.2.0-alpha, each loaded engine reserves one 64-byte-aligned allocation with up to 32 pairs of input and output buffers. The number of pairs is the smaller of the JVM's available processor count and 32. Each pair uses 18,432 bytes, for a maximum of 576 KiB per engine. Threads try their preferred slot first, then check the other slots once. When all slots are busy, the dispatcher returns to Java without waiting. Output is copied into a new Java array before releasing the slot.

## Experimental four-bit readout

Patch 0032 adds an opt-in Zig implementation of Moonrise's four-bit section readout. It applies only to the existing specialized path for 4,096 entries and 256 words. The server must already be running in SHADOW or approved NATIVE mode and have `-Darmoramc.nativeReadout=true`. Without the property the Java readout runs. An older ABI 1 library without the optional readout symbol keeps its existing packing behavior.

`mc_readout_palette4` and `mc_readout_palette4_scalar` receive a **private writable copy** of 256 packed 64-bit words and a separate output buffer for 4,096 unsigned 32-bit indices. They return the palette size (1–16), or −1 for invalid scratch input and −2 for invalid output. On success the first size bytes of scratch contain the original IDs in order of first appearance. Java resolves each ID to its palette object and retains the unmodified packed words in the copy cache. Never pass a world's backing array as scratch.

The AArch64 kernel uses NEON to interleave low and high nibbles, look up 16 remapped IDs with `tbl` and widen to 32-bit indices. Words introducing a new ID use ordered scalar discovery. Known uniform words use a fill. FFM reuses the existing 18 KiB buffers in reverse. SHADOW compares all indices and the ordered mapping against Java without mutating the Java output. Failure disables the engine for that process. Successful calls appear separately as `readouts` in `mcserver native status`.

See the [ARM64 readout comparison](arm64-native-readout.md) for measurements and limitations. Keep this property absent on live servers.

## Experimental four-bit block counting

Patch `0038` adds additive ABI 1 symbols for counting four-bit `SimpleBitStorage` sections (`mc_native_abi_version()` remains `1`): `mc_count_palette4`, `mc_count_palette4_scalar`, and `mc_count_palette4_neon`. They stay inactive unless the server runs in SHADOW or approved NATIVE mode with `-Darmoramc.nativeBlockCount=true`.

`mc_count_palette4*` accepts 256 packed 64-bit words (4,096 voxels), a 16-bit `rt_mask` selecting randomly ticking palette IDs (`0..15`), an output array of 16 `uint32_t` counts, and an optional `rt_coords` buffer of capacity 4,096 `uint16_t` entries (`NULL` and capacity `0` allowed when `rt_mask == 0`). On success it writes exact counts for all 16 IDs and returns `0..4096`, the number of tagged `(id << 12) | voxel_index` entries written to `rt_coords` in strictly ascending voxel order. Error codes match the existing ABI convention: `-1` invalid words/length, `-2` invalid counts/coords pointer or length, `-3` `rt_mask > 0xFFFF`, `-4` requested NEON unavailable.

`NativeBufferPool.Buffers` pre-slices `countOut` (`input[0..64)`) and `coordsOut` (`input[64..8256)`) inside the existing 18,432-byte slot, using `output` for the private 2 KiB copy of the packed words. No extra off-heap memory is reserved and per-call heap allocation is zero. `NativeEngine.blockCountCalls()` exposes the count separately so `NativeEngine.status()` keeps its existing format. In SHADOW mode, `verifyCount4` compares counts, entry count, and tagged coordinates against Java on thread-local buffers and latches `mode=OFF` on mismatch. See the [Stage 2 chunk-load report](arm64-chunk-load.md) for measurements and limitations.

## Experimental four-to-five-bit palette growth

Patch `0039` keeps all growth experiments off by default. `-Darmoramc.javaPaletteGrowth=true` selects a one-pass Java remap. `-Darmoramc.nativePaletteGrowth=true` takes precedence and follows the existing native mode, library and kernel selection. OFF, absent symbols and pool exhaustion retain upstream Java. SHADOW uses the original copy and compares the entire packed array and first-seen palette by identity before publication. A mismatch disables the engine for the process. NATIVE trusts the tested kernel after startup checks. Never enable it from a microbenchmark alone.

The optional ABI 1 symbols `mc_grow_palette4` and `mc_grow_palette4_scalar` take a writable private copy of 256 input words and a disjoint 342-word output. A positive return in 1..16 gives the number of original IDs written to the first bytes of scratch in scan order. Errors are -1 for the input and -2 for the output. Each output word holds twelve low-first 5-bit indices except the final four-entry word. Unused high bits are zero. The default kernel uses the NEON readout table on ARM64 and scalar readout elsewhere. Widening uses the same packing loop on both paths.

Only full 16-entry FastHashMapPalette sources with 4,096 entries and a fresh empty five-bit destination qualify. Presets stay on the original path. Repeated object identities fall back before native dispatch. Zig never sees block objects or the live backing array. It uses a 16 KiB intermediate on the call stack, reuses the existing FFM pool, and returns through a reusable Java scratch pair (342 longs and 16 ints per participating thread). The original resize still publishes the result, adds presets and resolves the triggering block.

## Experimental batch API

The additive ABI 1 symbol `mc_pack_palette4_batch` accepts 1–16 consecutive sections. For N sections the input count must be exactly N × 4,096 and the output count N × 256. Counts are elements, not bytes. Use the same alignment and non-overlap rules as the single-section entry point. If a later section contains an invalid value, earlier sections may have been written. Discard the entire output on any error.

The batch entry point selects NEON on supported ARM64 builds. The server still returns each repack result synchronously. Only the standalone [batch benchmark](../tools/benchmark/BatchBench.java) uses the new symbol. Older ABI 1 libraries can run the original server path but cannot run this experiment.

- OFF does not load the library.
- SHADOW uses the existing Java result for every target call. If even one word differs, it records a severe error and disables acceleration for that process.
- NATIVE uses Zig results after passing startup self-checks. This mode does not compare every call against Java. Undetected calculation errors could affect saved data, so do not use it before approval.
- Loading, ABI, and call errors fall back to Java. Do not replace the library in a running process. A memory access violation can terminate the process.

## Testing and Measurements

```sh
cd native
zig build test -Doptimize=ReleaseFast
zig build -Dtarget=aarch64-linux-gnu -Doptimize=ReleaseFast --prefix zig-out/linux
zig build-lib src/root.zig -dynamic -O ReleaseFast -target aarch64-linux-gnu -femit-asm=zig-out/neon.s -fno-emit-bin
```

Run on physical ARM64 hardware using a prepared release and an isolated SHADOW fixture. Stop the server and return to the repository root containing the test tools.

```sh
python3 tools/mcserver --instance /srv/mcserver/releases/candidate native benchmark
python3 tools/benchmark/replay.py /srv/mcserver-tests/shadow
```

The first benchmarks covered MCServer v0.1.0-alpha. The [v0.2.0-alpha comparison](benchmark-v02.md) adds original Purpur as a control and measures generation, block edits, and saves in the same run. The [v0.3.0-alpha comparison](benchmark-v03.md) separates chunk generation from storage. Its Java readout optimization works independently of the FFM packing mode.

1. Inspect the generated assembly and confirm vector instructions in the NEON path. Use QEMU only for feature checks.
2. Validate boundary values, 10,000 fixed-seed cases, round-trip conversion, and concurrent execution against Java's actual `SimpleBitStorage`.
3. Run Java, Zig scalar, and Zig NEON in three independent JVMs each, with a 1-second warm-up for five runs and a 1-second measurement period for ten runs. Compare medians per batch, including copying. NEON must be at least 10% faster than Java and faster than scalar.
4. Run OFF and NATIVE at least three times each on copies of the same test world. Perform 12 saves and flushes over 120 ticks. Native calls must cover eligible repacks, median total save time must decrease, and median tick p99 degradation must be no more than 2%. For manual review, both timing conditions must also hold together in a [strict majority of paired rounds](benchmarking.md#compare-runs-within-each-round).
5. Under real load, use spark to inspect CPU, heap, GC, MSPT, TPS, and save bottlenecks. Synthetic tests alone do not guarantee production throughput. Keep OFF if a threshold is missed or the evidence is insufficient.
