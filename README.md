# ArmoraMC

**English** · [한국어](docs/ko/README.md) · [日本語](docs/ja/README.md) · [简体中文](docs/zh-CN/README.md) · [繁體中文](docs/zh-TW/README.md)

**An experimental Purpur fork for Minecraft Java Edition 26.3 on ARM64 Linux.**

Purpur handles the world, tick loop, and plugins. ArmoraMC uses Java 25's Foreign Function & Memory API to test a Zig implementation of 4-bit chunk palette packing on ARM NEON. Native acceleration defaults to **OFF**.

[Download v0.3.0-alpha](https://github.com/Coozzi/ArmoraMC/releases/tag/v0.3.0-alpha) · [Installation](INSTALL.md) · [Security](SECURITY.md) · [Contributing](CONTRIBUTING.md) · [ARM64 results](docs/benchmark-v03.md)

**v0.3.0-alpha** · Java now uses a dedicated loop to read full four-bit sections. In [nine ARM64 VM trials](docs/benchmark-v03.md), median time for 12 forced saves was 7.9% lower with NEON than with OFF. NEON took longer in two of three rounds. Native acceleration stays **OFF** by default.

[v0.2.0-alpha results](docs/benchmark-v02.md) · In a nine-run ARM64 test, median save time in NATIVE was 1.4% shorter than ArmoraMC OFF and 3.4% longer than Purpur. Median effective TPS was 12.31 in both ArmoraMC modes. The batch API is experimental and is only used in a separate benchmark. Acceleration remains **OFF**.

## Try the alpha

Use a new test world on Linux ARM64 with Java 25. No plugins are required. Download `ArmoraMC-v0.3.0-alpha-linux-arm64.zip` and `SHA256SUMS` from the release page. Run these commands in the download directory.

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v0.3.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms1G -Xmx2G -jar server.jar --nogui
```

The first launch downloads Minecraft dependencies. Review the [Minecraft EULA](https://www.minecraft.net/eula) and accept it only if you agree. See the [installation guide](INSTALL.md) for local access, optional LuckPerms setup, and upgrades.

ArmoraMC was previously named MCServer. Run `armoramc native status` in the console to check acceleration. The `mcserver.yml` file, `mcserver` console command, permission nodes, and deployment paths remain compatible.

## What the benchmarks show

The first alpha tested 4,096 palette entries per batch, including FFM and buffer copies. The timing varied by device.

| Platform | Java | Zig NEON | Change in time |
|---|---:|---:|---:|
| [ARM64 Linux VM](docs/arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](docs/android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

In the VM's forced-save test, total save time rose 7.4% and p99 tick time rose 7.3%. The test used one CPU's worth of time and an in-memory filesystem. These results do not establish a TPS improvement. Leave acceleration off outside isolated tests.

## Documentation

| Guide | Topics |
|---|---|
| [Architecture](docs/architecture.md) | Purpur patches, Java builds, Zig 0.15.2, ARM64 packaging |
| [Native ABI](docs/native-abi.md) | Memory ownership, validation, benchmarks |
| [Compatibility](docs/compatibility.md) | LuckPerms, login, permissions, saves, restarts |
| [Operations and recovery](docs/recovery.md) | Diagnostics, version locks, rollback |
| [Validation history](docs/validation.md) | Builds, test results and limitations |

## Upstream and license

ArmoraMC is an independent fork based on [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174). [Report ArmoraMC issues here](https://github.com/Coozzi/ArmoraMC/issues). Remove credentials, player identifiers, and private addresses from logs before sharing them.

See the [MIT license](LICENSE), individual patch headers, and the upstream notices for [Purpur](https://github.com/PurpurMC/Purpur), [Paper](https://github.com/PaperMC/Paper), and [paperweight](https://github.com/PaperMC/paperweight).
