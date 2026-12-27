# ArmoraMC validation record

## Changes in v1.1.0-alpha

The [comparison of ordinary play](gameplay.md) covers patches 0054 and 0055 against Purpur 2662. With ten scripted players on an ARM64 KVM guest, ticks over 50 ms fell by 27% in six rounds with default JVM options. With the new start command they fell by 60%, and by 36% when Purpur used the same options. These passed the limits fixed before the runs. An earlier series with other equal options reached 22% and narrowly missed them. Both patches are on by default. The spawn lookups passed 4.9 million comparisons without a difference. A Galaxy A23 showed no gain from the build alone, and no physical ARM64 Linux machine was tested.

The same document covers newer patches on the ARM64 guest, each measured against the build before it. Waking the network thread once per connection and tick (0056) cut ticks over 50 ms by 27%. Skipping spawn attempts for absent mobs (0057) cut them by 13%. Both passed their limits and are on by default. Shorter site and path searches (0058 and 0059) lowered the mean tick by 0.6 ms but missed the p99 limit by 0.3 ms, so they are opt-in. A path search gave the same result as the original code in 4,000 pairs of searches. Starting memory cleanups between ticks (0060) cut ticks over 50 ms by 48%. The p99 time from tick to tick fell by only 1.5 ms instead of the required 3 ms and answers were no faster, so it is opt-in too. Fewer new objects on the server thread (0061 to 0064) cut ticks over 50 ms by 17% and p99 by 5 ms and passed every limit. Three of these patches are on by default. Patch 0064 is opt-in, because a plugin that changes private fields of a mob could go unnoticed. World generation with less work (0065 to 0068) gives the same terrain byte for byte and needs 4.7% less CPU of the whole process for the same number of chunks, but both of its series missed limits for the tick time. A later series with limits that respect the noise found no harm. Leaner chunks (0070 and 0071) and a cheaper check for a lagging server (0072) cut ticks over 50 ms by 52% and collector time by 40%. Patch 0069 repairs a fault that Purpur has on ARM64: the light engine could lose light updates, because it saw a block before its palette entry. The current candidate contains the patches up to 0059.

The [player save comparison](arm64-spread-player-saves.md) covers patch 0053 on an ARM64 KVM guest with 20 idle players. With `spreadSaveAllPlayers` the median `save-all` fell from 116.7 ms to 7.4 ms. The following 40 ticks contained one over 50 ms after 1 of 50 saves, against 50 of 50 without it. File contents matched in all interruption checks. The patch also stops frequent `save-all` requests from starving queued chunks. Both switches stay off pending moving players and larger worlds.

The opt-in `permission trace` now keeps the latest check of each permission node and result, with a count, instead of the last 128 checks. A player's command tree checks about 100 nodes at once, which could push out the entry an operator was looking for. This was found while testing the first v1.1.0-alpha candidate on emulated ARM64 and is part of the current one. The standalone checks, 10,296 upstream unit tests and the three-stage LuckPerms test passed on Windows x64.

The [spread `save-all` comparison](windows-spread-save-all.md) covers patch 0052 in eight Windows x64 soaks. With `spreadSaveAll` the median tick running `save-all` fell from 240 ms to 61 ms, but the worst tick in the following 200 stayed near one second. Tick p99 and CPU were worse in three of four pairings. One of those coincided with load from other programs, and the other two are unexplained. All restarts matched their ledger, including two after a kill without a final save. The switch stays off.

The [Windows x64 release soak](windows-release-soak.md) ran ArmoraMC with every switch unset against Purpur 2662 in two paired 30-minute runs with a moving player over fresh terrain. All four runs restarted cleanly and matched a ledger of 900 block positions and 55 armor stands. No failed save or exception was logged. Tick p50 and p99, `save-all` stalls and CPU time varied more between rounds than between servers. Periodic `save-all` caused the longest ticks, 89 to 971 ms, in both servers.

The [Android ARM64 idle chunk ticket comparison](android-idle-tickets.md) covers patch 0051 across six Galaxy A23 JVMs and 120 measured forced saves. `idleChunkTickets` cut world files per save from 10 to 7 and data preparation CPU from 8.53 ms to 6.50 ms. Process writes fell 16% and pooled tick p99 fell 12.0%, but the median command did not improve (58.15 ms against 55.33 ms). Every stored forced ticket list, two restarts and the LuckPerms smoke test passed. The chunk loop got no code change: its cost is mostly the required snapshots of light-changed chunks. The switch stays off.

The [Android ARM64 chunks-first comparison](android-chunks-first.md) covers patch 0050 across 12 Galaxy A23 JVMs and 240 measured forced saves. `chunksBeforePlayers` overlapped chunk I/O with the player and global passes. The final chunk drain fell from 23.30 ms to 1.20 ms, the median command fell 48.3% and pooled tick p99 fell 38.6%. Adding staged player writes and fast player JSON cut the 60-command maximum from 173.97 ms to 94.03 ms. Save ticks still exceeded 50 ms. All per-world game time checks, four restarts and the LuckPerms smoke test passed. The switches stay off pending dedicated ARM64 Linux trials.

The [Android ARM64 early world data comparison](android-world-data.md) covers patch 0049 across 12 Galaxy A23 JVMs and 240 measured forced saves. With `earlyWorldData` the per-world saved-data wait fell from 17.97 ms to about 10 µs and the median command fell 20.4%. Adding `cacheDiskStore` made it 23.1% and lowered pooled tick p99 by 19.1%. Every save tick still exceeded 50 ms. Game time in each world's level overrides matched the last flush in all runs, four restarts passed, and the LuckPerms smoke test passed with both switches on. Both stay off pending dedicated ARM64 Linux trials.

The [Android ARM64 player JSON comparison](android-player-json.md) repeated the patch 0048 workload on a Galaxy A23. The median forced save took 3.7% less time and pooled tick p99 fell 2.9%. Both arms recorded 66 ticks over 50 ms out of 600. Both reloads passed. Keep the feature off pending sustained ARM64 Linux tests.

The [player JSON experiment](windows-player-json.md) covers patch 0048 across six Windows x64 JVMs, 120 measured forced saves and two pre-logout JSON reloads. Combined JSON time fell by 26.1%, while median command time and pooled tick p99 rose. The default is off.

The [file flush experiment](windows-file-flush.md) covers patch 0047 across nine Windows x64 routes and three repeated-save windows. Staging helped median player write time in the repeated test, but the first-command median regressed. Pairing region forces did not reliably improve total latency. Both options remain disabled. Pre-disconnect checks passed for current and backup player data, world metadata and 1,152 block positions.

The [partial drain experiment](windows-flush-assist.md) tested patch 0046 in twelve Windows x64 runs. Main-thread assistance reduced median partial drain time at both thresholds, but five of six paired commands finished later. All 1,536 pre-stop block checks passed. Leave `armoramc.assistPartialFlush` disabled.

The [live snapshot and queue comparison](windows-live-snapshot.md) covers nine Windows x64 routes and 1,152 pre-stop block checks. Patch 0045 reduced main-thread allocation. Shortening the queue also lowered mean task age, but the combined median command was 24.5% slower than the compact NBT control. Keep both options off.

The [compact NBT experiment](windows-compact-nbt.md) measured 12.0% less Java allocation during blocking saves across the two three-run medians on Windows x64. The 768 pre-stop block checks and 18 binary NBT cases passed. Every command still exceeded the tick budget. Patch 0044 stays opt-in pending physical ARM64 testing.

The [short-window-only comparison](windows-flush-short.md) isolated the queue threshold on Windows x64. The six runs passed 768 pre-stop position checks. The shared ARM64 host protection check stopped the attempted baseline, leaving no isolated ARM64 result. Keep the switch off by default.

The [live flush window comparison](arm64-flush-window.md) evaluates patch `0043` (`shareFlushPalettes` and `shortFlushWindow`) on top of `warmBlockData` and `flushSectionNbt` across nine ARM64 KVM trials, 1,152 pre-stop block checks and a Windows x64 LuckPerms 5.5.96 three-stage smoke test. Sharing singleton templates alone regressed median flush time (+5.53 ms), while combining it with the 32-item drain threshold beat baseline in 3/3 rounds (−15.21 ms median flush, 49.78 → 15.46 ms avg serialization wait, 91.48 → 7.91 ms final drain, 6.90 → 4.28 ms post-save p99); every blocking flush remained over 300 ms and `shortFlushWindow` was not isolated alone. Both switches stay opt-in and are absent from the original v1.0.0-alpha archive.

The [first edit and live flush comparison](arm64-route-flush.md) covers six new ARM64 KVM trials and 768 pre-stop block checks. Patches 0041 and 0042 are opt-in and are absent from the original v1.0.0-alpha archive.

## Newer Paper below Purpur 2662

2026-12-26 · Paper 26.3 from d03ab77e to 3ea487e4 (build 278) · patches 0073 to 0076

Purpur 2662 of 2 December is the newest Purpur build for Minecraft 26.3. Paper has published 15 commits for 26.3 since then. Ten of them protect a server from clients, for example from rays that never end, from login steps in the wrong order and from items that are too large. ArmoraMC takes all of them. Two of Purpur's patches needed new surroundings, both for explorer maps. The other files are unchanged.

[RayLoopChecks](../integration-tests/native/RayLoopChecks.java) sends 200,000 rays with tiny differences through a world. With the older Paper 995 of them never end. With the newer one all end, and no other ray changes.

Four changes come from newer versions, which have not reached Paper 26.3:

- **Shared block shapes** (Moonrise, 0073). Most block states have a shape that other states have too. Each shape is kept once. A started server without players keeps 152 MiB in 3.17 million objects instead of 235 MiB in 5.08 million ([live-memory.py](../integration-tests/live-memory.py), ARM64 KVM guest, two starts each). Nearly all of the difference are shapes and their caches. [ShapeSharingChecks](../integration-tests/native/ShapeSharingChecks.java) compares the shapes of all 35,723 block states with fresh ones.
- **Chunks that exist only for an entity** (Moonrise, 0074). An arrow or a boat can be faster than the chunks and get into one that is not loaded. If a plugin or a function moved the entity, this chunk stayed for ever. It unloads now. [unloading.py](../integration-tests/unloading.py) moves 89 pigs into six such chunks and finds each of them exactly once, also after a restart.
- **Chunks for clients with a short view distance** (Moonrise, 0075). A client that asks for 4 chunks got 157 of them, the original game sends 117. The same test checks seven view distances.
- **Removed block entities** (Paper, 0076). The server searched all ticking block entities for removed ones in every tick, also when none was removed.

An ARM64 KVM guest ran the usual load in eight rounds with the old and the new base. The mean tick went from 15.46 to 15.48 ms, p99 from 30.6 to 31.4 ms and ticks over 50 ms from 12 to 10. The CPU of the process stayed the same. That is inside the limits set before the runs. [Ordinary play](gameplay.md#purpur-and-the-newer-paper-on-four-cpus) compares this build with Purpur.

The complete build passed all unit tests on the ARM64 guest: 10,270 ran, none failed. Three more need Mojang's server, which the test unit there cannot reach. They passed on Windows, where 10,273 ran. [unloading.py](../integration-tests/unloading.py) passed with the same build on the guest.

## Pause of an empty server

2026-12-26 · patch 0077 · ARM64 KVM guest

`pause-when-empty-seconds` in `server.properties` pauses a server without players. Paper sets it to -1, so the pause is off until somebody turns it on. It works in Purpur 2662 and ArmoraMC as long as nobody changes the setting while the server runs. A plugin or the management API can do that, and then Paper made two mistakes, which 0077 corrects:

- If the setting became -1 during a pause, the server ran again but `Server.isPaused()` still said that it was paused.
- After such a change the next pause began at once instead of after the set time. It was missing in the log, and the worlds were not saved.

[pause.py](../integration-tests/pause.py) starts a server and changes the setting five times. It checks when each pause begins, its line in the log, the saved worlds, the game time and the tasks of plugins, and that a ping does not end a pause but a player does. The build before 0077 fails with six faults, the build with it passes. The class was compiled alone for that comparison. The [v1.1.0-alpha candidate](#v110-alpha-candidate) contains it and passes as well.

A pause stops the game time, but not the tasks of plugins. In an empty world without loaded chunks it saves little: the server thread needed about 4 ms of CPU per second during a pause and about 6 ms while running (three turns each).

## v1.1.0-alpha candidate

The [v1.1.0-alpha test package](releases/v1.1.0-alpha.md) is prepared locally and replaces the unpublished v1.0.0-alpha package. The [runtime manifest](../deployment/manifests/v1.1.0-alpha.json) pins its binaries. GitHub publication is separate.

The current candidate contains patches 0053 to 0078 and the newer Paper. Applying all patches from the beginning in a clean checkout gave the sources it was built from. All its checks ran on an ARM64 Linux KVM guest:

- 10,270 unit tests passed, and none failed.
- The [packaged JAR and NEON library](results/v1.1.0-alpha/arm64-linux.json) passed startup, LuckPerms and the library checks with the start options.
- A [30-minute soak](results/v1.1.0-alpha/arm64-soak.json) with the same options ended with a restarted world that matched all 900 block positions and 55 armor stands. 8 of 35,999 ticks exceeded 50 ms, the longest took 131 ms. The client now tells the server its view distance, so it got 17,245 chunks instead of 8,109 in the soak before.
- [generation.py](../integration-tests/generation.py), [chunk-packets.py](../integration-tests/chunk-packets.py) and [world-editors.py](../integration-tests/world-editors.py) found no difference to Purpur 2662. [spawn-lookups.py](../integration-tests/spawn-lookups.py), [shortcuts.py](../integration-tests/shortcuts.py), [villager-search.py](../integration-tests/villager-search.py), [pause.py](../integration-tests/pause.py) and [unloading.py](../integration-tests/unloading.py) passed.

villager-search.py failed once. One of eight free villagers could not be offered a far barrel, while all searches agreed with the original code. A villager finds no path while it is in the air, and the test did not allow for that. This is the likely cause, but 300 further questions did not catch another such moment. The test now counts only villagers that can start to walk, and passed. The candidate did not run on Windows.

[Four rounds each](gameplay.md#the-v110-alpha-jar-against-purpur) compared this JAR with Purpur 2662. Ticks over 50 ms fell from 238 to 28 with thirty players and from 33 to 3 with nine.

The candidate from 2026-12-24 (JAR `95d3feb9…`) contained patches 0053 to 0059. It passed the same package checks and a soak with 10 ticks over 50 ms.

The candidate from 2026-12-23 (JAR `4aef4c28…`) contained patches 0053 to 0055. It passed startup and LuckPerms on Windows x64 and the same ARM64 checks. Its record said that the ARM64 soak used the new start options, but the soak driver ignored them, so it ran with default JVM options and had 18 ticks over 50 ms. The driver now takes such options as arguments and stores them in the result. The same soak on Windows x64 [did not finish](windows-release-soak.md#later-changes) because the server stopped responding on a PC that was out of memory.

An earlier candidate (JAR `6104437f…`) from 2026-12-22 passed a [30-minute soak on Windows x64](results/v1.1.0-alpha/windows-soak.json), forced saves on a [Galaxy A23](results/v1.1.0-alpha/android-a23.json) and the package checks on [emulated ARM64 Linux](results/v1.1.0-alpha/arm64-emulated.json). These were not repeated.

## v1.0.0-alpha release plan

The [v1.0.0-alpha test package](releases/v1.0.0-alpha.md) is prepared locally. GitHub publication is separate. The [runtime manifest](../deployment/manifests/v1.0.0-alpha.json) pins its binaries.

The [local player route](player-route.md) covered all three JARs on Windows x64. The native SHADOW run there used a Windows scalar build. The [Linux ARM64 KVM report](arm64-alpha-route.md) covers the exact archive and its NEON library. The [Stage 4 screening notes](stage4-screening.md) describe a separate experiment. Repeated moving-player tests on physical ARM64 remain outstanding.

### Internal checkpoints

- [x] **Save stalls.** Repeat the [fixed-world replay](arm64-flush-replay.md) with reporting deferred until after the 240 follow-up ticks. Keep the first tick in the results. Investigate the watchdog reports during all nine blocking saves and verify completion and recovery. Completed in the [deferred flush-stall replay](arm64-flush-stalls.md) and [clean-loaded-chunks replay](arm64-flush-clean.md) on ARM64 KVM; switches stay opt-in pending physical ARM64 and multi-player validation.
- [x] **Single-player screening.** The [nine ARM64 KVM routes](arm64-alpha-route.md) compare the candidate, previous alpha and upstream Purpur with the same moving test client. The candidate still shows long stalls before and during saves.
- [ ] **Physical gameplay.** Profile [chunk loading and block edits](gameplay-native-review.md) with multiple moving players under the [same ARM64 workload](benchmarking.md#performance-priority). Separate KVM results from physical hardware measurements.
- [x] **Release candidate.** The [ARM64 KVM checks](arm64-alpha-route.md) passed with no plugins and with LuckPerms, including loopback login, permissions, restart and world recovery. Java fallback and NEON SHADOW passed. Native acceleration remains OFF by default and plugins remain optional.
- [ ] **Single public package.** Pin the runtime commit and file hashes in `deployment/manifests/v1.0.0-alpha.json`. Prepare release notes with known limitations and update the five language editions of the download and installation guides together. Verify the [packager](../tools/package_release.py) output, checksum and clean installation before publishing the GitHub prerelease.

### Internal results from v0.5.0-alpha development

The [Stage 2 chunk-load report](arm64-chunk-load.md) evaluated patch `0038` (`DirectSectionDecode`, `BlockCounting`, and additive ABI 1 `mc_count_palette4*` Zig/NEON kernels) on ARM64 KVM with `cleanLoadedChunks` held off and standard DEFLATE. In the 12-JVM isolated microbenchmark on 6,791 real 4-bit terrain sections, Zig+FFM cut unthrottled floor time from 64.09 ms (Moonrise) to 17.02 ms (scalar, 3.77×) and 16.33 ms (NEON, 3.92×) with 0 B heap allocation (vs 3,242,336 B). In the 14-JVM end-to-end reload benchmark, live `shadow` passed 84,000 `DirectSectionDecode` and 7,773 NEON `recalcBlockCounts` checks (0 fallbacks, 0 mismatches), and all 14 trials passed 1,344 marker and 11,102 neighbor recovery checks (`ef9fd94b`, `oom_kill = 0`). `direct` reduced primary peak heap by 6.13% (−28.41 MiB, 3/3 rounds), follow-up mean heap by 7.00% (−34.98 MiB, 3/3 rounds), `chunkP99Ms` by 5.38% (2/3 wins), and total CPU by 1.23% (2/3 wins), while `loadTickP99Ms` rose +36.92% and `loadOver50` rose 33 → 57. `neon` ran 23,319 native 4-bit counts (0 fallbacks/mismatches) but raised total CPU by +4.28% and mean RSS by +25.18 MiB (+2.81%), and `combo` lowered `chunkP99Ms` by 10.60% (2/3 wins) and peak heap by 6.67% with higher `loadTickP99Ms` (+32.45%). All Stage 2 switches remain off by default.

The [clean-loaded-chunks replay](arm64-flush-clean.md) tested patch `0037` (`-Darmoramc.cleanLoadedChunks=true`) across nine ARM64 KVM reload JVMs on one frozen world with standard DEFLATE and deferred reporting. Avoiding redundant dirty marking on cleanly loaded chunks (`737 / 952`, 77.42% per run) and initializing absent entity chunks (`914–917` empty `DELETE` writes skipped per run) cut mean `save-all flush` time from 11.939 to 6.372 s (−46.63%, 6.326 s with `cleanhigh`), eliminated all watchdogs (0/3 vs 3/3), lowered serializations by 43.83% (2,852 → 1,602) and total CPU by 10.60% (85.03 → 76.02 s; 74.13 s `cleanhigh`), with unchanged region payload sizes (564 sectors). Returning 5.57 s earlier exposed unfinished background neighbor loads during ticks 1–240, raising pooled follow-up p99 from 16.03 to 59.51 ms (`clean`) and 63.14 ms (`cleanhigh`) while cutting first-tick max from 174.09 to 4.94 ms (`clean`) and 8.44 ms (`cleanhigh`). All 960 marker checks, 7,930 untouched neighbor chunk checks, and real-class `ChunkAccess.tryMarkSaved()` PDC checks passed. The switch remains off by default.

The [deferred flush-stall replay](arm64-flush-stalls.md) tested patch `0036` (`-Darmoramc.flushDeflate=true`) across 15 ARM64 KVM reload JVMs on the same frozen world with reporting deferred past the 240-tick window. Combining live-flush priority and level-1 DEFLATE (`boost`) reduced mean flush time from 11.621 to 8.898 s (−23.43%) with 0 watchdogs and lowered total CPU from 80.45 to 72.99 s (−9.27%), while `fast` alone reached 10.250 s (−11.80%). However, normal priority kept the lowest pooled follow-up p99 (19.36 vs 29.60 ms `fast` and 41.47 ms `boost`), and fast DEFLATE grew marker payloads by 20.52% (564 to 597 sectors). All 1,536 pre-shutdown marker checks (1,440 reload edits + 96 capture) and zlib header flags passed. Both switches stay off.

The [fixed-world replay](arm64-flush-replay.md) compared three priority policies in nine ARM64 KVM reload JVMs. Limiting promotion to the first half of the holder traversal reduced post-save p99 from 38.41 to 27.44 ms versus full promotion. Normal priority had the lowest pooled post-save p99 at 10.21 ms. All 864 marker checks passed. The two priority switches remain off.

The [gameplay native review](gameplay-native-review.md) identifies section block counting and palette expansion as profiling targets. The local disk census measures possible input shapes only. Player performance remains unverified.

The [live flush priority comparison](arm64-flush-priority.md) shortened mean forced save time after reload by 10.03% in three ARM64 KVM pairs. All six reloads still triggered the watchdog. Pooled tick p99 during the subsequent 240 ticks per run rose from 27.47 to 68.33 ms. All 576 markers survived. Priority promotion remains off.

The [normal terrain and NBT comparison](arm64-section-nbt.md) recovered all 576 target chunks in six ARM64 KVM trials. Reusing singleton palettes lowered reload request p99 by 4.98% but increased generation request p99 by 8.64%. All six reload flushes triggered watchdog reports. The option remains off. A longer NEON comparison retained the existing kernel.

The [Zig NEON readout experiment](arm64-native-readout.md) observed 13,085 readouts with zero mismatches or fallbacks in an ARM64 SHADOW trial. Sparse and dense microbenchmarks improved while uniform runs regressed. Java remains the default.

The [mixed ARM64 read and save comparison](arm64-mixed.md) completed 21,600 ticks on KVM. Parallel world flushes cut over-budget ticks from 102 to 65 versus default ArmoraMC. Save p99 rose 18.45% and concurrent read p99 rose 6.37%. All nine pre-shutdown recovery checks passed. The feature remains opt-in.

The [ARM64 forced world save comparison](arm64-world-flush.md) reduced total command time by 17.74% and median tick p99 by 14.38% across three KVM pairs. Ticks over 50 ms fell from three to two. All 12 block and plugin-data recovery checks passed. The worst tick increased in two individual pairs, and the feature stays opt-in pending physical hardware and plugin tests.

The [ARM64 ticket write experiment](arm64-ticket-writes.md) skipped 1,080 identical writes in three trials. A 554.30 ms tick in the third trial and a 5.71% increase in total forced save time warrant further investigation. Forced chunk persistence, synthetic portal expiry and all 14 block recovery checks passed. The feature remains off by default.

The [ARM64 main-thread profile](arm64-flush-phases.md) found that per-world saved data consumed 59.6% of command time across 360 forced saves. Two more diagnostic runs measured 14.88 and 15.08 ms per command waiting for saved-data writes. All ten block recovery checks passed. These tests used a separate diagnostic agent and leave runtime defaults unchanged.

The [sustained ARM64 compression comparison](arm64-compression-soak.md) measured 6,000 ticks and 600 blocking saves per policy on KVM. Default, forced level 1 and queue pressure recorded 0, 1 and 2 ticks over 50 ms respectively. All six reload checks passed. Forced level 1 reduced CPU time by 11.54% in this run. Both experimental policies remain opt-in.

The [ARM64 queue-based DEFLATE experiment](arm64-save-queue.md) passed two of three timing pairs. Median save time fell 4.95% and tick p99 fell 11.19%, with a 2.75% increase in JVM CPU time. All six worlds passed both reload checks. The experimental policy remains off by default.

The [ARM64 chunk batching comparison](arm64-chunk-batch.md) reduced median full chunk snapshots by 7.34% and encodes by 5.75%. Tick p99 increased 23.63%. All six trials passed both reload checks, but only one pair passed the timing screen. The delay and its counters remain off by default.

The [ARM64 tick budget test](arm64-tick-autosave.md) ran three paired trials on a KVM guest with ext4. Median JVM CPU time fell 5.26%, while tick p99 increased 9.39% and save time increased 1.58%. All six trials passed both world checks. Keep the fixed policy. The [x86-64 Btrfs comparison](tick-autosave.md) also passed zero of three timing pairs.

The [Zstd fast trials](zstd-fast.md) repeated the MCA codecs three times each and compared two autosave configurations separately. All eleven disposable worlds and both pre-shutdown region captures passed the restart checks. The checkpoint experiment increased CPU time and the worst tick. No production configuration changed.

The [mounted Btrfs comparison](mounted-storage.md) covered eight settings and a separate thread diagnostic under WSL2 on x64. All nine worlds reopened with default settings and passed the 98,688-position check. All nine images passed read-only filesystem checks. Each setting ran once. No live player or ARM64 Btrfs test was performed.

The [ARM64 ext4 and offline Btrfs experiments](region-layout.md) completed one additional compression pair and 60 image restore checks. The ARM64 VM used virtual storage. All Btrfs images were created separately on x64. No production volume, server setting or world format changed.

The [Windows compression comparison](windows-compression-soak.md) exercises the published v0.4.0-alpha runtime with the new paired storage runner. The results cover restart integrity and local NVMe testing. Linux ARM64 performance on physical storage remains open. Native acceleration stays OFF and fast region compression remains opt-in.

The [offline sector estimator](benchmarking.md#estimate-sector-use-before-changing-compression) processed 933 chunks from four copies of the synthetic overworld's region files. The files had identical SHA-256 hashes before and after inspection. The Java 25 regression check exercised a one-to-two-sector transition, overlapping and out-of-bounds allocations, an external chunk, truncated data, trailing data and a bad zlib header.

Linux under WSL passed 80 benchmark and nine operations tests. Windows passed 73 benchmark tests. Seven were skipped because the symlink, POSIX locking and Python 3.14 Zstd tests were unavailable there.

## v0.4.0-alpha

The [release manifest](../deployment/manifests/v0.4.0-alpha.json) pins the tested Paperclip JAR from runtime commit `47621d0`, the stripped ARM64 library and the default configuration. Later changes cover the probe, benchmarks, packaging and documentation. See the [release notes](releases/v0.4.0-alpha.md) for installation and the scope of the performance claims.

### Worker and compression combinations

The [four-setting ARM64 comparison](arm64-worker-matrix.md) completed 16 independent timing runs and four separate JFR diagnostics. All timing runs used the same server, MCProbe and seed hashes. The first round verified 98,688 block positions per setting after restarting under default settings. Level 1 passed the paired timing rule at each fixed worker count. The combined switch from one worker with default compression to two with level 1 passed only one pair. Production settings remain unchanged.

Linux passed 56 benchmark and nine operations tests. Windows passed 54 benchmark tests with two skips. The standalone Java check for GC pauses crossing tick boundaries passed. The diagnostic plugin was rebuilt to record tick times. The timing runs used the earlier plugin from the sustained worker experiment.

### Sustained worker comparison

The [ARM64 worker comparison](arm64-worker-soak.md) reused runtime `47621d0` and varied only the Moonrise worker count in test JVMs. Two JFR diagnostics and two untraced runs completed. Each sustained run saved 600 times and reopened under default settings with all 98,688 checked positions intact. A Windows x64 three-window smoke test also passed. Linux passed 51 benchmark and nine operations tests. Windows passed 49 benchmark tests with two skips. No deployment defaults changed.

### Opt-in region compression

Runtime `47621d0` adds the [level 1 region write option](architecture.md#experimental-region-compression). The tested Paperclip JAR has SHA-256 `5b931cf424c6d88292aeb9541feb72906b1921d80de8ec12015ea4fcd4dfe3d6`. The same JAR was used for both compression settings.

- The offline Gradle build passed. On JDK 25 the standalone stream test passed all four combinations of stage recording and fast compression. It checks byte equality with a fresh reference compressor at the selected level, decompression, event counters and cleanup.
- On Windows x64, each variant saved the varied world. Both reopened at the default compression level and verified 98,688 block positions. The 16 selected chunks occupied 24 sectors in each run. Compressed payloads totaled 57,398 bytes with default compression and 66,058 bytes with level 1. Windows did not report filesystem block allocation.
- Windows also passed plugin-free startup with default compression. With fast compression enabled, LuckPerms 5.5.96 passed all three scalar SHADOW integration stages. Startup failed as expected when a configured required plugin was missing.
- Linux passed 47 benchmark and nine operations tests. Windows passed 45 benchmark tests with two skips. The runner rejects a wrong compression setting, incomplete varied workload, overlapping sector allocations, invalid streams and missing restart evidence.
- The [ARM64 comparison](arm64-deflate.md#paired-server-trials-on-varied-chunks) passed both timing criteria in two of four pairs. Both first-round worlds reopened under default compression and verified 98,688 positions each. The option remains disabled by default.

### Stage diagnostics and offline compression

The [edit position and DEFLATE experiments](arm64-deflate.md) used the same runtime with a new MCProbe. Both edit positions passed clean restart checks on Windows and ARM64. The separate Java benchmark checked compression round trips and reuse equivalence on 16 synthetic chunks. Linux passed 41 benchmark and nine operations tests. Windows passed 39 benchmark tests with two skips and the standalone synthetic region check. No server setting changed.

Runtime `079e28b` adds opt-in save stage events. The Paperclip JAR has SHA-256 `ccab5151f294174ed9f11559be6f8c8b04e76ffd29540aa8bb417a71feb47506`. The [ARM64 save stage report](arm64-save-stages.md) covers three independent diagnostics with native acceleration OFF.

- The offline Gradle build passed. Reapplying patch 0025 to its parent reproduced all three built sources. With stage profiling both disabled and enabled, the standalone JDK 25 test checked byte-identical DEFLATE output, recording counts and cleanup.
- The Windows x64 and first ARM64 diagnostics each verified 384 edited block positions after a clean restart. Windows also passed plugin-free startup, the three-stage LuckPerms 5.5.96 integration test in scalar SHADOW with flush signaling enabled, and rejection of a missing required plugin.
- Linux passed 36 benchmark and nine operations tests. Windows ran 34 benchmark tests with two skips. Stage recording is disabled by default. The results do not qualify a new optimization for activation.

### Earlier flush and readout controls

Runtime commit `c8ced7c` adds the opt-in region flush signal. The Paperclip JAR has SHA-256 `2a6487c7126dd5e2aa853ee1dcb1019c538a5330cd4c61dc1861c5b6608c6b85`. The normal full flush loop remains the default. See the [ARM64 controls and diagnostics](arm64-save-controls.md) for the two separate experiments.

- The offline Gradle build passed, including the Zig tests. Applying patch 0024 to its parent reproduced the built Java source. RegionFlushChecks passed 2,000 completion races per JVM at 1, 4 and 16 processor slots, plus interrupted waiters, multiple waiters and early notifications.
- Windows x64 passed plugin-free startup with the default flush loop. With signaling enabled, a three-stage LuckPerms 5.5.96 run in scalar SHADOW mode passed permissions, reconnect, save and restart checks. A missing required plugin blocked startup.
- Separate Windows fixtures using native OFF with polling and signaling each verified 384 edited positions in 16 chunks after a clean restart. These tests do not cover abrupt power loss. Linux passed 33 benchmark and nine operations tests. The ARM64 trials used no LuckPerms or real players.

## v0.3.0-alpha

The tested Paperclip JAR was built from runtime commit `04940e8` with JDK 25 and Zig 0.15.2. Reapplying feature patch 0023 to its parent produced the same Java source. The follow-up patch formatting and benchmark changes leave the runtime unchanged.

- Windows x64 passed startup without plugins and rejection of a missing required plugin. The three-stage LuckPerms 5.5.96 test covered login, permission changes, explicit denial, reconnect, restarts and world persistence. The first SHADOW save reported 161 scalar comparisons, zero mismatches and zero fallbacks.
- Windows x64 passed the scalar FFM tests and 10,412 readout checks per setting. Linux ARM64 passed scalar and NEON FFM checks with 10,000 seeded inputs each, edge cases, concurrent calls and intentional failure tests. The [split report](benchmark-v03.md) covers the server and Java readout measurements.
- Linux passed 18 benchmark-tool tests and nine operations tests. These include rejection of missing setup saves, stalled native counters and invalid workloads.
- Paperclip SHA-256 `1210cf9f660b613cb03a0c67c0971329a163a10a2ded1dc78ee91ac362c48912`. Stripped ARM64 library SHA-256 `fc210b0fd945b5b66cd03e0ec08933e11fbee354a3b431b0cc3a8e5d7d069966`.

## v0.2.0-alpha

The runtime was built at `f53e86e`. Gradle assembled the Paperclip JAR, built the host and Linux ARM64 libraries, and ran the Zig tests. The [GitHub Actions run](https://github.com/Coozzi/ArmoraMC/actions/runs/49314699247) also exercised the benchmark and operations tests, host FFM validation, and ARM64 cross-compilation.

- Windows x64 with JDK 25 passed Java/FFM regression checks at 1, 4, and 32 processor slots. The local server passed plugin-free startup, the explicit missing-plugin check, and the three-stage LuckPerms SHADOW test. The first save reported 158 comparisons with no mismatches or fallbacks.
- Linux ARM64 passed the scalar and NEON correctness checks. See the [nine server trials and batch timings](benchmark-v02.md) for the results and limitations. Full production load and physical disk behavior remain unverified.
- The tested Paperclip JAR has SHA-256 `7d683cd59b5a0e6786873fe5d2a7b334d6af638b06c9ab98545152a8374b2e32`. The stripped ARM64 library has SHA-256 `fc210b0fd945b5b66cd03e0ec08933e11fbee354a3b431b0cc3a8e5d7d069966`.

## v0.1.1-alpha

On Windows x64 with JDK 25.0.3 and Zig 0.15.2, the patch application, native tests, and ARM64 package build succeeded. A fresh local server started without any plugins, identified itself as ArmoraMC, and reported no required plugins with acceleration OFF. The Linux management tools passed nine tests in WSL.

A separate compatibility fixture explicitly required LuckPerms 5.5.96. Both console command names worked, and the test client passed login, permission changes, event cancellation, reconnect, world save, and two restarts. Removing LuckPerms from a copy of that fixture blocked startup as configured.

The Paperclip JAR reports the runtime source commit `3caf6b7`. Its SHA-256 is `e91e487cd4055792d63194ecf0ada6bdb0af0a263ead2a26ebba42b5ed4fc58c`. ARM64 hardware performance was not measured again for this release.

## v0.1.0-alpha

The GitHub `v0.1.0-alpha` runnable ZIP differs in composition from the local test bundle below. The public release provides a LuckPerms installation script and removes the debug path from the native library. The 10 loaded ELF sections and four public symbols were confirmed to match the original. The public library SHA-256 is `ed79b7bf6546e7ff2e3236e1281e7fa111ac20836e29f15705437f2325bf9d2e`. Use the release's `SHA256SUMS` to verify the ZIP.

2026-12-14 · Purpur #2662-based · LuckPerms Bukkit 5.5.96 · JDK 25.0.3 · Zig 0.15.2

The SHA-256 of the local validation bundle, `build/MCServer-26.3-dev-linux-arm64.zip`, is `72bf167f9207bb104f4a953049b32695960ef76e2cf745814053d46bd18652d3`. Hashes of the server JAR, libraries, configuration, and LuckPerms JAR extracted from the ZIP matched the build directory. The ZIP contains no EULA acceptance file or user data.

## Validation performed

| Item | Result |
|---|---|
| Gradle 9.8.0 | applyAllPatches, applyPaperSingleFilePatches, assembleMcServer succeeded |
| Zig | Two tests passed on Windows x64 and two on QEMU Linux AArch64. Palette tests included 10,000 fixed-seed cases and boundary values |
| Binary | AArch64 ELF, four public functions, NEON ushr and xtn instructions confirmed |
| JDK FFM | Compared with the actual fork's SimpleBitStorage and a Windows x64 DLL. Passed 10,000 random cases, invalid ABI configuration, missing library, range errors, comparison mismatches, and concurrent execution |
| Original Purpur | Independent local login, permissions, world save, and two restarts passed |
| Required plugin removal | Confirmed LuckPerms missing-plugin diagnostic. Blocked before reaching connection-ready stage |
| Linux operations tools | Seven tests passed in WSL. Covered locking, tampering, paths, rollback, JAR and simulated failure handling. systemd unit syntax checked |
| Pre-operation diagnostics | doctor passed in the actual test folder. Confirmed LuckPerms optional dependency and dynamic code warnings |

## Fork integration results

On Windows 11 x64, a new isolated world was prepared for each mode. A non-admin connected on 127.0.0.1 using the protocol 777 test client. Group inheritance, explicit denial, removal, event cancellation, reconnect, saved blocks, permission revocation, and restart were verified. The figures below were read from the status command on the first run. Chunk counts differed between runs, so the times cannot be directly compared.

| Mode | Path | Targets | Native calls | Result |
|---|---|---:|---:|---|
| OFF | Java | 160 | 0 | All 3 stages passed |
| SHADOW | Java + Zig scalar | 160 | 160 | All 3 stages passed, 0 mismatches |
| NATIVE | Zig scalar | 161 | 161 | All 3 stages passed, 0 exception fallbacks |

A separate SHADOW repeat test ran 12 saves over 120 ticks. It recorded 1,336 comparisons, 0 mismatches, 0 exception fallbacks, 687.55ms total save-command time, and 79.97ms tick p99. During forced saves, p99 exceeded 50ms. This single measurement does not determine performance improvements on the target hardware or TPS under normal load.

These benchmarks were performed on the MCServer v0.1.0-alpha codebase before the ArmoraMC rebrand.

## Remaining validation

The [ARM64 Linux VM test](arm64-vm.md) and [Android ARM64 device results](android-a23.md) are documented separately.

Storage performance, operational load, and long-term stability on a dedicated physical Linux ARM64 server, actual systemd failure behavior, and external authenticated connections remain unverified. Acceleration defaults to OFF. Follow the [measurement procedure](native-abi.md).
