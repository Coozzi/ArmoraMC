# ArmoraMC Build and Architecture

ArmoraMC starts from Minecraft 26.3 Purpur #2662 source, on Paper 26.3 build 278 instead of the older Paper that Purpur #2662 uses. The upstream commits, LuckPerms download URL, and hash are recorded in [the baseline manifest](../deployment/manifests/upstream.json). Prepare the JDK and Zig intended for operation separately.

## Build

Prepare JDK 25 and Git, then run the following from the Git repository root. On Windows, use .\gradlew.bat instead of ./gradlew. The first run downloads upstream sources and libraries and applies patches, so it can take some time.

```sh
./gradlew applyAllPatches
./gradlew :purpur-server:createPaperclipJar
```

A Java-only build does not require Zig. To create the ARM64 Linux package, add Zig 0.15.2 to PATH and run these tasks.

```sh
./gradlew assembleMcServer --no-configuration-cache
```

- Check the `build/mcserver` directory for `server.jar`, `libmc_native.so`, and `mcserver.yml`. To add LuckPerms, optionally run `python3 deployment/scripts/stage-luckperms.py build/mcserver`. The installer will not overwrite an existing JAR.
- Build a library for the development PC with the separate `./gradlew buildNative` task. On Windows, it creates `native/zig-out/bin/mc_native.dll`.
- Before starting the server, review and accept the [Minecraft EULA](https://www.minecraft.net/eula) yourself. The package does not include an acceptance setting. Internet access is required on the first startup.
- Before operation, follow the [compatibility checks](compatibility.md) and [recovery procedure](recovery.md). Do not copy test server settings, test plugins, or test worlds into operation.

## Boundaries

The [gameplay native review](gameplay-native-review.md) traces the separate paths for chunk loading, block edits, packet writing and movement. Neither experimental save priority switch changes the native ABI.

```text
client -> Purpur network -> Bukkit/Paper plugins -> tick and world
                                                      |
                                            PalettedContainer.pack
                                             /                 \
                                  existing copy/zero       repack only
                                                              |
                                                   NativeEngine.repack
                                                      /             \
                                                Java original      FFM
                                                                     |
                                                               Zig batch
```

Existing Paper and Purpur event ordering, permission checks, scheduler, and world format are retained. After Purpur enables plugins, the server checks required plugins before accepting connections. There is no standalone engine or separate JVM-compatible server.

## Four-bit readout

Patch 0023 runs before the packing decision. For a full 4,096-entry section stored in 256 64-bit words of 16 entries each, Java copies every source word and assigns palette entries in first-seen order. If all 16 indices in a word match a known entry, it fills the corresponding range at once. Partial sections and other bit widths keep the general loop. Neither the on-disk layout nor the plugin API changes.

The specialized loop runs in all three native modes. To compare it with the general Java loop, add `-Darmoramc.disableUniformReadout=true` **before** `-jar` and restart. The switch is read once when the class loads. See the [test procedure](benchmarking.md).

## Experimental completion signal

Patch 0024 adds a JVM startup option, `-Darmoramc.signalRegionFlush=true`, for isolated full-flush tests. Its default is false. Remove the flag and restart to return to Moonrise polling. This experiment uses Java and runs independently of native acceleration.

When enabled, a full flush waits on a per-controller monitor while the existing atomic task count is nonzero. The last task wakes registered waiters. Each waiter rechecks the count after notification, interruption or a five-millisecond timeout. It restores interrupt status after the work drains. No pending write is skipped. Partial flushes, region file format, and the subsequent storage flush are unchanged.

See [profiling and verification](benchmarking.md#diagnose-region-flush-waits) before evaluating this option.

## Experimental region compression

Feature patch 0025 routes region DEFLATE output through `SaveStage.deflater`. With the default settings, the factory returns the original JDK stream. For a disposable test, add `-Darmoramc.fastRegionDeflate=true` before `-jar`. The option selects JDK level 1 for new DEFLATE region writes, including any entity and POI files that use that codec. It leaves the compression identifier, reader, other region codecs and network compression unchanged. It works with native acceleration OFF. Recording JFR stage timings is optional.

Remove the option and restart to restore the default for subsequent writes. Existing chunks keep their current representation until rewritten. No conversion pass runs. Faster compression can increase storage and I/O demand. Compare the [paired server measurements](benchmarking.md#compare-region-compression-on-the-server) on a disposable copy first.

## Reassemble the v1.1.0-alpha archive

The [release manifest](../deployment/manifests/v1.1.0-alpha.json) identifies the exact runtime binaries. Use the tested Paperclip JAR. A fresh build can have a different digest because the build records its Git commit and build metadata. The packaging tool rejects a different binary.

With Zig 0.15.2 and Python 3.10 or newer, run the following from a clean release checkout. The packager reads documentation, tools and test sources from the Git index. Use a new output directory for each attempt.

```sh
mkdir -p build/release-native
zig build-lib native/src/root.zig -O ReleaseFast -target aarch64-linux-gnu -dynamic -fstrip --name mc_native -femit-bin=build/release-native/libmc_native.so
python3 tools/package_release.py v1.1.0-alpha --jar build/mcserver/server.jar --library build/release-native/libmc_native.so --output build/releases/v1.1.0-alpha
python3 tools/verify_release.py build/releases/v1.1.0-alpha/ArmoraMC-v1.1.0-alpha-linux-arm64.zip
cd build/releases/v1.1.0-alpha
sha256sum -c SHA256SUMS
```

The ZIP and `SHA256SUMS` are the two release assets. Use `RELEASE_NOTES.md` as the release description. The packager does not create a tag or publish anything.

## Updating Upstream

1. Merge upstream changes in a separate branch and review `paperCommit` in `gradle.properties` alongside the baseline version.
2. Check Minecraft patches 0022–0025 in `purpur-server/minecraft-patches/features` and Paper patch 0005 in `purpur-server/paper-patches/features` at their call sites. Check whether Paper now has the changes of Minecraft patches 0073 to 0076, and remove the ones it has. Branding and compatibility IDs are in build patches and the `ServerBuildInfoImpl` file patch.
3. Run `applyAllPatches` again. Changes made only in generated paths such as `paper-server` and `purpur-server/src/minecraft` will not be retained.
4. Repeat validation starting with Java-only checks. Do not reuse native-enablement approval from a previous release.

The existing test client is fixed to Minecraft 26.3 protocol 777. Other Minecraft versions require separate validation.
