# First block edits and blocking saves on ARM64 KVM

These changes follow the [v1.0.0-alpha screening](arm64-alpha-route.md). They require a new build. The original alpha ZIP does not contain them.

## Results on 2026-12-20

The large early stall coincided with the first stone placement in all three control runs. The first lookup of the waypoint chunk took less than 0.1 ms in every run. Moving block data initialization to startup kept all three first edit ticks below 12 ms. The flush improvement was less consistent. The command finished sooner in two pairs and took 17 ms longer in the third. Every blocking save still exceeded the 50 ms tick budget.

| Metric | Both disabled | Both enabled |
|---|---:|---:|
| Median first stone placement | 618.55 ms | 1.76 ms |
| Median tick containing first edit | 658.32 ms | 10.26 ms |
| Median blocking command | 364.96 ms | 322.25 ms |
| Median chunk phase including drain | 301.34 ms | 256.37 ms |
| Median final region drain | 86.73 ms | 85.31 ms |
| TPS | 19.45 | 19.95 |
| Ticks over 50 ms | 13/1,162 | 9/1,156 |
| Tick p99 / worst | 57.54 / 905.90 ms | 45.59 / 342.04 ms |
| Post-save p99 / worst | 9.13 / 25.10 ms | 6.86 / 40.23 ms |
| Post-save ticks over 50 ms | 0/360 | 0/360 |
| Median reported startup | 33.20 s | 34.28 s |
| Median gameplay JVM CPU | 6.23 s | 5.46 s |
| Median full trial CPU | 54.52 s | 54.26 s |
| Median sampled peak heap | 467.47 MiB | 489.19 MiB |
| Maximum cgroup peak | 1,058.64 MiB | 1,072.42 MiB |
| Median cgroup read / write | 0 / 180.96 MiB | 0 / 180.97 MiB |

The median warmup took 853 ms. CPU work moved outside the player window and peak memory increased. The post-save maximum rose despite a lower pooled p99. Keep both changes opt-in pending physical ARM64 tests with more players and naturally generated terrain.

| Run in execution order | First edit tick ms | Flush ms | Over 50 ms | Reused palette encodings | Chunks delivered |
|---|---:|---:|---:|---:|---:|
| [OFF 1](results/arm64-route-flush/off1.json) | 905.90 | 364.96 | 6 | 0 | 93 |
| [ON 1](results/arm64-route-flush/on1.json) | 10.26 | 314.35 | 2 | 8,118 | 99 |
| [ON 2](results/arm64-route-flush/on2.json) | 9.06 | 322.25 | 6 | 8,118 | 105 |
| [OFF 2](results/arm64-route-flush/off2.json) | 566.54 | 400.93 | 2 | 0 | 116 |
| [OFF 3](results/arm64-route-flush/off3.json) | 658.32 | 318.94 | 5 | 0 | 88 |
| [ON 3](results/arm64-route-flush/on3.json) | 11.25 | 335.93 | 1 | 8,182 | 104 |

All six pre-stop snapshots passed 128 position checks each (768 total). The eight target chunks used eight sectors per run. Each measured flush recorded 198 serialization starts and zero fast DEFLATE streams. The region drain is included in the chunk phase. Palette and queue counts are process-wide deltas during the command and may include concurrent work.

A separate [three-stage smoke test](compatibility.md) ran with both switches enabled and native mode OFF. LuckPerms Bukkit 5.5.96 passed permission inheritance, explicit denial, reconnect and revocation checks. The saved emerald block survived both restarts. This loopback test excluded online account authentication.

The same test JAR (`df87924f5dfc6e78962bc782520cdfa770fcdd55765213548a975a3907943a0f`) and probe ran on shared ARM64 KVM with Java 25, a one-CPU quota, a 3 GB memory cap, no swap and private loopback. Each trial ran in its own fresh directory under the [same host limits](arm64-alpha-route.md#method-and-data). Only the two switches varied. Native acceleration, parallel world flush and compression experiments were disabled in both arms. This comparison cannot isolate the independent effects of each switch on save latency.

TPS uses total measured ticks divided by total elapsed time. Percentiles use nearest rank on pooled ticks. Post-save windows start the tick after the command. Unit CPU, memory and block I/O cover startup through shutdown, including copying the region snapshot. Cached reads can be zero and later writeback can be missed. Chunk delivery varied across short runs with one test client.

## Two independent switches

- `-Darmoramc.warmBlockData=true` asks for the block data of the default stone state on the server thread after initialization, before the tick clock starts. This initializes Paper's existing block data cache. It does not place a block, dispatch events, reload the cache or run plugin code on a worker. Expect additional startup time when no plugin has already initialized it.
- `-Darmoramc.flushSectionNbt=true` lets a live blocking chunk save reuse a previously encoded singleton palette within one chunk snapshot. The server passes the decision to the serialization task. Only zero-bit containers with identical values and a simple canonical encoding qualify. Each output gets a private copy. Mixed and noncanonical palettes use the original codec. This switch does not enable the reader optimization, change compression or skip the region drain. Ordinary autosaves, unloads, shutdowns and emergency saves keep their existing paths.

Both switches default to false. Remove them and restart to restore the baseline. The existing `armoramc.sectionNbt` experiment independently enables the broader reader and writer path. Leave it off to isolate the flush change.

## Test design

The [previous sampler](arm64-mixed.md#first-edit-and-later-ticks) identified first-use initialization inside CraftBlockData. The updated route probe records the zero-based tick index, time to get the chunk, first block lookup plus stone placement, and remaining edits in nanoseconds at all eight waypoints. It reports the measurements after the 120 recovery ticks. Chunk acquisition is a lookup at the waypoint, not a measurement of network delivery or total chunk load time.

Use the [connected route](player-route.md#reproduce) with a probe compiled against the new ArmoraMC server classpath. Use one worker, one JVM-visible processor, a 512–2,150 MiB heap and fresh flat worlds. Set the following properties via `JAVA_TOOL_OPTIONS` in both arms of the comparison.

```sh
export JAVA_TOOL_OPTIONS="-Darmoramc.trackSaveQueue=true -Darmoramc.trackWorldFlush=true -Darmoramc.trackSectionNbt=true"
# Append only for the optimized runs
export JAVA_TOOL_OPTIONS="$JAVA_TOOL_OPTIONS -Darmoramc.warmBlockData=true -Darmoramc.flushSectionNbt=true"
```

Pass `--capture "$out/$name.mca"` to the route runner. It checks two matching reads of the region after the recovery window, before disconnect and shutdown. In a fresh JVM verify the eight edited chunks with the Minecraft NBT reader. This checks all 64 remaining stone blocks and 64 air positions, region slots, chunk coordinates and standard zlib headers.

```sh
javac -proc:none -cp "$cp" -d "$out/checks" integration-tests/terrain/TerrainRecovery.java
java -cp "$out/checks:$cp" org.mcserver.test.TerrainRecovery "$out/$name.mca" route
```
