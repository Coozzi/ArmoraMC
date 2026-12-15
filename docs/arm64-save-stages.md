# ARM64 chunk save stages

The longest queue was before serialization. Encoding took the most cumulative worker time in all three runs. Keep native acceleration OFF and use the default region flush loop. These JFR runs locate delays and provide no comparison of speedups.

[Measurement procedure](benchmarking.md#measure-chunk-save-stages) · [Earlier paired trials](arm64-save-controls.md) · [Validation record](validation.md)

## Workload

Runtime `079e28b` ran on an ARM64 Linux VM with OpenJDK 25. The low-priority container had one CPU, a 6,000,000,000-byte memory cap, no swap and loopback networking only. Peak memory was 1,013.4 MiB with zero OOM kills. Each run started a fresh JVM with a 512–2,150 MiB heap and a fresh copy of the same synthetic flat world on tmpfs. MCProbe was the only plugin. No players participated.

Each run used specialized Java readout, POLL and native OFF. After setup and warmup, the probe edited 16 chunks and ran `save-all flush` every ten ticks over 120 ticks. The first save produced 16 tasks per stage and each subsequent save produced 36. All four stages therefore had 412 observations per run. The probe does not identify which additional chunks were saved. Only run 1 included a clean restart, which verified all 384 edited positions.

## Command times

Each row sums 12 saves in milliseconds. The links open the aggregate reports. Thread waits may overlap worker time and GC pauses.

| Run | Elapsed | Server thread CPU | Server thread waits | Of which region flush | GC pauses |
|---|---:|---:|---:|---:|---:|
| [1](results/arm64-stages-1.json) | 731.41 | 116.80 | 435.59 | 389.40 | 0.00 |
| [2](results/arm64-stages-2.json) | 845.52 | 113.79 | 445.20 | 404.71 | 93.47 |
| [3](results/arm64-stages-3.json) | 702.45 | 122.41 | 439.26 | 388.72 | 0.00 |

The median share of command time spent waiting for region flush was 53.2%. The measurement includes time when other threads could be doing useful work.

## Task times

Each cell is the median of three per-run statistics in milliseconds. The last column sums work across tasks within each run before taking the median. Tasks can overlap. Snapshot runs directly on the server thread.

| Stage | Queue p50 | Queue p95 | Work p50 | Work p95 | Total work |
|---|---:|---:|---:|---:|---:|
| Snapshot | — | — | 0.074 | 0.316 | 69.54 |
| Serialize | 17.231 | 90.375 | 0.320 | 0.999 | 177.66 |
| Encode | 0.009 | 0.015 | 0.393 | 1.026 | 265.05 |
| Region write | 0.090 | 1.393 | 0.078 | 0.147 | 37.13 |

DEFLATE stream writes and finalization took 129.44, 234.81 and 189.59 ms within encoding. The corresponding shares were 49.6%, 60.3% and 71.5%. The median share of 60.3% is computed from those three ratios. This timer includes any preemption and output buffering during the calls.

## Follow-up

The [edit position and compression experiments](arm64-deflate.md) reproduced the task counts at both positions and measured the size cost of level 1 compression.

Serialization queue p95 ranged from 46.32 to 107.26 ms. The one-CPU limit and bursts of queued work could both contribute. Test whether queue delays persist with more worker capacity on dedicated hardware. Measure any proposed change separately with JFR disabled and the paired save and tick p99 checks. This sample cannot establish physical disk latency, production TPS or a benefit from Zig.

To recompute the medians from the repository root, run

```sh
python3 tools/benchmark/stage_summary.py docs/results/arm64-stages-{1,2,3}.json
```
