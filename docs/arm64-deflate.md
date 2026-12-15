# Chunk edit position and DEFLATE on ARM64

Moving the edits to the center of each chunk left the save task counts unchanged. Level 1 compression took 68.5% less time in the standalone test and produced 49.9% more compressed bytes. Keep the server's current DEFLATE settings and native acceleration OFF pending whole-server measurements.

[Procedure](benchmarking.md#compare-edit-positions-and-compression) · [Previous stage diagnostics](arm64-save-stages.md) · [Validation](validation.md)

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

The small reset result gives little reason to add a pool. The next candidate is level 1 with a fresh compressor. Compare it on a varied synthetic corpus and check allocated sectors, paired end-to-end saves, tick p99 and restart behavior before considering a server default. The server JAR in these trials always used its existing compression level.
