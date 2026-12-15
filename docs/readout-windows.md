# Java readout on Windows x64

The specialized four-bit Java loop reduced the time spent in 12 forced saves in all four pairs. The median within-round reduction was **10.5%**. The change varied with execution order. The two rounds that ran the specialized loop first showed only 3.3% savings each. This small test does not establish an ARM64 or NEON speedup.

[Raw samples](results/v0.3.0-alpha-java-readout-windows.json) · [Reproduction steps](benchmarking.md#isolate-java-readout-on-a-server)

## Results

| Round | Ran first | General saves (ms) | Specialized saves (ms) | Save change | General tick p99 (ms) | Specialized tick p99 (ms) | p99 change |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | General | 913.05 | 716.03 | −21.6% | 179.68 | 136.28 | −24.2% |
| 2 | Specialized | 806.64 | 780.38 | −3.3% | 155.32 | 157.27 | +1.3% |
| 3 | General | 642.85 | 528.76 | −17.7% | 147.35 | 112.73 | −23.5% |
| 4 | Specialized | 601.05 | 580.93 | −3.3% | 113.27 | 107.94 | −4.7% |

The group medians for saving were 724.74 ms and 648.48 ms. The median paired change in tick p99 was −14.1%. Both groups still had p99 above the 50 ms tick budget during forced saves. Generation was measured separately and excluded from this comparison.

## Controls and limits

The two variants used the same v0.3.0-alpha Paperclip JAR on Windows x64 with Temurin 25.0.3, a 512–2,150 MiB Java heap and `-XX:ActiveProcessorCount=1`. The JVM processor setting did not impose an OS CPU quota. The new test-only MCProbe checked the loaded readout flag before every run. The raw report records both JAR hashes.

Each JVM used a fresh local copy of the same synthetic world, with MCProbe as the only plugin and no connected players. Each storage window covered 120 measured ticks after an untimed setup flush and 100 warm-up ticks. Every trial recorded 1,672 eligible repacks during storage and zero native calls, fallbacks or mismatches. A separate run without the native library also completed 12 saves. It is excluded from the timing results.

The general loop's save time fell from 913.05 to 601.05 ms over the four rounds. Cache effects and changing host load could influence the observed difference. Treat this as a local check of the existing Java implementation. Repeat the paired experiment on the target ARM64 host before drawing deployment conclusions.

```sh
python3 tools/benchmark/paired.py docs/results/v0.3.0-alpha-java-readout-windows.json
```
