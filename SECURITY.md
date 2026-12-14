# ArmoraMC security policy

**English** · [한국어](docs/ko/SECURITY.md) · [日本語](docs/ja/SECURITY.md) · [简体中文](docs/zh-CN/SECURITY.md) · [繁體中文](docs/zh-TW/SECURITY.md)

[Overview](README.md) · [Installation](INSTALL.md) · [Report a vulnerability privately](https://github.com/Coozzi/ArmoraMC/security/advisories/new)

## Reporting a vulnerability

Use [GitHub private vulnerability reporting](https://github.com/Coozzi/ArmoraMC/security/advisories/new) for suspected security issues. Sign in to GitHub if prompted. Keep sensitive details out of public issues, discussions, and pull requests.

Include the affected release or commit, platform, Java version, plugin versions, native mode, observed impact, and a minimal description of how you encountered the issue in an environment you control. Redact credentials, addresses, player information, and private paths. Do not attach worlds, database dumps, private keys, or complete server logs.

For ordinary bugs, use the [public issue forms](https://github.com/Coozzi/ArmoraMC/issues/new/choose). If the issue may expose private data or allow unauthorized access, use the private channel first.

## Release scope

ArmoraMC is experimental. Start with the [newest alpha](https://github.com/Coozzi/ArmoraMC/releases) when checking whether an issue persists. There is no long-term support or guaranteed response time. Reports about older builds are welcome. Identify the original version if you cannot safely retest.

## Running a test server

- Verify the archive against its release checksum. A matching checksum alone does not establish who published it.
- Use an unprivileged account and a separate test world. Restrict access to the server, backups, and logs. Keep authentication enabled and limit incoming connections. See the [installation guide](INSTALL.md).
- Install plugins only from trusted sources. Review their permissions and dependencies. Keep the executable files, native library, and release manifests read-only to the runtime account where possible.
- Keep native acceleration `OFF` by default. The native library runs inside the JVM. A native crash can terminate the entire process.
- Stop the server before creating a consistent backup. Test recovery on a separate copy. Never use the offline login settings or test plugin in `integration-tests` on a public server.

If you suspect compromise, isolate the instance, preserve relevant evidence privately, and rotate affected credentials from a trusted environment. Review the [recovery guide](docs/recovery.md) before restoring service.
