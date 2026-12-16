# Main-thread time in save-all flush

**Per-world saved data was the largest cost in all three runs.** Across 360 commands it took 16.27 ms of the 27.32 ms average. The Moonrise drain took 0.40 ms. This helps explain why faster chunk compression had little effect on total command time in the [sustained comparison](arm64-compression-soak.md).

## Typical and slow commands

The slow group contains the six longest commands in each JVM, 18 commands in total. Each column uses the same commands across phases. Rows partition main-thread wall time. World rows sum all three dimensions.

| Phase | All saves (ms) | Share | Slowest 5% (ms) | Extra time (ms) |
|---|---:|---:|---:|---:|
| Per-world saved data | 16.27 | 59.6% | 21.01 | +4.74 |
| Region storage flush | 4.16 | 15.2% | 7.30 | +3.14 |
| Global data including level.dat | 4.15 | 15.2% | 5.35 | +1.19 |
| Moonrise drain | 0.40 | 1.5% | 3.94 | +3.54 |
| Other work including command dispatch | 2.33 | 8.5% | 3.37 | +1.04 |
| **Total** | **27.32** | **100%** | **40.96** | **+13.64** |

The drain and storage flush together account for about 49% of the extra time in the slow group. Across all commands, four chunk file `FileChannel.force(true)` calls per save took 4.10 ms combined. No POI or entity files were forced in the measured calls. The global phase included 3.39 ms writing compressed level data and 0.28 ms replacing the file.

In these three runs the longest command took 54.11 ms in run 3, including 23.44 ms of per-world saved data, 9.05 ms of drain and 13.03 ms of region storage flush. The longest tick occurred in run 2 and took 100.83 ms. Its longest command took only 48.33 ms. The probe does not link individual command times to tick IDs, so the full tick stall cannot be attributed to saving.

## Why the main thread waits

Two additional JVMs profiled the work inside `ServerLevel.saveLevelData(true)`. These runs used different agent builds and are separate from the 360-command comparison. Each measured 120 commands with the same input hashes for the server, seed and probe.

| Profile | Command mean | World data | Schedule including encoding | Wait in join | Wait share of command | Tick p99 / max | Ticks over 50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| [Detailed 1](results/arm64-flush-phases/detail1.json) | 27.72 ms | 16.30 ms | 1.38 ms | 14.88 ms | 53.7% | 35.89 / 51.39 ms | 1 |
| [Detailed 2](results/arm64-flush-phases/detail2.json) | 29.48 ms | 16.50 ms | 1.38 ms | 15.08 ms | 51.1% | 33.61 / 240.32 ms | 2 |

1. `MinecraftServer.saveAllChunks` saves global data and visits each world in sequence. Each world fires its save event and processes its saved data before saving chunks.
2. `SavedDataStorage.scheduleSave` collects and encodes dirty tags on the calling thread. It chains the writes to the previous future and submits them to the dimension data I/O pool.
3. `SavedDataStorage.saveAndJoin` immediately calls `join()`. The next world's save cannot start until this call returns. The measured wait includes queueing, unfinished earlier writes, compression, synchronous file output and thread scheduling. It cannot isolate device latency.
4. `ChunkHolderManager.saveAllChunks` drains Moonrise and flushes region storage separately. Increasing chunk compression speed can only address part of this path.

**One outlier merits separate investigation.** In detailed run 2, command 79 took 238.63 ms. The call to `NbtIo.writeCompressed` for the temporary level file took 206.31 ms, compared with a 3.17 ms median for this phase. The subsequent file replacement took 0.29 ms. This call includes GZIP and an output stream opened with `StandardOpenOption.SYNC`. The 240.32 ms tick occurred in the same 120-tick window. Check compression, file open, write, close and JVM pauses separately before attributing the outlier to storage.

## Repeated saved data

The first detailed agent (commit `ac59f0950`) grouped 720 encodes as other. The second added `minecraft:chunk_tickets` and corrected the namespace of `paper:level_overrides`. It counted 360 encodes each for tickets, level overrides and world clocks, 120 for weather and 18 for raids. These are calls to the encoder. The agent does not count completed device writes by type.

During detailed run 2 a low-priority observer [sampled the private ticket files](results/arm64-flush-phases/ticket-samples.csv) in all three dimensions five times at seven-second intervals. It checked that each modification time stayed stable during hashing. At each successive sample all three modification times advanced. All 15 samples were 49 bytes and had identical SHA-256 digests. The samples cannot rule out changes between observations. The extra reads are another reason to keep this run separate.

In the pinned server, `ServerChunkCache.tick` normally invokes `TicketStorage.purgeStaleTickets`. This calls the Moonrise ticket manager and unconditionally marks ticket data dirty. `TicketStorage.packTickets` only includes persistent tickets. A tick can therefore trigger new save work even when the persistent set stays unchanged. By contrast, the world clock and Paper's game time can legitimately advance between commands.

## Next experiment

Start with an observation-only comparison of serialized ticket contents at each forced save. Count identical snapshots and measure their I/O completion time. Validate forced chunk addition, removal, expiry, dimension changes, write failures and restart before considering deduplication. Keep the explicit flush completion guarantee, world event order and synchronous durability settings. Investigate the level file outlier separately. No server default or persistence behavior changed in these tests.

## Measurements

| Profile | Mean command (ms) | Command p95 (ms) | World data (ms) | Tick p99 / max (ms) | Ticks over 50 ms | JVM CPU (s) | Peak sampled heap (MiB) |
|---|---:|---:|---:|---:|---:|---:|---:|
| [1](results/arm64-flush-phases/phase1.json) | 27.65 | 39.27 | 16.68 | 34.19 / 49.95 | 0 | 10.52 | 378.58 |
| [2](results/arm64-flush-phases/phase2.json) | 26.49 | 33.81 | 15.33 | 31.76 / 100.83 | 1 | 10.39 | 404.77 |
| [3](results/arm64-flush-phases/phase3.json) | 27.82 | 34.28 | 16.81 | 32.95 / 54.96 | 1 | 10.54 | 381.88 |

Each fresh JVM ran 1,200 ticks at approximately 20 TPS, with 120 measured saves. MCProbe edited 16 chunks every ten ticks and allowed nine ticks before each forced save. The incremental save interval was five ticks with a four-chunk cap. The initial setup flush falls outside the agent's measured dispatches.

The tests used the same pinned server, synthetic seed and MCProbe hashes as the sustained comparison. They ran sequentially on shared AArch64 KVM, virtual ext4, OpenJDK 25.0.5.1, one JVM-visible CPU, one Moonrise worker, one CPU of quota, idle CPU and I/O priority, private loopback, a 512–2,150 MiB heap, a 6 GB memory limit and no swap. Native acceleration stayed off. A preliminary attempt with missing agent output was excluded and repeated after fixing class hierarchy resolution.

The detailed runs used 10.66 and 10.48 seconds of JVM CPU and peaked at 405.64 and 395.07 MiB of sampled heap respectively. Across the five accepted runs, peak cgroup memory was 1,117,794,304 bytes with no OOM kills. Each world occupied 11,948 KiB on ext4. All five passed a normal restart and a separate recovery of the region captured before shutdown, with 98,688 block positions verified per check. Those checks do not validate ticket persistence.

These are instrumented wall times. They include scheduling delays and can include GC. The experiment measures synthetic forced saves. Player traffic, normal autosave latency, physical hardware and device write volume remain unmeasured.

[Build and run the profiler](benchmarking.md#profile-the-main-thread-inside-save-all-flush). To inspect the initial agent's reports together, run

```bash
python3 tools/benchmark/flush_summary.py docs/results/arm64-flush-phases/phase{1,2,3}.json
python3 tools/benchmark/flush_summary.py docs/results/arm64-flush-phases/detail1.json
python3 tools/benchmark/flush_summary.py docs/results/arm64-flush-phases/detail2.json
```
