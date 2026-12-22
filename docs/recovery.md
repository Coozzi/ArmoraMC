# Operations and Recovery

## Deployment Layout

Prepare JDK 25, Python 3.10 or later, and PyYAML on Linux ARM64. Install the repository's tools and integration-tests directories under /opt/mcserver with the same directory structure. Use mcserver as the service account. Use a separate installation directory for production servers, and do not deploy MCProbe for testing.

```text
/srv/mcserver/
  current -> releases/active
  previous -> releases/last-good
  state/
  releases/
    active/
      jdk/  server.jar  libmc_native.so  mcserver.yml
      cache/  libraries/  versions/  plugins/
      world/  config/  logs/
      release.lock
    last-good/
      ...
      verified.sha256
```

Each release uses a separate data copy. Never let two processes use the active world and permissions store at the same time. This procedure assumes LuckPerms' default local H2 configuration. External databases require additional backups using their own procedures.

1. Place a complete, independent JDK 25 and the distribution files in the release directory. Configure the production address, authentication, whitelist, and ports. Before exposing the server externally, start and stop it with Java alone in an isolated environment to prepare Paperclip and plugin dependencies.
2. With the service stopped, preserve the world, player data, plugin settings, and permissions store in one consistent backup. Keep the original and validate recovery using a copy.
3. Keep release code, JARs, libraries, settings, lock files, and symlinks owned by an administrator. Do not grant the execution account permission to replace code or rename parent directories. Allow writes only to logs, the world, plugin data, state files updated by the server, and state. Install the service file as root-owned with mode 0644.
4. Run the following commands in the new release. `version lock` does not overwrite an existing lock file. Create a new release directory when changing software.

```sh
python3 tools/mcserver --instance /srv/mcserver/releases/active doctor
python3 tools/mcserver --instance /srv/mcserver/releases/active version lock
python3 tools/mcserver --instance /srv/mcserver/releases/active version verify
```

`doctor` checks names, entry points, dependencies, known JAR hashes, and candidate API classes. Nested code and reflection require actual validation. Class-name checks do not guarantee method signatures. Missing required dependencies and hash mismatches block startup.

5. After verifying startup, connection, saving, shutdown, and recovery with the same file set, have an administrator record the single SHA-256 value of `release.lock` in `verified.sha256`. This is the recovery condition for the previous release. **Do not create a verification file without performing verification.**
6. The native default is OFF. Configure only combinations that pass [ARM validation](native-abi.md) as NATIVE, then create a new release lock. An administrator who validated the combination on that machine must record the lock file's single SHA-256 line in `native.approved` for the service to allow NATIVE. Keep the validation report separately. Revalidate whenever code or versions change.
7. Have an administrator point `current` and `previous` to separately verified releases. Test Linux file permissions and write paths before installing the provided systemd unit. Always launch through `serve` so the supervisor holds the lock throughout the server lifecycle.

## Diagnostics and Incident Response

| Situation | Procedure |
|---|---|
| Immediately after startup | For the first 5 minutes, check server logs, required plugins, world access, mode, and memory use. |
| First hour | Use spark to measure TPS, MSPT, GC, and save delays. Return to the Java baseline if values stay above 50ms or save delays increase. |
| Permissions issue | In the interactive local console, run `mcserver permission trace <player-name>`, reproduce the issue, then run the same command to see the latest check of each permission node and result, with a count (up to 512). Stop with `mcserver permission trace stop`. |
| Acceleration diagnostics | Run `mcserver native status` in the console. Check eligible, calls, nativeNs, fallback, mismatch, bufferBytes, and tick metrics. |
| Mismatch | Confirm that the record shows an immediate return to Java. Disable that native combination until it is revalidated. |
| Abnormal JVM exit | Check the systemd restart and `state/force-java`. After resolving the cause and validating the backup, have an administrator clear the flag while the server is stopped. |
| Hash mismatch | Keep the service stopped. Use a verified previous combination; do not bypass the check by recreating the existing lock file. |
| Abnormal save | Stop the service immediately. Preserve the data from the incident and check the backup and permissions in a separate directory. Review potential loss of changes made since the recovery point. |

Interactive console commands run inside the JVM. The systemd unit does not provide an interactive console by default. Do not open a remote command port.

## Version Recovery

First preserve the current data and try disabling acceleration on the same version. After shutdown, creating the `state/force-java` file allows recovery in Java-only mode without changing the version lock.

If version recovery is necessary, wait until the service is fully stopped, then check the previous release's backup point and data compatibility. `python3 tools/mcserver version rollback` checks the previous version's hash and atomically replaces the `current` link. It does not start the server automatically or overwrite the world. Data in the previous release may be old, so resume service only after checking saved blocks, permissions, and access using a copy. If necessary, the operator can restore data from a separate backup.
