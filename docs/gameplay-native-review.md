# Player-facing Zig and ARM NEON candidates

**Keep gameplay experiments opt-in.** See the [chunk-load trials](arm64-chunk-load.md) and [palette growth replay](palette-growth.md). Both have numeric work covering up to 4,096 entries in one call. Neither has demonstrated a player-facing speedup. The [forced save replay](arm64-flush-replay.md) used no players. The [existing native readout](arm64-native-readout.md) exercised the save codec and had a uniform-run regression. Its timings cannot establish either candidate's performance.

## 1. Count blocks when terrain loads

In the generated Minecraft source, `SerializableChunkData.java:212` constructs a `LevelChunkSection`. Its constructor at `LevelChunkSection.java:53–56` invokes `recalcBlockCounts`. Lines 192–250 skip empty sections, specialize singleton palettes and use `SimpleBitStorage.moonrise$countBlocks` for mixed sections. The loop at `SimpleBitStorage.java:418–460` extracts indices, groups by first encounter and records coordinates for randomly ticking states. This work can occur when a player requests unloaded terrain. A player moving through resident chunks may never reach it.

Start with four-bit sections of 4,096 blocks. Compare a Java histogram with the existing loop before adding a kernel. An initial Zig prototype could accept a private copy of 256 packed words (2 KiB) and return 16 counts plus first-encounter order. Java must resolve valid palette entries and retain block, fluid, special collision and random-tick semantics. For sections requiring ticking coordinates, fall back to the original algorithm until an ordered coordinate output is verified. Measure fallback frequency and its cost. Never retain an off-heap view beyond its lease.

The [read-only census](../integration-tests/terrain/PaletteCensus.java) on four local MCA fixtures found 933 chunks, 22,392 sections with a block palette and 53 entries without one. Of the sections with a palette, 22,102 had no data words and 290 (1.30%) had 2–16 entries and 256 words. This is disk shape coverage from a separate local sample. It is neither a runtime hit rate nor evidence about the replay world. A low rate under real exploration would argue against implementation.

To repeat, use the unpacked JDK 25 server classpath `cp` and `repo` from the [terrain build](benchmarking.md#compare-normal-terrain-generation-and-nbt-reload) inside the disposable build directory. Use stopped test regions with inline zlib chunks.

```sh
javac -proc:none -cp "$cp" -d classes "$repo/integration-tests/terrain/PaletteCensus.java"
java -cp "classes:$cp" org.mcserver.test.PaletteCensus "$TEST_REGION_DIR"/*.mca
```

## 2. Repack on block edits that expand a palette

`LevelChunkSection.setBlockState` reaches `PalettedContainer.getAndSet`. When adding an ID requires a resize, `PalettedContainer.onResize` calls `Data.copyFrom` at lines 168–185 and 501–520. Singleton storage already uses fill. For a mixed four-to-five-bit transition the loop performs 4,096 reads and writes, mapping palette entries in first-encounter order. This path is separate from the disk codec's `pack()`.

Patch `0039` compares a Java remap table with one Zig transform over packed words. Count transitions during building and bulk edits before considering activation. Reproduce first occurrence order, duplicate handling, unused entries and the 12 five-bit entries per word with zero padding. Test stale indices, negative locations, block and light updates, anti-xray presets and plugin cancellations. Build privately and publish through the existing Java path only after success. Keep preset, global and unsupported layouts on Java initially.

## Paths to defer

- **Player movement and collisions.** Moonrise `CollisionUtil.java:588–612` clips by movement distance, then examines a bounded three-dimensional voxel range. The axis stride and direction matter. Lines 1966–2010 skip air sections and restrict the block loop to the query bounds. Non-air states can have context-dependent collisions. A whole-section air comparison cannot replace these checks. Per-axis native calls would incur boundary costs on early exits. Keep movement resolution, damage, event cancellation and position updates on the server thread.
- **Chunk transmission.** `ClientboundLevelChunkPacketData.java:75–80,116–130` wraps a Java byte array. `LevelChunkSection.write` passes through `PalettedContainer.Data.write` to `FriendlyByteBuf.writeFixedSizeLongArray` at lines 269–273, which calls `writeLong` per packed word. There is no per-block palette repack here. Benchmark a Java bulk big-endian write first, preserving writer indices and anti-xray metadata. A separate FFM round trip adds staging copies.
- **Entity visibility and tracking.** `ChunkMap.TrackedEntity.updatePlayer` around lines 1408–1450 combines distance checks with player visibility and pairing. Keep policy, plugin hooks and packet ordering in Java. Only reconsider a pure distance mask if a profile demonstrates dense reusable numeric batches.

- **Packets such as block placement.** Reading the packet is a small part of the work and already runs on a network thread. Ten scripted players placed and broke 6,000 blocks each way in one minute on an ARM64 KVM guest (2026-12-23, v1.1.0-alpha JAR). JFR timed every call:

  | Step | Thread | Average |
  |---|---|---:|
  | Decode any packet (24,570 calls) | network | 6 µs |
  | Build the placement packet from its bytes, part of the decode | network | 0.7 µs |
  | Handle a placement (`useItemOn`) | server | 162 µs |
  | Handle a break (`handleBlockBreakAction`) | server | 110 µs |

  The server thread part calls plugin events, checks whether building is allowed, changes Java blocks and updates neighbours, so it has to stay in Java. On an x64 PC, decoding one placement took 69 ns in Java and 64–82 ns in Zig including the Java objects. Moving it to Zig would therefore save no server thread time, while a bounds error on untrusted input could crash the server instead of disconnecting one player. Compression and encryption already run in C on ARM64 Linux.

## Acceptance test

1. Use an isolated copy of the same world, identical view distance, plugin set, CPU, memory and storage limits. Compare stationary players, movement into loaded terrain, exploration into unloaded terrain, and repeated block changes across palette boundaries. Record actual client receipt and movement corrections. The existing loopback smoke client alone does not simulate this workload.
2. Collect JFR samples and aggregate call counts, widths, early exits, ticking-coordinate requirements, allocations and CPU time. Separate client-triggered activity from background generation and saves. Reject paths with little contribution to slow ticks.
3. Use ordinary FFM and bounded, leased native memory. Include all copies, setup and Java result conversion. A heap `MemorySegment.ofArray` cannot be passed as an address to the project's ordinary downcalls. Do not introduce critical calls or keep references into world storage. Compare Java, Zig scalar and NEON on the same inputs.
4. Run SHADOW with Java authoritative. Require exact counts, coordinate order, palette contents and packed words, no event or packet differences and successful save/reload. Exercise missing symbols, exhausted buffers and injected mismatches. Disable on disagreement.
5. After correctness gates, evaluate paired Java and native runs on physical ARM64 using the [performance review procedure](benchmarking.md#performance-priority). Include tick p99, over-budget ticks, worst stall, request-to-visible latency, throughput, CPU, RSS and I/O. Keep defaults off unless gameplay improves repeatably within budget.
