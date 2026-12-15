# Mounted Btrfs storage and save latency

**Keep the existing server defaults.** Of the three negative Zstd levels, `-1` had the lowest observed total save time and tick p99. The smallest filesystem data footprint came from uncompressed MCA writes with transparent Zstd level 1. LZ4 with Zstd level 1 gave the shortest total save time. Each configuration ran once in a fixed order on a shared development host. These are candidates for repeated trials.

[Procedure](benchmarking.md#compare-mounted-btrfs-storage) · [Earlier offline images](region-layout.md) · [Previous ARM64 traces](arm64-save-stages.md)

## Eight timing JVMs

The v0.4.0-alpha JAR and MCProbe used the same SHA-256 values and input seed as the [ARM64 ext4 trial](results/arm64-ext4-pair.json). Each run used Temurin 25.0.3+9 in Ubuntu under WSL2 on x64, kernel 6.18.58.1, btrfs-progs 6.17.1, a fresh 512 MiB loop image backed by virtual ext4 storage, one JVM processor, one Moonrise worker and one I/O thread. Only the world directory was mounted on Btrfs. The process ran unprivileged with loopback networking only, a 512–2,150 MiB JVM heap and a 6 GB group limit with swap disabled. No OOM kills occurred.

Native acceleration, the flush signal, fast Java DEFLATE and JFR were disabled for timing. Each JVM had three 120-tick windows and issued 36 synchronous saves on a synthetic flat world. No players connected. In each run, 36 of 360 measured ticks exceeded the 50 ms budget. Each test world reopened under default compression and verified 98,688 positions. After shutdown, each image passed a read-only filesystem check. Extent inspection confirmed Zstd usage on the compressed images.

| MCA writes | Btrfs | Save total (ms) | Tick p99 (ms) | Max tick (ms) | JVM CPU (ms) | Sampled heap (MiB) | World data (KiB) |
|---|---|---:|---:|---:|---:|---:|---:|
| [deflate](results/mounted-base.json) | off | 3,616.61 | 125.46 | 153.98 | 4,460 | 358.8 | 12,072 |
| [deflate](results/mounted-d1.json) | zstd:1 | 4,271.40 | 159.28 | 183.88 | 5,470 | 402.8 | 2,132 |
| [deflate](results/mounted-d3.json) | zstd:3 | 3,583.30 | 129.19 | 189.89 | 4,860 | 406.6 | 2,132 |
| [lz4](results/mounted-l1.json) | zstd:1 | 3,256.39 | 113.23 | 180.65 | 4,360 | 398.4 | 2,020 |
| [none](results/mounted-n1.json) | zstd:1 | 3,447.05 | 114.28 | 123.80 | 4,170 | 367.9 | 1,068 |
| [deflate](results/mounted-f1.json) | zstd:-1 | 3,471.24 | 109.53 | 139.85 | 3,980 | 363.3 | 2,132 |
| [deflate](results/mounted-f2.json) | zstd:-2 | 4,109.22 | 137.40 | 206.72 | 5,670 | 406.0 | 2,140 |
| [deflate](results/mounted-f3.json) | zstd:-3 | 3,714.28 | 137.62 | 173.10 | 4,390 | 367.6 | 2,148 |

World data is the Btrfs single data profile's used bytes after a clean stop and filesystem sync, before restart. It excludes metadata. Pre-existing seed chunks remain in their original encoding unless rewritten. JVM CPU includes all three measured windows and excludes work in separate kernel threads. The heap column is the largest of three end-of-window readings. Host load, caching, scheduling and GC can affect these observations.

Switching MCA writes to `none` increased the edited payload to 1,184,576 bytes across 298 sectors, versus 57,388 bytes across 24 sectors in the baseline. Transparent compression benefited from repeated bytes in the flat test world. Consider the cost of copying to a filesystem without transparent compression and test backups and external editors before changing codecs.

## Execution threads

The separate [JFR diagnostic](results/mounted-diag.json) used the same runtime with the updated MCProbe on Zstd level −1. In 12 synchronous saves it captured 426 events per stage. Every snapshot ran on the server thread. All 426 serialization, 426 encoding and 426 write events ran on other threads. No execution thread was unknown. These counts describe the Java stages only. They do not locate kernel Zstd work.

Save commands totaled 1,501.28 ms. The main thread recorded 1,012.81 ms in waits, including 391.49 ms attributed to region flush. The cumulative DEFLATE timer on encoding workers recorded 101.31 ms. Worker time can overlap server waits. These intervals cannot be added to calculate elapsed time. Recording changes the workload, so the diagnostic is excluded from the timing table.

Moonrise [queues compression and region writes separately](../purpur-server/minecraft-patches/features/0025-ArmoraMC-save-stage-events.patch). The synchronous flush must still wait for outstanding work. Preserve completion semantics and measure queue delay before adding a second executor. The trial changed no scheduling behavior. The [probe](../integration-tests/plugins/SaveTrace.java) saves counts only. It never exports thread IDs or names.

## Recalculate

```sh
python3 tools/benchmark/mounted_summary.py docs/results/mounted-{base,d1,d3,l1,n1,f1,f2,f3}.json
```

The command uses Bash brace expansion. Keep diagnostic traces outside the timing sample. The summary never changes a runtime setting. The next performance check needs balanced repeated trials on representative ARM64 storage and a workload with online players.
