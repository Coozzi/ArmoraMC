# Chunk edit position and DEFLATE on ARM64

Level 1 reduced the median paired save time by 22.9% on the varied workload. Only two of four pairs passed both timing checks. Keep the [level 1 option](architecture.md#experimental-region-compression) disabled by default. Native acceleration stayed OFF throughout.

[Procedure](benchmarking.md#compare-edit-positions-and-compression) · [Previous stage diagnostics](arm64-save-stages.md) · [Validation](validation.md)

## Paired server trials on varied chunks

[Aggregate measurements](results/arm64-deflate-server.json) · [Reproduction steps](benchmarking.md#compare-region-compression-on-the-server)

Runtime `47621d0` used the same JAR for DEFAULT and FAST. Each fresh JVM started with a copy of the same flat seed. MCProbe prepared 98,304 blocks using eight materials in 16 chunks, then ran a setup flush and a 100-tick warmup. Each save column sums 12 synchronous forced saves. Tick p99 covers the 120-tick storage window. All times are in milliseconds.

| Pair | First | Default saves | Fast saves | Change | Default p99 | Fast p99 | Change | Both passed |
|---|---|---:|---:|---:|---:|---:|---:|---|
| 1 | Default | 662.64 | 558.17 | −15.8% | 62.92 | 66.32 | +5.4% | No |
| 2 | Fast | 586.56 | 598.64 | +2.1% | 73.11 | 60.43 | −17.3% | No |
| 3 | Default | 821.52 | 545.50 | −33.6% | 99.25 | 83.37 | −16.0% | Yes |
| 4 | Fast | 889.58 | 622.92 | −30.0% | 108.73 | 82.07 | −24.5% | Yes |

The medians of the four paired percentage changes were −22.9% for saves and −16.7% for tick p99. The separate group medians were 742.08 vs 578.41 ms for saves and 86.18 vs 74.20 ms for tick p99. The rule requires shorter saves and at most 2% p99 regression for the group medians and a strict majority of pairs. Pair 1 missed the latency threshold and pair 2 missed the save target. Four short pairs leave considerable uncertainty about performance under sustained load.

| Median size after clean shutdown | Default | Fast |
|---|---:|---:|
| Compressed bytes in 16 edited slots | 57,399.5 | 66,054 |
| Allocated 4 KiB sectors in those slots | 24 | 24 |
| Target region file length in bytes | 1,224,704 | 1,224,704 |
| Total logical world file bytes | 12,040,825.5 | 12,040,827.5 |
| World file allocation in bytes on tmpfs | 12,234,752 | 12,234,752 |

The median compressed payload grew by 15.1%. All eight trials used the same number of sectors for the 16 edited slots and the same filesystem allocation for the world files. The extra compressed bytes fit into existing sectors on this sample. Larger or different worlds can cross sector boundaries. Half-byte medians come from averaging the middle two measurements.

The runner verified the selected setting and checked the DEFLATE header, sector bounds and decompression of all 16 slots after each shutdown. Both worlds in pair 1 reopened under DEFAULT and passed checks at all 98,688 positions. This checks switching back after a clean shutdown. No crash recovery was attempted.

The ARM64 Linux VM ran OpenJDK 25 with a one-CPU quota and 512–2,150 MiB Java heap in a low-priority container with a 6 GB cap, no swap and loopback networking. Peak container memory was 1,002.8 MiB with zero OOM kills. Each run used specialized readout, normal polling, no stage recording and MCProbe as the only plugin. There were no players or native calls. Pair 2 DEFAULT recorded 1,973 eligible repacks during storage and each other run recorded 1,974. These tmpfs trials do not establish physical disk latency or production TPS.

Recompute the result with `python3 tools/benchmark/paired.py docs/results/arm64-deflate-server.json`.

## Does edit position explain the extra tasks?

The same synthetic flat seed, runtime `079e28b`, MCProbe, specialized Java readout and POLL mode were used in four fresh JVMs. The isolated ARM64 Linux VM test had one CPU, a 6 GB memory ceiling, no swap, loopback networking and tmpfs world copies. Peak container memory was 1,002.2 MiB with zero OOM kills. Each run included 12 measured saves. Times are in milliseconds.

| Run | Local x,z | Total save time | Serialization queue p50 | Queue p95 | GC overlap | Tasks per stage |
|---|---|---:|---:|---:|---:|---:|
| [1](results/arm64-position-1.json) | 0,0 | 747.17 | 15.08 | 74.62 | 0 | 412 |
| [2](results/arm64-position-2.json) | 8,8 | 872.63 | 18.64 | 114.19 | 97.77 | 412 |
| [3](results/arm64-position-3.json) | 8,8 | 691.90 | 15.70 | 45.96 | 0 | 412 |
| [4](results/arm64-position-4.json) | 0,0 | 795.43 | 19.19 | 83.09 | 0 | 412 |

The first save had 16 tasks and each remaining save had 36 at all four stages. The probe edited 16 chunks. The counts cannot identify the extra work or prove that the same chunks were saved. Run 3 recorded 1,665 eligible palette repacks during storage, compared with 1,672 in the other runs. The direction of the timing difference reversed across the two pairs. There is no consistent advantage for either position.

Runs 1 and 2 each verified all 384 positions after a clean restart. Windows x64 also passed both restart checks with the same server and probe hashes.

## What does faster compression cost?

Three independent OpenJDK 25 JVMs on the ARM64 VM processed the same 16 chunks from a separate Windows boundary run after successful reload verification. The decoded input totaled 1,078,912 bytes. The bench compared fresh and reset compressors at each level. Before timing, every mode round-tripped every chunk and produced the same bytes as a fresh compressor at its level.

| Mode | Median ms per 16 chunks | Time change | Compressed bytes | Data sectors |
|---|---:|---:|---:|---:|
| Default | 6.550 | baseline | 14,994 | 16 |
| Default with reset | 6.532 | −0.2% | 14,994 | 16 |
| Level 1 | 2.070 | −68.5% | 22,477 | 16 |
| Level 1 with reset | 2.027 | −69.1% | 22,477 | 16 |

Each JVM rotated the four modes through four warmup and eight measured rounds. Each measurement repeated the 16 chunks 16 times. Time changes are medians of the three within-JVM ratios against default. [JVM 1](results/arm64-deflate-1.json) · [JVM 2](results/arm64-deflate-2.json) · [JVM 3](results/arm64-deflate-3.json)

Each compressed chunk still fits in one 4 KiB sector including its five-byte header. The sector count excludes the region header, other chunks and allocation history. Larger or more varied chunks may cross sector boundaries. The benchmark includes stream construction, buffered writes, closing and copying the output. It excludes tag serialization, scheduling, file writes and ticks.

The small reset result gave little reason to add a pool. The follow-up server trials above use a fresh compressor for each write. The earlier position tests and the server that produced the offline input used the original compression level.
