# 安装 ArmoraMC

[English](../../INSTALL.md) · [한국어](../ko/INSTALL.md) · [日本語](../ja/INSTALL.md) · **简体中文** · [繁體中文](../zh-TW/INSTALL.md)

[概览](README.md) · [安全](SECURITY.md) · [从源码构建](../architecture.md)

## 环境要求

请在 Linux ARM64 上使用独立的测试目录，并准备 Java 25、`unzip` 和 `sha256sum`。标准启动仅需 Java 25。使用无管理员权限的专用账户运行服务器。首次启动需要联网下载依赖项。生产数据请单独存放。

## 校验并解压

请使用同一版本的 ZIP 和 SHA256SUMS。在 GitHub 发布之前，请使用候选版本随附的文件。

从[同一发布页面](https://github.com/Coozzi/ArmoraMC/releases)下载 **ArmoraMC-v1.1.0-alpha-linux-arm64.zip** 和 **SHA256SUMS**。自动生成的源码归档不包含可运行的 JAR。在下载目录中运行以下命令。如果校验失败，请停止操作。

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -version
```

## 启动服务器

LuckPerms 为可选插件。服务器默认不要求安装任何插件，可以在没有插件的情况下启动。首次启动时请阅读 [Minecraft EULA](https://www.minecraft.net/eula)。只有在同意协议后，才在生成的 `eula.txt` 中设置 `eula=true`。以下示例使用 2 GiB 的 Java 堆，在短时间测试中，进程另外使用了约 600 MB 内存。如果使用插件，请预留更多内存。在[模拟十名玩家的 ARM64 测试](../gameplay.md)中，这三个 `-XX` 选项减少了慢 tick 和内存回收造成的停顿。Huge page 需要 Linux，并且内核必须允许。如果内核不允许，Java 会显示警告，并在不使用该功能的情况下启动。在其他系统上，请去掉 `-XX:+UseTransparentHugePages`。如果有多名玩家探索新地形，请不要将堆设置为小于 2 GiB。

启动前，请编辑 `server.properties`。本地测试可使用以下设置，将连接限制在本机并要求身份验证。另请参阅 [Paper 服务器设置](https://docs.papermc.io/paper/reference/server-properties/)。

```properties
server-ip=127.0.0.1
online-mode=true
white-list=true
enable-rcon=false
```

运行服务器：

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

启动完成后，在服务器控制台检查状态。

```text
armoramc doctor
armoramc native status
```

`armoramc doctor` 应确认没有必需插件。原生模式应为 `OFF`。在控制台运行 `whitelist add <player>` 添加测试玩家，然后从同一台机器上的 Minecraft Java 26.3 客户端连接。使用 `stop` 保存数据并正常关闭服务器。

## 可选的区域文件压缩设置

在测试世界的副本上，将 `-Darmoramc.fastRegionDeflate=true` 添加到 `-jar` 之前即可试用 DEFLATE 级别 1。即使原生加速为 OFF，此 Java 选项也能生效。它可能会增加存储空间需求。移除该选项并重启后，后续写入将恢复默认压缩设置，已保存的区块仍可读取。

## 可选安装 LuckPerms

此安装程序和管理工具需要 Python 3，标准服务器启动不需要 Python 3。如果需要 LuckPerms Bukkit 5.5.96，请先在服务器控制台运行 `stop`，并等待服务器退出。在服务器目录中运行安装程序。它会固定安装该版本、验证 SHA-256，并且不会覆盖已有的 JAR 文件。

```sh
python3 deployment/scripts/stage-luckperms.py .
```

重新启动服务器后，可在控制台运行 `lp info` 确认 LuckPerms 已加载。

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

若要要求服务器启动时必须加载该插件，请在 `mcserver.yml` 的 `plugins` 下设置 `required: [LuckPerms]`，并保留该文件中的其他设置。若用户配置已明确要求 LuckPerms，该要求会继续生效。只有隔离的兼容性测试会按设计要求安装此插件。

如果 `armoramc doctor` 报告仍有必需插件未安装，请检查 `mcserver.yml` 中 `plugins.required` 的设置。确认是否确实需要这些插件，并安装所有列出的插件；如不再需要某项要求，请在保留其他设置的前提下更新配置。

## 故障排查

- **Java 版本不正确** — 在启动服务器所用的同一 shell 或服务账户下运行 `java -version` 检查。
- **原生错误** — 在 `mcserver.yml` 中将 `native.mode` 设为 `"OFF"` 并重启。隔离环境中的 SHADOW 测试请参阅[原生 ABI 指南](../native-abi.md)。

## 升级与回滚

运行 `stop` 并等待进程退出，然后备份完整实例和任何外部权限数据库。在新目录中校验新归档。将备份副本恢复到该目录，保留新二进制文件，并测试登录、权限、保存和重启。测试期间请保持旧实例停止。要回滚，请停止新实例，并使用旧版二进制文件及其对应的备份。没有兼容备份时，切勿在旧版构建中打开已升级的世界。请参阅[运维与恢复](../recovery.md)。
