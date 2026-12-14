# Plugin Validation

## Scope

The initial baseline is Purpur 26.3 #2662 and LuckPerms Bukkit 5.5.96. Validate other JARs, direct NMS references, reflection, and native dependencies of individual plugins separately. Build with Java 25, Git, Python 3, and Zig 0.15.2. The operations tools require Linux and PyYAML.

Install JARs in the plugins directory as usual. Fresh installations require no plugins. The test fixture explicitly sets `plugins.required` to `[LuckPerms]` and checks that missing or disabled required plugins block startup. See the [operations guide](recovery.md) for diagnostics.

## Local Integration Validation

Tests run only on 127.0.0.1:25598. The client handles login, configuration completion, position checks, commands, and keeping the connection alive. Register one MCTest player on an isolated offline server and connect without administrator privileges. Start only in a new directory with no world files or plugin data.

Use the example below only if you have reviewed and accepted the Minecraft EULA. Use a different working directory for each mode. Do not run servers simultaneously.

```sh
repo="$PWD"
python3 integration-tests/prepare.py build/mcserver/server.jar /srv/mcserver-tests/shadow \
  --mode SHADOW --library build/mcserver/libmc_native.so --accept-eula
cd /srv/mcserver-tests/shadow
python3 "$repo/integration-tests/smoke.py" --mode SHADOW
```

- For OFF, `--library` may be omitted. On a Windows development PC, use native/zig-out/bin/mc_native.dll for SHADOW and NATIVE tests. On x86_64, validation uses scalar.
- The approval flag for NATIVE tests applies only to isolated fixtures. This validation does not automatically approve acceleration in production.
- Use `--repeat` only in disposable test directories created by this tool. A new directory is recommended for each revalidation.
- Do not install MCProbe.jar, test server.properties, or whitelist.json on a production server. Tests do not validate production network authentication, external access, actual gameplay, or concurrent user load.

## Checking both startup policies

From the repository root, run these tests sequentially with the stopped fixture created by `prepare.py`. Each uses its own temporary directory and the fixture's EULA acceptance.

```sh
python3 integration-tests/no-plugins.py /srv/mcserver-tests/shadow
python3 integration-tests/missing-plugin.py /srv/mcserver-tests/shadow
```

The first test starts a plugin-free server with the default config. The second verifies that the explicit LuckPerms requirement blocks startup when the JAR is missing.

## Pass Criteria

| Validation | Observation |
|---|---|
| Startup | LuckPerms active and `lp info` responds |
| First connection | op=false, no permission, execution count 0 |
| Grant group permission | Command execution count 1 |
| Cancellation by another listener | MONITOR observes the cancellation and execution count remains unchanged |
| Explicit user denial | Takes precedence over group inheritance and has no side effects |
| Remove denial and reconnect | Allowed state persists |
| First restart | Allowed state persists; saved emerald block exists |
| Revoke group and restart a second time | Denial persists; saved block exists |
| Native | Mode matches, actual target is called, and there are 0 result mismatches and 0 exception fallbacks |
| Console trace | Decision confirmed for mcserver.test.use |

An automated comparison platform across separate servers is a future task. Current tests validate observations from each individual server against the criteria above.
