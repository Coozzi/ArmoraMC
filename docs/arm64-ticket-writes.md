# Comparing chunk tickets before writing

**Keep the existing writer as the default.** The candidate skipped 1,080 of 1,089 ticket file writes on a synthetic workload with stable tickets. Two timing pairs improved. The third had two long ticks, including one at 554.30 ms. Across all three runs the candidate spent 5.71% longer in forced saves. The experiment shows that many tickets repeat, but it does not establish a reliable gameplay improvement.

[Reproduction steps](benchmarking.md#compare-chunk-ticket-writes) · [Main-thread profile](arm64-flush-phases.md) · [Validation record](validation.md)

## How it works

Patch 0030 changes only the write path for `TicketStorage.TYPE` in `SavedDataStorage`. The existing future chain orders writes for each storage instance. The main thread still collects dirty data, processes world events and waits for the save to finish. The implementation leaves ticket expiration, chunk serialization, other saved data and the MCA format unchanged.

| JVM property | Behavior |
|---|---|
| No property | Original writer with no ticket counters or comparisons |
| `-Darmoramc.ticketWrites=control` | Original writes, with timing when tracking is enabled |
| `-Darmoramc.ticketWrites=observe` | Compare the compressed bytes and write every snapshot |
| `-Darmoramc.ticketWrites=skip` | Compare the compressed bytes and omit identical writes |
| `-Darmoramc.trackTicketWrites=true` | Collect worker counters for the test probe |

Use experimental settings only on a disposable server. Remove the properties and restart to restore normal operation.

The first ticket save must complete through the original writer. Later saves with a positive NBT size estimate of at most 64 KiB can be compared on the I/O worker. It compresses the current tag with the existing NBT codec and reads at most the encoded length plus one byte. The extra byte detects a longer file with an identical prefix. A skipped write requires a regular file, a full byte match and a preceding successful write in the same storage instance.

Missing, unreadable or different files and oversized data take the original synchronous write path. A changed candidate can incur two encodes. If a write throws, the next save must write again even if identical bytes are visible. The original error handling and retry schedule remain in effect. The comparison assumes sole ownership of the world directory. It cannot guard against external edits racing a save.

## ARM64 results

The [observation run](results/arm64-ticket-writes/observe1.json) identified 360 matches while completing all 363 ticket writes. The six timing runs followed in the order shown. Each fresh JVM performed 120 measured saves in 1,200 ticks. Ticket counters also include the initial setup flush across three dimensions. The candidate wrote three files and skipped 360 matches in each run. This is a count of ticket writes, separate from total physical disk traffic.

| Run | Save total (ms) | Tick p99 (ms) | Worst tick (ms) | Ticks over 50 ms | CPU (s) | Peak sampled heap (MiB) | Comparison time (ms) | Ticket write time (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [Control 1](results/arm64-ticket-writes/control1.json) | 3,282.65 | 33.75 | 54.81 | 2 | 10.67 | 371.38 | 0 | 1,267.28 |
| [Skip 1](results/arm64-ticket-writes/skip1.json) | 3,263.90 | 33.45 | 47.00 | 0 | 10.62 | 387.20 | 74.66 | 54.02 |
| [Skip 2](results/arm64-ticket-writes/skip2.json) | 3,055.00 | 31.91 | 49.63 | 0 | 10.60 | 381.73 | 70.31 | 16.24 |
| [Control 2](results/arm64-ticket-writes/control2.json) | 3,262.81 | 33.81 | 52.27 | 1 | 10.67 | 406.53 | 0 | 1,275.37 |
| [Control 3](results/arm64-ticket-writes/control3.json) | 3,312.96 | 33.23 | 50.53 | 1 | 11.02 | 396.76 | 0 | 1,306.39 |
| [Skip 3](results/arm64-ticket-writes/skip3.json) | 4,102.16 | 35.79 | 554.30 | 2 | 10.92 | 381.39 | 67.99 | 14.46 |

Median save time fell 0.57% and median tick p99 fell 0.90%. The third pair regressed 23.82% in save time and 7.70% in p99. Across all 3,600 ticks per mode, the control recorded four over-budget ticks and the candidate recorded two. Total save time rose from 9.858 to 10.421 seconds, effective TPS went from 20.00 to 19.95 and JVM CPU time fell from 32.36 to 32.14 seconds. Worker timings overlap other I/O and cannot be subtracted directly from command time.

Both slow candidate ticks occurred in window 6 of run 3. The two longest ticks were 554.30 and 406.07 ms. The window's 12 commands took 1,243.59 ms combined. Reported cumulative GC time did not increase in that window. Counters for the whole run recorded 67.99 ms of ticket comparisons and 14.46 ms of ticket writes. The untraced timing runs cannot determine the cause. The next diagnostic should correlate individual slow ticks with level file writes, other saved-data waits, region flushes and host scheduling before changing defaults.

## Persistence checks and limits

- The [recovery test](results/arm64-ticket-writes/recovery.json) added a forced Overworld chunk, copied the three ticket files before shutdown and verified the forced state in a new JVM. After removal the files matched the initial digests. A third JVM with the feature off verified the absence of forced chunks. The Nether and End files stayed unchanged.
- The [expiry test](results/arm64-ticket-writes/expiry.json) created a synthetic portal ticket in the Nether. Its persisted timer decreased from 295 to 273 ticks. After expiry all three ticket files matched the empty snapshots. This exercises the saved ticket timer without a connected player.
- The observation run and all six paired runs each verified 98,688 block positions after normal restart and again from a region captured before shutdown. All 14 checks passed. The standalone Java tests also inject a failed close, a comparison error and damaged files.

The shared AArch64 KVM guest ran OpenJDK 25.0.5.1 on virtual ext4 with one CPU of quota, one Moonrise worker, idle CPU and I/O priority, private loopback, a 512–2,150 MiB JVM heap, a 6 GB memory cap and no swap. Native acceleration and the phase profiler stayed off. Peak cgroup usage was 1,156,001,792 bytes, with zero OOM kills. Each timed world occupied 11,948 KiB. These runs did not measure physical ARM hardware, power loss, live traffic or storage device endurance.
