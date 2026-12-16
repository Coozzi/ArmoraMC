# DEFLATE under save queue pressure

**The candidate passed the paired timing screen in two of three rounds.** Comparing the medians of three runs per mode, the total time in 36 blocking saves fell 4.95% and tick p99 fell 11.19%. JVM CPU time rose 2.75%. The first pair regressed on both timing metrics. The [sustained three-way comparison](arm64-compression-soak.md) found a smaller save time reduction and a slight p99 increase. Keep this opt-in.

Patch 0029 is **off by default**. The [earlier single-worker trace](results/arm64-worker-trace1.json) measured 65.57 ms p95 queue time for serialization and 0.013 ms for encoding. In that trace, DEFLATE took 152 ms of the 302 ms total encode work. Moonrise schedules both stages on the same worker group. Shorter encoding can let the worker return to serialization sooner.

## Policy

Use `-Darmoramc.queueDeflate=true` before `-jar` on a disposable server. At the start of each non-null chunk encode, the worker reads its world's save executor counts. When scheduled minus executed tasks is at least two, the candidate uses JDK DEFLATE level 1 for that chunk. Otherwise it uses the configured default. The two counters are sampled separately and can include work in progress, so the queue depth is approximate.

The choice is local to the worker's current chunk encode and is restored on return or exception. Other codecs, region identifiers, world mutation, save order and worker counts are unchanged. The separate `-Darmoramc.fastRegionDeflate=true` setting forces level 1 regardless of queue pressure. Leave it off when testing this policy. Remove the experimental flags and restart to return to the default path.

## Measurement

The [paired runner](benchmarking.md#compare-compression-under-save-queue-pressure) enables `-Darmoramc.trackSaveQueue=true` for both modes. The test probe subtracts the counters after generation from those after the workload. These differences include storage preparation and warmup. The measured tick, CPU and command timings exclude warmup.

| Counter | Meaning |
|---|---|
| `serializations`, `serializeWaitNs` | Chunk serialization tasks started and their total time waiting to start |
| `encodes`, `encodeWaitNs` | Chunk encode tasks started and their total wait after input became ready |
| `busy` | Non-null chunk encodes that observed at least two outstanding save tasks |
| `streams`, `fast` | Chunk DEFLATE streams opened and the subset using level 1 |
| `flushes`, `drainNs` | World flush calls from the save-all path and elapsed time waiting for Moonrise I/O tasks, excluding the following file storage flush |

Task waits can overlap. Divide each wait total by its task count for an average. Adding waits across tasks does not give the time a player spent waiting. The final region headers reflect only the last write to each edited slot.

## ARM64 results

Six fresh timing JVMs ran on an AArch64 KVM guest using OpenJDK 25.0.5.1, virtual ext4 storage, one JVM-visible processor and one Moonrise worker. The test used isolated loopback networking, a one-CPU quota, idle CPU and I/O priority, a 512–2,150 MiB heap, a 6 GB memory limit and no swap. Native acceleration, JFR tracing, adaptive scheduling, tick budgeting and chunk batching stayed off.

The synthetic workload used a five-tick autosave interval and a four-chunk cap. Each trial measured 360 ticks with 36 blocking saves nine ticks after edits. Both policies used identical server, probe and seed hashes. The table follows execution order.

| Trial | Save total (ms) | Tick p99 (ms) | Longest tick (ms) | JVM CPU (ms) | Drain total (ms) | Level 1 streams / total |
|---|---:|---:|---:|---:|---:|---:|
| [Default 1](results/arm64-save-queue/default1.json) | 1,091.60 | 37.67 | 42.86 | 4,570 | 59.26 | 0 / 1,185 |
| [Queue 1](results/arm64-save-queue/queue1.json) | 1,099.51 | 41.95 | 50.04 | 4,860 | 64.32 | 529 / 1,242 |
| [Queue 2](results/arm64-save-queue/queue2.json) | 1,095.50 | 37.95 | 48.81 | 4,690 | 61.22 | 556 / 1,247 |
| [Default 2](results/arm64-save-queue/default2.json) | 1,228.67 | 45.75 | 97.52 | 4,730 | 116.83 | 0 / 1,243 |
| [Default 3](results/arm64-save-queue/default3.json) | 1,154.71 | 42.73 | 102.33 | 4,850 | 131.75 | 0 / 1,241 |
| [Queue 3](results/arm64-save-queue/queue3.json) | 1,097.57 | 37.14 | 44.66 | 5,130 | 108.46 | 536 / 1,237 |

The median of the within-pair changes was −4.95% for save time and −13.09% for p99. The latter differs from the change between group medians because the runs are paired before calculating the median. Two default ticks and one candidate tick exceeded 50 ms across 1,080 measured ticks per mode. That small difference cannot establish fewer stalls.

Median total drain time over 111 world flush calls per run fell from 116.83 to 64.32 ms (−44.95%). Mean serialization wait per task fell in each pair, from 1.69 to 1.62 ms, 2.02 to 1.74 ms and 2.19 to 2.07 ms. Mean encode wait varied considerably, including a rise from 0.005 to 0.401 ms in the first pair. The counters alone cannot isolate the cause.

The candidate used level 1 for 1,621 of 3,726 chunk DEFLATE streams (43.51%). Of 16 inspected slots, six, six and nine had fast headers. Median compressed payload across these slots grew from 57,380 to 60,704 bytes (+5.79%). They still occupied 24 sectors in each run. This result concerns the edited slots only.

All six worlds passed checks of 98,688 positions on normal restart and again using a region captured before shutdown in a separate seed copy. Peak cgroup memory was 1,113,337,856 bytes with zero OOM kills. The test did not measure physical ARM64 hardware, NEON, power loss or production player traffic.

```bash
python3 tools/benchmark/mounted_summary.py --queue-rounds \
  docs/results/arm64-save-queue/{default1,queue1,queue2,default2,default3,queue3}.json
```
