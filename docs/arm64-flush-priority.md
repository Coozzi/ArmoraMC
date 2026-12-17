# Live chunk save priority on ARM64

**Keep the default priority.** After reload, raising the priority of live flush writes shortened all three blocking saves. The mean fell from 11.583 to 10.421 seconds. All six reloads still triggered the watchdog. During the next 240 ticks per run, pooled tick p99 rose from 27.47 to 68.33 ms. The experiment did not establish a sustained gameplay improvement.

[Reproduce the trials](benchmarking.md#compare-live-flush-priority) · [Previous terrain profile](arm64-section-nbt.md) · [Validation](validation.md)

## Scope

Patch 0034 adds an experimental `-Darmoramc.prioritizeFlush=true` switch. A live, blocking world flush submits new chunk serialization tasks and their region writes at Moonrise HIGH priority. This includes `save-all flush` and other callers using that live flush path. Normal saves, unloads, shutdown, emergency saves, entity and POI writes retain their previous priorities. The patch preserves the partial drain threshold, final drain and storage force. Omit the switch or set it to false on restart to restore NORMAL.

The generation, load, serialization and compression executors share the server worker group. The region I/O executor uses a separate group. The experiment changes scheduling in Java. Both arms keep native acceleration, NBT reuse, adaptive compression and parallel world flush off. No format or plugin API changes are required.

## Where the main thread waits

The manager checks the number of saved entries after each holder. After more than 100 additional saves it waits until at most 100 region tasks remain across the world's region data controllers. The final drain waits for completion. The table reports wall time per command averaged across three JVMs per mode. Queue ages are weighted by the number of started tasks and overlap across tasks.

| Phase | Priority | Command (s) | Partial drains (s) | Final drains (s) | Serializations | Mean serialization queue age (ms) |
|---|---|---:|---:|---:|---:|---:|
| Generate | Normal | 3.866 | 3.099 | 0.220 | 2,846 | 241.56 |
| Generate | High | 3.799 | 3.043 | 0.194 | 2,852 | 123.54 |
| Reload | Normal | 11.583 | 10.356 | 0.308 | 2,845 | 642.03 |
| Reload | High | 10.421 | 9.088 | 0.495 | 2,856 | 169.75 |

Intermediate waits accounted for 89.4% of control reload command time. They fell by 1.268 s while final drain time rose by 0.187 s. Mean serialization queue age fell 73.56%. Mean encode queue age was below 0.02 ms in all four groups. This measures time until work starts and excludes compression itself. Command time also includes snapshots and work outside the two drain timers.

| Reload pair | Normal command (s) | High command (s) | Normal follow-up ticks >50 ms | High follow-up ticks >50 ms |
|---|---:|---:|---:|---:|
| 1 | 12.279 | 10.704 | 3 | 2 |
| 2 | 10.813 | 10.420 | 1 | 5 |
| 3 | 11.657 | 10.139 | 2 | 3 |

## Gameplay and work after the command

The primary window covers 96 requests per JVM through the blocking save tick. The combined window includes another 240 ticks per JVM with plugin tickets retained. TPS uses elapsed wall time. Each pooled row includes 288 requests.

| Phase | Priority | Primary TPS | Requests/s through save | Request p99 (ms) | Combined TPS | Combined ticks >50 ms | Combined tick p99 (ms) | Worst tick (s) |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| Generate | Normal | 18.10 | 1.706 | 9,002 | 18.43 | 39 / 3,776 | 55.32 | 4.122 |
| Generate | High | 18.13 | 1.683 | 8,505 | 18.43 | 187 / 3,822 | 61.38 | 4.258 |
| Reload | Normal | 9.76 | 3.985 | 1,607 | 13.23 | 53 / 1,425 | 82.16 | 12.293 |
| Reload | High | 10.22 | 4.144 | 1,794 | 13.61 | 51 / 1,430 | 75.44 | 10.726 |

All target requests finish before the measured flush starts. During generation, 180 of the 187 over-budget ticks in high runs occurred before that flush, including 133 in high 3 alone. Controls had 31 before the flush. This variation on a shared VM limits causal conclusions about generation and request latency. Generation follow-up recorded five slow ticks under normal priority and four under high priority.

Reload combined tick p99 improved in only one pair despite a lower pooled value. Follow-up p99 crossed the 50 ms budget, with 10 slow ticks out of 720 versus 6 for normal. Follow-up maximum rose from 155.85 to 195.13 ms. At command return, the high reload runs showed scheduled minus executed counts of 12, 28 and 13 for Overworld generation. Controls showed zero. Follow-up included 88 load, 26 compression and 69 I/O task completions in high runs versus zero for those queues in controls. Neither group recorded further save executor completions. All five differences were zero at the end of each observation. These snapshots include background work and are non-atomic. They are consistent with some work shifting later and cannot attribute an individual stall to a specific task.

## Cost and recovery

CPU and Linux process I/O are summed across the three combined windows. Heap is the largest sampled value and RSS is the largest JVM lifetime high-water mark observed through the end of a window.

| Phase | Priority | CPU (s) | Follow-up CPU included (s) | Heap / RSS (MiB) | Reads (KiB) | Writes (MiB) |
|---|---|---:|---:|---:|---:|---:|
| Generate | Normal | 175.20 | 6.30 | 586 / 1,010 | 36 | 23.56 |
| Generate | High | 177.47 | 6.20 | 591 / 1,008 | 24 | 23.49 |
| Reload | Normal | 77.80 | 9.90 | 569 / 987 | 0 | 22.40 |
| Reload | High | 77.21 | 11.71 | 495 / 899 | 0 | 22.45 |

The shared AArch64 KVM host used virtual ext4, OpenJDK 25.0.5.1, a 512–2,150 MiB heap, one Moonrise worker and one CPU of quota at idle scheduling priority. The private loopback runs had a 3 GB memory cap and no swap. Cgroup memory peaked at 1,399,926,784 bytes with zero OOM kills. Reload reads were cache-warm. These results do not measure physical ARM64 capacity or production traffic.

Each run used a new normal world with the same seed, structures disabled and only the test plugin. Before stopping the generation JVM the runner captured two matching reads of the target region. Each new reload JVM reopened that capture. All 576 target markers survived. The block and biome sample CRC32 was `ef9fd94b` in every phase. These checks cover selected data, not full world equality. Server, probe and seed hashes matched across trials.

Reports in order are [normal 1](results/arm64-flush-priority/normal1.json), [high 1](results/arm64-flush-priority/high1.json), [high 2](results/arm64-flush-priority/high2.json), [normal 2](results/arm64-flush-priority/normal2.json), [normal 3](results/arm64-flush-priority/normal3.json) and [high 3](results/arm64-flush-priority/high3.json).

The next useful measurement is the number and type of outstanding tasks at each partial drain, paired with worker CPU samples and continued chunk requests after the command. Preserve the completion barrier and memory bound while investigating the remaining nine seconds of intermediate waits.
