# Ordinary play on ARM64, compared with Purpur

2026-12-26 · Linux ARM64 KVM guest (Neoverse-N1) and Galaxy A23 · OpenJDK 25 · ArmoraMC 26.3 · patches 0054 to 0078 · Purpur 2662

**On the ARM64 guest, ArmoraMC with its start command had 60% fewer ticks over 50 ms than Purpur with default JVM options. When Purpur used the same options, the difference was 36%.** An earlier series with other equal options gave 22%. Every server stayed at 20 TPS. On the phone the build alone was slightly slower than Purpur.

**The v1.1.0-alpha JAR had 88% fewer ticks over 50 ms than Purpur with thirty players, and 3 instead of 33 with nine.** Both servers used the same JVM options and all four CPUs of the ARM64 guest. See [the comparison of the JAR](#the-v110-alpha-jar-against-purpur).

The measured JAR is a local build with the SHA-256 `b63d43eedbd0f1c7b9c2ecf55f9cee7c3001d18faa91ec637a500ae84e70b6a6`. It contains patches 0054 and 0055. The newer patches were measured later, each against the build before it. The v1.1.0-alpha JAR `30dfd61fdfaa44d43b9bc59899e0e9b69407fbde0ccd7c8fd6ffa2dba29edf13` contains all of them. It was compared with Purpur [as a whole](#the-v110-alpha-jar-against-purpur).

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

### Fewer objects on the server thread

Eight more pairs measured patches 0061 to 0064 together. With them the server thread creates 21% fewer new objects (66 → 52 MB per second in one recorded run each), and the whole server 7% fewer.

| Median of the runs | Before | With the four patches | Median of the paired differences |
|---|---:|---:|---|
| Mean tick | 23.6 ms | 22.7 ms | −0.9 ms, lower in 7 of 8 pairs |
| Tick p99 | 47.0 ms | 42.6 ms | −5.0 ms, lower in 7 of 8 |
| Ticks over 50 ms, all runs | 230 of 28,800 | 190 | −17%, lower in 7 of 8 |
| Longest tick | 98 ms | 88 ms | −3 ms, lower in 5 of 8 |
| p99 time from tick to tick | 74.0 ms | 69.4 ms | −4.5 ms, lower in 7 of 8 |
| Mean time to an answer | 57.0 ms | 55.3 ms | −1.0 ms, lower in 6 of 8 |
| CPU of the server thread per tick | 21.6 ms | 20.6 ms | −1.1 ms, lower in 8 of 8 |
| CPU of the whole process per tick | 84.2 ms | 82.5 ms | −1.7 ms, lower in 8 of 8 |
| Memory | 2,574 MiB | 2,578 MiB | +4 MiB |

All limits fixed before the runs held, so patches 0061 to 0063 are on by default. Patch 0064 stays opt-in for the reason [below](#what-changed). Its part is small: the iterators that it avoids were about 2% of the new objects. In the last pair other servers on the host were busy. The run with the patches then had 56 slow ticks, the longest with 418 ms. The seven pairs before it went from 208 to 134.

Part of the gain comes from the scripted redstone, which runs every tenth tick: those ticks fell from 32.6 to 28.8 ms and all others from 22.4 to 21.8 ms. A server without redstone gains less. See the [results file](results/gameplay/arm64-server-thread-objects.json). The measured build had switches with other names. After a review, patch 0061 also became stricter: it now skips the search only if no movement of the tick comes near a block that can do something.

### What world generation costs the ticks

New terrain is generated on other threads, but these compete with the server thread for the CPU. Four pairs measured how much, with the same build on both sides. In one arm the explorers fly over terrain that an earlier run had already generated and saved.

| Median of the runs | New terrain | Known terrain | Median of the paired differences |
|---|---:|---:|---|
| CPU of the whole process per tick | 80.4 ms | 43.7 ms | −46% |
| Tick p99 | 51.3 ms | 46.8 ms | −5.5 ms, lower in 3 of 4 pairs |
| Ticks over 50 ms, all runs | 334 of 14,400 | 106 | −68%, lower in 3 of 4 |
| p99 time from tick to tick | 77.5 ms | 70.5 ms | −7.0 ms, lower in 4 of 4 |
| Mean tick | 23.6 ms | 23.3 ms | −0.2 ms, lower in 3 of 4 |

This is a ceiling for faster generation, not a result of a patch. The first run with new terrain was disturbed by other servers and had 231 of the 334 slow ticks. The other three pairs went from 103 to 81. The runs with known terrain also had 27% more chunks loaded and 12% more entities, which costs them time. See the [results file](results/gameplay/arm64-known-terrain.json).

### World generation with less work, limits missed

Two series of eight pairs measured patches 0065 to 0068 together. Both missed limits that were fixed before their first run.

| Change, median of the paired differences | Three explorers | Two explorers |
|---|---:|---:|
| Chunks sent | +12.2% | +0.0% |
| Terrain ahead of the explorers, of 8 chunks | 5.7 → 7.3 | 8.3 → 8.3 |
| CPU of the whole process per tick | +2.4% | −4.7%, lower in 8 of 8 pairs |
| Mean tick | **+1.2 ms**, lower in 0 of 8 | **+0.5 ms**, lower in 2 of 8 |
| Tick p99 | **+1.8 ms**, lower in 4 of 8 | +0.9 ms, lower in 3 of 8 |
| Ticks over 50 ms, all runs | **286 → 320 (+12%)** | 166 → 163 (−2%) |
| Longest tick | −19 ms | +9 ms |
| p99 time from tick to tick | **+2.0 ms**, lower in 3 of 8 | +0.1 ms, lower in 4 of 8 |
| Mean time to an answer | **+1.3 ms**, lower in 2 of 8 | +0.4 ms, lower in 2 of 8 |
| Collector time | **+2.5%** | −2.3% |

Bold values missed their limit.

**Three explorers.** The server had one thread for terrain here, and three explorers keep it busy all the time. With the patches it makes 12% more chunks out of the same time, so the explorers see further. But then 15% more chunks are loaded, and the server thread has more to do. Per chunk the process needs 8.7% less CPU.

**Two explorers.** Both versions can keep up with two, so both did the same work. The only missed limit is the mean tick, which had to be at most 0.1 ms higher. That was a badly chosen limit: from pair to pair the difference scatters by 0.9 ms, so eight pairs neither show a loss nor exclude one. It stays a miss, because it was fixed first.

So the patches save CPU and bring terrain earlier when generation is the bottleneck. They do not make ticks better. See the results of [three](results/gameplay/arm64-world-generation.json) and [two](results/gameplay/arm64-world-generation-same-work.json) explorers. A [later series](#five-builds-in-one-series) with limits that respect the noise confirmed the lower CPU use and found no harm, so the patches stay.

### Five builds in one series

Two packages had missed limits that were tighter than what eight pairs can show: world generation (0065 to 0068) and the second step of the leaner chunks (0071). The noise of a series was then measured with 24 runs of the same server, and a new series got limits that respect it. This was their second look, and there is no third. Eight rounds with seven residents and two explorers ran five servers, each with one more change than the one before it. Every run measured four minutes, on three CPUs of the ARM64 guest.

| Change, median of the paired differences | Mean tick | Tick p99 | Ticks over 50 ms, all runs | Collector time | CPU of the whole process | Limits |
|---|---:|---:|---:|---:|---:|---|
| World generation (0065 to 0068) | −0.2 ms | +0.6 ms | 149 → 144 of 38,400 | −3% | −5.0%, lower in 8 of 8 pairs | held |
| Leaner chunks and the average tick rate (0070 to 0072) | −0.3 ms | −0.2 ms | 144 → 69 (−52%), lower in 8 of 8 | −40% | −2.0%, lower in 7 of 8 | held |
| Chunks at the edge start to tick a few at a time (not in this version) | +0.1 ms | −5.8 ms, lower in 8 of 8 | 69 → 54 (−22%), lower in 3 of 8 | −1% | −0.3% | **one missed** |
| Java 27 with cleanups between ticks | −0.3 ms | +0.1 ms | 54 → 133 (+146%) | +4% | +0.8% | **missed** |

- **World generation** costs less CPU and does not change the ticks. That was its goal this time.
- **Leaner chunks.** The usual stop for the collector fell from 43 to 26 ms, because fewer objects have to be moved. Most ticks over 50 ms contained such a stop.
- **Chunks at the edge.** The plan asked for half the peak after a player crosses a chunk border. It fell by 42%, from 12.0 to 6.7 ms above the quiet ticks. So the limit is missed, although p99 was lower in all eight pairs, and slow ticks after a border fell from 30 to 8.
- **Java 27** has shorter stops, but 103 of its 133 slow ticks came from one run, the longest with 539 ms. The start command stays with Java 25.

Patch 0069 was not part of this series. See the [results file](results/gameplay/arm64-five-builds.json). Its servers are `old`, `gen`, `off`, `on` and `best`, in the order of the table.

### Purpur and the newer Paper on four CPUs

This series used all four CPUs of the ARM64 guest and the start command on every server. `up` is ArmoraMC with patches up to 0072, the newer Paper and patches 0073 to 0076. Its code for chunks at the edge was switched off. It ran in the same rounds as Purpur 2662. Every run measured three minutes. The table shows medians over the runs, and all runs together for ticks over 50 ms.

| | Purpur, 9 players | ArmoraMC, 9 players | Purpur, 30 players | ArmoraMC, 30 players |
|---|---:|---:|---:|---:|
| Mean tick | 18.0 ms | 15.5 ms | 25.6 ms | 21.4 ms |
| Tick p99 | 37.0 ms | 31.4 ms | 54.4 ms | 41.7 ms |
| Ticks over 50 ms | 63 of 28,800 | 10 | 405 of 21,600 | 89 |
| Mean time to an answer | 44.1 ms | 41.6 ms | 54.2 ms | 49.4 ms |
| CPU of the process per tick | 63.6 ms | 55.8 ms | 83.8 ms | 73.2 ms |
| Peak memory | 2,623 MiB | 2,548 MiB | 2,655 MiB | 2,593 MiB |

Nine players are seven residents and two explorers, in eight rounds. Thirty are 28 residents and two explorers, in six rounds. Mean tick, slow ticks, answers, CPU and memory were better in every round. Tick p99 was better in 13 of 14.

- **The newer Paper** protects the server from harmful clients. It had to do no harm. Against the build before it, in the same eight rounds, the mean tick went from 15.46 to 15.48 ms, p99 from 30.6 to 31.4 ms, slow ticks from 12 to 10, and the CPU stayed the same. It held all limits.
- **Slow ticks with thirty players.** The residents walk in step, so all of them cross a chunk border in the same tick. The server thread then builds about 500 chunk packets at once. This tick takes about 40 ms on some starts and about 54 ms on others, for the whole life of the server. It happened with every build, Purpur too. [Patch 0078](#chunk-packets-with-less-work) removes the cause that was found. 59 of the 89 slow ticks of ArmoraMC are such ticks, and 44 of the 89 come from one run.

See the results files for [nine](results/gameplay/arm64-four-cores.json) and [thirty](results/gameplay/arm64-many-players.json) players. Their other servers are `lean`, the build before the newer Paper, `small`, with the small savings that were [rejected](#tried-and-rejected), and `full`, which also starts chunks at the edge a few at a time.

### Chunk packets with less work

Patch 0078 changes how the server thread writes a chunk for a client. The bytes stay the same. The reason for it was the slow tick with thirty players from the series above. Eight more starts with a recorder showed why some starts are slower: Java compiles the code again on every start. In one of the four starts of the old code it left a call with several checks for every long number of a chunk. The tick at the border took 66 ms there, and 44 to 49 ms in the three others. The new code copies whole arrays, so there is no such call. The tick took 37 to 41 ms in all four starts.

The series after that used four CPUs, 28 residents and 2 explorers in six rounds, and 7 residents and 2 explorers in eight. The table shows medians over the runs, and all runs together for ticks over 50 ms.

| | Before, 9 players | With 0078, 9 players | Before, 30 players | With 0078, 30 players |
|---|---:|---:|---:|---:|
| Tick in which all residents cross a border | | | 42.3 ms | 35.5 ms |
| Mean tick | 15.5 ms | 15.5 ms | 21.7 ms | 21.2 ms |
| Tick p99 | 31.2 ms | 31.6 ms | 43.1 ms | 39.1 ms |
| Ticks over 50 ms | 19 | 10 | 88 | 45 |
| CPU of the process per tick | 55.8 ms | 55.7 ms | 73.5 ms | 72.9 ms |
| Peak memory | 2,544 MiB | 2,548 MiB | 2,584 MiB | 2,592 MiB |

With thirty players the tick at the border was faster in all six rounds. All limits written before the runs were held: this tick at least 10% faster, slow ticks at least 30% fewer, and mean, p99, CPU and memory at most 3% worse. With nine players the limit was only that nothing gets worse. The mean tick and p99 stayed within 2% there, so fewer players than thirty gain little. The residents walk in step, which real players do not, so a real server sees fewer and smaller peaks of this kind. After the runs two lines changed places, for a kind of buffer that the server does not use here. The checks were repeated with the final code.

Reports for [thirty](results/gameplay/arm64-chunk-packets.json) and [nine](results/gameplay/arm64-chunk-packets-nine.json) players. `up` is the build before, `send` has the patch. With thirty players there was a third server, `both`, which also starts chunks at the edge a few at a time. That was [rejected](#tried-and-rejected).

### The v1.1.0-alpha JAR against Purpur

2026-12-27 · The JAR of the release candidate and Purpur 2662, both with the start command, a 2 GB heap and four CPUs. Four rounds with 28 residents and 2 explorers and four with 7 residents and 2 explorers, in changing order. The table shows medians over the runs, and all runs together for ticks over 50 ms.

| | Purpur, 9 players | ArmoraMC, 9 players | Purpur, 30 players | ArmoraMC, 30 players |
|---|---:|---:|---:|---:|
| Mean tick | 18.1 ms | 15.2 ms | 24.7 ms | 20.7 ms |
| Tick p99 | 38.0 ms | 30.1 ms | 54.7 ms | 38.5 ms |
| Ticks over 50 ms, of 14,400 | 33 | 3 | 238 | 28 |
| Mean time to an answer | 44.0 ms | 41.3 ms | 53.4 ms | 48.8 ms |
| CPU of the process per tick | 64.0 ms | 55.2 ms | 82.9 ms | 72.4 ms |

Every value of the table was better in all four rounds. Peak memory was equal, because the heap has the same size. Java stopped the server for 422 ms per run instead of 749 with thirty players. Every patch had been judged before, so this series had no limits.

**Rounds that do not count.** The guest shares its CPUs with real servers. In the evening people played there, and the test servers waited up to 10 ms per tick for a CPU. After three such rounds a rule was written: a round starts only when nobody plays, and counts only if the real servers need less than 5 ms per tick. All eight rounds above hold it. In the three rounds before, ArmoraMC had fewer slow ticks than Purpur with thirty players (154 against 377), but more with nine (87 against 48). The third one stopped halfway. Two more rounds with thirty players (8 against 112 and 4 against 43) do not count either, because the record of the other load was lost.

**Errors in the logs.** ArmoraMC logged none. Purpur logged `Missing Palette entry` once while the players warmed up. This is the fault that [patch 0069](#what-changed) corrects. In three of the runs with nine players Purpur also logged `Accessing poi chunk off-main` while it stopped, as [above](#no-spawn-attempts-for-absent-mobs).

Reports for [thirty](results/gameplay/arm64-candidate-thirty.json) and [nine](results/gameplay/arm64-candidate-nine.json) players. `rc` is ArmoraMC.

### Nobody or one player online

Purpur 2662 against ArmoraMC with the patches up to 0078, but without 0077, which only changes the [pause of an empty server](validation.md#pause-of-an-empty-server). Both had the same start command, a 2 GB heap and four CPUs. Two rounds with nobody online: the server rests for two minutes, then two minutes are measured. Four rounds each with one player who walks in the village of the usual load, and with one who flies over new terrain, two minutes each. The table shows medians.

| | Purpur | ArmoraMC |
|---|---:|---:|
| Nobody: live memory | 220 MiB | 142 MiB |
| Nobody: CPU of the server thread per second | 6.5 ms | 4.7 ms |
| Nobody: CPU of the process per second | 24.0 ms | 23.8 ms |
| One player who walks: mean tick | 5.3 ms | 4.6 ms |
| One player who walks: tick p99 | 20.3 ms | 14.1 ms |
| One player who walks: CPU of the process per tick | 9.0 ms | 8.3 ms |
| One player who walks: peak memory | 2,588 MiB | 2,486 MiB |
| One player who explores: mean tick | 3.6 ms | 3.0 ms |
| One player who explores: tick p99 | 12.0 ms | 11.0 ms |
| One player who explores: CPU of the process per tick | 27.2 ms | 24.2 ms |
| One player who explores: peak memory | 2,596 MiB | 2,546 MiB |

With one player the mean tick, p99 and CPU were lower in all four rounds. Both servers have much room left at this load, so nobody will notice the difference in a tick. The smaller live memory is the main gain. No tick of Purpur needed more than 50 ms, and one of ArmoraMC did: it took 62 ms, of which its own work was 4 ms, while other programs used the CPUs. There were no limits for these runs, because nothing is decided by them.

Reports for [nobody](results/gameplay/arm64-nobody.json), [one walking](results/gameplay/arm64-one-walker.json) and [one exploring](results/gameplay/arm64-one-explorer.json) player. `send` is ArmoraMC.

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

### Memory cleanups between ticks, not on by default

Four more rounds measured patch 0060 alone, with the same JAR and load on both sides. Java stops the whole server for about 42 ms when its area for new objects is full, here about every seven seconds. With the patch, most of these stops start right after a tick instead of inside one.

| Median of the runs | Stops at any moment | Stops between ticks | Median of the paired differences |
|---|---:|---:|---|
| Mean tick | 23.9 ms | 23.6 ms | −0.05 ms, lower in 4 of 8 pairs |
| Tick p99 | 48.0 ms | 43.8 ms | −3.9 ms, lower in 7 of 8 |
| Ticks over 50 ms, all runs | 246 of 28,800 | 129 | −48%, lower in 7 of 8 |
| Longest tick | 99 ms | 86 ms | −23 ms, at worst +20 ms |
| p99 time from tick to tick | 72.7 ms | 71.7 ms | **−1.5 ms**, lower in 7 of 8 |
| More than 100 ms from tick to tick, all runs | 58 | 16 | −72%, lower in 7 of 8 |
| Mean time to an answer | 56.5 ms | 56.5 ms | **+0.2 ms**, lower in 3 of 8 |
| p99 time to an answer | 102.1 ms | 102.0 ms | **+0.1 ms**, lower in 3 of 8 |
| CPU of the whole process per tick | 84.3 ms | 84.5 ms | +0.2 ms, lower in 2 of 8 |

It missed three limits fixed before any result was read: the p99 time from tick to tick had to fall by 3 ms, and both answer times had to be no higher. So the patch stays opt-in.

The tick times look better than what players notice. The stop still happens, and only the part that fits into the free time before the next tick is hidden. The time from tick to tick shows what is left. There the long gaps became rare, while the usual ones hardly changed. Ticks over 50 ms with a stop in them or in the wait before them fell from 152 to 33. Those without one did not change (94 and 96). Terrain reached the explorers slightly later: 1.6% fewer chunks lay ahead of them, in 7 of 8 pairs.

One run without the patch logged `Accessing poi chunk off-main` while the server stopped, from the same upstream code as [above](#no-spawn-attempts-for-absent-mobs). See the [results file](results/gameplay/arm64-gap-collections.json).

A review after the series found that the measured version could clean up after every tick when the heap was nearly full. Two limits prevent that now. They are described [below](#what-changed) and would have changed at most 8 of the 265 cleanups in the series.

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

**Patch 0060, memory cleanups between ticks, opt-in.** With `-Darmoramc.collectBetweenTicks=true` the server looks after each tick how much room for new objects is left. If it would last for less than two ticks, the server fills it with empty arrays that nobody keeps, and the cleanup starts at once. Dead objects are not copied, so they do not make the stop longer. Filling took a median of about 22 MB and a few milliseconds each time. It never fills more than about 150 MB, and it stops trying until the next cleanup if Java enlarges the area instead. At least four fifths of the room must be used, so there are at most a quarter more cleanups. Without enough time before the next tick the server leaves the start to Java. The switch does nothing with collectors other than G1. `-Darmoramc.trackGapCollections=true` logs every start.

**Patch 0061, touched blocks.** Every tick the server searches all blocks that an entity touched on its way, in case one of them is fire, water or a cobweb. Now it first looks at the few blocks in and around the way. If none of them can do anything to an entity, for no movement of the tick, the search is skipped. Players always get the original search, because entering any block can earn an advancement. `-Darmoramc.disableTouchedBlockShortcut=true` turns this off.

**Patch 0062, redstone signals.** One change of a redstone wire looks up the power of dozens of blocks around it. Each lookup created a new position, and some created whole block states. They now share one movable position. The answers and the order of updates are the same. `-Darmoramc.disableSignalPositionReuse=true` brings the original lookups back.

**Patch 0063, physics events.** For every block update the server created an event for plugins, also when no plugin listened. It now creates the event only for a listener. `-Darmoramc.disableUnheardEventSkipping=true` turns this off.

**Patch 0064, behaviors of mobs, opt-in.** Villagers and other mobs with a brain walk through nested maps of all their behaviors twice per tick. With `-Darmoramc.flatBehaviorLists=true` the server keeps the same behaviors in arrays, in the same order, and renews the arrays when it adds or removes behaviors. A plugin that changes the private maps by reflection would go unnoticed. That is why it is off by default.

**Patches 0065 to 0068, world generation.** The same seed gives the same chunks, byte for byte, so these patches have no switch.

- 0065: an ore vein uses the working memory of the vein before it, instead of new memory each time.
- 0066: the surface rules draw many single random numbers, each from a random source of its own. The number is now computed directly. The server patch 0007 does the same for bedrock.
- 0067: caves, geodes, monster rooms and the placement of plants create fewer short-lived objects.
- 0068: the surface rules decide for every block of stone whether it becomes grass, sand, deepslate, bedrock or an ore vein. Deep below the surface nearly none of them can apply. Each rule now tells at which height it can apply next, and the server goes straight there. This also works for rules from data packs.

**Patch 0069, palette entries.** A chunk section stores its blocks as numbers and keeps a list, the palette, that says which block type each number stands for. The light engine reads sections on its own thread, without a lock, while the server thread places blocks. When a block type is new in a section, the server wrote the list entry, the length of the list and the block, but nothing kept another thread from seeing the block first. ARM64 processors reorder such writes. Then the light engine stopped with `MissingPaletteEntryException: Missing Palette entry for index`, the light changes of that chunk were lost, and the chunk stayed loaded until the next restart. Purpur has the same fault. x86 processors keep the order, so it is hard to notice there. The server now makes the entry visible before the length and the length before the block, and a reader that finds nothing looks a second time. The fix is always on.

**Patches 0070 and 0071, leaner chunks.** A loaded chunk of the overworld consisted of about 1,100 objects, and Java moves every new object twice before it leaves it alone. Now about 313 are left, and a chunk needs 43 KB instead of 69 KB. The server patch 0008 belongs to them. Blocks, light, waiting ticks and saved files are the same as before, so these patches have no switch.

- 0070: sections that hold a single block or biome share their data. A palette has one small table instead of two arrays. Lists of ticking blocks are created with their first entry, and so are the sections of the wrapper that a loaded chunk keeps for its neighbours.
- 0071: a waiting tick is one reference and five numbers instead of up to four objects. Height maps are kept once instead of in two forms. A mob forgets the nodes of a path search when it is over. Empty light arrays are created only when somebody asks for them.

A plugin that writes into the inner arrays of a section by reflection could reach data that sections share. Known world editors replace the whole container instead, and that works as before.

**Patch 0072, average tick rate.** Before every tick Purpur checks whether the server lags. It computed four averages for that, over up to 15 minutes, and used only the one of five seconds. That read up to 25,200 recorded ticks each time, about 0.6% of the server thread after a few minutes and more after 15. Now it computes only the average that it uses. Plugins and `/tps` get the same numbers as before.

**Patch 0078, chunk packets.** To send a chunk, the server thread first measured the packet, then wrote it number by number, and looked up the light of the chunk again for each of its sections. Now it writes the packet once into a buffer that it keeps, copies whole arrays, looks up the light once and copies it once. Clients get the same bytes. The patch has no switch.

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
| Lower priority for worker and compiler threads | The server thread still waited 3.5 ms per tick for a CPU, instead of 3.6 ms, when the scripted players had a low priority as well |
| Lower priority only for the threads that mark memory for G1 | Eight pairs: ticks over 50 ms 195 → 181 (−7%, lower in 4 of 8) instead of the required −10%, p99 0.3 ms higher, and marking took as long as before ([results](results/gameplay/arm64-marking-priority.json)) |
| `MaxGCPauseMillis=20` or `30` together with cleanups between ticks | The p99 time from tick to tick fell by 3–6 ms, but the server thread needed up to 1 ms more CPU per tick and answers came about 2 ms later |
| `MaxTenuringThreshold=0` | The usual stop fell from 40 to 30 ms, but every third one, which also empties older areas, rose from 50 to 54 ms. Collector time (−4 and 0%) and ticks over 50 ms (28 and 28 against 30 and 27) hardly changed in two runs each. Java also ran out of space while the server saved and stopped, with stops of 300 and 308 ms |
| Later marking: `-XX:-G1UseAdaptiveIHOP -XX:InitiatingHeapOccupancyPercent=60` | Collector time 5% lower in all eight pairs, but ticks over 50 ms did not change (323 and 325) and p99 was 1.2 ms higher ([results](results/gameplay/arm64-packet-wakeups.json), `mark`) |
| Java 27 together with cleanups between ticks | Eight pairs: ticks over 50 ms 54 → 133, most of them in one run, p99 unchanged. The usual stop was 2 ms shorter ([results](results/gameplay/arm64-five-builds.json)) |
| New chunks at the edge start to tick a few at a time instead of a whole row at once | With nine players p99 fell in earlier series. With thirty players, on top of the chunk packets of 0078, the mean tick rose by 0.7 ms (limit 0.5) and ticks over 50 ms from 45 to 51 (limit +10%) ([results](results/gameplay/arm64-chunk-packets.json), `both` against `send`) |
| Twelve small savings on the server thread, such as one array with all player positions, attributes found by number and one update of the locator bar per tick | The mean tick fell by 1.2 ms with nine players and 1.8 ms with thirty, and the CPU of the process by up to 15%. But ticks over 50 ms rose from 10 to 12 and from 89 to 149, and the limit was +10%. The cause may be the [slow starts](#purpur-and-the-newer-paper-on-four-cpus) that all builds have, but the limits were set before ([nine](results/gameplay/arm64-four-cores.json) and [thirty](results/gameplay/arm64-many-players.json) players, `small` against `up`). A second and last try with thirty players on top of patch 0078, which has no slow starts, failed too: the mean tick fell by 2.0 ms and the CPU by 14%, but p99 rose by 2.1 ms and p99 from tick to tick by 4.4 ms, both with a limit of 2 ms ([results](results/gameplay/arm64-small-savings.json), `small` against `send`) |

The runs with helper threads are in the results file for the small heap. The raw reports of the two short trials with ZGC and `MaxGCPauseMillis` are not published, and neither are the short trials of two or three runs that rejected the lower priority, `MaxGCPauseMillis` with cleanups between ticks and `MaxTenuringThreshold=0`.

## Checks

- **Spawn lookups.** A [test server](../integration-tests/spawn-lookups.py) repeats every original lookup and check and compares the answers. In 4.9 million comparisons at three structures, in the Nether and in the End there was no difference. Seven builds with one deliberate fault each failed this test before the last review. An eighth fault, in the world border check, went unnoticed. Natural spawning only runs in chunks that lie completely inside the border, so that check never fails there.
- **Listeners.** A listener added while the server runs sees and cancels every natural spawn attempt.
- **Block effects.** A [check](../integration-tests/native/BlockEffectChecks.java) compares 200,000 random sequences with a copy of the original steps. Effects and their order were equal, also after an effect that throws an exception.
- **Network wake-ups.** A [check](../integration-tests/native/PacketWakeupChecks.java) sends 30,346 packets of five connections to a real Netty loop. The order was the same with and without the patch, and wake-ups fell from 30,646 to 1,405. Three builds with one deliberate fault each failed it. The check covers neither the epoll transport nor the whole server.
- **Empty spawn attempts.** The same test server tries every skipped kind of mob anyway. About 2.45 million skipped attempts at seven places all had an empty list of mobs. After a plugin had written biomes directly, 73 chunks were wrong at first and none after the next reading. Seven builds with one deliberate fault each failed.
- **Path and site searches.** A [test server](../integration-tests/villager-search.py) searches 4,000 paths twice in the same tick, with the original code and with the patch, for 12 kinds of mobs among 53 kinds of blocks. Blocks change between the searches, some paths touch the world border, and about a fifth of them run at the bottom of the world. Paths and all 2.4 million positions they looked at were equal. So were 8,000 site searches, the chunks they load, and 26 million single answers while villagers lived on their own. Without the switches nothing is shortened. Twenty-five builds with one deliberate fault each failed the test. For some faults the test had to be extended first.
- **Fewer objects on the server thread.** A [test server](../integration-tests/shortcuts.py) runs the same work with and without the four patches: random redstone circuits, 20,000 entities that move through random blocks, and mobs with a brain. About 360,000 physics events per seed came in the same order, all movements had the same effects, and 1.47 million redstone lookups and 9,000 lists of behaviors were equal. Two servers without the patches also agreed with each other. Ten builds with one deliberate fault each failed. Another [check](../integration-tests/native/TouchedBlockChecks.java) compares the blocks that patch 0061 looks at with those the original search visits. A plugin block whose class mentions missing classes must keep the original search.
- **Memory cleanups between ticks.** A [check](../integration-tests/native/GapCollectionChecks.java) runs short ticks next to a busy thread and counts where the cleanups start. On the ARM64 guest with G1 it passed three times in a row. With much room in the heap it found none inside a tick and 17 to 19 between ticks. Without the switch 9 to 12 were inside. In a heap that is nearly full, the switch lowered those inside from 24–40 to 10–18. Without free time between ticks it started none, and with the Serial and Parallel collectors it does nothing. Four builds with one deliberate fault each failed. In the eight runs with players, all 265 started cleanups of the earlier version succeeded.
- **World generation.** A [test](../integration-tests/generation.py) generates the same chunks with the build before and after the patches and compares what both save. Blocks, biomes, block entities, scheduled ticks, structures, height maps and light were equal byte for byte in all 69,249 chunks of 12 pairs of worlds. Among them were 17 rare biomes, flat bedrock and nine data packs with other surface rules: four with random rules, four with random rules for thin layers, and one with a rule for each limit at which the generator may skip blocks. Two runs of the old build also agreed with each other. Each of 24 builds with one deliberate fault failed at least one of these comparisons. Five of the faults went unnoticed at first, and the last two kinds of data packs were added for them. Two smaller checks compare the [skipping of rules](../integration-tests/native/SurfaceRuleChecks.java) with a plain walk over every block, and [200 million single numbers](../integration-tests/native/FirstNumberChecks.java) with those of a random source.
- **Palette entries.** A [test](../integration-tests/native/PaletteVisibilityChecks.java) lets one thread add 255 block types to a section, one after the other, while two others read each new block at once. In 12 seconds on the phone (Cortex-A73), 17,191 of 11 million reads went wrong with the unmodified Purpur classes and none with the fix. Builds with only one half of the fix also failed: the writer alone 22 times, the reader alone 1,756 times in eight seconds. One of 399 server logs from the ARM64 guest contains the fault, and so does one of the 40 runs above. A read got 7% faster on the phone (13.9 to 12.9 ns per block), because it no longer reads the length. On x86 both versions pass. A [second test](../integration-tests/lost-light.py) uses whole servers. A data pack writes the same blocks into 7,168 sections while light tasks read them, so all of them must end up with the same light. On the ARM64 guest 171 and 221 light tasks failed with Purpur 2662 in two runs, and 136 and 171 sections were saved with wrong light. On the phone 4 and 1 light tasks failed. With the fix no light task failed, and all sections were equal in all four runs ([results](results/gameplay/arm64-lost-light.json)).
- **Leaner chunks.** Random operations against the former classes gave equal answers: 14.6 million questions about [waiting ticks](../integration-tests/native/WaitingTickChecks.java), 7,020 height maps and 60,000 chunks whose light other threads read at the [same time](../integration-tests/native/ChunkPartChecks.java), [palettes](../integration-tests/native/ChunkObjectChecks.java), [containers that share data](../integration-tests/native/SectionDataChecks.java), and [counters](../integration-tests/native/SectionCountChecks.java). The same seed gave the same chunks byte for byte, also after saving, loading and generating more around them. All 53 builds with one deliberate fault failed. An independent review of each step found a tick that could get lost if two threads used one chunk at the same moment, and a palette that could give another thread a wrong block. Both are fixed, and checks with a second thread cover them.
- **World editors.** A [test](../integration-tests/world-editors.py) edits the same terrain 25 times with WorldEdit 7.4.6 and with FastAsyncWorldEdit 2.16.3, on the build before and after the leaner chunks. After each edit a plugin reads all blocks, biomes and height maps of 49 chunks and counts the blocks of each section again. The answers of both servers were equal, all saved chunks as well, and so was the edited world after a restart. After 12 seconds with a hundred times the usual random ticks every section still knew its own numbers. One step is compared without its blocks: `//regen` of FastAsyncWorldEdit works on several threads, and even one server gave three different results in five tries.
- **Chunk packets and anti-xray.** Paper's anti-xray hides ores in chunk packets on other threads, which read the palettes of live chunks. A [test](../integration-tests/chunk-packets.py) builds 392 packets in each of three worlds, reads them back like a client and changes blocks in the same chunks meanwhile. Without anti-xray and with engine mode 1 the packets of both builds were equal byte by byte. With the modes 2 and 3, which use random numbers, every block was the real one or one that the settings show instead of it. Three builds with one deliberate fault each failed the test.
- **Average tick rate.** A test server compared the flag with the average of five seconds in 240 ticks, while the server was slow and after that. Two builds with one deliberate fault each failed.
- **Unit tests.** 10,270 tests ran on the ARM64 guest with the v1.1.0-alpha JAR, and none failed.
- **Soak.** After 30 minutes on Windows x64 and a restart, all 900 blocks and 55 armor stands matched. The longest tick was a plain `save-all` with 854 ms. The v1.1.0-alpha JAR passed the same check on the [ARM64 guest](results/v1.1.0-alpha/arm64-soak.json), with a longest tick of 131 ms.
- **LuckPerms and startup.** The three-stage test passed with native mode OFF and SHADOW, and so did both startup checks. All passed again with `MaxTenuringThreshold=1` and compact headers on Windows x64.

## Limits

- The guest is a shared cloud machine. The test ran on three of its four CPUs with the lowest priority, next to other servers, and the scripted players used the same CPUs. The server thread waited 5–8 ms per tick for a CPU. No physical ARM64 Linux machine was tested.
- One run of 30 minutes does not show how a server behaves over days.
- Scripted players do not fight, build or craft, and no other plugins were installed. Their loopback connections used neither compression nor encryption.

## Reproduction

Compile `integration-tests/gameplay/GameplayProbe.java` against the Paper API and `SpawnProbe.java`, `SearchProbe.java`, `ShortcutProbe.java` and `GenerationProbe.java` from the other folders of `integration-tests` against the unpacked server JAR and its libraries. Package each with its `plugin.yml`. Use Linux, where the report also contains CPU waits.

```sh
python3 tools/benchmark/gameplay.py cache/mojang_26.3.jar GameplayProbe.jar round1.json --heap 2G --warmup 90 --seconds 180 \
  --server purpur=purpur.jar --server armora=server.jar --accept-eula
python3 tools/benchmark/gameplay_summary.py round*.json --base purpur --candidate armora \
  --limit "p99<=-3" --limit "over50<=-25%" --limit "monsters>=-10%" --limit "max<=+50"
python3 integration-tests/spawn-lookups.py server.jar cache/mojang_26.3.jar SpawnProbe.jar --accept-eula
python3 integration-tests/villager-search.py server.jar cache/mojang_26.3.jar SearchProbe.jar --accept-eula
python3 integration-tests/shortcuts.py server.jar cache/mojang_26.3.jar ShortcutProbe.jar --accept-eula
python3 integration-tests/generation.py old.jar new.jar cache/mojang_26.3.jar GenerationProbe.jar --accept-eula
python3 integration-tests/lost-light.py server.jar cache/mojang_26.3.jar --accept-eula
```

The test of world generation takes other surface rules with `--random-rules 1`, `--random-rules 1 --thin-layers` or `--edge-rules`, and flat bedrock with `--flat-bedrock`. With `--restart 3` both servers start a second time and generate more terrain around the saved chunks.

The tool runs the servers in the given order. Reverse the order in every second round, because the later server often finds a different machine load. Add JVM options after the JAR, as in `--server final=server.jar,-XX:+UseTransparentHugePages,-XX:MaxTenuringThreshold=1`. `TickProfile.java` splits a recording made with `--jfr` by server work.

On Linux the report also holds, for every tick, how long the server thread ran and how long it waited for a CPU, and every 50 ms how busy the whole computer was. `slow_ticks.py` names the main cause of each slow tick from these numbers: work, waiting for a CPU, the collector, or something else that blocked the thread.

```sh
python3 tools/benchmark/slow_ticks.py round*.json --all
```

A tick that waited for a CPU says more about the machine than about the server. If other programs share the machine, give the test a low CPU weight, but not the idle class. Linux treats a CPU that only runs idle work as free and puts woken threads there. In a trial of 60 seconds per server, the server threads of two builds waited 3.4 and 4.1 s in the idle class, and 2.0 and 1.2 s with the weight 1.
