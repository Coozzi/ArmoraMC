# Avoiding redundant saves of cleanly loaded chunks

**Keep `cleanLoadedChunks` off by default.** Keeping cleanly disk-loaded `LevelChunk`s clean and initializing absent entity chunks to `lastEntitySaveNull = true` cut mean blocking `save-all flush` time from 11.939 to 6.372 seconds (−46.63%) with standard DEFLATE, eliminated all watchdog alerts (0/3 vs 3/3), lowered serializations by 43.83% (2,852 → 1,602), reduced total CPU by 10.60% (85.03 → 76.02 s), and left payload sizes unchanged (564 sectors). Combining it with live-flush priority (`cleanhigh`) reached 6.326 seconds (−47.02%) and 74.13 CPU seconds (−12.82%). However, returning 5.57 seconds earlier exposed unfinished background neighbor-load work during the 240 follow-up ticks, raising pooled follow-up p99 from 16.03 to 59.51 ms (`clean`) and 63.14 ms (`cleanhigh`). The switch remains opt-in pending physical ARM64 and multi-player testing.

[Reproduction](benchmarking.md#measure-clean-loaded-chunks-on-a-fixed-world) · [Deferred flush-stall baseline](arm64-flush-stalls.md)

## Change and safety guards

Patch `0037-ArmoraMC-clean-loaded-chunks.patch` and `CleanLoadedChunks.java` add two opt-in system properties (both default `false`): `-Darmoramc.cleanLoadedChunks=true` and `-Darmoramc.trackCleanLoadedChunks=true`.

1. **Existing PDC `tryMarkSaved()` fix (`ChunkAccess.java`).** Previously `ChunkAccess.tryMarkSaved()` only cleared `persistentDataContainer.dirty(false)` when `this.unsaved` was `true`. A clean chunk with a PDC-only edit would otherwise remain dirty forever on autosave and fail `unloadChunk(x, z, false)`. `tryMarkSaved()` now clears PDC dirtiness whenever `this.unsaved || this.persistentDataContainer.dirty()`. Verified against the real compiled `ChunkAccess` / `ProtoChunk` and `DirtyCraftPersistentDataContainer` classes in `CleanChunkServerChecks`.
2. **Strict clean-load eligibility (`ChunkLoadTask.java`, `SerializableChunkData.java`).** Only when every guard holds is `chunk.tryMarkSaved()` called at the end of `armora$read()` (before `ChunkFullTask`, `runPostLoad()`, `loadCallback()`, `ChunkLoadEvent`, light updates, block edits, or plugin PDC edits run):
   - `DataVersion == CURRENT_DATA_VERSION` and `upgradeChunkTag(data) == data` (no DataFixer ran).
   - `Status == minecraft:full` (`ChunkType.LEVELCHUNK`) and matching chunk coordinates.
   - `isLightCorrect() == true` both before and after `loadStarlightLightData()`.
   - Absent `UpgradeData` (and `upgradeData.isEmpty()`), `blendingData == null`, `belowZeroRetrogen == null`.
   - Empty `entities` (no legacy pre-1.17 embedded entities), empty `blockEntities` (avoids unmarked drops/mismatches in `postLoadChunk`/`setBlockEntity`), empty or absent raw `block_ticks`/`fluid_ticks` tags, no non-empty `PostProcessing` lists, and absent or `CompoundTag` `ChunkBukkitValues`.
   - All block sections `[minSectionY, maxSectionY]` present exactly once with both `block_states` and `biomes`, zero `promotePartial` codec errors, no unexpected out-of-range sections carrying block/biome data, and Starlight `*_light_state >= 0` present whenever raw `BlockLight`/`SkyLight` bytes exist (with `hasSkyLight` checked for sky light).
   - Every heightmap entry matches its expected raw array length and `toPrime` is empty (no fallback `primeHeightmaps`).
   - Empty `structures.starts` (avoids `OceanMonumentStructure.regeneratePiecesAfterLoad` and unknown starts), and every `structures.References` entry resolves to a known structure with a valid long array and chessboard distance ≤ 8.
3. **Absent entity chunk initialization (`ChunkLoadTask.java`, `NewChunkHolder.java`).** `EntityDataLoadTask` distinguishes confirmed absent-on-disk (`data == null`, returned as `NewChunkHolder.ABSENT_ENTITY_CHUNK`) from empty-on-disk tags (`data.isEmpty()`) and load exceptions (`throwable != null`). `loadInEntityChunk(false)` explicitly sets `this.lastEntitySaveNull = CleanLoadedChunks.shouldInitEntitySaveNull(absentOnDisk)`, resetting to `false` on holder reuse or when the switch is off. Skipping a `null` entity save skips the redundant `NORMAL`-priority `DELETE` task on `compressionExecutor` and `ioExecutor`.
4. **Known behavioral drift.** Vanilla/Paper already skips saving chunks whose only change is `InhabitedTime` after their first save. Keeping cleanly loaded chunks clean removes the accidental one-per-load write of `InhabitedTime` and `LastUpdate` on untouched chunks across load/unload cycles. On-disk format, compression codec (standard DEFLATE), save barriers, and `FileChannel.force(true)` are unchanged.

## First 240 ticks after the command

Each mode ran once per position across three rotated rounds on independent copies of the same frozen world (matching SHA-256 across server, probe, seed, world and target region, with reporting deferred past tick 240: `reportMaxMs = 0.00`). Pooled p99 is the eighth slowest of 720 ticks; each run's p99 is its third slowest tick.

| Policy | Round 1 p99 (ms) | Round 2 | Round 3 | Pooled p99 | Over 50 ms (first 20 / later) | Max (ms) | First tick max (ms) | Pooled p99 excl. first tick (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 12.74 | 32.15 | 16.03 | **16.03** | **5** (5 / 0) | 174.09 | 174.09 | **10.46** |
| Clean (`clean`) | 66.03 | 44.89 | 59.55 | 59.51 | 19 (5 / 14) | 117.51 | **4.94** | 59.51 |
| Clean + high (`cleanhigh`) | 21.79 | 27.43 | 64.05 | 63.14 | 10 (3 / 7) | **72.92** | 8.44 | 63.14 |

**Why follow-up p99 rose while the first post-save tick collapsed.** In `normal`, the 11.939 s blocking save kept the server thread frozen long enough for all 1,870 background chunk/entity/POI loads per run (`load_set = 5,610` per run, 16,830 pooled) to finish *before* `save-all flush` returned (`followLoadExecuted = 0`, `followCompressionExecuted = 0`, `followIOExecuted = 0`, `followCpu = 10.77 s`). Because `clean` returned 5.57 seconds earlier, pooled follow-up execution still ran **1,254** load tasks, **1,254** I/O tasks, **415** compression tasks, and 3,936 `parallelGenExecutor` tasks (vs 3,080 in `normal`) during ticks 1–240 (`followCpu = 21.23 s`), producing 14 ticks over 50 ms in ticks 21–240. Adding live-flush priority (`cleanhigh`) finished more loads before return (903 pooled follow-up load tasks and 888 I/O tasks) and cut follow-up >50 ms ticks from 19 to 10 and follow-up max from 117.51 to 72.92 ms.

Round-by-round wins: `clean` beat `normal` on mean flush time and total CPU in 3/3 rounds, follow-up max in 2/3, follow-up >50 ms and combined >50 ms in 1/3, and follow-up p99 and combined p99 in 0/3. `cleanhigh` beat `normal` on mean flush time, follow-up max and total CPU in 3/3 rounds, follow-up p99, combined p99 and combined >50 ms in 1/3, and follow-up >50 ms in 0/3. `cleanhigh` beat `clean` on follow-up p99, follow-up >50 ms, follow-up max, mean flush time, combined p99 and total CPU in 2/3 rounds, and combined >50 ms in 1/3.

## End-to-end checks

| Policy | Mean flush (s) | Partial / final drains (s) | Mean serialize wait (ms) | Watchdogs (partial runs) | Serializations | Cleaned / loaded | Entities absent / skipped | Payload bytes (96×3) | Sectors (96×3) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 11.939 | 10.487 / 0.488 | 674.03 | 3 (3) | 2,852 | 0 / 2,856 | 0 / 0 | 1,559,743 | 564 |
| Clean (`clean`) | 6.372 | 4.448 / 1.030 | 1,038.82 | **0 (0)** | 1,602 | 2,211 / 2,856 | 2,862 / 2,745 | 1,559,649 | 564 |
| Clean + high (`cleanhigh`) | **6.326** | **2.004** / 3.484 | **385.15** | **0 (0)** | **1,597** | 2,211 / 2,856 | 2,862 / 2,747 | 1,559,758 | 564 |

Every reload loaded 952 chunks (`737` cleaned = 77.42%, `215` kept dirty due to natural terrain `fluid_ticks`, `postProcessing`, `block_entities`, or `block_ticks`), and marked 954 absent entity chunks (`914–917` empty `DELETE` writes skipped per run). Serializations dropped from `950–952` per run (`normal`) to `532–535` (`clean`) and `528–537` (`cleanhigh`); the extra ~220 serializations above `215 + 96` reflect cleaned chunks naturally dirtied by ticks or lighting between load and flush. Total settled `ioExecutor` operations dropped from `7,510–7,514` (`normal`) to `6,177–6,180` (`clean`) and `6,171–6,181` (`cleanhigh`), and `compressionExecutor` operations from `3,684–3,688` to `2,351–2,354` (`clean`) and `2,345–2,355` (`cleanhigh`). Zero fast DEFLATE streams were used (`fastStreams = 0`).

| Policy | Combined TPS | Combined >50 ms | Tick p99 (ms) | Max tick (s) | Total CPU (s) | Follow CPU (s) | Peak Heap / RSS (MiB) | Read KiB / Writes (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| Normal | 13.20 | **47** / 1,467 | 93.39 | 12.155 | 85.03 | **10.77** | **466.7 / 907.3** | **0** / 23.13 |
| Clean (`clean`) | **15.40** | 70 / 1,420 | 104.10 | **6.511** | 76.02 | 21.23 | 540.1 / 954.6 | **0** / **23.04** |
| Clean + high (`cleanhigh`) | 15.36 | 70 / 1,437 | **92.20** | 7.302 | **74.13** | 19.99 | 544.5 / 965.7 | 184 / **23.04** |

Combined windows cover chunk requests, the blocking save and 240 subsequent ticks (totals over three rounds). Peak RSS rose 47.3 MiB (+5.2%) in `clean` and 58.4 MiB (+6.4%) in `cleanhigh`, and `cleanhigh` recorded 184 KiB of physical reads.

## Recovery verification

Before shutdown, the runner captured two matching reads of `r.50.50.mca` and opened those bytes in a separate JVM (`TerrainRecovery --verify-neighbors`). Because `RegionFile.padToFullSector()` runs only in `close()`, the verifier bounds payloads against `Math.min(capacity, fileLength - offset)`. `TerrainRecovery` rejects any zlib header `FLEVEL` other than `2` (default) or `0` (fast, counted in `recovery.fast`). All 10 runs (`freeze` plus 9 reloads) passed all 96 edited marker checks (960 total, `marker(i ^ 1)` on reload) and all 793 untouched `minecraft:full` neighbor chunks in `r.50.50.mca` (7,930 total), recording `recovery.fast = 0`, `fastStreams = 0`, and sample CRC32 `ef9fd94b`. These checks verify selected marker blocks and structural readability of saved region entries, not full byte-for-byte world equality.

## Environment and limits

The shared AArch64 KVM guest ran OpenJDK 25.0.5.1 on virtual ext4 with one CPU of quota, idle CPU and I/O priority, one Moonrise worker, 512–2,150 MiB heap, 3 GB cgroup memory cap, zero swap and private loopback. Each run waited until `loadavg <= 3.25`, `MemAvailable >= 5.5 GiB`, and `/proc/pressure/{cpu,io,memory}` `some avg10 <= 2.0` and `avg60 <= 3.0`. Peak cgroup memory was 1,250,889,728 bytes (`freeze`) and 1,215,574,016 bytes (`clean3`) with zero OOM kills. Native acceleration stayed off. No players or production plugins were connected; physical ARM64 performance and long-running player workloads remain unverified.

## Reports in run order

[Capture](results/arm64-flush-clean/freeze.json) · [Normal 1](results/arm64-flush-clean/normal1.json) · [Clean 1](results/arm64-flush-clean/clean1.json) · [Clean + high 1](results/arm64-flush-clean/cleanhigh1.json) · [Clean + high 2](results/arm64-flush-clean/cleanhigh2.json) · [Clean 2](results/arm64-flush-clean/clean2.json) · [Normal 2](results/arm64-flush-clean/normal2.json) · [Clean 3](results/arm64-flush-clean/clean3.json) · [Normal 3](results/arm64-flush-clean/normal3.json) · [Clean + high 3](results/arm64-flush-clean/cleanhigh3.json)
