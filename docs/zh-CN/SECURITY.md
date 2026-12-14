# ArmoraMC 安全政策

[English](../../SECURITY.md) · [한국어](../ko/SECURITY.md) · [日本語](../ja/SECURITY.md) · **简体中文** · [繁體中文](../zh-TW/SECURITY.md)

[概览](README.md) · [安装](INSTALL.md) · [私下报告漏洞](https://github.com/Coozzi/ArmoraMC/security/advisories/new)

## 报告漏洞

如怀疑存在安全问题，请通过 [GitHub 私密漏洞报告](https://github.com/Coozzi/ArmoraMC/security/advisories/new)提交。若系统提示，请登录 GitHub。请勿在公开 issue、讨论区或拉取请求中披露敏感细节。

请提供受影响的发布版本或提交、平台、Java 版本、插件版本、原生模式、观察到的影响，以及在你控制的环境中发现问题的简要说明。请删除凭据、地址、玩家信息和私人路径。请勿附上世界文件、数据库转储、私钥或完整服务器日志。

普通错误请使用[公开问题表单](https://github.com/Coozzi/ArmoraMC/issues/new/choose)。如果问题可能泄露私人数据或导致未授权访问，请优先使用私密渠道。

## 发布版本范围

ArmoraMC 仍处于实验阶段。排查问题是否仍然存在时，请从[最新 alpha 版本](https://github.com/Coozzi/ArmoraMC/releases)开始。目前不提供长期支持，也不保证响应时间。欢迎报告旧版本的问题。如果无法安全地重新测试，请注明最初使用的版本。

## 运行测试服务器

- 根据发布页提供的校验和验证归档。校验和匹配本身不能证明发布者身份。
- 使用无特权账户和独立测试世界。限制服务器、备份和日志的访问权限。保持身份验证开启，并限制入站连接。请参阅[安装指南](INSTALL.md)。
- 只安装可信来源的插件。检查其权限和依赖项。条件允许时，请将可执行文件、原生库和发布清单设为运行账户只读。
- 默认保持原生加速为 `OFF`。原生库在 JVM 内运行，原生崩溃可能导致整个进程退出。
- 创建一致的备份前先停止服务器。在单独的副本上测试恢复。切勿在公开服务器上使用离线登录设置或 `integration-tests` 中的测试插件。

如果怀疑实例已遭入侵，请隔离该实例，并私下保留相关证据。随后从可信环境轮换受影响的凭据。恢复服务前请查看[恢复指南](../recovery.md)。
