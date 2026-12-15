# Moonrise worker count and sustained chunk saves

With two workers, total time in 600 forced saves fell 28.1% and tick p99 fell 10.5% in this test. The longest tick grew from 78.48 to 104.70 ms. Each setting ran once under sustained load. Keep the current automatic worker selection until independent runs establish whether these effects repeat.

[Reproduction steps](benchmarking.md#compare-moonrise-worker-counts-under-sustained-saves) · [Earlier compression experiment](arm64-deflate.md) · [Validation record](validation.md)

## What changed

Moonrise creates separate save and compression queues in the same server worker group. The test changed the number of workers serving that group with the existing `Paper.WorkerThreadCount` JVM property. Startup logs confirmed one or two workers and one I/O thread. The server JAR, JVM processor count and container CPU quota were the same. Other work in that group can also be affected.

The same runtime (`47621d0`) and MCProbe ran in four fresh OpenJDK 25 JVMs on an ARM64 Linux VM. Starting from copies of the same synthetic flat seed, the probe generated 16 chunks and prepared 98,304 blocks. It used default region compression, specialized readout, ordinary flush polling and native OFF. There were no players. The low-priority container had loopback networking, a one-CPU quota, a 6 GB memory limit and no swap. Its peak memory was 1,033.0 MiB with no OOM kills. World copies used tmpfs.

## Separate JFR measurements

The first two JVMs ran one 12-save diagnostic window each, in one-worker then two-worker order. Both recorded 30 serialization tasks in the first save and 36 in each of the other 11. Each timer below is a percentile over the 426 tasks, in milliseconds.

| Metric | [One worker](results/arm64-worker-trace1.json) | [Two workers](results/arm64-worker-trace2.json) |
|---|---:|---:|
| Serialization queue p50 | 16.82 | 10.80 |
| Serialization queue p95 | 65.57 | 28.24 |
| Serialization work p95 | 1.03 | 2.54 |

Queue p95 dropped 56.9%, while elapsed time inside a serialization task rose at p95. The timers include preemption. A one-CPU quota can permit short bursts of concurrency. These traces cannot distinguish scheduler effects from the cost of serialization itself.

## Sustained runs

The next two JVMs ran in reverse order with stage recording disabled. Each completed 50 contiguous 120-tick windows after one warmup. The probe performed a forced save every ten ticks and changed the persistent block type each window. The table uses whole-run tick percentiles and cumulative save times. The initial and final rows cover the first and last ten windows, respectively.

| Metric | [One worker](results/arm64-worker-soak1.json) | [Two workers](results/arm64-worker-soak2.json) |
|---|---:|---:|
| Measured ticks | 6,000 | 6,000 |
| Elapsed time | 299.98 s | 299.98 s |
| Effective TPS | 20.00 | 20.00 |
| Total time in 600 saves | 14.625 s | 10.516 s |
| Median time per 12-save window | 274.94 ms | 193.10 ms |
| Initial median | 312.77 ms | 243.49 ms |
| Final median | 268.85 ms | 187.24 ms |
| Tick p95 | 23.52 ms | 15.32 ms |
| Tick p99 | 28.64 ms | 25.64 ms |
| Longest tick | 78.48 ms | 104.70 ms |
| Ticks above 50 ms | 8 | 5 |
| GC collections | 30 | 30 |
| GC time | 235 ms | 241 ms |
| Highest end-of-window heap sample | 412.69 MiB | 410.81 MiB |

Both longest ticks occurred in the first measured window. The window records contain cumulative GC counters, so the summary uses their final values. The runner checked all 16 stopped region slots and verified all 98,688 prepared and edited positions after restarting each world with default settings.

These measurements cover a synthetic, write-heavy workload over about five minutes per setting. Consecutive windows are correlated. They do not satisfy the independent paired timing rule, identify a production thread count, measure physical disk performance or demonstrate a Zig speedup. A follow-up should alternate the starting setting across independent pairs and check the long ticks on the intended hardware.

Recompute the summary from the repository root.

```sh
python3 tools/benchmark/worker_summary.py docs/results/arm64-worker-*.json
```
