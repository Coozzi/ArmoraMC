# ArmoraMC

**English** · [한국어](docs/ko/README.md) · [日本語](docs/ja/README.md) · [简体中文](docs/zh-CN/README.md) · [繁體中文](docs/zh-TW/README.md)

**An experimental Purpur fork for Minecraft Java Edition 26.3 on ARM64 Linux.**

Purpur handles the world, tick loop, and plugins. ArmoraMC uses Java 25's Foreign Function & Memory API to test a Zig implementation of 4-bit chunk palette packing on ARM NEON. Native acceleration defaults to **OFF**.

[Releases](https://github.com/Coozzi/ArmoraMC/releases) · [Installation](INSTALL.md) · [Security](SECURITY.md) · [Contributing](CONTRIBUTING.md) · [ARM64 results](docs/arm64-worker-matrix.md)

**[v1.1.0-alpha](docs/releases/v1.1.0-alpha.md)** · This test build does less work per tick, keeps less in memory and no longer loses light updates on ARM64. A new start command shortens memory cleanup. These changes reduced long ticks in [scripted ordinary play](docs/gameplay.md). It also adds experiments aimed at faster path searches and shorter blocking world saves, which are off by default. Gameplay performance on a physical ARM64 server remains unverified.

Previous results · [v0.3.0-alpha](docs/benchmark-v03.md) · [v0.2.0-alpha](docs/benchmark-v02.md)

## Try the alpha

Use a new test world on Linux ARM64 with Java 25. No plugins are required. Use the ZIP and SHA256SUMS supplied together. If this version is not listed on GitHub yet, use only the matching files provided with the candidate.

`ArmoraMC-v1.1.0-alpha-linux-arm64.zip` · `SHA256SUMS`

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

The first launch downloads Minecraft dependencies. Review the [Minecraft EULA](https://www.minecraft.net/eula) and accept it only if you agree. See the [installation guide](INSTALL.md) for local access, optional LuckPerms setup, and upgrades.

ArmoraMC was previously named MCServer. Run `armoramc native status` in the console to check acceleration. The `mcserver.yml` file, `mcserver` console command, permission nodes, and deployment paths remain compatible.

## What the benchmarks show

**Ordinary play.** Scripted players shared a world on an ARM64 KVM guest, with the start command above on both servers. With thirty players v1.1.0-alpha had [88% fewer ticks over 50 ms](docs/gameplay.md) than Purpur 2662, and the mean tick fell from 24.7 to 20.7 ms. With nine players it had 3 such ticks instead of 33. On a Galaxy A23 an earlier build was not faster. No physical ARM64 Linux server was tested.

**Native acceleration.** The first alpha tested 4,096 palette entries per batch, including FFM and buffer copies. The timing varied by device.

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

ArmoraMC is an independent fork based on [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) and [Paper 26.3 build 278](https://github.com/PaperMC/Paper/tree/3ea487e49eb132f29170873cde9bf5816a4dfda3). [Report ArmoraMC issues here](https://github.com/Coozzi/ArmoraMC/issues). Remove credentials, player identifiers, and private addresses from logs before sharing them.

See the [MIT license](LICENSE), individual patch headers, and the upstream notices for [Purpur](https://github.com/PurpurMC/Purpur), [Paper](https://github.com/PaperMC/Paper), and [paperweight](https://github.com/PaperMC/paperweight).
