# Run ArmoraMC v1.1.0-alpha

The GitHub archive `ArmoraMC-v1.1.0-alpha-linux-arm64.zip` includes a server based on Purpur #2662 and the ARM64 Linux library. The [installation guide](../INSTALL.md) covers archive verification and optional LuckPerms setup.

1. Prepare Java 25 on a Linux ARM64 server and extract the ZIP into an empty, dedicated directory. Run it under a dedicated unprivileged account.
2. Use an isolated test directory. The first launch downloads Minecraft dependencies. The server starts without plugins.
3. Run these commands from the working directory.

```sh
java -version
java -Xms2G -Xmx2G -XX:+UseTransparentHugePages -XX:MaxTenuringThreshold=1 -XX:+UseCompactObjectHeaders -jar server.jar --nogui
```

4. Review the [Minecraft EULA](https://www.minecraft.net/eula) and mark acceptance in the generated `eula.txt` only if you agree. Set the allowed connection range, authentication, whitelist, and port in `server.properties`, then restart.
5. Check the status from the local server console with these commands.

```text
armoramc doctor
armoramc native status
stop
```

The `armoramc` and `mcserver` console commands are interchangeable. Existing configurations still use `mcserver.yml`. Leave acceleration `OFF` for normal use. For an isolated comparison, change `mode` to `"SHADOW"` and add `--enable-native-access=ALL-UNNAMED` to the Java command before `-jar`. Complete [hardware validation](native-abi.md) and [version pinning](recovery.md) before enabling NATIVE.

When updating the server, back up existing worlds and the `plugins` directory. The archive contains no user data or EULA acceptance record. For Linux operational tools, refer to the package's `tools` and `deployment` directories. Run integration tests and source builds in the full project.
