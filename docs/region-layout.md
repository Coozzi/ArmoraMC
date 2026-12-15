# Region storage experiments

**Keep the current DEFLATE MCA writer.** The first filesystem setting worth testing on a dedicated volume is transparent Zstd level 1. The current 26.3 runtime accepts `gzip`, `deflate`, `none` and `lz4` in `region-file-compression`. It has no registered Zstd chunk reader or writer. Configuring `zstd` there triggers an invalid setting error. The existing [compression patch](../purpur-server/minecraft-patches/features/0025-ArmoraMC-save-stage-events.patch) retains the DEFLATE identifier.

## Live server process on an isolated ARM64 VM

One [ext4 pair](results/arm64-ext4-pair.json) used the published v0.4.0-alpha JAR and the same MCProbe and seed SHA-256 values as the [Windows tests](windows-compression-soak.md). OpenJDK 25 ran on a shared KVM guest with virtual block storage. The private container had one CPU of quota, a 6 GB limit, no swap, no external network and low CPU and I/O priority. Peak memory was 1,124,937,728 bytes with zero OOM kills. Each timing JVM used one Moonrise worker, one I/O thread and native OFF. There were no players.

| Setting | 36 forced saves | Tick p99 | Longest tick | Edited payload | Edited sectors | World file allocation |
|---|---:|---:|---:|---:|---:|---:|
| Default | 2,367.32 ms | 97.20 ms | 173.59 ms | 57,383 B | 24 | 12,234,752 B |
| Level 1 | 2,390.28 ms | 124.72 ms | 455.55 ms | 66,043 B | 24 | 12,234,752 B |

Each run covered three consecutive 120-tick windows, then restarted under default compression and verified 98,688 block positions. The extra compressed bytes fit in the same sectors. Level 1 failed the timing rule in this pair. Run order, scheduling, storage and other activity may affect these results. One pair cannot establish a trend. No physical NVMe, mounted Btrfs or gameplay latency was measured here.

## Offline Btrfs images on x64

The experiment used stopped copies of the ARM64 region and an additional flat seed sample. For each input, the [offline tool](../tools/benchmark/region_layout.py) built four layouts and three filesystem images per layout. It used [mkfs.btrfs --rootdir](https://btrfs.readthedocs.io/en/latest/mkfs.btrfs.html) from btrfs-progs 6.17.1 on Linux under WSL. All 60 images passed a read-only filesystem check, restore and byte hash comparison. Compression used Zstd 1.5.7 in the Python layout tool. No filesystem was mounted.

The table reports file data extents in KiB, excluding metadata. The [edited sample](results/layout-default16.json) preserves the 16 modified slots with their default DEFLATE payloads. The [full region](results/layout-default.json) includes 273 additional, mostly flat chunks. Synthetic flat terrain makes these files unusually compressible.

| Layout | Edited, no FS compression | Edited, Zstd 1 | Edited, Zstd 3 | Full, no FS compression | Full, Zstd 1 | Full, Zstd 3 |
|---|---:|---:|---:|---:|---:|---:|
| Original MCA | 104 | 56 | 56 | 1,196 | 248 | 240 |
| Uncompressed MCA slots | 1,200 | 72 | 72 | 3,072 | 128 | 128 |
| Per-chunk Zstd size model | 104 | 56 | 56 | 1,196 | 104 | 104 |
| Linear v1 | 44 | 44 | 44 | 48 | 48 | 48 |

The [level 1 DEFLATE edited sample](results/layout-fast16.json) needed 60 KiB with transparent Zstd 1, versus 56 KiB for default DEFLATE. The [full level 1 region](results/layout-fast.json) needed 264 KiB. The [flat seed](results/layout-flat.json) covers four files and 933 chunks. Its small Linear files fit inside metadata leaves. For those files, zero separately allocated data extents still means nonzero storage. The JSON includes inline payload bytes and total used bytes including metadata. Do not add these counters together.

The Zstd model uses a temporary binary file with independent level 1 frames, a five-byte slot header and sector padding. It has no valid MCA codec identifier. It estimates size only. The Linear experiment encodes a checksummed region frame following the [Linear v1 reference](https://github.com/xymb-endcrystalme/LinearRegionFileFormatTools/blob/master/linear.py) and checks each decoded payload and occupied timestamp. A whole-region frame changes the cost of small updates and random reads. The server has no Linear storage backend. Neither experimental layout is installed or offered for world migration.

## Decision

The 16-slot sample showed no additional space benefit from replacing DEFLATE with a private Zstd codec under transparent Zstd. Linear saved a further 12 KiB, with no server-side update, tooling or crash-recovery validation. Keep the standard format while measuring mounted filesystem latency, allocation and recovery on representative worlds. [Btrfs compression](https://btrfs.readthedocs.io/en/latest/Compression.html) applies to new writes and can vary with extent boundaries and write patterns. Offline image allocations cannot predict repeated small writes, metadata churn, CPU cost or tick p99. See the [reproduction instructions](benchmarking.md#compare-mca-linear-v1-and-transparent-zstd).
