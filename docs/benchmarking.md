# Reproducing the ArmoraMC comparison

The [split comparison](benchmark-v03.md) measures generation and storage in separate windows. The [earlier combined comparison](benchmark-v02.md) uses a single window. Both compare upstream Purpur with ArmoraMC OFF and NATIVE. Never point the runner at a production directory.

## Performance priority

ArmoraMC's primary optimization goal is sustained gameplay performance on physical ARM64 Linux. Start with a profile of the target workload and identify what makes players wait. Choose the optimization with the largest repeatable improvement under the same CPU, memory and storage constraints.

1. Compare the current default and the candidate with the same world, plugins, JVM settings and workload. Repeat paired trials and vary execution order. Include upstream Purpur when evaluating a release.
2. Report sustained TPS, tick p99, the longest tick and the number of ticks over budget (50 ms at 20 TPS). At the TPS cap, use these latency measures to distinguish candidates. For capacity claims, increase load and measure how much each candidate sustains at the same tick target.
3. Report the affected operation's latency and throughput with JVM CPU time, memory and I/O. For asynchronous work, include queue age, final drain time and reload checks. Moving work outside a timing window can conceal a backlog.
4. Prefer a repeatable gameplay gain within the resource budget, even if it costs some CPU. When results are indistinguishable, prefer lower resource use. Verify world and plugin behavior and apply the existing feature-specific activation checks before changing defaults.

The [mixed play load](gameplay.md#reproduction) is the default workload for step 1. It runs several servers one after another and judges the paired differences by limits that you set in advance. Reverse the order in every second round. `slow_ticks.py` then says whether the slow ticks came from work, from waiting for a CPU or from the collector.

## Build a disposable seed

Use the tagged source checkout on Linux ARM64 with JDK 25, Python 3.10 or later, and Zig 0.15.2. Build the [ARM64 package](architecture.md). Obtain the exact Purpur 26.3 build 2662 Paperclip JAR from the upstream project. Confirm its SHA-256 matches `7de4b76859d6611764c250833d5f658166f8a756440c01a27904d2400cf7a1d3`. Keep it outside the seed directory.

Follow the [compatibility test instructions](compatibility.md) in a new directory. Use the test fixture only if you have accepted the Minecraft EULA. Finish all three smoke stages and check that the server has stopped. This creates the synthetic flat world with seed 2662. The preparation tool copies its world, Minecraft cache, loopback settings, test whitelist, and MCProbe into a new seed. It excludes LuckPerms and resets native mode to OFF.

```sh
python3 tools/benchmark/prepare_compare.py /srv/mcserver-tests/shadow /srv/mcserver-tests/comparison \
  --library build/mcserver/libmc_native.so
```

Use a **fresh output path** for every new seed and report. The stop check is an additional safeguard on Linux. It cannot prove that a directory is safe to use. The fixture uses offline authentication and must stay isolated.

## Run all three modes

Use a private test environment with loopback only, no published ports, a separate temporary directory, and adequate resources. The JVM heap is limited to 2,150 MiB. Apply any overall CPU and memory limits outside the JVM. To reproduce the storage conditions in the report, set `TMPDIR` to a private, writable tmpfs with at least 768 MiB available.

```sh
python3 tools/benchmark/compare.py /srv/mcserver-tests/comparison \
  /srv/mcserver-tests/purpur.jar build/mcserver/server.jar \
  --rounds 3 --split --output comparison.json
```

The runner starts one JVM at a time. It uses fresh copies of the template for every trial and rotates the order across three rounds. Use `--rounds 6` to include the reverse order of each rotation so every permutation runs once. Only the temporary NATIVE copy receives the test approval flag. The runner checks bootstrap identity, save count, mode, native calls, fallbacks, and mismatches. It refuses to overwrite a report.

Use the MCProbe built from this checkout. With `--split`, each phase has 100 warm-up ticks and 120 measured ticks in the same JVM.

1. `mcprobe generate` checks that the 4 × 4 target area starting at chunk (1600, 1600) is untouched. It requests one chunk every seven ticks until all 16 are pinned by plugin tickets. It issues no save commands.
2. `mcprobe storage` runs one unmeasured flush. After the warm-up it checks that all 16 chunks are still loaded. It edits a different layer every ten ticks and runs 12 measured `save-all flush` commands.

Use `phaseMetrics` and `phaseMedians` for separate timings. In split reports, `metrics`, `medians`, effective TPS, CPU percentage and the native review decision refer to storage. Subtract `statusBeforeStorage` from the final counters to exclude generation and the setup flush. RSS is the process high-water mark before shutdown. Without `--split`, the original test generates all 16 chunks on the first measured tick and includes generation in the save workload.

## Compare runs within each round

Recalculate results from the archived samples without starting a server or changing the original reports.

```sh
python3 tools/benchmark/paired.py docs/results/v0.2.0-alpha-comparison.json
python3 tools/benchmark/paired.py docs/results/v0.3.0-alpha-comparison.json
```

Pair OFF and NATIVE by round number. Each change is `100 × (NATIVE − OFF) / OFF`. Negative values mean less time. A pair passes if saving takes less time **and** tick p99 increases by at most 2%. New reports require both the previous conditions on group medians and a strict majority of passing pairs before manual review. Ties fail the majority check. This is a screening rule for small samples, not a statistical significance test. Automatic activation stays off.

| Archived workload | Median paired save change | Median paired tick p99 change | Pairs passing both checks |
|---|---:|---:|---:|
| v0.2 combined | +0.8% | +9.0% | 0/3 |
| v0.3 storage | +7.9% | −17.9% | 1/3 |

The v0.3 group medians were 681.29 ms for OFF and 627.25 ms for NATIVE, a 7.9% decrease. The three within-round changes were +7.9%, −7.9% and +16.9%. Their median is a 7.9% increase. The two calculations answer different questions. Neither archived run passes the new consistency check.

## Isolate Java readout on a server

Compare the [Windows control experiment](readout-windows.md) with the [ARM64 follow-up](arm64-save-controls.md). Both used the same v0.3.0-alpha runtime for readout.

Use a fresh MCProbe built from this checkout and a server containing patch 0023. The test-only console command `mcprobe readout` checks the setting loaded by the server class. A missing or unexpected setting aborts the trial. This comparison uses the same server JAR and native mode OFF for both variants. It can run without Zig or an ARM processor.

```sh
python3 tools/benchmark/prepare_compare.py /srv/mcserver-tests/shadow /srv/mcserver-tests/java-seed --java-only
python3 tools/benchmark/readout_compare.py /srv/mcserver-tests/java-seed build/mcserver/server.jar \
  --rounds 4 --output readout-server.json
python3 tools/benchmark/paired.py readout-server.json
```

The runner also accepts a standard comparison seed. Each round measures two fresh JVMs. Odd rounds run GENERAL first and even rounds run SPECIALIZED first. The runner sets `armoramc.disableUniformReadout` to true for GENERAL and false for SPECIALIZED. It checks the server and probe hashes before and after the run. Use an even number of rounds, at least four. The paired analysis uses the storage window and treats GENERAL as the baseline. It makes no decision about NEON.

## Diagnose region flush waits

Build the candidate JAR with patches 0023 and 0024 and prepare a Java-only seed using the new MCProbe. For the timed comparison, both variants use the specialized readout and native OFF. POLL keeps the original full flush loop. SIGNAL enables `-Darmoramc.signalRegionFlush=true`. The probe checks both settings in the running JVM.

```sh
python3 tools/benchmark/readout_compare.py /srv/mcserver-tests/java-seed build/mcserver/server.jar \
  --flush --rounds 4 --output flush-server.json
python3 tools/benchmark/paired.py flush-server.json
```

Run Java Flight Recorder (JFR) separately. These runs include instrumentation overhead. Each starts a fresh server on a disposable copy and records only the storage phase after the setup flush. The optional restart reads back 384 block positions in the 16 edited chunks after clean shutdown.

```sh
for mode in POLL SIGNAL
do
  python3 tools/benchmark/trace_saves.py /srv/mcserver-tests/java-seed build/mcserver/server.jar \
    --mode "$mode" --verify-reload --output "trace-$mode.json"
done
```

- `wallNs` measures each synchronous save command. `serverCpuNs` uses the JVM thread CPU clock, which can have coarse resolution.
- `waitNs` counts the overlap of server-thread park and monitor-wait events with those commands. `flushWaitNs` is the subset with a full Moonrise region flush on the stack. These waits include real work by other threads.
- `monitorNs` covers server-thread monitor contention. These three JFR event types use a 100 µs threshold. `gcPauseNs` counts overlapping GC pauses. Do not add the fields together. For example, GC can occur while the server thread is parked.
- `samples` groups Java execution samples from any thread during the save windows by the first recognized stack frame. The requested sampling interval is 2 ms. Counts are approximate and do not assign elapsed time to a method.

The probe deletes its temporary recording after analysis. Reports contain counters and categories only. A diagnostic report cannot enter the paired timing gate.

### Measure chunk save stages

Use a JAR with feature patch 0025 and the matching MCProbe in a disposable Java-only seed with default DEFLATE compression. The `--stages` option enables `-Darmoramc.profileSaveStages=true` in the recording JVM. A restart uses the regular server settings. Save each report under a new name.

```sh
seed=/srv/mcserver-tests/java-seed
for run in 1 2 3
do
  reload=
  if [ "$run" = 1 ]; then reload=--verify-reload; fi
  python3 tools/benchmark/trace_saves.py "$seed" build/mcserver/server.jar \
    --mode POLL --stages $reload --output "run$run.json" || exit 1
done
python3 tools/benchmark/stage_summary.py run1.json run2.json run3.json
```

The v2 diagnostic groups chunk-data events fully contained in each measured save window. It excludes separate entity and POI region tasks. The four stages must report matching counts in all 12 windows, each with at least 16 tasks. A forced save can include more chunks than the probe edited. Counts alone cannot identify individual chunks. The optional restart checks the actual edited positions.

| Stage | What the work timer measures |
|---|---|
| `snapshot` | Copying live chunk state into a serializable snapshot on the server thread |
| `serialize` | Turning the snapshot into a tag tree |
| `encode` | Preparing the region write, including NBT output and compression |
| `write` | Completing the region write, including any synchronous flush inside the task |

The queue timer starts at submission and ends when the worker starts the measured work. Snapshot has no queue. Work timers measure elapsed time and can include preemption. The DEFLATE timer covers inner stream writes and close, including finalization. It is part of encode time. `inputBytes` counts bytes passed to that stream before compression.

The summary takes the median of each per-run statistic, including the nearest-rank percentiles and ratios. It checks the server and probe hashes, variant, native OFF counters, save durations and per-window task counts across reports. Run on the same machine with the same seed and limits. Those conditions cannot be inferred from the reports. Queue waits overlap across pending tasks, and workers run while the server thread waits. Never add these totals to estimate command latency.

### Compare edit positions and compression

Use the current MCProbe with a fresh disposable Java-only seed. The default offsets are (0,0) and (0,1) within each chunk. `--center` uses (8,8) and (8,9). The tool checks the reported offset and uses the same coordinates for reload verification. Compare the positions separately. Historical v2 reports without a position used the boundary.

```sh
seed=/srv/mcserver-tests/java-seed
jar=build/mcserver/server.jar
for run in 1 2 3 4
do
  position= reload=
  case $run in 2|3) position=--center ;; esac
  case $run in 1|2) reload=--verify-reload ;; esac
  python3 tools/benchmark/trace_saves.py "$seed" "$jar" --mode POLL --stages \
    $position $reload --output "position-$run.json" || exit 1
done
python3 tools/benchmark/stage_summary.py position-1.json position-4.json
python3 tools/benchmark/stage_summary.py position-2.json position-3.json
```

For an offline compression comparison, capture a separate synthetic region in a private scratch directory. Capture requires a clean stop and successful restart verification. Keep the region local and out of version control. The bench expects the probe's 4×4 square in region 50,50 with inline DEFLATE data. Only use disposable synthetic worlds.

```sh
scratch=$(mktemp -d) || exit 1
python3 tools/benchmark/trace_saves.py "$seed" "$jar" --mode POLL --stages --verify-reload \
  --output "$scratch/capture.json" --capture-region "$scratch/chunks.mca" || exit 1
javac -d "$scratch" tools/benchmark/DeflateBench.java || exit 1
for run in 1 2 3
do
  java -Xms64m -Xmx128m -XX:ActiveProcessorCount=1 -cp "$scratch" DeflateBench \
    "$scratch/chunks.mca" > "$scratch/bench$run.json" || exit 1
done
python3 tools/benchmark/deflate_summary.py "$scratch"/bench*.json
```

The [ARM64 report](arm64-deflate.md) describes the measurements. To reproduce the published summary, run `python3 tools/benchmark/deflate_summary.py docs/results/arm64-deflate-*.json`. The CLI checks the input digest and sizes across JVMs. Use separate JVM launches for each input file.

### Compare region compression on the server

Build the current development JAR and MCProbe. Use the disposable Java-only seed. Each trial starts a fresh JVM and a separate world copy. Use the same clock, filesystem, JVM and CPU limits throughout. Avoid other JVM option overrides.

```sh
python3 tools/benchmark/readout_compare.py /srv/mcserver-tests/java-seed build/mcserver/server.jar \
  --deflate --rounds 4 --output deflate-server.json
python3 tools/benchmark/paired.py deflate-server.json
```

DEFAULT uses the original JDK stream. FAST uses `-Darmoramc.fastRegionDeflate=true`. The runner alternates the starting variant each round. Both use native OFF, specialized readout and the original region flush loop. The probe confirms the settings before measurement. No JFR recording runs during these trials.

Before the setup flush, the probe fills zero, one, two or three sections per chunk with a fixed sequence of eight block types. Each group contains four chunks. That adds 98,304 blocks across 16 chunks, below the subsequent edits. The regular 100-tick warmup and 120-tick storage phase follow. The 12 timed saves exclude setup, shutdown and verification.

After shutdown, the runner reads the 16 edited region slots, verifies sector bounds and DEFLATE headers, and decompresses each payload with a 2 MiB limit. The first pair also restarts both worlds using DEFAULT and verifies all 98,304 prepared blocks and 384 edited positions. Subsequent pairs skip the restart. This exercises rollback after a clean shutdown.

The report distinguishes four scopes of storage usage.

- `payloadBytes` counts compressed data in the 16 slots without the region record headers.
- `chunkSectors` records each slot's allocation in 4 KiB sectors, including padding.
- `regionBytes` is the logical length of the entire target region file. It includes the location and timestamp tables, other chunks and any free sectors.
- `worldBytes` sums logical file sizes under the world directory. `worldAllocatedBytes` sums filesystem allocation from `st_blocks` in 512-byte units when available. It is null on Windows.

The timing test uses the existing paired save and tick p99 criteria. Examine storage costs separately. No result modifies deployed settings.

### Compare Moonrise worker counts under sustained saves

Use the current MCProbe, the same Java-only disposable seed for every JVM, and a separate output directory. No extra plugin or native library is needed. The runner sets `-DPaper.WorkerThreadCount` in the test JVM and checks the Moonrise startup log for exactly the requested number of workers and one I/O thread. An explicit `chunk-system.worker-threads` in the seed can override this default and fail the check.

```sh
set -e
seed=/srv/mcserver-tests/java-seed
jar=build/mcserver/server.jar
out=$(mktemp -d)
for w in 1 2
do
  python3 tools/benchmark/worker_soak.py "$seed" "$jar" --workers "$w" --trace --output "$out/trace$w.json"
done
for w in 2 1
do
  python3 tools/benchmark/worker_soak.py "$seed" "$jar" --workers "$w" --windows 50 --output "$out/soak$w.json"
done
python3 tools/benchmark/worker_summary.py "$out"/trace*.json "$out"/soak*.json
```

The `--trace` runs record a single 120-tick JFR storage window on varied chunks. The `--windows` runs use fresh JVMs without JFR stage recording. They keep the same 16 chunks loaded for 2 to 100 consecutive windows. Setup, warmup and generation run once per JVM. Each window changes 12 layers, one every ten ticks, then flushes after each edit. The persistent block alternates between granite and stone in successive windows, ending in stone. Each 50-window run performs 600 measured saves in 6,000 ticks, about five minutes at 20 TPS. The runner checks the save count for every window, reads the stopped region slots and verifies 98,688 positions after restarting with default settings.

The probe computes nearest-rank tick percentiles over all measured ticks in the sustained run. The summary also reports median save time per 12-save window, medians for the first and last fifths, and the largest end-of-window heap sample. That sample is not a process memory peak. The effective tick rate divides measured ticks by summed window durations. It excludes setup, reporting between windows and restart. Each worker setting contributes a single sustained JVM run. Consecutive windows share the same JVM and cannot count as independent pairs for activation.

### Estimate sector use before changing compression

Use JDK 25 and **copies of region files from a stopped test world**. Choose several representative regions, including dense builds. Run from the project root. The tool reads the files without opening a server. It prints aggregate counts only.

```sh
java -Xmx96m tools/benchmark/RegionFootprint.java /srv/mcserver-tests/snapshot/region/*.mca
```

Each occupied slot is decoded once. The tool recompresses the same bytes with the JDK default and level 1. Each estimate includes the five-byte chunk header and rounds each slot up to a 4,096-byte sector. For example, 4,091 compressed bytes fit in one sector and 4,092 need two. A positive `sectorDeltaBytes` means level 1 would need more space. Check `largerSlots` and `smallerSlots` for changes that cancel out in the total.

The calculation excludes region headers, fragmentation, filesystem allocation and future edits. It cannot predict write latency or the exact size of a rewritten world. The tool stops on unsupported input, including external chunks, non-DEFLATE codecs, decoded payloads over 16 MiB and output requiring external storage. An incomplete or overlapping allocation also stops the run. A successful estimate says nothing about NBT semantics or crash recovery.

### Compare MCA, Linear v1 and transparent Zstd

Use Python 3.14 with the standard library Zstd module. Supply private copies of stopped regions containing only inline DEFLATE chunks. Each region must fit in 128 MiB both on input and after decoding. Each decoded chunk must fit in 16 MiB. The uncompressed layout also needs to fit the inline MCA limit. Start with one region. Leave enough temporary storage for all four layouts, a filesystem image and the restored files.

```sh
python3.14 tools/benchmark/region_layout.py /path/to/snapshot/r.0.0.mca
python3.14 tools/benchmark/region_layout.py --btrfs /path/to/snapshot/r.0.0.mca
python3.14 tools/benchmark/region_layout.py --btrfs --probe-slots /path/to/mcprobe/r.50.50.mca
```

The optional `--btrfs` mode needs Linux and btrfs-progs with `mkfs.btrfs --rootdir --compress` support (tested with 6.17.1). It creates temporary regular files, checks each image, restores it and compares SHA-256 hashes. It never mounts an image or takes a device name as an output. Only the JSON report is retained on stdout. The script does not convert live worlds.

Use `--probe-slots` only for the synthetic MCProbe region. It preserves the 16 selected compressed payloads and timestamps in a compact MCA layout and discards all background slots in the temporary copy. See [storage results and limitations](region-layout.md).

### Compare mounted Btrfs storage

This Linux test writes a disposable world. Use a private mount namespace, a loopback-only network namespace, a disposable Java-only seed, JDK 25, Python 3.10 or later, util-linux, coreutils and btrfs-progs. Run the Python and Java processes as an unprivileged user. Apply a 6 GB memory limit and disable swap for the test group.

Prepare a **new, separate filesystem for each run**. Our [mounted comparison](mounted-storage.md) used 512 MiB regular file images backed by the WSL ext4 volume. Each image used the single data profile, 4 KiB sectors and a fresh Btrfs root. The only entry in each fixture directory was the empty Btrfs mount named `world`. Keep the seed, JAR, result directory and other server files outside these mounts. Never use a production filesystem or a subvolume of one.

| Fixture name | Btrfs mount option | MCA codec |
|---|---|---|
| base | no compression option | deflate |
| d1 | `compress=zstd:1` | deflate |
| d3 | `compress=zstd:3` | deflate |
| l1 | `compress=zstd:1` | lz4 |
| n1 | `compress=zstd:1` | none |
| f1 | `compress=zstd:-1` | deflate |
| f2 | `compress=zstd:-2` | deflate |
| f3 | `compress=zstd:-3` | deflate |

Negative [Btrfs Zstd levels](https://btrfs.readthedocs.io/en/latest/Compression.html) require kernel support introduced in Linux 6.15. Confirm the actual option with `findmnt`. Leave `armoramc.fastRegionDeflate` disabled throughout. That flag selects Java DEFLATE level 1 and has no effect on Btrfs compression.

After provisioning the empty mounts, run the following from the checkout root. The runner checks the mount and data profile. It never creates a filesystem, mounts a device or cleans up a fixture. Each output name must be new.

```sh
set -e
root=/srv/mcserver-tests
out=$(mktemp -d)
trial() {
  python3 tools/benchmark/mounted_storage.py "$root/java-seed" build/mcserver/server.jar \
    "$root/$1" --codec "$2" --level "$3" --windows 3 --output "$out/$1.json"
}
trial base deflate off
trial d1 deflate zstd:1
trial d3 deflate zstd:3
trial l1 lz4 zstd:1
trial n1 none zstd:1
trial f1 deflate zstd:-1
trial f2 deflate zstd:-2
trial f3 deflate zstd:-3
python3 tools/benchmark/mounted_summary.py "$out"/*.json
```

For a separate 12-save JFR diagnostic, rebuild MCProbe from this checkout and prepare a new seed and a fresh fixture with the selected Zstd option. The diagnostic records stage counts by execution thread relative to the server thread. It stores no thread names or IDs. Keep it out of the timing directory.

```sh
python3 tools/benchmark/mounted_storage.py "$root/trace-seed" build/mcserver/server.jar \
  "$root/diag" --codec deflate --level zstd:-1 --trace --output "$root/trace.json"
```

The runner copies the seed, sets `region-file-compression` in the test copy and checks all 16 edited slots after shutdown. Existing seed chunks may retain their original codec. Each saved world is reopened with the default reader settings. After the test process exits, unmount each private test image and run `btrfs check --readonly` on its backing file. Check that no test mounts remain before removing disposable files.

The runner calls `sync -f` on the world mount before reading the Btrfs data profile with `btrfs filesystem df --raw`. This happens outside the timing window. Use `finalDataBytes` for filesystem data use. It excludes metadata. File lengths and the sum of file `st_blocks` have different meanings, particularly with compressed extents. JVM process CPU excludes work done by other kernel threads. The heap figure is the largest end-of-window sample. A single pass through the table cannot justify switching defaults.

### Rotate MCA codecs under fast Zstd

Follow the [mounted setup](#compare-mounted-btrfs-storage). Prepare nine fresh fixtures on separate filesystems with `compress=zstd:-1`. Use the same seed and MCProbe for all nine. The server verifies the codec of each of the 16 edited slots after shutdown. The summary expects the reports in execution order. Run in Bash from the checkout root.

```bash
set -e
root=/srv/mcserver-tests
out=$(mktemp -d)
order=(d1 l1 n1 l2 n2 d2 n3 d3 l3)
for id in "${order[@]}"; do
  case "$id" in
    d*) codec=deflate ;;
    l*) codec=lz4 ;;
    n*) codec=none ;;
  esac
  python3 tools/benchmark/mounted_storage.py "$root/java-seed" build/mcserver/server.jar \
    "$root/$id" --codec "$codec" --level zstd:-1 --windows 3 --output "$out/$id.json"
done
python3 tools/benchmark/mounted_summary.py --codec-rounds "$out"/{d1,l1,n1,l2,n2,d2,n3,d3,l3}.json
```

Each codec occupies each position once. Each pair compares against DEFLATE in the same round. A passing pair requires a lower save total and no more than a 2% rise in tick p99. The timing rule requires the same conditions for group medians and at least two passing pairs out of three. Review the worst ticks, logical file sizes and CPU as well. No settings change automatically.

### Measure incremental saves before a checkpoint

Rebuild MCProbe from this checkout and use two new fixtures on `compress=zstd:-1`. The seed must omit `config/paper-world-defaults.yml` and the target region, and have no per-world autosave overrides. Keep the temporary directory outside the seed. The two reports use a separate schema. They cannot be compared to the immediate-flush workload above.

```sh
set -e
root=/srv/mcserver-tests
out=$(mktemp -d)
for mode in control spread; do
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" build/mcserver/server.jar \
    "$root/$mode" --codec deflate --level zstd:-1 --windows 3 --checkpoint "$mode" \
    --output "$out/$mode.json"
done
python3 tools/benchmark/mounted_summary.py --checkpoints "$out/control.json" "$out/spread.json"
```

Both trials edit the same 16 chunks on tick 1 of each ten-tick cycle and issue the same blocking `save-all flush` on tick 10. The control sets Paper's autosave interval to 6,000 ticks with up to 24 chunks per tick. The spread experiment uses five ticks and four chunks per tick to expose autosave activity inside a short test. These are synthetic workload settings. Do not copy them into a production world.

The probe reads the effective settings from the overworld. It samples the global eligible four-bit repack count after the edits, immediately before the command and after it returns. These counters indicate when repacks occurred. They do not identify individual chunks or measure time spent on I/O. The runner verifies the last flushed region in two ways. It reopens the normally stopped world, then loads a copy of the region captured before shutdown into a separate copy of the untouched seed. These checks verify the final region state. Power-loss durability requires separate testing.

### Compare fixed and adaptive autosave

Build a Java server with patch 0026 and rebuild MCProbe. Use the same checkpoint seed as above and four fresh [mounted fixtures](#compare-mounted-btrfs-storage) with `compress=zstd:-1`. Supply the path of the newly built Paperclip JAR. Run sequentially in Bash inside the isolated test environment.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d)
for run in fixed1 adaptive1 adaptive2 fixed2; do
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$root/$run" --codec deflate --level zstd:-1 --windows 3 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --autosave "$out"/{fixed1,adaptive1}.json
python3 tools/benchmark/mounted_summary.py --autosave "$out"/{adaptive2,fixed2}.json
```

Both policies request a five-tick interval and a cap of four chunks. The harness sets `-Darmoramc.adaptiveAutosave=true` only for the adaptive measurement JVM. MCProbe reads the actual manager state from the console before storage preparation and after the workload. Counter differences include preparation and warmup. Peaks are cumulative since world creation. Check the number of limited decisions before attributing a change to the governor. The summary rejects mixed binaries, settings, durations or mismatched runtime policies. Both reload checks use the default JVM options.

See the [autosave experiment](adaptive-autosave.md) for interpretation and limits.

### Compare fixed and tick budget autosave

Use patch 0027 and the same isolated [checkpoint setup](#measure-incremental-saves-before-a-checkpoint). Prepare six fresh Btrfs fixtures with `compress=zstd:-1`. Run the following in Bash. Keep the same server JAR, MCProbe, seed, JVM and resource limits throughout.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d)
runs=(fixed1 tick1 tick2 fixed2 fixed3 tick3)
for run in "${runs[@]}"; do
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$root/$run" --codec deflate --level zstd:-1 --windows 3 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --tick-rounds "$out"/{fixed1,tick1,tick2,fixed2,fixed3,tick3}.json
```

The runner enables `-Darmoramc.tickBudgetAutosave=true` only in the tick candidate. Compare command time, p99, ticks over budget, worst stalls and CPU together. The [scheduler notes](tick-autosave.md) explain the counters. The paired timing check only screens for a faster save total and at most 2% p99 regression. A pass cannot change the default.

### Repeat the tick budget comparison on ext4

Use the same server, MCProbe and checkpoint seed as the Btrfs comparison. Use a new private directory on an ext4 test volume, keep the JVM temporary directory outside the seed and use an isolated network with loopback only. Start each trial only when the host has enough headroom. The [ARM64 test](arm64-tick-autosave.md) ran each timing JVM and its two reloads sequentially under a one-CPU quota and a 6 GB memory limit with swap disabled.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/ext4.XXXXXXXX")
for run in fixed1 tick1 tick2 fixed2 fixed3 tick3; do
  mkdir -p "$out/$run/world"
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$out/$run" --ext4 --codec deflate --level off --windows 3 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --tick-rounds "$out"/{fixed1,tick1,tick2,fixed2,fixed3,tick3}.json
```

The ext4 runner checks the filesystem type and requires a fresh empty world directory. It sums allocated blocks of regular files under that world only. It does not flush the host filesystem. Btrfs reports count allocated data on a dedicated filesystem. The two measurements have different meanings, so the summary rejects mixed reports.

### Measure repeated chunk saves

Build a Paperclip JAR with patch 0028 and use the same disposable seed and resource controls as the [ext4 comparison](#repeat-the-tick-budget-comparison-on-ext4). Use Bash in a private test environment. The two modes share the same counters and fixed cap. The candidate can delay a recently dirtied chunk for up to two ticks before it becomes eligible again.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/batch.XXXXXXXX")
for run in observe1 batch1 batch2 observe2 observe3 batch3; do
  mkdir -p "$out/$run/world"
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$out/$run" --ext4 --codec deflate --level off --windows 3 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --batch-rounds \
  "$out"/{observe1,batch1,batch2,observe2,observe3,batch3}.json
```

Check that the candidate actually deferred work. Compare snapshots, repeat counts, encodes and writes together with the timing results. The [measurement notes](arm64-chunk-batch.md) describe the populations and time windows of these counters.

### Compare compression under save queue pressure

Build patch 0029 and use the same disposable [ext4 fixtures](#repeat-the-tick-budget-comparison-on-ext4) and isolation limits. Use Bash with a new output directory. The two policies use fixed autosave scheduling, standard DEFLATE MCA files, one worker, native OFF and identical queue counters.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/queue.XXXXXXXX")
for run in default1 queue1 queue2 default2 default3 queue3; do
  mkdir -p "$out/$run/world"
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$out/$run" --ext4 --codec deflate --level off --windows 3 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --queue-rounds \
  "$out"/{default1,queue1,queue2,default2,default3,queue3}.json
```

The baseline requires default zlib flags in all 16 edited slots. The candidate accepts both default and level 1 flags and reports how many of the final slots carry the fast header. Both checks also inflate each slot. Check the [queue counters](arm64-save-queue.md) to confirm whether the threshold was reached.

### Compare three DEFLATE policies under sustained load

Use the same patch, isolated ext4 test environment and fresh checkpoint seed as above. Run each policy in a separate JVM with the same queue counters. This Bash example measures 6,000 ticks and 600 blocking saves per policy. Each run also checks a normal restart and a copy of the region captured before shutdown.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/deflate-soak.XXXXXXXX")
for policy in default fast queue; do
  mkdir -p "$out/$policy/world"
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$out/$policy" --ext4 --codec deflate --level off --windows 50 --checkpoint spread \
    --autosave "$policy" --output "$out/$policy.json"
done
python3 tools/benchmark/mounted_summary.py --compression-soak "$out"/{default,fast,queue}.json
```

`fast` forces level 1 for the timing JVM. Its queue status still reads `default` because the pressure switch stays off. The runner checks the probe's forced setting, every tracked stream and the zlib flags in all 16 final slots. The queue trial must exercise both levels across the workload. All three runs must use the same artifacts, seed, filesystem setting and duration of 50–100 windows.

Read the whole-run tick percentiles alongside the number of ticks and windows over 50 ms. The initial and final save times are medians of 12-save totals in the first and last fifth of each run. These windows share a JVM. Repeat with fresh fixtures and rotate policy order to check repeatability before changing any default.

### Profile the main thread inside save-all flush

Use the same disposable ext4 environment and checkpoint seed as in the preceding three-policy experiment. Build the diagnostic agent from source with JDK 25. It runs only on the measured server in the private test fixture. The two recovery JVMs use the original server without an agent. Keep the agent outside the seed, plugins directory and runtime distribution.

```bash
set -eu
root=/srv/mcserver-tests
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/flush-profile.XXXXXXXX")
src=tools/benchmark/flush-agent
mkdir "$out/classes"
javac -d "$out/classes" "$src/FlushAgent.java"
jar cfm "$out/flush.jar" "$src/MANIFEST.MF" -C "$out/classes" .
for n in 1 2 3; do
  mkdir -p "$out/run$n/world"
  python3 tools/benchmark/mounted_storage.py "$root/checkpoint-seed" "$jar" \
    "$out/run$n" --ext4 --codec deflate --level off --windows 10 --checkpoint spread \
    --autosave default --flush-agent "$out/flush.jar" --output "$out/run$n.json"
done
python3 tools/benchmark/flush_summary.py "$out"/run{1,2,3}.json
```

The agent uses the JDK class-file API to bracket invocations in MCProbe and the pinned server. It runs in the bootstrap loader so both class loaders can access the timers. It captures wall time on the server thread during measured dispatches only. It writes one CSV on shutdown with one row per command. The runner embeds those counters in a separate JSON schema and checks both reloads. Keep the same agent JAR across trials because its SHA-256 is part of the input identity.

Each phase sums all calls in one command before percentiles are computed. A world phase covers all three worlds. Use `exclusivePercent` to add contributions without counting child calls twice. The initial records from commit `de28cb282` aggregate the work inside `worldData`. The current agent also splits it into scheduling, dirty tag collection, encoding and completion waits. Analyze different agent builds separately. Check the call sites and counts again after upstream changes. These instrumented runs diagnose time distribution and cannot establish a speedup.

### Compare chunk ticket writes

Use patch 0030, JDK 25 and the same disposable ext4 checkpoint seed and isolation limits as the three-policy DEFLATE comparison. Each timing JVM uses the default compression path, one worker and native OFF. Keep the profiler agent out of these runs. Run the observation and recovery checks before comparing the two timing policies. Use a fresh temporary directory on the test filesystem for the recovery JVMs.

```bash
set -eu
root=/srv/mcserver-tests
seed="$root/checkpoint-seed"
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/tickets.XXXXXXXX")
export TMPDIR="$out"
trial() {
  mkdir -p "$out/$1/world"
  python3 tools/benchmark/mounted_storage.py "$seed" "$jar" "$out/$1" \
    --ext4 --codec deflate --level off --windows 10 --checkpoint spread \
    --autosave "ticket-${1%?}" --output "$out/$1.json"
}
trial observe1
python3 tools/benchmark/ticket_recovery.py "$seed" "$jar" > "$out/recovery.json"
python3 tools/benchmark/ticket_recovery.py "$seed" "$jar" --expiry > "$out/expiry.json"
for name in control1 skip1 skip2 control2 control3 skip3; do trial "$name"; done
python3 tools/benchmark/mounted_summary.py --autosave "$out"/{control1,observe1}.json
python3 tools/benchmark/mounted_summary.py --ticket-rounds \
  "$out"/{control1,skip1,skip2,control2,control3,skip3}.json
```

The benchmark enables `-Darmoramc.trackTicketWrites=true` for all three modes. `control` times writes, `observe` also compares compressed bytes and still writes every snapshot, and `skip` omits only matching writes. Compare worker totals separately from wall time. Counters cover setup and warmup as well as the measured commands. Compare timing pairs in execution order. A separate observation run cannot replace a control or a candidate.

The recovery runner copies only pre-shutdown ticket files into fresh copies of the seed. It queries forced chunk state in all three dimensions after addition and removal. The expiry check derives a temporary Nether portal ticket from one synthetic forced ticket and verifies that its saved countdown decreases and expires. Never use these checks on a live world.

### Compare forced world save completion

Use patch 0031 and rebuild MCProbe from the same checkout. Prepare a new checkpoint seed on private ext4 with the updated MCProbe as its only plugin. Keep the server, probe and seed unchanged across the six trials. Use the same isolation limits as the ticket experiment. Leave ticket skipping, the profiler agent, adaptive autosave, compression overrides and native acceleration off.

```bash
set -eu
root=/srv/mcserver-tests
seed="$root/checkpoint-seed"
jar=$(realpath purpur-server/build/libs/*-paperclip-*.jar)
out=$(mktemp -d "$root/world-flush.XXXXXXXX")
export TMPDIR="$out"
for run in serial1 parallel1 parallel2 serial2 serial3 parallel3; do
  mkdir -p "$out/$run/world"
  python3 tools/benchmark/mounted_storage.py "$seed" "$jar" "$out/$run" \
    --ext4 --codec deflate --level off --windows 10 --checkpoint spread \
    --autosave "${run%?}" --output "$out/$run.json"
done
python3 tools/benchmark/mounted_summary.py --world-rounds \
  "$out"/{serial1,parallel1,parallel2,serial2,serial3,parallel3}.json
```

Both variants enable `-Darmoramc.trackWorldFlush=true`. The serial control waits immediately after each saved-data submission. The candidate sets `-Darmoramc.parallelWorldFlush=true` and waits at the end of the world loop. Timing starts before the global save. The probe records 12 commands in each 120-tick window, with tick numbers starting at one. It links each command to its enclosing tick before sorting percentiles. Check `slowSaves` for ticks over 50 ms containing a measured save and `otherSlowTicks` for the remaining over-budget ticks.

The `overlap` counter counts submissions where the new future and at least one prior world's future were both observed unfinished. A zero count is possible when saved data finishes during chunk work. The counter does not measure device concurrency.

After measurement MCProbe issues a separate flush from a scheduled main-thread task. Its world save listener stores a distinct marker in each world's persistent data. The runner captures those files before shutdown. Both a normal restart and a fresh seed with the captured files and region must recover all three markers and 98,688 block positions. Compare event order across modes and retain outliers when reviewing the aggregate results.

### Compare concurrent chunk reads and forced saves

Use a private Linux network namespace with only loopback, virtual or physical ext4, Java 25 and Python 3.11 or newer. Use a new scratch directory for each series. Grant write access only to that directory. These commands create an offline synthetic world with a dedicated version of MCProbe. Never install this plugin or the timing agent on a live server.

Set `PURPUR` to the absolute path of the pinned #2662 JAR, `ARMORA` to the Paperclip JAR with patch 0031 and `CACHE` to a directory containing the corresponding Minecraft cache. Set `SCRATCH` to an existing empty private directory. Run from the checkout after accepting the Minecraft EULA. Use one CPU of quota, idle CPU and I/O priority, a 3 GB cgroup limit and zero swap. Run one JVM at a time.

```bash
set -eu
repo=$PWD
out=$(mktemp -d "$SCRATCH/mixed.XXXXXXXX")
export TMPDIR="$out" PYTHONDONTWRITEBYTECODE=1
mkdir -p "$out/seed/plugins" "$out/seed/cache" "$out/agent" "$out/plugin"
cp integration-tests/server.properties deployment/mcserver.yml "$out/seed/"
cp "$CACHE/mojang_26.3.jar" "$out/seed/cache/"
printf 'eula=true\n' >"$out/seed/eula.txt"
printf '[]' >"$out/seed/whitelist.json"
(
  cd "$out"
  cp -r seed/cache .
  java -Dpaperclip.patchonly=true -jar "$PURPUR"
  cp=$(find versions libraries -name '*.jar' | tr '\n' :)
  javac -proc:none -cp "$cp" -d plugin "$repo/integration-tests/mixed/MixedProbe.java"
  jar cf seed/plugins/MCProbe.jar -C plugin . -C "$repo/integration-tests/mixed" plugin.yml
)
javac -d "$out/agent" tools/benchmark/queue-agent/QueueAgent.java
jar cfm "$out/queue.jar" tools/benchmark/queue-agent/MANIFEST.MF -C "$out/agent" .
python3 tools/benchmark/mixed.py prepare "$out/seed" "$PURPUR"
runs=(purpur1 default1 parallel1 parallel2 purpur2 default2 default3 parallel3 purpur3)
reports=()
for name in "${runs[@]}"; do
  python3 tools/benchmark/mixed.py run "$out/seed" "$PURPUR" "$ARMORA" \
    "$out/queue.jar" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/mixed_summary.py "${reports[@]}"
```

Preparation stamps 480 flat-world chunks on Purpur and creates a separate region for edits. Each JVM pins 16 edit chunks, performs a setup flush and waits 60 ticks. Every ten ticks the probe edits one new position per pinned chunk, requests a pre-existing chunk on tick five and requests another immediately before the tick ten flush. Generation is disabled for both requests. Already loaded chunks, missing markers, a different event order or incomplete callbacks invalidate the run.

Each JSON row contains the two callback latencies, the save duration, the ten tick durations and saved-data worker counters in the declared column order. The agent wraps the existing `SavedDataStorage` executor submissions. Queue age spans submission to worker entry. Worker time spans the task body, including any I/O and scheduling delays. The final worker timestamp is relative to dispatch. These times can overlap. The runner rejects any measured task completing after command return. It collects JVM I/O counters from Linux around the workload, including the warmup and probe logging. Report write bytes and cancelled writes separately. Cached reads may generate very little device traffic.

After the last callback the runner captures the edited region and all three world plugin-data files before stopping the JVM. It restores them onto a fresh seed with the same server JAR, default flags and no agent, then verifies 3,840 distinct edits and three final markers. The primary metrics retain every tick and include callback drain time in throughput. The secondary `after120` view removes the first 120 ticks of each run for diagnosis only. Compare all three rounds and inspect outliers before drawing conclusions.

For a separate first-edit diagnostic, use the same seed in two new JVMs. The sampler starts after the setup flush, checks the server thread about every 5 ms for seven seconds and retains method names only while the probe is editing blocks. These short runs exclude the queue agent and stop after the tenth measured save. Keep them outside the timing series.

```bash
mkdir "$out/first"
javac -d "$out/first" tools/benchmark/first-edit/FirstEdit.java
jar cfm "$out/first.jar" tools/benchmark/first-edit/MANIFEST.MF -C "$out/first" .
python3 tools/benchmark/first_edit.py "$out/seed" "$ARMORA" "$out/first.jar" "$out/armoraEdit.json"
python3 tools/benchmark/first_edit.py "$out/seed" "$PURPUR" "$out/first.jar" "$out/purpurEdit.json"
```

### Compare normal terrain generation and NBT reload

Use the private Linux namespace and CPU, memory and I/O limits of the [mixed test](#compare-concurrent-chunk-reads-and-forced-saves). Set `ARMORA` to the absolute Paperclip path with patches through 0036, `CACHE` to the matching cache and `SCRATCH` to an empty private directory. Run from the checkout after accepting the Minecraft EULA. Only use a dedicated test server and synthetic data. Do not install the terrain probe on live worlds.

```bash
set -eu
repo=$PWD
out=$(mktemp -d "$SCRATCH/sections.XXXXXXXX")
export TMPDIR="$out" PYTHONDONTWRITEBYTECODE=1
mkdir -p "$out/seed/plugins" "$out/seed/cache" "$out/classes" "$out/plugin"
cp integration-tests/server.properties deployment/mcserver.yml "$out/seed/"
cp "$CACHE/mojang_26.3.jar" "$out/seed/cache/"
printf 'eula=true\n' >"$out/seed/eula.txt"
printf '[]' >"$out/seed/whitelist.json"
(
  cd "$out"
  cp -r seed/cache .
  java -Dpaperclip.patchonly=true -jar "$ARMORA"
  cp=$(find versions libraries -name '*.jar' | tr '\n' :)
  javac -proc:none -cp "$cp" -d classes "$repo/integration-tests/native/SectionPaletteChecks.java"
  java -Darmoramc.trackSectionNbt=true -cp "classes:$cp" org.mcserver.acceleration.SectionPaletteChecks
  javac -proc:none -cp "$cp" -d plugin "$repo/integration-tests/terrain/TerrainProbe.java" \
    "$repo/integration-tests/terrain/FlushFollow.java" \
    "$repo/integration-tests/terrain/TerrainRecovery.java" \
    "$repo/integration-tests/plugins/SaveTrace.java"
  jar cf seed/plugins/MCProbe.jar -C plugin . -C "$repo/integration-tests/terrain" plugin.yml
)
reports=()
for name in base1 reuse1 reuse2 base2 base3 reuse3; do
  python3 tools/benchmark/terrain.py "$out/seed" "$ARMORA" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/terrain_summary.py "${reports[@]}"
python3 tools/benchmark/terrain.py "$out/seed" "$ARMORA" base1 "$out/profile.json" --profile
```

Use a fresh world for each trial. The runner changes the test fixture's flat preset to normal terrain, retaining seed 2662, structures off and loopback binding. The first JVM requests 96 chunks on a three-chunk grid in one MCA region. It issues at most one async request every two ticks with up to four in flight. Each completed request gets a plugin ticket and a marker at Y=304. The last measured tick includes a blocking flush. After sampling the runner takes two matching reads of the region before stopping the server. It restores this capture into the same disposable world and starts a fresh JVM with generation disabled on the 96 requests. The new JVM must read every marker. The CRC32 covers one block type and biome per vertical section in each chunk. The pooled analysis checks the same sample across both phases and all six runs. It does not prove whole-world equality.

Both arms use one Moonrise worker and `-Darmoramc.trackSectionNbt=true`. Only the candidate adds `-Darmoramc.sectionNbt=true`. The helper is scoped to a single parse or write and separate for blocks and biomes. For reads, a single-entry palette must have the same shallow tag as a previously successful zero-bit decode. Block reads with preset values always call the original codec. For writes, only zero-bit storage with the same value object and a simple prior encoding can hit. Cached tags and containers are private, and each hit returns an independent copy or a fresh singleton container. No native mode is required.

The timing window includes callback drain and the final save. `preFlushMaxMs` and `preFlushOver50` exclude only the final tick. Keep watchdog events and full elapsed time in the primary report. Linux process I/O counters include buffering and filesystem caching. Compare chunk latency, flush time, tick budget and resource cost together.

### Compare live flush priority

Use the [normal terrain fixture](#compare-normal-terrain-generation-and-nbt-reload) through probe packaging. Skip the NBT loops. Run in a clean environment without other experiment flags. Use one CPU, a 3,000,000,000 byte memory limit, no swap and a single Moonrise worker. The runner enables `trackSaveQueue` and `trackFlushPriority` in both modes and sets `-Darmoramc.prioritizeFlush=true` only in high trials. Queue-based compression, section reuse, parallel world flush and native acceleration stay off.

```bash
reports=()
for name in normal1 high1 high2 normal2 normal3 high3; do
  python3 tools/benchmark/terrain.py "$out/seed" "$ARMORA" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/priority_summary.py "${reports[@]}"
```

The region capture still precedes shutdown. The probe keeps tickets for another 240 ticks after each command to catch deferred work. The first extra tick includes sampling and logging. Compare the original interval, follow-up and combined window separately. The combined CPU, wall time, sampled heap, process RSS high-water mark and process I/O already include the original interval. The `returned` and `settled` arrays each contain five scheduled/executed pairs for Overworld generation, load, save, compression and region I/O. These independent counters can include other work. They do not certify completion. The original full drain, region force and marker recovery checks remain mandatory.

See the [ARM64 measurements](arm64-flush-priority.md) before interpreting a shorter command as a gameplay improvement. Leave priority off until representative physical ARM64 testing confirms a repeatable benefit.

### Replay the same world after a blocking save

Prepare the [normal terrain fixture](#compare-normal-terrain-generation-and-nbt-reload) through probe packaging, then use the [live priority test limits](#compare-live-flush-priority). Use an empty scratch directory on the test filesystem. The first invocation creates a private world image and a capture report. Each subsequent invocation starts a fresh JVM with an independent copy. Keep the reports in execution order.

```bash
reports=()
for name in freeze normal1 high1 taper1 high2 taper2 normal2 taper3 normal3 high3; do
  python3 tools/benchmark/flush_replay.py "$out/seed" "$ARMORA" "$out/frozen" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/replay_summary.py "${reports[@]}"
```

The capture restores the target region from the pre-shutdown sample after the generation JVM stops. All reloads must match the full world, region, seed, server and probe hashes as well as the sampled fingerprint. The runner checks that a tapered run exercised both priorities. The capture is excluded from the three pooled results.

Compare `followP99Ms`, `followOver50` and `followMaxMs` over all 240 ticks per run. Also inspect each run, the first 20 ticks, the remaining 220, command duration and the combined window. The first follow-up tick includes reporting. Its measured reporting cost is retained in `reportNs`. The secondary `afterFirstP99Ms` excludes that entire tick for sensitivity analysis only. The [replay report](arm64-flush-replay.md) covers the activation decision.

### Measure save stalls without reporting in the first tick

Use a fresh [normal terrain fixture](#compare-normal-terrain-generation-and-nbt-reload) through probe packaging. Keep the [live priority resource limits](#compare-live-flush-priority) and a clean JVM environment. The deferred trial also changes the 96 marker blocks after verifying them on reload. Compare modes within this series only.

```bash
reports=()
for name in freeze normal1 high1 taper1 fast1 boost1 boost2 fast2 taper2 high2 normal2 taper3 boost3 normal3 high3 fast3; do
  python3 tools/benchmark/flush_replay.py --deferred "$out/seed" "$ARMORA" "$out/frozen" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/replay_summary.py --deferred "${reports[@]}"
```

Normal, high and taper repeat the original policies. Fast uses `-Darmoramc.flushDeflate=true` at normal priority. Boost combines that switch with `-Darmoramc.prioritizeFlush=true`. All modes retain the blocking save tick and all 240 follow-up ticks. CPU and elapsed snapshots precede formatting, fingerprinting and logging. Process I/O and RSS are sampled at the command completion message and on receipt of the follow-up report, so the latter can include report output. Stack frame counters identify where the watchdog sampled the wait. They do not measure duration.

After observation, the runner requires two matching reads of the target region before shutdown. It opens those bytes in a separate JVM, verifies chunk positions, reads the packed palette at each edited location and checks the zlib level flags. It records the payload and allocated sectors for these 96 slots. The checks are specific to this 26.3 test fixture. Keep the backup and recovery procedures for live data separate. See the [save stall results](arm64-flush-stalls.md).

### Measure clean loaded chunks on a fixed world

Use a fresh [normal terrain fixture](#compare-normal-terrain-generation-and-nbt-reload) with patches through `0037`. Keep the [live priority resource limits](#compare-live-flush-priority), a clean JVM environment, and wait until `loadavg <= 3.25`, `MemAvailable >= 5.5 GiB`, and `/proc/pressure/{cpu,io,memory}` `some avg10 <= 2.0` and `avg60 <= 3.0` before each run.

```bash
reports=()
for name in freeze normal1 clean1 cleanhigh1 cleanhigh2 clean2 normal2 clean3 normal3 cleanhigh3; do
  python3 tools/benchmark/flush_replay.py --clean "$out/seed" "$ARMORA" "$out/frozen" "$name" "$out/$name.json"
  reports+=("$out/$name.json")
done
python3 tools/benchmark/replay_summary.py --clean "${reports[@]}"
```

All three reload modes keep standard DEFLATE (`fastStreams = 0`), defer reporting past tick 240, and enable `-Darmoramc.trackCleanLoadedChunks=true`. `clean` enables `-Darmoramc.cleanLoadedChunks=true` at normal priority; `cleanhigh` adds `-Darmoramc.prioritizeFlush=true`. After observation, `TerrainRecovery --verify-neighbors` opens two matching pre-shutdown reads of `r.50.50.mca` in a separate JVM, bounds payloads against `Math.min(capacity, fileLength - offset)`, and verifies all 96 edited marker slots plus every saved non-marker `minecraft:full` chunk in the region (793 in the frozen seed). See the [clean-loaded-chunks results](arm64-flush-clean.md).

### Measure Stage 2 chunk-load acceleration on a fixed world

Build the Paperclip JAR with patch `0038`, rebuild `MCProbe` from `integration-tests/terrain/`, and build the target `libmc_native.so` with Zig 0.15.2. Use a fresh disposable seed on private ext4 and run one JVM at a time under the same isolation limits as the clean-loaded-chunks replay.

```bash
set -eu
out=$(mktemp -d "$SCRATCH/chunkload.XXXXXXXX")
export TMPDIR="$out" PYTHONDONTWRITEBYTECODE=1
for name in freeze shadow base1 direct1 neon1 combo1 direct2 neon2 combo2 base2 neon3 combo3 base3 direct3; do
  python3 tools/benchmark/chunk_load.py "$out/seed" "$ARMORA" "$LIB" "$out/frozen" "$name" "$out/$name.json"
done
python3 tools/benchmark/chunk_load_summary.py "$out"
```

All 14 trials keep `cleanLoadedChunks=false` and standard DEFLATE (`fastStreams = 0`, `recovery.fast = 0`) and defer reporting past tick 240 (`reportNs = 0`). `shadow` enables `armoramc.directSectionDecodeShadow=true` and `armoramc.nativeBlockCount=true` in `SHADOW` mode (`kernel=neon`). `direct`, `neon`, and `combo` toggle `armoramc.directSectionDecode` and `armoramc.nativeBlockCount` (`NATIVE` mode) individually and together across three rotated rounds. `chunk_load_summary.py` verifies matching SHA-256 digests, fingerprint, recovery counts, shadow zero-mismatch checks, and zero fallbacks.

Standalone verification checks:
- `NativeCountFfmChecks`: compiles and runs without Minecraft classes against `NativeBufferPool.java`, `NativeLibrary.java`, and `NativeEngine.java` (`-Darmoramc.nativeBlockCount=true --enable-native-access=ALL-UNNAMED`).
- `DirectSectionDecodeChecks` and `NativeBlockCountChecks --verify`: run from a disposable working directory with the Paperclip runtime classpath (`versions/` jars before `libraries/` jars) and target native library.

See the [Stage 2 chunk-load results](arm64-chunk-load.md).

### Compare compression under sustained saves

Use the disposable Java-only seed from the worker comparison. Select a private scratch directory on the storage device to measure. Keep it outside the seed. All world copies and extracted server files go there. The script never installs a plugin on a running server. Run each pair sequentially under the same CPU, heap and storage conditions. Record the JDK version, device and filesystem alongside the results.

```sh
set -e
seed=/srv/mcserver-tests/java-seed
jar=build/mcserver/server.jar
out=$(mktemp -d)
scratch=$(mktemp -d /srv/mcserver-tests/storage.XXXXXXXX)
for round in 1 2 3 4
do
  python3 tools/benchmark/compression_soak.py "$seed" "$jar" \
    --workers 1 --windows 50 --scratch "$scratch" \
    --round "$round" --output "$out/round$round.json"
done
python3 tools/benchmark/compression_summary.py "$out"/round*.json
rmdir "$scratch"
```

Rounds 1 and 3 run DEFAULT first. Rounds 2 and 4 run FAST first. Each setting gets a fresh JVM, a new seed copy, native OFF and no JFR trace. The runner checks the worker count, compression setting, region headers and decompression. After each run, another JVM reopens the saved world with default compression and verifies 98,688 positions. Both settings must finish before the pair is written.

Choose 2–100 windows. At 50 windows, each JVM measures 600 forced saves over 6,000 ticks. The summary sums save time across windows and uses MCProbe's p99 over all measured ticks in that JVM. The four pairs are the independent comparisons. A pair passes if level 1 reduces save time and tick p99 rises by at most 2%. The overall timing rule also requires at least three passing pairs and the same conditions on the group medians. Review payload sizes and the worst ticks separately. The summary never enables an option.

The summary rejects mismatched platforms, server, probe or seed digests, worker counts, durations, run order, traces and missing restart checks. It cannot detect a change of hardware or background load on the same platform. Use a new results directory for every experiment.

### Repeat the four worker and compression settings

This experiment uses the same varied seed and 120-tick storage workload as the paired compression test. Each of the 16 trials starts a fresh JVM in a new disposable copy. Keep the CPU limit, available processors, I/O thread count and filesystem identical across all rounds. The runner checks the selected worker count, compression setting, specialized readout, normal flush polling and native OFF. It also checks the DEFLATE headers and allocation after shutdown. In round 1, it reopens each world with the default settings and verifies all 98,688 positions.

Use Bash from the checkout root with the server JAR and matching Java-only seed. Use a new output directory for each experiment.

```bash
set -e
seed=/srv/mcserver-tests/java-seed
jar=build/mcserver/server.jar
out=$(mktemp -d)
for round in 1 2 3 4
do
  python3 tools/benchmark/worker_matrix.py "$seed" "$jar" --round "$round" --output "$out/round$round.json"
done
python3 tools/benchmark/matrix_summary.py "$out"/round*.json
```

D means default compression and F means level 1. The number is the Moonrise worker count. A balanced order puts each setting in each position once, with each other setting as its predecessor once within a round.

| Round | First | Second | Third | Fourth |
|---|---|---|---|---|
| 1 | D1 | D2 | F2 | F1 |
| 2 | D2 | F1 | D1 | F2 |
| 3 | F1 | F2 | D2 | D1 |
| 4 | F2 | D1 | F1 | D2 |

The report checks hashes for the server, probe and full seed tree. It compares worker counts at each compression level, compression levels at each worker count, and the combined change against D1. Each comparison uses the paired save and p99 rule. The four measurements in a round are shared across comparisons. Interpret the results as exploratory. The script never changes defaults.

### Trace ticks above 100 ms

Use the updated MCProbe in a separate seed. Do not mix diagnostic reports into a timing comparison. The additional JFR recording can change latency.

```bash
for key in f1 d2 f2 d1
do
  fast=
  case "$key" in f*) fast=--fast ;; esac
  python3 tools/benchmark/worker_soak.py "$seed" "$jar" --trace --workers "${key#?}" $fast \
    --output "$out/trace$key.json"
done
python3 tools/benchmark/tick_summary.py "$out"/trace*.json
```

The diagnostic matches all 120 tick durations to the profile percentiles. Tick numbers start at 1. Ticks 1, 11, …, 111 contain synchronous save commands. The probe anchors each tick duration at the tick-end callback to estimate wall-clock overlap with JFR GC pause events. Callback dispatch and clock differences can shift the boundaries slightly. Save-specific GC and full region flush waits come from the command interval. These durations can overlap. Never add them together or attribute a previous unrecorded tick to a later diagnostic.

## Java readout microbenchmark

Run in a fresh disposable directory on Linux with the tested JAR and its Minecraft cache. Set `REPO` to the absolute source checkout. Paperclip extracts the runtime classpath with the following commands.

```sh
java -Dpaperclip.patchonly=true -jar server.jar
mkdir -p classes
cp="classes:$(find versions libraries -name '*.jar' | tr '\n' :)"
javac -proc:none -cp "$cp" -d classes "$REPO/integration-tests/native/ReadoutChecks.java"
for mode in "" "--four-bit-only"
do
  for flag in true false false true true false
  do
    java -Darmoramc.disableUniformReadout="$flag" -cp "$cp" org.mcserver.acceleration.ReadoutChecks $mode
  done
done
```

Each JVM checks first-seen palette order, object identity, re-encoded indices and copied words against a reference implementation before timing. By default it covers full and partial sections and widths from 1 to 13 bits. The second set of JVMs uses `--four-bit-only` to check how earlier execution of other widths affects JIT compilation. Both sets time the same four-bit data.

Each input type uses eight sections, 6,000 warm-up calls and 20,000 timed calls. Compare medians across three JVMs per setting. The optional `--quick` argument runs shorter checks. This experiment excludes FFM, disk I/O and the rest of the tick.

## Isolated batch experiment

```sh
mkdir -p build/batch
javac -d build/batch tools/benchmark/BatchBench.java
java --enable-native-access=ALL-UNNAMED -cp build/batch \
  org.mcserver.acceleration.BatchBench build/mcserver/libmc_native.so
```

Run in three fresh JVMs for the full comparison. The `--quick` option is for correctness checks in CI. Each pair of measurements uses the same 16 sections, copies inputs to native buffers, and allocates and fills Java output arrays. The difference is the number of FFM calls. The benchmark verifies the output against an independent Java reference and checks invalid lengths and guard words.

The separate [native validation procedure](native-abi.md) covers Java, scalar Zig, and NEON for single-section calls. Any failed check or missing performance evidence keeps acceleration OFF. No benchmark enables acceleration in a deployed server.

### Replay block edits that expand four-bit palettes

Use patch `0039`, JDK 25, a freshly built library and the unpacked server classpath from the terrain build. Run in a disposable directory. Extract from a stopped, trusted zlib region copy. The output contains only 256 big-endian packed longs per full four-bit section. Extraction uses the server's actual block codec. The replay substitutes distinct object identities for the original palette to isolate the resize.

```bash
set -eu
javac -proc:none -cp "$cp" -d classes "$repo/integration-tests/native/"{NativeBlockCountChecks,PaletteGrowthChecks,PaletteGrowthRegionChecks}.java
testclass=org.mcserver.acceleration.PaletteGrowthChecks
java -cp "classes:$cp" "$testclass" extract "$TEST_REGION" patterns.bin
for mode in SHADOW NATIVE; do
    java --enable-native-access=ALL-UNNAMED -cp "classes:$cp" org.mcserver.acceleration.PaletteGrowthRegionChecks "$TEST_REGION" "$LIB" "$mode"
done
python3 "$repo/tools/benchmark/palette_growth.py" "classes:$cp" "$LIB" patterns.bin growth.json
```

The runner selects `neon` on ARM64. Pass `--kernel auto` on x86. It checks SHADOW first and rotates three fresh JVMs per candidate. Each JVM checks raw words, palette identity and order, dead entries, duplicate identities, malformed indices, preset handling, publication of a fresh snapshot, reload and 5→6 fallback. Native runs intentionally exhaust the buffer pool once before measuring. For the optional-symbol fallback test, use `java --enable-native-access=ALL-UNNAMED -cp "classes:$cp" "$testclass" fallback "$OLD_ABI_1_LIB" patterns.bin` with a pre-0039 library. Omit the pattern file in a direct Java invocation to use seeded synthetic input.

For server frequency profiling, rebuild the terrain probe and pass `-Darmoramc.trackPaletteGrowth=true` without either optimization. `TERRAIN_GROWTH` reports process-wide eligible resizes and native calls during the probe window. With deferred reporting this includes the post-flush observation window. The existing high-altitude marker workload may exercise no growth. Compare representative building and bulk edits separately. See [palette growth results](palette-growth.md).
