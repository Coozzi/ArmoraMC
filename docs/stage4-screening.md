# Stage 4 internal screening for v1.0.0-alpha

**Keep postFlushBudget OFF.** Two pairs on shared ARM64 KVM are available. A third pair could not run within the host headroom limits. These [four historical trials](results/stage4-screening/) predate the new measurement reset. They cannot be combined with a rebuilt server or probe.

Each JVM loaded 96 chunks, placed 24,576 blocks, removed 12,288 and issued one synchronous save-all flush. Recovery checked a region captured before shutdown in a separate JVM. The test used a plugin with physics disabled, no moving clients, one CPU quota and a 3 GB memory cap. It does not establish physical ARM64 gameplay performance.

| Pooled metric across two runs | Default | Budget |
|---|---:|---:|
| First 20 post-save ticks, worst ms | 116.19 | 71.94 |
| All 480 post-save ticks, p99 ms | 31.71 | 44.81 |
| Post-save ticks over 50 ms | 4 | 4 |
| All ticks over 50 ms | 70/978 | 79/998 |
| Median blocking flush ms | 11973 | 11064 |
| Chunk latency p99 ms | 1979.67 | 1932.54 |
| Observed TPS including stalls | 13.14 | 13.58 |
| Cumulative process CPU seconds | 56.81 | 55.05 |
| Peak RSS bytes | 932823040 | 940433408 |
| Physical bytes read / written | 0 / 16166912 | 0 / 16220160 |

Both individual p99 values fell, but pooling changed the rank from the third slowest per run to the fifth slowest across runs. The combined tail worsened. Both modes saw watchdog warnings in both runs. The budget only affects work after the flush. Differences in the preceding load and flush cannot be credited to it.

## Fresh validation

Rebuild Paperclip with patch 0040 and rebuild MCProbe using the [terrain instructions](benchmarking.md). Keep the server and probe together. The probe resets queue statistics before measurement while the scheduler is idle, including maxima that cannot be subtracted. Reject extra windows. A 2 ms slice is cooperative. A single task may exceed it, and higher-priority tasks continue. The experiment does not change synchronous waits or skip save completion.

Use a new private scratch directory on an isolated test machine with the same JDK, seed and resource limits. From the repository root run

```bash
set -eu
mkdir "$out/trials"
for name in freeze base1 budget1 budget2 base2 base3 budget3; do
  python3 tools/benchmark/block_edits.py "$seed" "$jar" "$out/frozen" "$name" "$out/trials/$name.json"
done
python3 tools/benchmark/block_edits_summary.py "$out/trials"
```

Review paired and pooled results, queue drain, stalls and resource costs independently. The report never enables a feature. Moving-player comparisons against Purpur and the previous alpha remain separate release checks.
