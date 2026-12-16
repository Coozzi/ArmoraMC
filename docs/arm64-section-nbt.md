# Normal terrain, chunk NBT and forced saves

**Keep section palette reuse off.** On a shared ARM64 VM the candidate lowered pooled chunk request p99 by 4.98% during reload. Generation request p99 rose 8.64%. The reload phase recorded 55 ticks over 50 ms versus 46 for the control. All six reloads spent over ten seconds inside the final forced save.

[Reproduction](benchmarking.md#compare-normal-terrain-generation-and-nbt-reload) · [Mixed flat-world comparison](arm64-mixed.md) · [Validation](validation.md)

## Changes under test

Patch 0033 uses `-Darmoramc.sectionNbt=true` for an optional Java shortcut. It retains one successful singleton palette per kind within a chunk parse or write. Repeated sections receive independent containers or copied tags. It does not persist cached data across chunks. The original codecs handle initial values, multiple entries, properties, partial results, extra data and block reads with preset values. The format, compression, generation algorithm, scheduler, plugin callbacks and flush semantics stay unchanged.

Block and biome objects belong to the JVM. Keeping the shortcut next to the existing codec avoids transferring object graphs through FFM. Both arms used native mode OFF. The separate NEON experiment below measures numeric work only.

## Paired ARM64 measurements

Each row pools three fresh JVMs per mode. Each JVM requested 96 chunks on normal terrain with structures disabled. On each trial the load JVM reopened a pre-shutdown region captured by the generation JVM. The last measured tick includes a single `save-all flush`. The remaining tick count varies with asynchronous completion, so report both counts and rates. A three-chunk stride keeps ticket neighbours from preloading the next target. Requests can still trigger work on many surrounding chunks.

| Phase and mode | TPS | Over 50 ms / ticks | Tick p99 (ms) | Max tick (s) | Chunk p50 / p99 (ms) | Chunks/s | Mean flush (s) |
|---|---:|---:|---:|---:|---:|---:|---:|
| Generate, control | 18.17 | 192 / 3,079 | 61.54 | 4.31 | 1,608 / 8,192 | 1.700 | 3.697 |
| Generate, reuse | 18.11 | 184 / 3,070 | 57.03 | 4.13 | 1,608 / 8,900 | 1.699 | 3.898 |
| Reload, control | 9.91 | 46 / 704 | 114.98 | 11.41 | 20.17 / 1,708 | 4.055 | 11.051 |
| Reload, reuse | 9.83 | 55 / 685 | 124.74 | 11.57 | 13.25 / 1,623 | 4.132 | 11.069 |

Request p99 improved in all three reload pairs and regressed in all three generation pairs. With 96 requests per run, nearest-rank p99 is the slowest individual request. Pooled p99 uses 288 requests. Tick p99 improved in two reload pairs but worsened when pooling their raw ticks. Generation had large run-to-run variation, including 159 over-budget ticks in reuse 2 and 139 in control 3. The workload stresses one CPU and ends with a forced save. It does not predict sustained live player capacity.

| Phase and mode | CPU (s) | Peak heap sample / RSS (MiB) | Linux read (KiB) | Linux write (MiB) | Decode / encode hits |
|---|---:|---:|---:|---:|---:|
| Generate, control | 169.61 | 564 / 992 | 428 | 23.52 | 0 / 0 |
| Generate, reuse | 169.60 | 560 / 989 | 36 | 23.45 | 0 / 89,259 |
| Reload, control | 66.86 | 468 / 948 | 0 | 22.46 | 0 / 0 |
| Reload, reuse | 64.52 | 449 / 974 | 0 | 22.43 | 184,589 / 89,259 |

Reload CPU time fell 3.50%. JVM RSS high water increased 2.76%. Linux accounted no physical reads to the reload JVMs on this cache-warm workload. The worker counters include nearby chunks. The six trials ran sequentially on virtual ext4 under OpenJDK 25.0.5.1, one CPU of quota, idle CPU and I/O priorities, one Moonrise worker, loopback only, a 512–2,150 MiB heap, 3 GB cgroup limit and zero swap. Peak usage was 1,238,728,704 bytes with zero OOM kills.

All 576 marker checks passed. The sampled block and biome fingerprint was `ef9fd94b` across both phases and all trials. This is a sampled consistency check. The codec tests also exercised mutation isolation, both singleton shapes, malformed input and mixed palettes. No production worlds or plugins were used.

Reports in run order are [base 1](results/arm64-section-nbt/base1.json), [reuse 1](results/arm64-section-nbt/reuse1.json), [reuse 2](results/arm64-section-nbt/reuse2.json), [base 2](results/arm64-section-nbt/base2.json), [base 3](results/arm64-section-nbt/base3.json) and [reuse 3](results/arm64-section-nbt/reuse3.json). The first pilot encountered already loaded neighbours. Two subsequent pilots stopped when watchdog stacks included the probe's caller frame during full and partial region drains. The runner now recognizes that frame in a save watchdog dump and counts the stalls. All six accepted reloads retained one watchdog event each.

## Where the main thread waited

The [first JFR run](results/arm64-section-nbt/profile.json) recorded 949 chunk snapshots, serializations, encodes and writes during the reload flush. The server thread spent 0.272 CPU seconds inside a 10.935 s command. Recorded parks and monitor waits on that thread covered 7.113 s. GC pauses overlapped 0.116 s. Worker serialization queue age reached 1.009 s at p95. Worker serialization, encoding and writing summed to 1.211, 2.739 and 0.159 seconds respectively. Encoding includes 2.223 seconds in DEFLATE. These durations can overlap, and the write timer excludes the final storage force. The first trace attributed only full region drains to its flush wait counter.

A [second JFR run](results/arm64-section-nbt/queues.json) also classified partial drains and separated more background work. During the 12.639 s reload flush, **8.380 s of main-thread waits** were in the region drain paths. The server thread used 0.284 CPU seconds. The trace recorded 950 snapshots and 950 operations in each downstream stage. Serialization queue age reached 1.189 s at p95. DEFLATE occupied 2.045 s within the 2.452 s of measured encode work. World generation appeared in 758 of 1,952 execution samples across threads during the command. Disabling generation for a probe request does not prevent ticket-driven work in neighbouring chunks.

The next experiment should measure worker contention between terrain generation and serialization during these drains. The samples establish overlap, and cannot attribute all the wait to one type of task. Preserve callback order, the full write barrier and the original storage force. Both diagnostics used separate probe builds with profiling enabled, outside the six timed trials. The second diagnostic uses the current sample categories. Neither diagnostic has been included in performance deltas.

## Repeated NEON measurements

The [earlier short readout test](arm64-native-readout.md) suggested a regression on runs of identical words. We tested a [candidate Zig patch](results/arm64-uniform-readout.patch) that discovers the ID of a uniform word once and fills the entire contiguous run. It was slower on two corpora, so the existing NEON kernel remains in the build.

| Input | Java (µs) | Existing NEON (µs) | Run fill (µs) | Change vs existing |
|---|---:|---:|---:|---:|
| Sparse | 3.140 | 1.169 | 1.286 | +10.06% |
| Uniform runs | 2.378 | 1.092 | 1.142 | +4.53% |
| Dense random | 6.117 | 1.705 | 1.702 | −0.14% |

The [nine raw JVM runs](results/arm64-uniform-readout.json) use the same 4,096-entry corpora and FFM bridge as the earlier comparison. Each JVM ran 25,412 correctness cases and six warmup rounds, followed by nine timed rounds of 20,000 readouts per corpus in rotating order. The table takes the median within each JVM, then the median of three JVMs for each implementation. All nine checksums agreed. A separate SHADOW check passed 10,412 cases. The uniform regression against Java did not recur under this protocol. The test group peaked at 914,128,896 bytes with no OOM kills. This microbenchmark cannot establish a gameplay improvement.

To repeat the comparison, use the [readout build steps](arm64-native-readout.md#reproduction) with patch 0033's JAR and append `--steady` to each timed `NativeReadoutChecks` invocation. Build the existing library from the unmodified tree. For the candidate use a disposable copy of `native/` and apply the archived patch there with `git apply -p2` from inside that copy. Use OFF for Java and NATIVE with kernel `neon` for the two standalone native cases. Follow the order recorded in the JSON. Never install the experimental binary on a server.
