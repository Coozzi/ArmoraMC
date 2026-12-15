# ARM64 save experiments

Neither Java change met the paired performance criteria on this VM. Keep native acceleration OFF and leave region flush signaling disabled. The four-bit Java loop remains the default from v0.3.0-alpha. To test the general loop, start the server with `-Darmoramc.disableUniformReadout=true` before `-jar`.

[Reproduction steps](benchmarking.md) · [Validation record](validation.md) · [Implementation](architecture.md) · [Follow-up stage measurements](arm64-save-stages.md)

## Test design

Each experiment ran four pairs of fresh JVMs using the same JAR within the pair. The first variant alternated each round. After generating and pinning 16 chunks in a synthetic flat world, the probe flushed once, warmed up for 100 ticks, and timed 12 synchronous forced saves over 120 ticks. Each save followed edits to a different layer. All runs used native OFF. There were no players. MCProbe was the only plugin.

The ARM64 Linux KVM VM ran OpenJDK 25 in an isolated low-priority container with a one-CPU quota, a 6,000,000,000-byte memory cap, no swap and loopback networking only. JVM heaps ranged from 512 to 2,150 MiB. World copies were on tmpfs. The results cannot establish physical disk or production performance.

The tables show milliseconds. Changes are relative to the baseline in the same round. Each pair must reduce total save time and keep tick p99 within 2% of baseline. Both conditions must hold for group medians and a strict majority of pairs. With 120 ticks, p99 is the second-slowest tick. Four rounds give little evidence about long-term variability.

## Java readout on v0.3.0-alpha

[Readout trials](results/arm64-readout-control.json) · [Windows comparison](readout-windows.md)

| Round | First | General saves | Specialized saves | Change | General p99 | Specialized p99 | Change |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | General | 790.37 | 712.82 | −9.8% | 95.50 | 95.05 | −0.5% |
| 2 | Specialized | 720.65 | 713.88 | −0.9% | 88.09 | 81.19 | −7.8% |
| 3 | General | 551.22 | 786.67 | +42.7% | 58.87 | 107.56 | +82.7% |
| 4 | Specialized | 606.25 | 846.16 | +39.6% | 69.22 | 100.34 | +45.0% |

Two pairs passed. The median paired changes were +19.3% for saving and +22.2% for tick p99. The same server and probe hashes produced four passing pairs on Windows. Host scheduling, GC and the rest of the save pipeline can affect these short trials. The results do not isolate a cause for the reversal in rounds 3 and 4.

## Full region flush on candidate c8ced7c

[Flush trials](results/arm64-flush-control.json)

POLL uses Moonrise's original backoff loop. SIGNAL wakes the waiting thread when the region controller's task count reaches zero. Both variants used the specialized Java readout loop. Each storage window in both experiments recorded 1,672 eligible repacks, zero native calls and no fallbacks or mismatches.

| Round | First | Poll saves | Signal saves | Change | Poll p99 | Signal p99 | Change |
|---|---|---:|---:|---:|---:|---:|---:|
| 1 | Poll | 597.51 | 762.32 | +27.6% | 70.32 | 101.93 | +45.0% |
| 2 | Signal | 675.63 | 536.27 | −20.6% | 79.19 | 62.95 | −20.5% |
| 3 | Poll | 669.43 | 585.33 | −12.6% | 76.46 | 146.42 | +91.5% |
| 4 | Signal | 698.13 | 627.41 | −10.1% | 124.46 | 145.96 | +17.3% |

Signaling shortened saves in three rounds. The median paired change in save time was −11.3%, but tick p99 grew by a median of 31.1%. Only round 2 passed both criteria. The group medians were 672.53 ms and 606.37 ms for saving and 77.83 ms and 123.94 ms for p99, respectively. The two containers peaked at 1,058.3 MiB for readout and 1,066.6 MiB for the flush comparison. Neither had an OOM kill.

## Separate JFR diagnostics

One additional run per variant used Java Flight Recorder. These samples are excluded from the eight timing trials above. Values are totals in milliseconds over the 12 save commands.

| Variant | Elapsed | Server thread CPU | Server thread waits | Of which full region flush waits |
|---|---:|---:|---:|---:|
| [Poll](results/arm64-flush-poll-trace.json) | 631.58 | 107.40 | 405.49 | 366.04 |
| [Signal](results/arm64-flush-signal-trace.json) | 577.86 | 106.94 | 441.14 | 401.42 |

Full region flush waits accounted for about 58% and 69% of the recorded command time, respectively. The result gives no evidence that completion signaling reduced this wait. A wait can include workers serializing chunks, compressing data or performing I/O. JFR execution samples included NBT and codec work, but the sample counts are too small to attribute the delay to an individual method. A useful next measurement would separate queue time, serialization, compression and writes per region task. The [diagnostic procedure](benchmarking.md#diagnose-region-flush-waits) defines the counters and caveats.

The Windows restart checks used a later MCProbe with the verification command. The ARM64 diagnostic runs did not include a restart. The server JAR was identical across the flush control, diagnostics and restart checks.
