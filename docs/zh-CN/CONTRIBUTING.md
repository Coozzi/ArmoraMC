# 为 ArmoraMC 贡献代码

[English](../../CONTRIBUTING.md) · [한국어](../ko/CONTRIBUTING.md) · [日本語](../ja/CONTRIBUTING.md) · **简体中文** · [繁體中文](../zh-TW/CONTRIBUTING.md)

请先阅读[构建说明](../architecture.md)。本项目跟踪 [Purpur](https://github.com/PurpurMC/Purpur)，固定的上游提交记录在 [upstream.json](../../deployment/manifests/upstream.json) 中。

## 修改项目

1. 使用 Git 克隆你自己的分支，并从默认分支创建一个新分支。
2. 使用 JDK 25 应用上游补丁。对生成的 Minecraft 和 Paper 源码所做的修改应放在对应的 Purpur 补丁目录中。ArmoraMC 自有 Java 代码应放在 `purpur-server/src/main/java/org/mcserver` 中。
3. 关闭加速，测试 Java 路径。修改原生代码时，还要使用 Zig 0.15.2 运行 `./gradlew testNative`，并按照[验证流程](../native-abi.md)对比两种实现。
4. 使用一次性世界进行[集成测试](../compatibility.md)。只有隔离的兼容性测试会按设计要求安装 LuckPerms。不要将服务器文件、私人地址、凭据、生成的源码或玩家数据提交到 Git。
5. 向 ArmoraMC 提交拉取请求，说明修改内容、已运行的检查，以及仍存在的限制。

首要目标是最大限度地提高 ARM64 上长时间运行时的游戏性能。请按照[基准测试指南](../benchmarking.md#performance-priority)报告硬件、工作负载和各模式的结果。请列出游戏刻处理时间的 p99、超出时间预算的游戏刻数、所优化操作的延迟及资源用量。

## 报告问题

安全问题请遵循[私密报告流程](SECURITY.md)。

请使用[问题表单](https://github.com/Coozzi/ArmoraMC/issues/new/choose)。如果你在未经修改的 Purpur 上测试过相同行为，请附上版本和结果。上游问题请按照 [Purpur 贡献指南](https://github.com/PurpurMC/Purpur/blob/HEAD/CONTRIBUTING.md)报告。
