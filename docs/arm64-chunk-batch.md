# Batching recent chunk edits

**Keep the fixed schedule.** The experiment reduced the median number of full chunk snapshots by 7.34% and chunk encodes by 5.75%. Median tick p99 rose 23.63%, JVM CPU time rose 2.62% and time in the 36 blocking save commands rose 4.21%. Only the last of the three pairs passed both timing checks.

Patch 0028 tests whether a brief delay before the first incremental snapshot can absorb follow-up changes. It is **off by default**. The server keeps Paper's existing interval, per-world cap, region format, compression workers and explicit save paths.

## Behavior

The server tracks the first clean-to-dirty transition through `LevelChunk.markUnsaved()`. If incremental saving selects that chunk in the same or following tick, the candidate makes it eligible again two ticks after that transition. The delay is capped at the configured interval. It consumes one slot in the current tick and never extends the window on subsequent edits. Actual service can still take longer when the queue is busy.

The holder remains dirty. Only the chunk snapshot is deferred. Entity and point-of-interest data can still be saved. Explicit saves, unloads and shutdown bypass the delay. A successful save clears the timing marker. If the dirty state comes from another source and the transition time is unknown, saving proceeds immediately. The scheduler never compares chunk hashes or discards a queued write.

For a disposable test, use one of these JVM flags before `-jar`. Restart without either flag to return to the default path.

| Mode | Flag | Effect |
|---|---|---|
| Observe | `-Darmoramc.trackChunkSaves=true` | Record counters with the fixed schedule |
| Batch | `-Darmoramc.coalesceChunkSaves=true` | Record the same counters and delay recently dirtied chunks |

## Reading the measurements

The test probe reads aggregate counters before storage preparation and after the final workload. Differences include setup and warmup. The CPU, save and tick timings cover only the three measured windows. No chunk coordinates or NBT contents are logged.

| Counter | Scope |
|---|---|
| `snapshots` | Full chunk snapshots reaching the synchronous save hook |
| `repeats` | Snapshots of the same loaded chunk object within five ticks of its previous snapshot |
| `recent` | First incremental checks within the two-tick window |
| `delayed` | Checks that deferred the chunk snapshot |
| `encodes` | Successful non-null chunk data encodes before write I/O |
| `writes` | Non-null chunk data writes returning from the region controller |

Repeat counts can include legitimate new changes. Encode and write counters cover all chunk data submitted to Moonrise across worlds, including data outside the full chunk snapshot path. They measure operations, not disk flushes or durability. In this DEFLATE workload an encode includes compression.

See the [reproduction procedure](benchmarking.md#measure-repeated-chunk-saves) and [deterministic checks](../integration-tests/native/ChunkSaveBatchChecks.java).

## ARM64 results

Each trial ran in its own network namespace with only loopback on a shared AArch64 KVM guest. OpenJDK 25.0.5.1 used one JVM-visible processor, one worker, a 512–2,150 MiB heap and native acceleration OFF. The guest used virtual ext4 storage and DEFLATE in standard MCA files. A transient service limited each trial to one CPU and 6 GB, disabled swap and assigned idle CPU and I/O priority. The harness checked resource headroom between trials.

The synthetic workload used a five-tick interval and a cap of four chunks per tick. Each blocking save followed edits by nine ticks. Every run used the same server JAR, MCProbe and seed digests. The baseline had tracking enabled. These measurements do not quantify the cost of tracking relative to a production server with both flags off.

| Execution order | Snapshots | Repeats | Delayed | Encodes | Writes | Save total (ms) | Tick p99 (ms) | JVM CPU (ms) |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [Observe 1](results/arm64-chunk-batch/observe1.json) | 1,185 | 336 | 0 | 1,235 | 1,235 | 1,066.15 | 35.80 | 4,580 |
| [Batch 1](results/arm64-chunk-batch/batch1.json) | 1,098 | 40 | 238 | 1,164 | 1,163 | 1,118.74 | 45.37 | 4,510 |
| [Batch 2](results/arm64-chunk-batch/batch2.json) | 1,098 | 41 | 242 | 1,150 | 1,150 | 1,138.12 | 45.00 | 4,940 |
| [Observe 2](results/arm64-chunk-batch/observe2.json) | 1,185 | 329 | 0 | 1,235 | 1,235 | 1,077.62 | 36.40 | 4,570 |
| [Observe 3](results/arm64-chunk-batch/observe3.json) | 1,183 | 328 | 0 | 1,234 | 1,234 | 1,148.17 | 42.27 | 5,450 |
| [Batch 3](results/arm64-chunk-batch/batch3.json) | 1,098 | 47 | 213 | 1,182 | 1,176 | 1,122.95 | 40.38 | 4,700 |

The drop from 329 to 41 median repeats depends on a five-tick cutoff. Delaying a snapshot can move the next one outside that cutoff even when both still run. Total snapshots fell from 1,185 to 1,098 and encodes from 1,235 to 1,164. These totals better describe the reduction in work. Encodes exceeded observed writes by one and six at two candidate samples. The counters are read while workers can still run, so those gaps do not establish the final queue depth.

Across 1,080 measured ticks per mode, one baseline tick and three candidate ticks exceeded 50 ms. The longest ticks reached 56.42 and 71.76 ms respectively. To investigate the slowdown, measure when delayed snapshots reach the worker queue relative to the next flush, including queue depth and drain time. The current counters cannot establish the cause.

Each trial verified 98,688 block positions after restart and again using a pre-shutdown region capture in a fresh copy. Peak cgroup memory was 1,112,485,888 bytes with zero OOM kills. The experiment did not cover power failure, live players, physical ARM64 hardware or the normal production autosave interval.

```bash
python3 tools/benchmark/mounted_summary.py --batch-rounds \
  docs/results/arm64-chunk-batch/{observe1,batch1,batch2,observe2,observe3,batch3}.json
```
