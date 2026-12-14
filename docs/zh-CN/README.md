# ArmoraMC

[English](../../README.md) · [한국어](../ko/README.md) · [日本語](../ja/README.md) · **简体中文** · [繁體中文](../zh-TW/README.md)

**面向 Minecraft Java Edition 26.3、运行于 ARM64 Linux 的实验性 Purpur 分支。**

Purpur 负责世界、游戏刻循环和插件。ArmoraMC 使用 Java 25 的 Foreign Function & Memory API，测试以 Zig 实现的 4 位区块调色板打包，并利用 ARM NEON。原生加速默认设为 **OFF**。

[下载 v0.3.0-alpha](https://github.com/Coozzi/ArmoraMC/releases/tag/v0.3.0-alpha) · [安装](INSTALL.md) · [安全](SECURITY.md) · [参与贡献](CONTRIBUTING.md) · [ARM64 测试结果](../benchmark-v03.md)

**v0.3.0-alpha** · Java 现在使用专用循环读取 4 位区块段。[ARM64 虚拟机上的 9 次测试](../benchmark-v03.md)显示，启用 NEON 时，12 次强制保存的总耗时中位数比 OFF 低 7.9%。但三轮中有两轮 NEON 更慢，因此原生加速默认仍为 **OFF**。

[v0.2.0-alpha 测试结果](../benchmark-v02.md) · 在 ARM64 上共进行了 9 次测试。NATIVE 的保存耗时中位数比 ArmoraMC OFF 短 1.4%，比原版 Purpur 长 3.4%。在生成区块和强制保存的压力测试中，两种 ArmoraMC 模式的实际 TPS 中位数均为 12.31。新的批处理 API 仅用于单独的实验，加速默认保持 **OFF**。

## 试用 alpha 版本

请在 Linux ARM64 上使用 Java 25 和新的测试世界。标准启动仅需 Java 25。请从发布页面下载 `ArmoraMC-v0.3.0-alpha-linux-arm64.zip` 和 `SHA256SUMS`，并在下载目录中运行以下命令。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v0.3.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -Xms1G -Xmx2G -jar server.jar --nogui
```

首次启动时会下载 Minecraft 依赖项。请阅读 [Minecraft EULA](https://www.minecraft.net/eula)，仅在同意后接受协议。允许玩家加入前，请先按照[安装指南](INSTALL.md)操作。LuckPerms 为可选插件；如需安装，请参阅[安装指南中的可选插件说明](INSTALL.md#可选安装-luckperms)。

ArmoraMC 的旧名称是 MCServer。在控制台运行 `armoramc native status` 可查看加速状态。`mcserver.yml` 文件、`mcserver` 控制台命令、权限节点和部署路径保持兼容。

## 基准测试结果

首个 alpha 版本测试了每批 4,096 个调色板条目，测量范围包括 FFM 和缓冲区复制。结果因设备而异。

| 平台 | Java | Zig NEON | 耗时变化 |
|---|---:|---:|---:|
| [ARM64 Linux 虚拟机](../arm64-vm.md) | 1.785 µs | 1.524 µs | −14.6% |
| [Galaxy A23](../android-a23.md) | 5.473 µs | 6.856 µs | +25.3% |

在虚拟机的强制保存测试中，总保存时间增加了 7.4%，tick p99 时间增加了 7.3%。测试使用相当于一个 CPU 核心的计算时间，并采用内存文件系统。这些结果不能证明 TPS 有所提升。除隔离测试外，请保持加速关闭。

## 文档

| 指南 | 主题 |
|---|---|
| [架构](../architecture.md) | Purpur 补丁、Java 构建、Zig 0.15.2、ARM64 打包 |
| [原生 ABI](../native-abi.md) | 内存所有权、验证、基准测试 |
| [兼容性](../compatibility.md) | LuckPerms、登录、权限、保存、重启 |
| [运维与恢复](../recovery.md) | 诊断、版本锁定、回滚 |
| [验证历史](../validation.md) | 首个 alpha 版本的测试结果和限制 |

## 上游项目与许可证

ArmoraMC 是基于 [Purpur build 2662](https://github.com/PurpurMC/Purpur/tree/f819952d96ff5fa5304ddcd0a15616a0bfb58174) 的独立分支。[在此报告 ArmoraMC 问题](https://github.com/Coozzi/ArmoraMC/issues)。分享日志前，请移除凭据、玩家标识符和私人地址。

请参阅 [MIT 许可证](../../LICENSE)、各补丁文件头，以及 [Purpur](https://github.com/PurpurMC/Purpur)、[Paper](https://github.com/PaperMC/Paper) 和 [paperweight](https://github.com/PaperMC/paperweight) 的上游声明。
