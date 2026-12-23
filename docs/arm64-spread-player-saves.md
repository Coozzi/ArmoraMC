# Spreading player saves over ticks on ARM64

2026-12-22 · Linux ARM64 KVM guest (Neoverse-N1, ext4) and Windows 11 x64 · OpenJDK 25.0.5.1 · ArmoraMC 26.3 · patch 0053

**`spreadSaveAllPlayers` removed most of the `save-all` stall with 20 players.** On ARM64 the worst tick in the two seconds after each `save-all` fell from a median of 121 ms to 21 ms. It exceeded 50 ms after 1 of 50 saves with the switch and after all 50 without it. The switch stays opt-in: the clients were idle, the world was small and flat, and the guest shared its CPUs with other services.

## What changes

`save-all` saves every online player in one tick, which costs 5–6 ms per player on this guest. `spreadSaveAll` spreads only chunks. Adding `-Darmoramc.spreadSaveAllPlayers=true` also saves players over the following ticks, with the same limit of 100 ticks. Up to 100 players means one per tick.

- Each player is still saved completely on the server thread, in the same files and format.
- Quitting saves a player at once, as before. The request keeps no player objects, so it cannot write old data over a player who rejoined.
- `save-all flush`, `savePlayers()`, stopping and emergency saves still save everyone at once. After `save-off`, waiting players are saved on the next tick.
- Player time counts against the shared chunk budget. Chunks still finish within the tick limit.
- `Saved the game` is printed before player files are written. A crash or hard kill in that time leaves waiting players with their previous file. Items moved between a player and a container during that time can be lost or duplicated by such a crash. Backup scripts should use `save-all flush`.

The switch has no effect without `spreadSaveAll`. When both are off, each tick adds one check.

Patch 0053 also fixes the chunk queue. Requests in quick succession used to restart it with the same chunks. With a `save-all` every tick, 328 of 400 edited chunks were never saved. Waiting chunks now go first.

## ARM64 results, 20 players

| Mode | Runs / saves | `save-all`, median / max ms | Worst tick within 40 ticks, median / max ms | Saves followed by a tick >50 ms |
|---|---:|---:|---:|---:|
| Both off | 5 / 50 | 116.7 / 148.6 | 120.9 / 544.2 | 50 |
| `spreadSaveAll` | 2 / 20 | 112.0 / 152.8 | 118.2 / 164.3 | 20 |
| Both on | 5 / 50 | 7.4 / 15.7 | 20.9 / 99.6 | 1 |

The runs used three builds, in the orders [off, on, on, off](results/spread-player-saves/arm64-1.json), [off, on, chunks, chunks, on, off](results/spread-player-saves/arm64-2.json) and [on, off](results/spread-player-saves/arm64-3.json). The second build includes review fixes, and the third adds the queue fix. Each server ran under a one-CPU quota at idle priority with 3 GB of memory. A `savePlayers()` call took 104–110 ms in every mode, with one outlier of 835 ms in a run with both off.

On [Windows x64](results/spread-player-saves/windows.json), one run per mode, the worst tick with 20 players fell from a median of 203 ms to 21 ms. With 8 players it fell from 94 ms to 61 ms. That run was disturbed: its plain `savePlayers()` calls took four times as long as in the other modes.

## Checks

The content check compares the level stored in each player file with the player. It passed with 1 and 8 players on both systems, for these cases:

- a single request, which saved one player per tick
- requests every tick and every third tick
- `savePlayers()`, `save-all flush` and `save-off` during a request
- quitting and rejoining while requests keep arriving

A build without fair ordering saved only 2 of 8 players under repeated requests and failed. The [queued chunk test](../integration-tests/spread-save.py) passed on both systems with a new step for requests every tick. The step failed before the fix. The 10,296 upstream unit tests ran on the final source with no failures and 22 skipped.

A [kill test](../integration-tests/kill-player-saves.py) on Windows x64 ended the server process while a request was running, once after 2 of 20 players and once after 8. Every player had a level of their own, so mixed-up files would be found. All player files were complete. The restarted server loaded every player with the level of the file, so waiting players came back with their previous save. It ran on a later build with patches 0054 and 0055.

Not tested: a power failure, statistics and advancement file contents, moving players, large worlds, and more than 20 players.

## Reproduction

Compile `integration-tests/players/PlayerSaveProbe.java` against the server classpath and package it with its `plugin.yml`.

```sh
python tools/benchmark/player_saves.py SERVER.jar cache/mojang_26.3.jar PlayerSaveProbe.jar out.json --players 20 \
  --modes off,players,players,off --rounds 10 --accept-eula
python tools/benchmark/player_saves.py SERVER.jar cache/mojang_26.3.jar PlayerSaveProbe.jar none.json --check --players 1,8 --accept-eula
python integration-tests/kill-player-saves.py SERVER.jar cache/mojang_26.3.jar --delay 0.4 --accept-eula
```
