# Contributing to ArmoraMC

**English** · [한국어](docs/ko/CONTRIBUTING.md) · [日本語](docs/ja/CONTRIBUTING.md) · [简体中文](docs/zh-CN/CONTRIBUTING.md) · [繁體中文](docs/zh-TW/CONTRIBUTING.md)

Start with the [build instructions](docs/architecture.md). The project tracks [Purpur](https://github.com/PurpurMC/Purpur), and the pinned upstream commits are in [upstream.json](deployment/manifests/upstream.json).

## Making a change

1. Clone your fork with Git and create a branch from the default branch.
2. Apply the upstream patches using JDK 25. Keep changes to generated Minecraft and Paper sources in the corresponding Purpur patch directories. Keep ArmoraMC's own Java code in `purpur-server/src/main/java/org/mcserver`.
3. Test the Java path with acceleration off. For native changes, also run `./gradlew testNative` with Zig 0.15.2 and compare both implementations using the [validation procedure](docs/native-abi.md).
4. Use a disposable world for [integration tests](docs/compatibility.md). Keep server files, private addresses, credentials, generated sources, and player data out of your commits.
5. Open a pull request against ArmoraMC with a description of the change, the checks you ran, and any remaining limitations.

Our top priority is sustained gameplay performance on ARM64. Follow the [benchmarking guide](docs/benchmarking.md#performance-priority) and report hardware, workload and results for each mode. Include tick p99, ticks over budget, the optimized operation's latency and resource use.

## Reporting a problem

For security concerns, follow the [private reporting process](SECURITY.md).

Use the [issue forms](https://github.com/Coozzi/ArmoraMC/issues/new/choose). If you have tested the same behavior on unmodified Purpur, include the version and result. Report upstream issues according to [Purpur's contribution guide](https://github.com/PurpurMC/Purpur/blob/HEAD/CONTRIBUTING.md).
