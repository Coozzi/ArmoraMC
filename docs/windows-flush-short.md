# Isolating the short flush window on Windows x64

**Keep `armoramc.shortFlushWindow` opt-in.** In this single-player screen, all three pairs showed lower average queue age. The blocking save finished faster in two pairs. Summed serialization time and combined drain time showed no consistent improvement. A shorter wait for each queued task does not establish a faster serializer.

## Scope

An isolated baseline attempt on shared ARM64 KVM stopped before producing a sample. The host protection check tripped during startup. It recorded a combined memory or I/O pressure alarm without identifying which condition fired. The test was stopped and removed. No production TPS was measured. The six completed runs below used a Windows development machine. Keep them separate from the [earlier ARM64 comparison](arm64-flush-window.md), which combined two changes.

The same patch 0043 JAR and probe from the ARM64 comparison ran in every trial. Each fresh flat world used the [connected route](player-route.md#workload) with one loopback client, 72 chunks delivered, eight waypoints, a blocking save and 120 recovery ticks. Each flush recorded 198 serializations, 198 encodes, zero fast streams, 8,118 within-chunk palette reuses and zero shared hits. All 768 pre-stop position checks passed, with eight sectors in each capture. Hashes and individual tick durations are in the linked records.

## Results in execution order

| Trial | Command ms | Serialization sum ms | Mean queue age ms | Partial drain ms | Final drain ms | Ticks >50 ms |
|---|---:|---:|---:|---:|---:|---:|
| [Base 1](results/windows-flush-short/base1.json) | 206.71 | 18.29 | 35.89 | 25.70 | 28.19 | 1 |
| [Short 1](results/windows-flush-short/short1.json) | 156.41 | 18.18 | 5.67 | 54.22 | 3.62 | 2 |
| [Short 2](results/windows-flush-short/short2.json) | 151.40 | 18.59 | 5.47 | 44.81 | 9.09 | 2 |
| [Base 2](results/windows-flush-short/base2.json) | 194.64 | 17.51 | 18.90 | 38.38 | 25.10 | 1 |
| [Base 3](results/windows-flush-short/base3.json) | 130.80 | 12.39 | 13.20 | 22.65 | 17.53 | 1 |
| [Short 3](results/windows-flush-short/short3.json) | 132.77 | 13.45 | 3.39 | 38.67 | 5.29 | 1 |

| Metric | Threshold 100 | Threshold 32 |
|---|---:|---:|
| Median blocking command | 194.64 ms | 151.40 ms |
| Median chunk phase | 84.15 ms | 73.22 ms |
| Median serialization sum | 17.51 ms | 18.18 ms |
| Median mean serialization queue age | 18.90 ms | 5.47 ms |
| Median combined drain per run | 53.89 ms | 53.90 ms |
| TPS | 20.00 | 20.00 |
| Ticks over 50 ms | 3/1,140 | 5/1,142 |
| Tick p99 / worst | 6.94 / 275.16 ms | 6.64 / 161.68 ms |
| Post-save p99 / worst | 3.01 / 5.31 ms | 3.26 / 4.11 ms |
| Post-save ticks over 50 ms | 0/360 | 0/360 |
| Median JVM CPU | 8.28 s | 9.05 s |
| Median sampled peak heap / end RSS | 475.09 / 522.22 MiB | 479.83 / 605.11 MiB |
| Median process read / write | 0.028 / 8.905 MiB | 0.043 / 8.974 MiB |

The shorter window moved waiting earlier. Combined drain is the median of each run's partial plus final drain. Queue age divides accumulated serialization wait by task count. Tasks can wait concurrently. Tick percentiles use pooled nearest rank and TPS divides total ticks by total elapsed time. The command tick exceeded budget in every run. The two other slow ticks occurred at zero-based index 160 in Short 1 and Short 2, before the measured save. Their cause is unknown. The sample is small and background activity, JVM compilation and memory pressure varied. Windows process I/O includes buffered activity and does not measure physical disk traffic.

## Reproduce

Use the [route and pre-stop recovery procedure](arm64-route-flush.md#test-design) on a disposable Windows test host. Use Java 25.0.3, two JVM-visible processors, one Moonrise worker, below-normal launcher priority and the following process-local options. Only flip the final property for the short runs. Restore the environment after testing.

```powershell
$env:_JAVA_OPTIONS = '-Xms128m -Xmx880m -XX:ActiveProcessorCount=2 -XX:+UseSerialGC ' +
    '-Darmoramc.trackWorldFlush=true -Darmoramc.trackSaveQueue=true -Darmoramc.trackSectionNbt=true ' +
    '-Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true -Darmoramc.trackFlushPriority=true ' +
    '-Darmoramc.trackFlushWork=true -Darmoramc.shareFlushPalettes=false -Darmoramc.shortFlushWindow=false'
```
