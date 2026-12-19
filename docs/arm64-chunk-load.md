# Stage 2 chunk-load acceleration (`DirectSectionDecode` and `mc_count_palette4`)

**Keep all Stage 2 chunk-load switches off by default.** Patch `0038-ArmoraMC-chunk-load-acceleration.patch` and additive ABI 1 `mc_count_palette4*` kernels remain opt-in (`armoramc.directSectionDecode=false`, `armoramc.directSectionDecodeShadow=false`, `armoramc.javaBlockCount=false`, `armoramc.nativeBlockCount=false`, `mcserver.yml` `mode: OFF`). In isolated ARM64 microbenchmarks on 6,791 real 4-bit terrain sections, Zig+FFM 4-bit block counting cut per-pass unthrottled floor time from 64.09 ms (Moonrise) to 17.02 ms (scalar, **3.77×**) and 16.33 ms (NEON, **3.92×**) with **0 B** heap allocation (vs 3,242,336 B), and offline direct NBT section decoding cut decode time by 59.25% and allocation by 82.30%. In the 14-JVM end-to-end ARM64 KVM reload benchmark, live `shadow` passed 84,000 `DirectSectionDecode` and 7,773 NEON `recalcBlockCounts` checks with **0 fallbacks and 0 mismatches**, and `direct` lowered primary peak heap by 6.13% (−28.41 MiB, 3/3 rounds), follow-up mean heap by 7.00% (−34.98 MiB, 3/3 rounds), `chunkP99Ms` by 5.38% (2/3 wins), and total CPU by 1.23% (2/3 wins). However, neither `direct`, `neon`, nor `combo` improved `loadTickP99Ms` or `loadOver50` on the paced 1-vCPU KVM reload, and `neon` raised total CPU by 4.28% and mean RSS by 25.18 MiB (+2.81%).

[Reproduction](benchmarking.md#measure-stage-2-chunk-load-acceleration-on-a-fixed-world) · [Zig ABI contract](native-abi.md#experimental-four-bit-block-counting) · [Clean-loaded-chunks replay](arm64-flush-clean.md)

## ARM64 chunk-load profile (Phase 2A)

Two read-only profiling passes on ARM64 KVM identified where disk-backed chunk loading spent CPU time and heap allocations before implementing patch `0038`:

- **Offline 889-chunk breakdown** ([offline-breakdown.json](results/arm64-chunk-load/offline-breakdown.json)): 4,810,835 B compressed (4.59 MiB / 4.81 MB) expanded to 39,016,153 B raw NBT (37.21 MiB / 39.02 MB, **8.11×**). The 21,336 block sections comprised 13,766 singleton and 7,570 mixed sections: **6,791 4-bit (89.7%)**, 761 5-bit (10.1%), and 18 6-bit (0.2%), with 1,516 sections containing randomly ticking blocks (`1,067` matched ascending voxel order; `449` differed in sequence while matching as a set). All 21,336 direct-decode and histogram checks matched (`directDecodeVerified = 21,336`, `histVerifiedAll = 21,336`, `histVerifiedMixed = 7,570`).

| Offline stage (889 chunks, 3 warmup + 5 timed) | Median (ms) | µs / chunk | Median alloc (MiB) |
|---|---:|---:|---:|
| `inflateFastBuffered` | 121.12 | 136.24 | 126.92 |
| `fastNbtParse` | 65.87 | 74.10 | 78.53 |
| `dfuBlockPaletteDecodeAll` | 83.22 | 93.61 | 115.39 |
| `directNbtBlockDecodeAll` (prototype) | **33.91** (−59.25%) | **38.15** | **20.42** (−82.30%) |
| `dfuBiomePaletteDecodeAll` | 14.93 | 16.79 | 24.55 |
| `recalcBlockCountsMoonriseMixed` | 75.34 | 84.75 | 4.08 |
| `recalcBlockCountsJavaHistMixedWithShortList` | **63.99** (−15.06%) | **71.98** | **0.00** |

- **Live load-only JFR** ([live-load-jfr.json](results/arm64-chunk-load/live-load-jfr.json)): across a 13,113 ms `loadWindow`, JFR recorded 8,116 total samples (2,317 Java + 5,799 native; subtracting the 5,710 blocked I/O waiters leaves ~2,406 active CPU samples), **571.58 MiB** allocated, and 5 GC pauses totaling **543.15 ms**. `net.minecraft.util.SimpleBitStorage.moonrise$countBlocks` was the single largest active leaf method (237 samples; `recalc_block_counts` = 248 samples). `palette_dfu_decode` was the largest disk-load CPU category (311 samples) and accounted for **272.83 MiB (47.7%)** of all load allocations. `starlight_light_load` accounted for 519 samples, `worldgen` 189, `nbt_parse` 167, `inflate` 35, `entity_poi_load` 67, `serializable_chunk_other` 175, and `chunk_system_other` 210.

## Implementation and safety guards

Patch `0038-ArmoraMC-chunk-load-acceleration.patch` adds opt-in hooks guarded by `BlockCounting.ACTIVE` (`armoramc.javaBlockCount` or `armoramc.nativeBlockCount`) and `DirectSectionDecode.ACTIVE` (`armoramc.directSectionDecode` or `armoramc.directSectionDecodeShadow`), plus tracking flags `armoramc.trackBlockCount` and `armoramc.trackDirectSectionDecode`. All flags default to `false`.

1. **Additive ABI 1 Zig 4-bit counting (`native/src/count.zig`, `native/src/root.zig`, `native/include/mc_native.h`).** Exports `mc_count_palette4`, `mc_count_palette4_scalar`, and `mc_count_palette4_neon` without bumping `mc_native_abi_version()` (stays `1`). Scalar uses 4-bank `[16]u32` accumulators with a uniform-word fast path. AArch64 NEON skips uniform words, accumulates 16 live `u8x16` lanes flushed every 64 word pairs (max 128 per lane, below `u8` overflow at 255), and uses NEON `tbl` lookup to skip non-matching pairs when `rt_mask != 0`, emitting tagged `(id << 12) | voxel_index` entries in strictly ascending voxel order.
2. **Zero extra native/heap allocation (`NativeBufferPool.java`, `NativeLibrary.java`, `NativeEngine.java`).** `NativeBufferPool.Buffers` pre-slices `countOut` (`input.asSlice(0, 64)`) and `coordsOut` (`input.asSlice(64, 8192)`) inside the existing 18,432-byte slot (`output` holds the private 2 KiB copy of the 256 packed words). No extra off-heap memory is allocated and per-call heap allocation drops to **0 B**. `NativeEngine.blockCountCalls()` reports native count calls separately so `NativeEngine.status()` stays byte-for-byte compatible with existing parsers. Startup self-tests `count4` when `-Darmoramc.nativeBlockCount=true`; `verifyCount4(...)` uses thread-local buffers and latches `mode=OFF` on mismatch.
3. **Exact Moonrise counting parity (`BlockCounting.java`, `LevelChunkSection.java`).** Handles mixed `SimpleBitStorage` (`bits <= 6`, `size == 4096`) using thread-local `Scratch`. Checks `counts[id] != 0` for `id >= paletteSize` and calls `palette.valueFor(id)` *before* mutating `tickingBlocks`, preserving exact `MissingPaletteEntryException` behavior. When more than one randomly ticking palette ID occurs in a section, `BlockCounting` reconstructs Moonrise's exact first-seen-ID coordinate grouping order for strict SHADOW parity.
4. **Strict canonical NBT direct decode (`DirectSectionDecode.java`, `PalettedContainer.java`, `SerializableChunkData.java`).** Accepts only canonical 1-key (`palette`) or 2-key (`palette`, `data`) containers with non-empty palettes where `!cfg.alwaysRepack()` and `cfg.bitsInMemory() == cfg.bitsInStorage()`. Uses `BuiltInRegistries.BLOCK.get(id)` / `biomeRegistry.get(id)` (never `getValue`, avoiding silent fallback to air on unknown IDs), clones `src.clone()` for mutation isolation from the backing `LongArrayTag`, bypasses Anti-Xray sections (`presetBlockStates != null`), and returns `null` to fall back to DFU on any unknown, extra, non-canonical, or malformed entry (including raw `{"": str}` compounds). In `SHADOW` mode, `verifyShadow(...)` compares storage metadata, palette entries, and every voxel against DFU, latching `SHADOW_OK = false` on mismatch.

## Layer 1: isolated ARM64 4-bit block-counting microbenchmark

Twelve rotated fresh JVMs (three rounds × four modes) timed `recalcBlockCounts` on all **6,791** real 4-bit sections from the frozen Overworld fixture (3 warmup + 9 timed passes per JVM). Every JVM matched `sink = 76701603`, peak cgroup memory observed by the runner stayed in 498.8–511.4 MiB (`oom_kill = 0`, runner-reported outside the archived JSON), and both native modes executed exactly `blockCountCalls = 81,492` (`12 × 6,791` warmup + timed calls).

Because the KVM guest ran with a 1-vCPU 100 ms CFS quota (`CPUQuota=100%`), individual pass times show +50 ms quantization steps in `passNs`. The table below reports both the raw median-of-medians and each round's unthrottled minimum pass (plus the overall minimum):

| Mode | Raw median-of-medians (ms) | Raw µs / section | Per-round min (ms) | Median min (ms) | Overall min (ms / µs per sec) | Speedup vs Moonrise (median min / raw) | Median alloc (B) |
|---|---:|---:|---|---:|---|---:|---:|
| `moonrise` | 112.870 | 16.621 | 64.09, 65.57, 63.86 | 64.09 | 63.86 / 9.40 | 1.00× / 1.00× | 3,242,336 |
| `javahist` | 81.047 | 11.935 | 32.20, 31.99, 39.24 | 32.20 | 31.99 / 4.71 | 1.99× / 1.39× | **0** |
| `scalar` (Zig + FFM) | 34.818 | 5.127 | 17.02, 17.02, 19.22 | 17.02 | 17.02 / 2.51 | 3.77× / 3.24× | **0** |
| `neon` (Zig NEON + FFM) | **18.782** | **2.766** | 16.33, 18.05, 16.29 | **16.33** | **16.29 / 2.40** | **3.92× / 6.01×** | **0** |

Zig scalar already captures 3.77× of the 3.92× unthrottled gain over Moonrise (NEON is **1.97×** faster than `javahist` and **1.04×** faster than `scalar` on median min) because uniform-word skipping handles a large share of real 4-bit terrain words before vector accumulation runs.

## Layer 2: end-to-end ARM64 chunk-reload comparison (14 JVMs)

Fourteen fresh JVMs ran sequentially on independent copies of the same frozen world (`fingerprint = ef9fd94b`, matching SHA-256 across server, probe, seed, native library, world, and target region) with `cleanLoadedChunks = false` and standard DEFLATE (`fastStreams = 0`, `recovery.fast = 0`) to isolate Stage 2. Reporting was deferred past tick 240 (`reportNs = 0`).

- **Live `shadow` verification** ([shadow.json](results/arm64-chunk-load/shadow.json)): `DirectSectionDecode` verified **42,000 block + 42,000 biome = 84,000 live checks** with **0 fallbacks and 0 mismatches**. ARM64 NEON `BlockCounting` verified **7,773 live 4-bit sections** (`8,607` mixed, `1,098` RT; `nativeStatus` reported `0` native fallbacks and `0` mismatches, `mode=SHADOW kernel=neon eligible=98 calls=98 nativeNs=7431222 fallback=0 mismatch=0 bufferBytes=18432 readouts=0`; `stage2.blockCounting[3] = 8,607` counts Java-executed sections because Java remains authoritative in `SHADOW` mode with `javaBlockCount = false`). `loadWallMs = 14,536.608 ms`, `flushMs = 12,127.954 ms`.

### Timed modes (three rotated rounds each)

| Mode | Load wall mean (ms) | Chunks/s | Chunk p50 / p99 / max (ms) | Load tick p99 / max (ms) | Load >50 ms | Flush mean (ms) | Watchdogs |
|---|---:|---:|---:|---:|---:|---:|---:|
| `base` | 12,924.446 | 7.428 | **21.340** / 1,884.858 / 1,969.586 | **89.798** / **212.801** | **33** / 716 (4.61%) | 12,184.518 | 3 / 3 |
| `direct` | **12,753.885** | **7.527** | 41.541 / 1,783.370 / 1,805.553 | 122.949 / 998.608 | 57 / 707 (8.06%) | **11,687.518** | 3 / 3 |
| `neon` | 13,065.346 | 7.348 | 35.184 / 1,989.732 / 2,031.372 | 106.371 / 1,044.045 | 45 / 725 (6.21%) | 12,592.153 | 3 / 3 |
| `combo` | 13,130.221 | 7.311 | 24.995 / **1,685.052** / **1,780.023** | 118.934 / 243.797 | 34 / 734 (4.63%) | 12,118.143 | 3 / 3 |

| Mode | Total CPU (s) | Follow CPU total (s) | Peak heap (MiB) | Follow heap mean (MiB) | RSS mean / max (MiB) | Follow p99 (ms) / >50 | Reads (KiB) / Writes (MiB) | Stage 2 hits (direct / native 4-bit) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `base` | 70.63 | **80.09** | 463.30 | 499.45 | 895.73 / 918.15 | 22.718 / **4** | **0.00** / **23.14** | 0 / 0 |
| `direct` | **69.76** | 80.86 | 434.89 | **464.47** | **887.46 / 895.66** | 16.915 / **4** | **0.00** / **23.14** | 126,000 / 0 |
| `neon` | 73.65 | 84.88 | 456.50 | 505.28 | 920.91 / 945.94 | **16.427** / 5 | **0.00** / 23.15 | 0 / 23,319 |
| `combo` | 72.50 | 82.26 | **432.39** | 494.54 | 911.12 / 970.22 | 21.411 / 5 | **0.00** / **23.14** | 126,000 / 23,319 |

All three `direct` and `combo` trials decoded 42,000 block + 42,000 biome sections per run (`126,000` each pooled, `0` fallbacks). All three `neon` and `combo` trials executed 7,773 native 4-bit counts per run (`23,319` pooled, `0` fallbacks, `0` mismatches). Watchdogs remained `3/3` in all four modes because `cleanLoadedChunks` was held `false`.

### Percentage deltas and round-by-round wins vs `base`

| Comparison | `loadWallMsMean` (wins) | `chunkP50Ms` (wins) | `chunkP99Ms` (wins) | `loadTickP99Ms` (wins) | `loadOver50` | `cpuSTotal` (wins) | `rssMiBMean` (wins) | `flushMsMean` |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| `direct` vs `base` | −1.32% (1/3) | +94.66% (0/3) | −5.38% (2/3) | +36.92% (0/3) | +72.73% | −1.23% (2/3) | −0.92% (1/3) | −4.08% |
| `neon` vs `base` | +1.09% (1/3) | +64.87% (1/3) | +5.56% (1/3) | +18.46% (1/3) | +36.36% | +4.28% (0/3) | +2.81% (1/3) | +3.35% |
| `combo` vs `base` | +1.59% (1/3) | +17.13% (2/3) | −10.60% (2/3) | +32.45% (1/3) | +3.03% | +2.65% (1/3) | +1.72% (1/3) | −0.54% |

### Interpretation

- **`direct` delivered real heap relief without clear tick-latency wins.** Primary peak heap dropped by 28.41 MiB (−6.13%, lower in 3/3 rounds: `434.26 / 427.63 / 434.89` vs `463.30 / 449.73 / 439.21 MiB`), and follow-up mean heap dropped by 34.98 MiB (−7.00%, lower in 3/3 rounds: `465.25 / 468.74 / 459.42` vs `499.51 / 498.48 / 500.37 MiB`). However, `loadTickP99Ms` rose +36.92% (0/3 wins), `loadOver50` rose from 33 to 57, and `direct2` hit a 998.608 ms tick at tick 28/230 (1-based).
- **`neon` alone is bounded by Amdahl's law on this workload.** Saving ~(64.09 − 16.33) × (7,773 / 6,791) ≈ **54.67 ms** on 7,773 4-bit sections represents only **~0.23%** of the 23.543 s mean 1-vCPU load+flush CPU time, while enabling `NATIVE` mode also initialized the native library, allocated FFM pool buffers, ran ~98–100 `NATIVE` pack calls, and raised total CPU by +4.28% (0/3 wins) and mean RSS by +25.18 MiB (+2.81%). `neon2` also hit a 1,044.045 ms tick at tick 29/237 (1-based).
- **`combo` lowered tail chunk latency and peak heap.** `combo` reached the lowest `chunkP99Ms` (1,685.052 ms, −10.60%, 2/3 wins), lowest primary peak heap (432.39 MiB, −6.67%), near-flat `loadOver50` (34 vs 33), and no 1-second tick spike (`loadTickMaxMs = 243.797 ms`), though `loadWallMsMean` (+1.59%), `loadTickP99Ms` (+32.45%), `cpuSTotal` (+2.65%), and `rssMiBMean` (+1.72%) were higher than `base`.
- **Harness pacing and dominant work.** `TerrainProbe` throttles chunk requests to `submitted - complete < 4 && count % 2 == 0`, creating a ≥192-tick (~9.6 s) floor for 96 chunks. Inside the 1-vCPU reload, Starlight light loading, zlib inflate, NBT parsing, and ~4,700 worldgen tasks dominate end-to-end wall time.

## Recovery verification and limits

All 14 Layer 2 JVMs passed pre-shutdown `TerrainRecovery --verify-neighbors`: **1,344** edited marker checks (`96 × 14`), **11,102** untouched `minecraft:full` neighbor chunk checks (`793 × 14`), identical `fingerprint = ef9fd94b`, `recovery.fast = 0`, and `fastStreams = 0`. Layer 2 SHA-256 digests:

- `server`: `a8383e97bded672a15c312d71c1d534a5de90e9cf9f8149d6eada85994cbcd6c`
- `probe`: `5dabeaa80ccaf76172e6ee807539b624e3911d9b96b951661c324f7dba9fb3da`
- `seed`: `554dcd3af1469ebc4e50552f9f118bb8e911cb3490beb1b83c4adfd5bbaf88ca`
- `library`: `80593a9827ef3965314134202cdce8a1769638f662667a176ec659f7a6f96b75`
- `world`: `7aa09f903d88c6fc1b243c4f4433df1ea319fc463af1ce2287215d9bb422f3d3`
- `region`: `b30db5e07b0d2aaecf86adc5f1beb69e97bc176ba33f5f95bc2216e6c4d73772`

The shared AArch64 KVM guest ran OpenJDK 25.0.5.1 on virtual ext4 with 1 CPU quota, idle CPU/I/O priority, 1 Moonrise worker, 512–2,150 MiB heap, 3 GB cgroup memory cap, zero swap, and private loopback. Peak process RSS HWM recorded in the archived JSONs was 1,057,898,496 B follow-up (`freeze`, 1,053,462,528 B primary) and 1,038,655,488 B follow-up (`neon2`, 991,887,360 B primary). Separately, the remote runner observed host cgroup `memory.peak` of 1,353,125,888 B (`freeze`) and 1,254,809,600 B (`neon2`), with `oom_kill = 0` on all 14 trials (runner-reported outside the archived JSONs). These KVM replay results do **not** establish physical ARM64 performance or moving-player gameplay behavior; no players or production plugins were connected.

## Reports in run order

- **Phase 2A profile:** [Offline breakdown](results/arm64-chunk-load/offline-breakdown.json) · [Live load JFR](results/arm64-chunk-load/live-load-jfr.json)
- **Layer 1 microbenchmark:** [12-JVM ARM64 block counting](results/arm64-chunk-load/layer1-blockcount.json)
- **Layer 2 reload (14 JVMs):** [Capture](results/arm64-chunk-load/freeze.json) · [Shadow](results/arm64-chunk-load/shadow.json) · [Base 1](results/arm64-chunk-load/base1.json) · [Direct 1](results/arm64-chunk-load/direct1.json) · [NEON 1](results/arm64-chunk-load/neon1.json) · [Combo 1](results/arm64-chunk-load/combo1.json) · [Direct 2](results/arm64-chunk-load/direct2.json) · [NEON 2](results/arm64-chunk-load/neon2.json) · [Combo 2](results/arm64-chunk-load/combo2.json) · [Base 2](results/arm64-chunk-load/base2.json) · [NEON 3](results/arm64-chunk-load/neon3.json) · [Combo 3](results/arm64-chunk-load/combo3.json) · [Base 3](results/arm64-chunk-load/base3.json) · [Direct 3](results/arm64-chunk-load/direct3.json)
