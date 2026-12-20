# Live flush window and shared singleton palettes on ARM64 KVM

The subsequent [Windows x64 comparison](windows-flush-short.md) isolates the shorter window. The matching standalone ARM64 test remains open.

These changes follow the [first edit and live flush comparison](arm64-route-flush.md). All three arms keep `-Darmoramc.warmBlockData=true` and `-Darmoramc.flushSectionNbt=true` enabled and vary only patch `0043` (`shareFlushPalettes` and `shortFlushWindow`). They require a new build and are absent from the original v1.0.0-alpha archive.

## Results on 2026-12-20

Lowering the live-flush partial drain threshold from 100 to 32 alongside cross-chunk singleton sharing (`both`) finished the blocking `save-all flush` faster than the baseline in all three rounds (−15.21 ms median, −4.27%), cut average per-task serialization wait by 68.95% (49.78 → 15.46 ms), reduced final region drain by 91.35% (91.48 → 7.91 ms), and lowered pooled post-save p99 from 6.90 to 4.28 ms (3/3 rounds lower). Sharing singleton templates alone (`share`) reached 394 cross-chunk hits per run but regressed median flush time (+5.53 ms, +1.55%; 1/3 wins) and raised pooled post-save p99 to 23.40 ms with one post-save tick at 53.45 ms. Every blocking flush in all three arms still exceeded the 50 ms tick budget.

| Metric | Baseline | Share palettes | Share + short window |
|---|---:|---:|---:|
| Median blocking command | 356.51 ms | 362.04 ms | 341.30 ms |
| Median chunk phase including drain | 295.30 ms | 296.63 ms | 241.36 ms |
| Median partial region drain | 84.59 ms | 86.53 ms | 104.13 ms |
| Median final region drain | 91.48 ms | 29.79 ms | 7.91 ms |
| Median serialization execution sum | 26.52 ms | 73.42 ms | 24.67 ms |
| Median avg serialization wait | 49.78 ms | 33.09 ms | 15.46 ms |
| Median avg encode wait | 0.004 ms | 0.004 ms | 0.003 ms |
| Median saved-data prep / wait | 2.67 / 21.76 ms | 3.08 / 21.36 ms | 23.98 / 20.22 ms |
| Median saved-data total | 31.32 ms | 26.74 ms | 56.44 ms |
| Reused palette encodings / shared hits | 8,118 / 0 | 8,512 / 394 | 8,512 / 394 |
| Median first stone placement | 1.95 ms | 2.19 ms | 1.73 ms |
| Median tick containing first edit | 9.26 ms | 11.49 ms | 9.53 ms |
| TPS | 19.91 | 19.92 | 19.92 |
| Ticks over 50 ms | 8/1,150 | 8/1,150 | 7/1,148 |
| Tick p99 / worst | 37.72 / 368.69 ms | 26.86 / 389.42 ms | 45.77 / 350.09 ms |
| Post-save p99 / worst | 6.90 / 32.87 ms | 23.40 / 53.45 ms | 4.28 / 9.07 ms |
| Post-save ticks over 50 ms | 0/360 | 1/360 | 0/360 |
| Median warmup | 766 ms | 1,014 ms | 829 ms |
| Median reported startup | 33.12 s | 33.40 s | 32.96 s |
| Median gameplay JVM CPU | 5.26 s | 5.13 s | 5.43 s |
| Median full trial CPU | 53.23 s | 53.89 s | 52.91 s |
| Median sampled peak heap | 466.45 MiB | 466.97 MiB | 462.67 MiB |
| Maximum cgroup peak | 1,065.77 MiB | 1,065.58 MiB | 1,067.56 MiB |
| Median cgroup read / write | 0 / 181.00 MiB | 0 / 180.98 MiB | 0 / 180.97 MiB |

In `share` and `both`, `paletteReuses` increased by 394 (8,118 → 8,512) because the first chunk encodes the two singleton templates (block and biome) and the remaining 197 chunks each miss their local slot once, hit the batch template, and count that write as reused (`198 × 43 − 2 = 8,512` vs `198 × 43 − 396 = 8,118`). Serialization execution sum spiked to 73–81 ms in three runs (`share1`, `both2`, `share3`) versus 22–30 ms in the other six, consistent with CPU contention or 50 ms CFS throttling on the shared one-vCPU guest. In `both`, draining every 32 saves moved wait time out of the final drain into partial flushes without lowering total blocking save work below 300 ms, and larger saved-data prep times (`worlds[5]`) in `both2` (23.98 ms) and `both3` (39.82 ms) offset part of `both`'s −53.95 ms median chunk-phase reduction. This three-arm matrix did not isolate `shortFlushWindow` with `shareFlushPalettes` disabled. Keep both switches opt-in pending an isolated `shortFlushWindow` run and physical ARM64 tests with multiple players and naturally generated terrain.

| Run in execution order | Flush ms | Ser exec ms | Avg ser wait ms | Partial drain ms | Final drain ms | Over 50 ms | Post p99 ms | Reuses / shared | Chunks delivered |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| [base1](results/arm64-flush-window/base1.json) | 325.10 | 24.85 | 49.78 | 43.42 | 97.31 | 1 | 8.27 | 8,118 / 0 | 86 |
| [share1](results/arm64-flush-window/share1.json) | 362.04 | 73.42 | 46.76 | 84.39 | 84.42 | 1 | 22.00 | 8,512 / 394 | 93 |
| [both1](results/arm64-flush-window/both1.json) | 302.52 | 24.67 | 12.09 | 44.73 | 6.20 | 4 | 3.86 | 8,512 / 394 | 90 |
| [share2](results/arm64-flush-window/share2.json) | 380.87 | 25.00 | 33.09 | 86.53 | 29.79 | 1 | 7.90 | 8,512 / 394 | 93 |
| [both2](results/arm64-flush-window/both2.json) | 341.33 | 74.28 | 19.80 | 104.13 | 8.56 | 1 | 3.15 | 8,512 / 394 | 97 |
| [base2](results/arm64-flush-window/base2.json) | 356.51 | 26.52 | 56.76 | 97.59 | 87.97 | 5 | 6.75 | 8,118 / 0 | 104 |
| [both3](results/arm64-flush-window/both3.json) | 341.30 | 22.42 | 15.46 | 113.01 | 7.91 | 2 | 4.48 | 8,512 / 394 | 96 |
| [base3](results/arm64-flush-window/base3.json) | 362.94 | 30.44 | 45.58 | 84.59 | 91.48 | 2 | 5.99 | 8,118 / 0 | 90 |
| [share3](results/arm64-flush-window/share3.json) | 332.57 | 81.18 | 29.37 | 90.85 | 20.04 | 6 | 25.56 | 8,512 / 394 | 101 |

A separate Windows x64 microbenchmark (`SectionPaletteBench`, 20 measured rotated rounds per mode after 40 warmup rounds, 198 chunks × 24 singleton block and biome sections) measured mean thread CPU `1.875 ms` and `5,607,360 B` allocated with `share=false` versus mean `1.484 ms` (−0.391 ms, −20.83%) and `5,587,320 B` (−20,040 B, −0.36%) with `share=true`. Both modes reported a median CPU time of `1.563 ms` because Windows thread CPU accounting quantized in ~15.625 ms increments across 10 repetitions. That ~0.39 ms CPU difference on Windows x64 explains why cross-chunk singleton sharing alone could not overcome noise in a ~350 ms ARM64 blocking save. Do not treat the Windows microbenchmark as ARM64 evidence.

All nine pre-stop region captures passed 128 position checks each (1,152 total) in a fresh JVM, matching each recorded `regionSha256`, with eight sectors per run and standard zlib headers. Every measured flush recorded 198 serialization starts, 198 encodes, zero fast DEFLATE streams, three world flushes and `oom_kill = 0`. A separate [three-stage LuckPerms 5.5.96 smoke test](compatibility.md) ran on Windows x64 loopback with native mode OFF and all four switches enabled (`warmBlockData`, `flushSectionNbt`, `shareFlushPalettes`, `shortFlushWindow`). It passed permission inheritance, cancellation, explicit denial, reconnect, revocation and emerald-block persistence across both restarts. Online account authentication and ARM64 LuckPerms execution for patch `0043` were not tested.

The same server JAR (`cd331565c1523e2496303e56c603f2ec75a40731689bd9cca2149fb8071457a8`) and probe (`1d6911fbb9b87dd8621566c6d13b819ff59ae81493a440d7bcf2dae8931cdddd`) ran on shared ARM64 KVM with Java 25, a one-CPU quota, a 3 GB memory cap, no swap and private loopback under the [same host limits](arm64-alpha-route.md#method-and-data). TPS uses pooled measured ticks divided by pooled elapsed nanoseconds; percentiles use nearest rank on pooled ticks. Unit CPU, memory and block I/O cover startup through shutdown.

## Switches and instrumentation

- `-Darmoramc.shareFlushPalettes=true` allocates one `SectionPalettes.Batch` per live blocking flush (`flush && !shutdown && !emergency`) and shares immutable singleton `StringTag` palette leaves across chunks within that flush. Each output constructs fresh `CompoundTag` and `ListTag` containers, checks codec identity (`hit.codec == codec`), and keeps no global state. Note that a non-null batch enables singleton palette reuse even if `armoramc.flushSectionNbt` is `false`.
- `-Darmoramc.shortFlushWindow=true` lowers the live-flush `partialFlush` threshold from 100 to 32 saved items (`flush && !shutdown && !emergency`). Ordinary autosaves, unloads, shutdowns and emergency saves retain the existing threshold of 100.
- `-Darmoramc.trackFlushWork=true` lets `RouteProbe` emit `ROUTE_WORK [serializeNs, partialDrainNs, sharedHits]` as process-wide deltas around `save-all flush`. Combine it with `trackSaveQueue`, `trackFlushPriority` and `trackSectionNbt` so all three counters increment.

Both optimization switches and the tracking switch default to `false`. Remove them and restart to restore the previous behavior.

## Reproduce

Run the [connected route](player-route.md#reproduce) with one worker, one JVM-visible processor, a 512–2,150 MiB heap and fresh flat worlds. Set the tracking properties and `warmBlockData` / `flushSectionNbt` in all three arms, then append the experimental switches per arm:

```sh
export JAVA_TOOL_OPTIONS="-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true -Darmoramc.trackFlushPriority=true -Darmoramc.trackFlushWork=true -Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true"
# share arm:
export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Darmoramc.shareFlushPalettes=true"
# both arm:
export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Darmoramc.shareFlushPalettes=true -Darmoramc.shortFlushWindow=true"
```

Run the standalone singleton microbenchmark in a separate JVM against the unpacked server classpath:

```sh
javac -proc:none -cp "$cp" -d "$out/bench" integration-tests/native/SectionPaletteBench.java
java -cp "$out/bench:$cp" org.mcserver.acceleration.SectionPaletteBench
```
