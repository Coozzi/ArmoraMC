# One connected player on a local test world

For the instrumented probe, compile against ArmoraMC and follow the [first edit and flush procedure](arm64-route-flush.md#test-design). The results below use the earlier probe.

This is a functional screen for v1.0.0-alpha. Each binary ran once on a busy Windows x64 development machine. The Purpur run overlapped a local build. JVM warmup, memory pressure, fresh spawn coordinates and background activity were uncontrolled. Do not rank builds from these samples or infer ARM64 performance.

## Workload

The same MCProbe JAR, Java 25.0.3, one Moonrise worker, two JVM-visible processors, 128–1,100 MiB heap, seed 2662, flat generator, view and simulation distances of three, and fresh loopback directories were used. ArmoraMC used OFF. A protocol 777 test client joined without operator privileges. After an initial spectator teleport, it sent 256 half-block position updates with client tick boundaries. The server confirmed arrival at each of eight consecutive chunks before the next leg. The client acknowledged chunk batches and received 72 chunk packets during each timed route.

MCProbe placed 16 stone blocks and removed eight per waypoint via Bukkit with physics disabled. It issued one blocking save after the last edit. The following 120 ticks exclude the flush tick. These are synthetic edits, not interactive survival gameplay. There were no production plugins or other players. The separate LuckPerms test checks persistence on restart.

## Single observations in execution order

| Build | TPS | Ticks over 50 ms | Tick p99 / worst ms | Flush ms | Post p99 ms | CPU s | End RSS MiB | Process read / write MiB |
|---|---:|---:|---:|---:|---:|---:|---:|---:|
| [Purpur 2662](results/v1.0.0-alpha/purpur.json) | 19.85 | 3/391 | 49.81 / 354.75 | 350.91 | 4.20 | 16.42 | 536.2 | 0.31 / 9.18 |
| [v1.0.0-alpha](results/v1.0.0-alpha/candidate.json) | 20.00 | 2/384 | 7.16 / 280.69 | 275.32 | 4.88 | 12.25 | 849.5 | 0.29 / 8.97 |
| [v0.4.0-alpha](results/v1.0.0-alpha/previous.json) | 20.00 | 3/384 | 7.33 / 261.03 | 150.16 | 3.28 | 10.47 | 753.4 | 0.31 / 8.99 |

Each run had zero over-budget ticks in the 120-tick recovery window. The candidate had a longer flush, higher CPU time and higher end RSS than the previous alpha in this sample. The CPU window includes the wait for the client. Optional psutil counters cover process I/O, including buffered operations, between the ready and completion messages. Physical disk traffic and sustainable player capacity were not measured.

## Reproduce

Run from a source checkout. Use a private local test host with TCP port 25598 free. Build the probe once against an unpacked 26.3 runtime classpath (versions before libraries). Install psutil if process-level I/O and RSS are required. Use the EULA flag only after accepting the Minecraft EULA. Do not copy test settings to a live server.

```bash
mkdir -p "$out/route-classes"
javac -proc:none -cp "$cp" -d "$out/route-classes" integration-tests/route/RouteProbe.java
jar cf "$out/MCProbe.jar" -C "$out/route-classes" . -C integration-tests/route plugin.yml
export _JAVA_OPTIONS="-Xms128m -Xmx1100m -XX:ActiveProcessorCount=2"
python3 tools/benchmark/player_route.py "$jar" "$mojang_cache_jar" "$out/MCProbe.jar" "$out/route.json" --accept-eula
```

Use a fresh output path for each run. For performance conclusions, use repeated, rotated runs on dedicated ARM64 with matched resources and representative worlds.
