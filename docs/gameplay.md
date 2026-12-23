# Ordinary play on ARM64, compared with Purpur

2026-12-24 · Linux ARM64 KVM guest (Neoverse-N1) and Galaxy A23 · OpenJDK 25 · ArmoraMC 26.3 · patches 0054 to 0059 · Purpur 2662

**On the ARM64 guest, ArmoraMC with its start command had 60% fewer ticks over 50 ms than Purpur with default JVM options. When Purpur used the same options, the difference was 36%.** An earlier series with other equal options gave 22%. Every server stayed at 20 TPS. On the phone the build alone was slightly slower than Purpur.

The measured JAR is a local build with the SHA-256 `b63d43eedbd0f1c7b9c2ecf55f9cee7c3001d18faa91ec637a500ae84e70b6a6`. It contains patches 0054 and 0055. The newer patches were measured later, each against the build before it. The v1.1.0-alpha JAR `95d3feb9b3351de7cbcd32ac9d5087afa9e7091f12a021634566f142a796160c` contains all of them. This JAR as a whole was not compared with Purpur again.

## The load

Ten scripted players share a new world at midnight, with a view distance of 8. Seven walk between animal pens, 30 villagers, hopper rings, redstone lines and loose items while monsters hunt them. Three fly over new terrain at 8 blocks per second. After 90 seconds of warm-up, 180 seconds are measured. About 880 entities and 1,700 chunks are loaded.

Every run starts a new server and world with the same seed. Each round runs every server once, and the order changes from round to round. The limits for a pass were written down before the runs.

## Results on ARM64 Linux

Six rounds with a 2 GB heap. Times are medians over the runs, except for the longest tick of all runs. The CPU column is server thread time per tick. "Start command" means the three options [described below](#what-changed).

| Server | Mean tick | Tick p99 | Ticks over 50 ms | Longest tick | CPU | Memory |
|---|---:|---:|---:|---:|---:|---:|
| Purpur 2662 | 31.2 ms | 65.6 ms | 725 of 21,600 | 172 ms | 27.2 ms | 2,570 MiB |
| Purpur 2662, start command | 28.6 ms | 58.3 ms | 448 | 112 ms | 24.8 ms | 2,571 MiB |
| ArmoraMC, huge pages only | 26.6 ms | 56.1 ms | 377 | 142 ms | 23.3 ms | 2,574 MiB |
| ArmoraMC, start command | 26.7 ms | 52.6 ms | 289 | 119 ms | 23.3 ms | 2,571 MiB |

- **The patches:** with the start command on both servers, the mean tick, p99, slow ticks and CPU of ArmoraMC were lower in all six rounds. The longest ticks were alike.
- **The options:** they lowered the same values and the longest tick of Purpur in all six rounds.
- **Same work:** the median number of monsters differed by at most 3%. Terrain ahead of the flying players was equal or loaded slightly further.

The [results file](results/gameplay/arm64-start-command.json) holds every run with a histogram of its ticks.

**Thirty minutes.** One run each with 1,800 measured seconds. All three servers stayed at 20 TPS, without a full collection or a problem line in the log.

| Server | Mean tick | Tick p99 | Ticks over 50 ms | Longest tick | Collector time | Stops over 75 ms | Heap left, last 10 min |
|---|---:|---:|---:|---:|---:|---:|---:|
| Purpur 2662, start command | 28.5 ms | 55.3 ms | 668 of 36,000 | 122 ms | 10.7 s | 4 | 955 MiB |
| ArmoraMC, huge pages only | 27.8 ms | 55.4 ms | 498 | 150 ms | 15.7 s | 22 | 1,004 MiB |
| ArmoraMC, start command | 27.8 ms | 53.5 ms | 541 | 127 ms | 10.5 s | 1 | 965 MiB |

The heap left after a collection grew during the first five minutes on every server and then stayed level. In this single run ArmoraMC had more slow ticks with the full start command than with huge pages only, unlike in the six short rounds. One flying player reached a mountain after 2,145 blocks and stayed there, on Purpur as well. See the [results file](results/gameplay/arm64-thirty-minutes.json).

### Fewer wake-ups of the network thread

This series came after the tables above and measured patch 0056 alone, with the start command on both sides. Four rounds gave eight pairs of neighbouring runs. In this load each of the ten players also asks the server three questions per second, and the test records how long the answer takes.

| Median of the runs | Wake-up for every packet | Batched wake-ups | Median of the paired differences |
|---|---:|---:|---|
| Mean tick | 27.2 ms | 24.8 ms | −2.5 ms, lower in 8 of 8 pairs |
| Tick p99 | 52.2 ms | 48.6 ms | −3.2 ms, lower in 6 of 8 |
| Ticks over 50 ms, all runs | 374 of 28,800 | 274 | −27%, lower in 7 of 8 |
| Longest tick | 94 ms | 97 ms | +0.5 ms, at worst +44 ms |
| Mean time to an answer | 60.0 ms | 57.9 ms | −2.2 ms, lower in 8 of 8 |
| p99 time to an answer | 104.7 ms | 103.1 ms | −1.9 ms, lower in 5 of 8 |
| CPU of the whole process per tick | 86.4 ms | 84.2 ms | −2.5 ms, lower in 8 of 8 |

It passed every limit fixed before the runs, so it is on by default. One value outside the limits got worse: the longest time from one tick to the next rose by a median of 8 ms. The measured build had the patch behind a switch that was off by default. See the [results file](results/gameplay/arm64-packet-wakeups.json).

### No spawn attempts for absent mobs

Four more rounds measured patch 0057 alone, with patch 0056 on both sides and the same load.

| Median of the runs | All attempts | Without empty attempts | Median of the paired differences |
|---|---:|---:|---|
| Mean tick | 24.5 ms | 23.9 ms | −0.6 ms, lower in 8 of 8 pairs |
| Tick p99 | 49.8 ms | 47.4 ms | −2.5 ms, lower in 6 of 8 |
| Ticks over 50 ms, all runs | 276 of 28,800 | 241 | −13%, lower in 6 of 8 |
| Longest tick | 94 ms | 99 ms | +6 ms, at worst +22 ms |
| Mean time to an answer | 56.9 ms | 56.7 ms | −0.6 ms, lower in 5 of 8 |
| CPU of the whole process per tick | 85.2 ms | 84.1 ms | −1.0 ms, lower in 8 of 8 |

The number of monsters and entities did not change. It passed the limits fixed before the runs, the one for the mean tick (−0.5 ms) only narrowly, so it is on by default. The measured build had both patches behind switches that were off by default.

One run without the patch logged `Accessing poi chunk off-main` while the server stopped, after the measured time. A worker was still generating a tree with a bee nest, and a stopped server runs such tasks on the calling thread. That code comes from upstream and is unchanged. The run is part of the table. See the [results file](results/gameplay/arm64-empty-spawns.json).

### Villager and path searches, not on by default

Four more rounds measured patches 0058 and 0059 together, with the two patches above on both sides and the same load. They missed one limit fixed before any code was written: p99 had to be no higher, and its median difference was +0.3 ms. So both patches stay opt-in.

| Median of the runs | Original searches | Shortened searches | Median of the paired differences |
|---|---:|---:|---|
| Mean tick | 23.9 ms | 23.2 ms | −0.6 ms, lower in 6 of 8 pairs |
| Tick p99 | 47.6 ms | 47.2 ms | **+0.3 ms**, lower in 4 of 8 |
| Ticks over 50 ms, all runs | 248 of 28,800 | 247 | −0.4%, lower in 3 of 8 |
| Longest tick | 92 ms | 96 ms | +6 ms, at worst +34 ms |
| CPU of the whole process per tick | 84.6 ms | 83.6 ms | −0.9 ms, lower in 7 of 8 |

The single p99 differences ranged from −7.6 to +11.0 ms, so eight pairs show neither a gain nor a loss there. One run with the patches logged `Accessing poi chunk off-main` while the server stopped, from the same upstream code as [above](#no-spawn-attempts-for-absent-mobs). See the [results file](results/gameplay/arm64-path-searches.json). The measured build had the patches on, behind switches with other names.

**Many walking mobs.** In a second test 150 zombies chase a moving target without any players. This was measured for information only, in three pairs.

| Median of three runs | Original searches | Shortened searches | Paired differences |
|---|---:|---:|---|
| Mean tick | 18.9 ms | 16.4 ms | −2.4, −2.4, −3.6 ms |
| Tick p99 | 29.9 ms | 25.7 ms | −2.7, −5.4, −6.4 ms |

See the [results file](results/gameplay/arm64-chase.json). A server with large groups of hunting monsters or villagers can gain from the switches. Ordinary play gains little, because path searches take about 4% of the server thread there.

### Earlier series

| Comparison, six rounds each | Mean tick | Tick p99 | Ticks over 50 ms | Results |
|---|---:|---:|---:|---|
| Purpur → ArmoraMC, default options | 31.1 → 29.7 ms | 62.7 → 58.1 ms | 673 → 493 (−27%) | [builds](results/gameplay/arm64-builds.json) |
| ArmoraMC, spawn lookups off → on | 31.0 → 29.7 ms | 61.7 → 58.1 ms | 654 → 493 (−25%) | [builds](results/gameplay/arm64-builds.json) |
| Purpur → ArmoraMC, both with huge pages and `AlwaysPreTouch` | 30.4 → 28.2 ms | 63.6 → 59.4 ms | 629 → 489 (−22%) | [equal options](results/gameplay/arm64-equal-options.json) |

The release limits were 25% fewer slow ticks and a p99 that is 3 ms lower and better in four of five rounds. The last row narrowly missed them: its median p99 difference was 2.96 ms and p99 was better in four of six rounds. The other host load changed between the series, so compare only within a row.

### Memory cleanup

Java stops the server while it moves live objects. With default options each stop copied about 115 MB, but only a third of it had survived for the first time. The rest was the same objects, copied up to three more times. In 1 to 15 stops per run Java found no free space to copy into, and three of the 84 runs without `MaxTenuringThreshold=1` and with a 2 GB heap had a full collection of 550–670 ms. All three came right after the measured time, so the tick columns do not contain them. `MaxTenuringThreshold=1` lets an object be copied once within the new area and then moves it out.

| Per run, medians | Collector time | Stops without free space | Stops over 75 ms, all runs | Full collections, all runs |
|---|---:|---:|---:|---:|
| ArmoraMC, huge pages only | 1,850 ms | 9 | 20 | 1 |
| ArmoraMC, start command | 1,229 ms | 1 | 2 | 0 |

### Heap size

With a 1.5 GB heap the load left about 850 MB in use after collections. In the round that logged them, every server, Purpur included, had full collections of 540–670 ms. [Four rounds with the small heap](results/gameplay/arm64-small-heap.json) gave 646 slow ticks for Purpur, 525 for ArmoraMC and 337 with huge pages. Not everything was better: the mean tick of ArmoraMC was not lower than that of Purpur, and ticks over 500 ms occurred in three of its four runs, against two of four for Purpur. Those rounds used an earlier build of the two patches, from before the last review, and none of the runs used `MaxTenuringThreshold`.

## Results on a Galaxy A23

The phone ran one walking and two flying players with a 1 GB heap on its four fast cores, in six rounds of 120 seconds. It used the earlier build as well.

| Server | Mean tick | Tick p99 | Ticks over 50 ms | CPU |
|---|---:|---:|---:|---:|
| Purpur 2662 | 26.5 ms | 64.3 ms | 634 of 14,400 | 25.8 ms |
| ArmoraMC | 26.7 ms | 68.5 ms | 674 | 25.6 ms |
| ArmoraMC with compact object headers | 25.3 ms | 62.0 ms | 519 | 24.6 ms |

ArmoraMC alone had a 3.6 ms higher p99 and 6% more slow ticks. It was lower in only two of six rounds, both in the mean and in p99. The phone drifts by more than that from run to run. `-XX:+UseCompactObjectHeaders` lowered collector time in all six rounds and the mean tick in five. See the [results file](results/gameplay/android-a23.json). It counts 19 known harmless log lines per run separately. They come from missing system libraries on Android and from the test plugin after the players had left.

## What changed

**Patch 0054, natural spawning.** Most spawn attempts fail, and each one used to look up the same chunk, biome and mob list several times. The new checks give the same answers with fewer lookups, in the same order of random numbers. The switch `-Darmoramc.disableSpawnLookups=true` brings the original lookups back. A plugin that listens to `PreCreatureSpawnEvent` also gets the original order of steps.

**Patch 0055, blocks that affect entities.** For every block an entity touches, the server collected effects such as fire or freezing. It now skips that step when the blocks recorded no effect. This part has no switch and was not measured alone.

**Patch 0056, network wake-ups.** During a tick the server queues packets and flushes each connection once at the end. Each queued packet used to wake the network thread, which costs the server thread a system call whenever that thread sleeps. Now only the flush, every 32nd packet of a connection and every chunk wake it. The order of packets stays the same. The switch `-Darmoramc.disableBatchedWakeups=true` restores a wake-up for every packet. The patch also copies the buffers that plugins pass to `sendMap`, `sendPluginMessage` and `openBook`, because the network thread may now read them a little later.

**Patch 0057, empty spawn attempts.** Every tick the server tries each kind of mob in every chunk near a player, also kinds that no biome or structure there has, such as axolotls outside lush caves. Each chunk now remembers which kinds its own biomes and structures and those up to two chunks away can have, and the server skips the others. Monsters are never skipped. Later random numbers differ, so single spawns differ from a run without the patch. If a plugin writes biomes directly into the sections of a chunk, new kinds can start to spawn up to 512 ticks (26 seconds) later. The switch `-Darmoramc.disableEmptySpawnSkipping=true` brings all attempts back.

**Patch 0058, searches for sites, opt-in.** Villagers without a bed, a job or a bell look for one about every second, in all chunks up to 48 blocks away. Most of these searches find nothing. With `-Darmoramc.siteSearches=true` the server first looks whether any of those chunks has a free site of that kind, and skips the search if none has. It loads the same chunks as before.

**Patch 0059, path searches, opt-in.** A path search asks for the same blocks many times: once for every position around them, and once for every step of a tall or wide mob. With `-Darmoramc.walkSearch=true` each search remembers the type of a block, the danger around a position and the height of the floor until it ends. Nothing is kept for the next search, so an opened trapdoor or a new block counts immediately. This helps every mob that walks, not only villagers. Mobs that swim or fly, and mobs with their own path rules, use the original code.

**New setting, off by default.** With `mobs.villager.search-radius.acquire-poi-only-in-reach-while-riding: true` in `purpur.yml`, a villager in a boat or minecart only takes a bed, job or bell that it can use from where it sits, and searches no path to others. This changes behaviour: such a villager no longer claims a bed or workstation far away. Reach is measured from the ground below the vehicle, so over deep water a workstation beside the boat can be refused. A villager that sits in a boat can still take a bed far away for its child.

**Start command.** The guides now use these options:

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

- `UseTransparentHugePages` exists only on Linux and needs `madvise` or `always` in `/sys/kernel/mm/transparent_hugepage/enabled`. With `never`, Java prints a warning and runs without them.
- `MaxTenuringThreshold=1` moves objects out of the new area after one extra copy.
- `UseCompactObjectHeaders` makes every object smaller. It needs Java 25.
- The process used 500–600 MB on top of the heap in the short runs. Plan for more with plugins.

The last two options each missed a limit when added alone: `MaxTenuringThreshold=1` lowered [slow ticks by 9.9%](results/gameplay/arm64-collector-options.json) instead of 10% and p99 by 1 ms instead of 3 ms. Compact headers lowered [p99 by 2.9 ms](results/gameplay/arm64-compact-headers.json) instead of 3 ms. Both cut collector time in all six rounds. The table above is a new series of both together, under the same limits, which it passed.

## Tried and rejected

| Idea | Result on ARM64 Linux |
|---|---|
| Ruling out spawn attempts on helper threads | Mean tick −1.2 ms, but p99 +1.0 ms, and the server thread waited up to 74 ms for a helper |
| ZGC | p99 25 and 49 ms higher in two rounds |
| `MaxGCPauseMillis=20` | Half as many ticks over 75 ms, but 14 and 70 more over 50 ms in two rounds |
| `AlwaysPreTouch` with huge pages | Mean tick 0.6 ms higher, in all six rounds ([results](results/gameplay/arm64-collector-options.json)) |
| Later marking: `-XX:-G1UseAdaptiveIHOP -XX:InitiatingHeapOccupancyPercent=60` | Collector time 5% lower in all eight pairs, but ticks over 50 ms did not change (323 and 325) and p99 was 1.2 ms higher ([results](results/gameplay/arm64-packet-wakeups.json), `mark`) |

The runs with helper threads are in the results file for the small heap. The raw reports of the two short trials with ZGC and `MaxGCPauseMillis` are not published.

## Checks

- **Spawn lookups.** A [test server](../integration-tests/spawn-lookups.py) repeats every original lookup and check and compares the answers. In 4.9 million comparisons at three structures, in the Nether and in the End there was no difference. Seven builds with one deliberate fault each failed this test before the last review. An eighth fault, in the world border check, went unnoticed. Natural spawning only runs in chunks that lie completely inside the border, so that check never fails there.
- **Listeners.** A listener added while the server runs sees and cancels every natural spawn attempt.
- **Block effects.** A [check](../integration-tests/native/BlockEffectChecks.java) compares 200,000 random sequences with a copy of the original steps. Effects and their order were equal, also after an effect that throws an exception.
- **Network wake-ups.** A [check](../integration-tests/native/PacketWakeupChecks.java) sends 30,346 packets of five connections to a real Netty loop. The order was the same with and without the patch, and wake-ups fell from 30,646 to 1,405. Three builds with one deliberate fault each failed it. The check covers neither the epoll transport nor the whole server.
- **Empty spawn attempts.** The same test server tries every skipped kind of mob anyway. About 2.45 million skipped attempts at seven places all had an empty list of mobs. After a plugin had written biomes directly, 73 chunks were wrong at first and none after the next reading. Seven builds with one deliberate fault each failed.
- **Path and site searches.** A [test server](../integration-tests/villager-search.py) searches 4,000 paths twice in the same tick, with the original code and with the patch, for 12 kinds of mobs among 53 kinds of blocks. Blocks change between the searches, some paths touch the world border, and about a fifth of them run at the bottom of the world. Paths and all 2.4 million positions they looked at were equal. So were 8,000 site searches, the chunks they load, and 26 million single answers while villagers lived on their own. Without the switches nothing is shortened. Twenty-five builds with one deliberate fault each failed the test. For some faults the test had to be extended first.
- **Unit tests.** 10,296 tests ran with no failures and 22 skipped.
- **Soak.** After 30 minutes on Windows x64 and a restart, all 900 blocks and 55 armor stands matched. The longest tick was a plain `save-all` with 854 ms. The v1.1.0-alpha JAR passed the same check on the [ARM64 guest](results/v1.1.0-alpha/arm64-soak.json), with a longest tick of 193 ms.
- **LuckPerms and startup.** The three-stage test passed with native mode OFF and SHADOW, and so did both startup checks. All passed again with `MaxTenuringThreshold=1` and compact headers on Windows x64.

## Limits

- The guest is a shared cloud machine. The test ran on three of its four CPUs with the lowest priority, next to other servers, and the scripted players used the same CPUs. The server thread waited 5–8 ms per tick for a CPU. No physical ARM64 Linux machine was tested.
- One run of 30 minutes does not show how a server behaves over days.
- Scripted players do not fight, build or craft, and no other plugins were installed. Their loopback connections used neither compression nor encryption.

## Reproduction

Compile `integration-tests/gameplay/GameplayProbe.java` against the Paper API and `integration-tests/spawning/SpawnProbe.java` and `integration-tests/searches/SearchProbe.java` against the unpacked server JAR and its libraries. Package each with its `plugin.yml`. Use Linux, where the report also contains CPU waits.

```sh
python3 tools/benchmark/gameplay.py cache/mojang_26.3.jar GameplayProbe.jar round1.json --heap 2G --warmup 90 --seconds 180 \
  --server purpur=purpur.jar --server armora=server.jar --accept-eula
python3 tools/benchmark/gameplay_summary.py round*.json --base purpur --candidate armora \
  --limit "p99<=-3" --limit "over50<=-25%" --limit "monsters>=-10%" --limit "max<=+50"
python3 integration-tests/spawn-lookups.py server.jar cache/mojang_26.3.jar SpawnProbe.jar --accept-eula
python3 integration-tests/villager-search.py server.jar cache/mojang_26.3.jar SearchProbe.jar --accept-eula
```

The tool runs the servers in the given order. Reverse the order in every second round, because the later server often finds a different machine load. Add JVM options after the JAR, as in `--server final=server.jar,-XX:+UseTransparentHugePages,-XX:MaxTenuringThreshold=1`. `TickProfile.java` splits a recording made with `--jfr` by server work.
