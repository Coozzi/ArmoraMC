# v1.0.0-alpha on shared ARM64 KVM

On 2026-12-20 we tested the Linux ARM64 archive from packaging commit `8132da331` with OpenJDK 25.0.5.1. The [runtime manifest](../deployment/manifests/v1.0.0-alpha.json) pins the JAR, shared library and configuration. The archive SHA-256 was `287283136a3036a4c0e9b2f580fcb5e528a37716684e68b039d3fa3e5370822a`. This report supplements the original archive without repacking it.

## Release checks

- The archive verifier passed locally and on the guest. Paperclip applied its patches from the cached Minecraft 26.3 JAR. A clean install reached ready with zero plugins, no required plugins and native mode OFF.
- Both scalar and NEON passed the Java FFM packing and palette growth suites (10,000 seeded cases each per kernel), block counts, edge and concurrency checks. The readout suite passed 10,412 checks per mode in OFF, SHADOW and NATIVE. NATIVE ran only in the isolated readout harness.
- A separate SHADOW save replay with LuckPerms and MCProbe matched Java on all 1,553 eligible NEON packing calls, with zero fallbacks. This verifies agreement for that workload. It provides no speedup estimate.
- The [three-stage OFF smoke test](compatibility.md) with LuckPerms Bukkit 5.5.96 checked non-operator access, group inheritance, denial, cancellation, tracing, reconnection and revocation. The saved emerald block survived both restarts. Group access survived the first and remained revoked after the second.
- Requesting SHADOW without the shared library emitted a warning, recorded one fallback and reached ready in OFF. Explicitly requiring an absent LuckPerms stopped startup before ready.

All worlds, caches and plugin data were disposable. A private network namespace exposed only loopback. The test client used the offline whitelist fixture. External service requests were unreachable by design. Online authentication, public clients and live worlds were outside the test.

## Connected player results

**Keep native acceleration and experimental scheduling OFF.** This run supports functional alpha testing. It does not establish a sustained gameplay improvement. The candidate had fewer slow ticks after saving than the previous alpha, yet more across the entire route. Its blocking save took longer than Purpur's in all three rounds and longer than the previous alpha's in two.

| Build | TPS | Ticks >50 ms | p99 ms | Worst ms | Median flush ms | Post-save p99 ms | Post-save >50 ms |
|---|---:|---:|---:|---:|---:|---:|---:|
| v1.0.0-alpha | 19.51 | 12/1,167 | 64.17 | 674.82 | 367.35 | 4.47 | 0/360 |
| v0.4.0-alpha | 19.54 | 9/1,165 | 37.95 | 702.06 | 335.05 | 30.79 | 1/360 |
| Purpur 2662 | 19.50 | 12/1,161 | 59.62 | 828.12 | 324.23 | 4.40 | 0/360 |

Every run's longest tick was the 32nd or 33rd measured tick. This is near the first waypoint. The probe did not timestamp individual edits, so the cause remains open. Instrument the first waypoint, chunk delivery and the first block change separately before choosing a new optimization. Each candidate run's worst tick occurred before the save. Nine slow ticks occurred before the three flush ticks, and the three flush ticks themselves all exceeded budget. The longest tick in the subsequent 120-tick windows was 12.58 ms.

| Build | Flush duration by round (ms) | CPU s | Peak heap MiB | Max unit MiB | Unit read / write MiB | Chunks delivered by round |
|---|---|---:|---:|---:|---:|---|
| v1.0.0-alpha | 367.35 / 326.25 / 463.71 | 5.83 | 474.33 | 1,057.14 | 0 / 180.97 | 98 / 86 / 92 |
| v0.4.0-alpha | 335.05 / 327.86 / 362.48 | 6.58 | 483.03 | 1,066.39 | 0 / 180.95 | 102 / 91 / 102 |
| Purpur 2662 | 345.21 / 324.23 / 314.66 | 6.19 | 461.87 | 1,051.46 | 0 / 180.91 | 83 / 99 / 96 |

CPU and peak heap are medians of JVM process CPU time and tick-sampled used heap in the route window. Unit peak is the maximum cgroup memory peak during the three complete trials. Unit I/O reports median cgroup block device counters sampled after shutdown, including patching, startup and disposable world creation. Cached reads can register as zero. These counters cannot isolate the save or account for later writeback. No unit reported an OOM kill.

## Method and data

Each JVM ran alone among the test processes on a shared guest, with a one-CPU quota, idle CPU and I/O priority, a 3 GB memory cap and no swap. Before each trial the guest needed at least 5,500,000 KiB available, one-minute load at most 3.25 and CPU, I/O and memory pressure (`some`) at most 2% over 10 seconds and 3% over 60 seconds. A busy guest or the quota may affect any individual tick.

Use the [route procedure](player-route.md#reproduce) with the default runner JVM arguments on Linux. Leave `_JAVA_OPTIONS` unset for these runs. The runner sets a 512–2,150 MiB heap, one visible processor and one Moonrise worker. The three orders were candidate / previous / Purpur, previous / Purpur / candidate and Purpur / candidate / previous. Both ArmoraMC builds used OFF. Only the route probe was installed for timed runs.

One spectator sent 256 movement updates in a fresh flat world (seed 2662, both distances three). Eight waypoints triggered 128 placements and 64 removals via Bukkit without physics. Each route included a blocking save followed by 120 ticks. Tick percentiles use nearest rank over pooled raw durations. TPS divides total ticks by total elapsed time. Post-save windows exclude the flush tick. The reported flush duration covers the synchronous command inside that tick.

All nine routes completed. Chunk delivery varied and startup, JIT compilation and other guest activity were uncontrolled. The route measures a short single-client workload. It does not measure per-chunk load latency, physical ARM64 capacity or multiplayer stability. A difference of a few slow ticks near the 1% cutoff can move p99 substantially.

The [trial manifest](results/v1.0.0-alpha/arm64-kvm/trials.json) records binary identities, run order, checks and resource counters. Each timed entry names a sibling JSON file with the raw tick durations. Recompute from this checkout with

```sh
python3 tools/benchmark/player_route_summary.py docs/results/v1.0.0-alpha/arm64-kvm
```
