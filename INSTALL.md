# Install ArmoraMC

**English** · [한국어](docs/ko/INSTALL.md) · [日本語](docs/ja/INSTALL.md) · [简体中文](docs/zh-CN/INSTALL.md) · [繁體中文](docs/zh-TW/INSTALL.md)

[Overview](README.md) · [Security](SECURITY.md) · [Build from source](docs/architecture.md)

## Requirements

Use a separate test directory on Linux ARM64 with Java 25, `unzip`, and `sha256sum`. Python 3 is only needed for the optional plugin installer and management tools. Run the server as a dedicated user without administrator privileges. The first launch needs internet access to fetch dependencies. Keep production data separate.

## Verify and extract

Use the ZIP and SHA256SUMS supplied together. If this version is not listed on GitHub yet, use only the matching files provided with the candidate.

Download **ArmoraMC-v1.1.0-alpha-linux-arm64.zip** and **SHA256SUMS** from the [same release](https://github.com/Coozzi/ArmoraMC/releases). The automatic source archives do not include a runnable JAR. Run the following in the download directory. Stop if verification fails.

```sh
sha256sum -c SHA256SUMS
unzip ArmoraMC-v1.1.0-alpha-linux-arm64.zip -d armoramc
cd armoramc
java -version
```

## First start

The default configuration starts without plugins.

```sh
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

Review the [Minecraft EULA](https://www.minecraft.net/eula). Only if you agree, set `eula=true` in the generated `eula.txt`. The example uses a 2 GiB Java heap, and the process used about 600 MB more in a short test. Plan for more with plugins. In an [ARM64 test with ten players](docs/gameplay.md) the three `-XX` options reduced slow ticks and pauses for memory cleanup. Huge pages need Linux and a kernel that allows them. If the kernel does not, Java prints a warning and starts without them. On other systems, leave out `-XX:+UseTransparentHugePages`. Do not go below 2 GiB with several players who explore.

Before the next start, edit `server.properties`. For a local test, use these settings to keep connections on the same machine and require authentication. See [Paper's server settings](https://docs.papermc.io/paper/reference/server-properties/).

```properties
server-ip=127.0.0.1
online-mode=true
white-list=true
enable-rcon=false
```

Restart with the same Java command. After startup completes, check the server console.

```text
armoramc doctor
armoramc native status
```

Expect `No required plugins configured` and native mode `OFF`. Add your test player with `whitelist add <player>` in the console and connect from Minecraft Java 26.3 on the same machine. Use `stop` to save and shut down cleanly.

## Optional region compression

On a disposable copy, insert `-Darmoramc.fastRegionDeflate=true` before `-jar` to test level 1 DEFLATE. This Java option works with native acceleration OFF. It can increase storage use. Remove the option and restart to restore the default for future writes. Previously written chunks remain readable.

## Optional LuckPerms support

For group and permission management, stop the server and run the installer with Python 3.

```sh
python3 deployment/scripts/stage-luckperms.py .
```

The installer downloads LuckPerms Bukkit 5.5.96, checks its SHA-256, and refuses to overwrite an existing JAR. Restart and run `lp info` in the console.

To block startup if LuckPerms fails to load, change `required: []` to `required: [LuckPerms]` under `plugins` in `mcserver.yml`. Leave the other settings intact. Existing installations that explicitly require the plugin retain that requirement. The compatibility test fixture always requires it.

## Troubleshooting

- **Wrong Java version** — Check `java -version` in the same shell or service account used to start the server.
- **LuckPerms missing** — Check the required list in `mcserver.yml`. If your server relies on LuckPerms, verify the installer output and `plugins/LuckPerms.jar` before reopening it.
- **Native error** — Set `native.mode` to `"OFF"` in `mcserver.yml` and restart. See the [native ABI guide](docs/native-abi.md) for isolated SHADOW testing.

## Upgrade and rollback

Run `stop` and wait for exit before backing up the complete instance and any external permission database. Verify the new archive in a fresh directory. Restore a copy of the backup there, preserve the new binaries, and test login, permissions, saving, and a restart. Keep the old instance stopped during the test. To revert, stop the new instance and use the previous binaries with their matching backup. Never open an upgraded world in an older build without a compatible backup. See [operations and recovery](docs/recovery.md).
