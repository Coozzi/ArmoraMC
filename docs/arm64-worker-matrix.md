# ARM64 worker and compression comparison

**One worker with level 1 DEFLATE had the lowest median save time and tick p99.** At one worker, level 1 beat the default in all four rounds on both metrics. Increasing the worker count alone failed the paired timing rule at both compression levels. Keep automatic worker selection and default compression for general use. Level 1 is available as an [opt-in experiment](architecture.md#experimental-region-compression).

[Reproduction steps](benchmarking.md#repeat-the-four-worker-and-compression-settings) · [Earlier sustained runs](arm64-worker-soak.md) · [Earlier compression pairs](arm64-deflate.md)

## Four settings in independent JVMs

All 16 timing runs used ArmoraMC runtime `47621d0`, the same MCProbe and identical copies of the same synthetic flat seed. The [round 1](results/arm64-matrix-round1.json), [round 2](results/arm64-matrix-round2.json), [round 3](results/arm64-matrix-round3.json) and [round 4](results/arm64-matrix-round4.json) records include all three hashes. Each setting ran once in each position. Each timed storage window covered 120 ticks and 12 forced saves after preparing 98,304 blocks in 16 chunks. The first round also verified 98,688 positions per world after restarting all four under default settings.

The ARM64 Linux VM ran OpenJDK 25 with one CPU of container quota, one JVM processor, one I/O thread, a 512–2,150 MiB heap and a 6 GB container limit. The low-priority test containers used tmpfs for world copies, loopback networking and no swap. The server used specialized Java readout, ordinary region flush polling and native OFF. MCProbe was the only plugin. No players participated. The timing JVMs ran without JFR recording.

## Results

The first two timing columns are medians across four runs. Each save measurement sums 12 commands. The longest tick column shows the maximum over all four runs for that setting. All times are in milliseconds.

| Setting | Workers | DEFLATE | Save time | Tick p99 | Longest tick | Runs with a tick over 100 ms |
|---|---:|---|---:|---:|---:|---:|
| D1 | 1 | Default | 641.30 | 77.47 | 109.80 | 1/4 |
| D2 | 2 | Default | 693.10 | 85.71 | 140.64 | 3/4 |
| F1 | 1 | Level 1 | 551.40 | 66.45 | 104.51 | 1/4 |
| F2 | 2 | Level 1 | 574.14 | 79.38 | 130.15 | 1/4 |

The next table uses the median of the four **within-round percentage changes**. A pair passes when saves are faster and p99 grows by at most 2%. The overall timing rule requires both group medians to meet those conditions and at least three passing pairs. Comparisons share the same 16 runs.

| Change | Saves | Tick p99 | Pairs passed | Timing rule |
|---|---:|---:|---:|---|
| D1 → D2 | +9.17% | +15.18% | 1/4 | Fail |
| F1 → F2 | +4.35% | +32.56% | 0/4 | Fail |
| D1 → F1 | −19.57% | −15.95% | 4/4 | Pass |
| D2 → F2 | −16.07% | −10.09% | 3/4 | Pass |
| D1 → F2 | −11.31% | +3.29% | 1/4 | Fail |

Level 1 increased median compressed bytes in the 16 edited slots from 57,399.5 to 66,056, about 15.1%. All runs used 24 sectors for those slots and 12,234,752 bytes of filesystem allocation for the world files. Larger payloads can cross sector boundaries in other worlds.

The previous compression comparison passed only two of four pairs. In the earlier five-minute runs, two workers shortened saves but increased the longest tick. Those runs shared a warmed JVM across 50 windows per setting. Here each measurement starts in a fresh JVM. Differences in warmup, run order, GC and host activity may matter. This comparison cannot isolate their effects. Repeat the compression comparison under sustained load on representative storage before changing the default.

Recompute all five comparisons from the repository root.

```sh
python3 tools/benchmark/matrix_summary.py docs/results/arm64-matrix-round*.json
```

## Where the long ticks occurred

Four additional fresh JVMs recorded JFR events with a separate diagnostic build of MCProbe. They ran in F1, D2, F2, D1 order. Each run covered 120 ticks and 12 forced saves. Recording overhead can change latency. These observations cannot explain an individual tick in an earlier unrecorded JVM. The highest memory peak across the timing and diagnostic containers was 1,003.8 MiB. No OOM kills occurred.

Nine of 480 diagnostic ticks exceeded 100 ms. All nine ran a synchronous save, which occupied at least 91% of the tick in each case. Four overlapped a recorded GC pause and five did not. The latter five were all in the two-worker runs. Region flush wait varied considerably, including among the ticks without GC. Neither GC nor waiting for the region queue alone explains all nine observations.

All durations below are in milliseconds. Tick numbers start at 1. GC overlap and region flush waits can coincide inside the save command. Do not add the columns.

| Setting | Tick | Tick time | Save command | GC overlap | Region flush wait |
|---|---:|---:|---:|---:|---:|
| [D1](results/arm64-matrix-traced1.json) | 51 | 120.57 | 118.00 | 60.43 | 79.73 |
| [D2](results/arm64-matrix-traced2.json) | 1 | 134.06 | 123.18 | 0.00 | 80.15 |
| D2 | 21 | 121.82 | 119.10 | 0.00 | 32.24 |
| D2 | 31 | 125.33 | 123.30 | 44.88 | 4.96 |
| [F1](results/arm64-matrix-tracef1.json) | 31 | 113.63 | 112.06 | 62.13 | 12.67 |
| [F2](results/arm64-matrix-tracef2.json) | 1 | 131.57 | 122.19 | 0.00 | 74.54 |
| F2 | 11 | 110.33 | 105.83 | 0.00 | 70.07 |
| F2 | 21 | 101.59 | 99.14 | 0.00 | 4.16 |
| F2 | 51 | 106.27 | 103.89 | 43.31 | 3.23 |

This workload deliberately forces a full save every ten ticks. It does not model routine incremental autosaves or live traffic. See the [diagnostic method](benchmarking.md#trace-ticks-above-100-ms) for how the probe aligns JFR timestamps with server ticks.

```sh
python3 tools/benchmark/tick_summary.py docs/results/arm64-matrix-trace*.json
```
