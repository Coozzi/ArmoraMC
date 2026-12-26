"""Edit the same terrain with a world editor on two server JARs and compare the results, on disposable servers without players.

World editors such as WorldEdit and FastAsyncWorldEdit reach into chunks: they replace whole sections, read the inner arrays of
blocks and height maps, and count blocks on their own threads. After every edit a plugin reads all blocks, biomes and heights.
The answers of both servers must be equal, and every section must have counted its own blocks correctly. The saved chunks must be
equal as well. Then each server starts again with its edited world, must find the same blocks, and edits the loaded chunks. At
the end the world runs for some seconds with many random ticks, and the counts must still be right."""
import argparse
import re
import shutil
import socket
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path[:0] = [str(ROOT / 'tools/benchmark'), str(ROOT / 'integration-tests')]
from generation import _first_nbt_diff, canonical_region, chunks, entity_summary, read_nbt, wait_generated  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch, properties  # noqa: E402

TERRAIN, BALL, ALL = ('//pos1 -20,55,-20', '//pos2 27,95,27'), ('//pos1 -10,100,-10', '//pos2 10,125,10'), ('//pos1 -20,-64,-20', '//pos2 27,319,27')
# Each edit with the area to select before it and what the editor says when it is done.
FIRST = [
    (TERRAIN, '//overlay grass_block', 'overlaid'),
    ((), '//smooth 2', 'smoothed'),
    ((), '//naturalize', 'more natural'),
    ((), '//setbiome minecraft:desert', 'Biomes were changed'),
    ((), '//replace stone oak_leaves[persistent=false]', 'have been replaced'),
    ((), '//replace dirt,grass_block farmland', 'have been replaced'),
    (BALL, '//generate -h oak_leaves[persistent=false] (x^2+y^2+z^2)<1', 'have been created'),
    ((), '//walls glass', 'have been changed'),
    ((), '//replace air water', 'have been replaced'),
    ((), '//copy', 'entities affected'),
    ((), '//rotate 90', 'has been rotated'),
    ((), '//paste -a', 'entities affected'),
    ((), '//move 5 up', 'blocks moved'),
    ((), '//stack 2 east', 'blocks changed'),
    ((), '//set lava', 'Operation completed|have been changed'),
    (ALL, '//regen', 'Region regenerated'),
    ((), '//undo 4', 'Undid'),
    ((), '//redo 2', 'Redid'),
    ((), '//set stone', 'Operation completed|have been changed'),
    ((), '//undo', 'Undid'),
]
SECOND = [
    (TERRAIN, '//replace air oak_leaves[persistent=false]', 'have been replaced'),
    ((), '//setbiome minecraft:plains', 'Biomes were changed'),
    (BALL, '//set wheat[age=0]', 'Operation completed|have been changed'),
    (ALL, '//replace oak_leaves water', 'have been replaced'),
    ((), '//undo', 'Undid'),
]


def state(server, radius):
    server.command(f'editorprobe {radius}')
    line = server.wait('EDITOR_STATE ', 120).split('EDITOR_STATE ')[1].strip()
    return {k: int(v) for k, v in re.findall(r'(\w+)=(-?\d+)', line)} | {'line': line}


def run(jar, editor, args):
    with tempfile.TemporaryDirectory(prefix='armora-editor-', ignore_cleanup_errors=True) as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache', 'config'):
            (root / folder).mkdir()
        shutil.copyfile(args.cache, root / 'cache/mojang_26.3.jar')
        for name, file in (('GenerationProbe', args.generation_probe), ('EditorProbe', args.probe), ('Editor', editor)):
            shutil.copyfile(file, root / f'plugins/{name}.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'config/paper-global.yml').write_text('chunk-system:\n  worker-threads: 1\n')
        (root / 'config/paper-world-defaults.yml').write_text('chunks:\n  auto-save-interval: 0\n  min-chunk-unload-count: 0\n  min-chunk-unload-fraction: 0.0\n')
        (root / 'server.properties').write_text(properties(8))
        (root / 'eula.txt').write_text('eula=true\n')
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        states, bad, saved = [], [], []
        for start, steps in enumerate((FIRST, SECOND)):
            server = launch(jar, root, args.flag, args.heap)
            try:
                server.wait(r'Done \(', 900)
                if not any('as the Bukkit adapter' in line for line in server.all_lines):
                    raise RuntimeError('the world editor does not support this server')
                server.command('gamerule minecraft:spawn_mobs false')
                if not start:
                    server.command('generationprobe 0 0 0 7')
                    wait_generated(server, 600)
                states.append((f'start {start + 1}', state(server, args.radius)))
                server.command('//world world')
                server.wait('Set the world override', 30)
                for area, edit, answer in steps:
                    for corner, line in enumerate(area):
                        server.command(line)
                        server.wait(('First', 'Second')[corner] + ' position set', 30)
                    server.command(edit)
                    server.wait(answer, 180)
                    time.sleep(args.pause)  # FastAsyncWorldEdit answers before its last chunks are in the world
                    states.append((edit, state(server, args.radius)))
                if start:
                    side = args.radius * 16
                    server.command(f'forceload add {-side} {-side} {side + 15} {side + 15}')  # only these chunks run random ticks
                    server.wait('force loaded', 60)
                    server.command('gamerule minecraft:random_tick_speed 300')
                    server.command('tick unfreeze')
                    time.sleep(12)
                    server.command('tick freeze')
                    time.sleep(0.5)
                    states.append(('after random ticks', state(server, args.radius)))
            except Exception:
                print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
                raise
            finally:
                finish(server, None)
            offline_update = ('com.fastasyncworldedit.core.util.UpdateNotification', 'java.net.ConnectException', 'UnresolvedAddressException', 'CompletableFuture.wrapInCompletionException', 'Utils.toConnectException')
            bad += [line for line in bad_lines(server.all_lines) if not any(tok in line for tok in offline_update)]
            if not start:
                saved = {key: canonical_region(data) if '/region/' in key[0] else entity_summary(data) for key, data in chunks(root)}
        return states, saved, bad


def problems(old, new):
    """What is wrong with the two runs, as a list of sentences."""
    found = [f'problem line: {line}' for run in (old, new) for line in run[2]]
    for name, run in (('first', old), ('second', new)):
        states = dict(run[0])
        for step, now in run[0]:
            if now['wrong']:
                found.append(f'{name} server, {step}: {now["line"]}')
        before = [now for step, now in run[0] if step != 'start 2'][len(FIRST)]
        if any(before[k] != states['start 2'][k] for k in ('blocks', 'biomes', 'heights', 'ticking')):
            found.append(f'{name} server: other blocks after the second start: {before["line"]} and {states["start 2"]["line"]}')
        numbers = [now['blocks'] for step, now in run[0]]
        if len(set(numbers)) < 0.5 * len(numbers) or numbers[-1] == numbers[-2] or not any(now['ticking'] > 10000 for _, now in run[0]):
            found.append(f'{name} server: the edits changed too little, this proves nothing')
    for (step, a), (_, b) in zip(old[0], new[0]):
        # FastAsyncWorldEdit regenerates on several threads: even on one server a few blocks differ from one time to the next.
        keys = ('sections', 'biomes', 'heights', 'ticking') + (() if step == '//regen' else ('blocks',))
        if step != 'after random ticks' and any(a[k] != b[k] for k in keys):
            found.append(f'{step}: {b["line"]} instead of {a["line"]}')
    if old[1].keys() != new[1].keys():
        found.append(f'{len(old[1].keys() ^ new[1].keys())} chunks were saved by only one server')
    differ = sorted(k for k in old[1].keys() & new[1].keys() if old[1][k] != new[1][k])
    for name, place in differ[:3]:
        a, b = old[1][name, place], new[1][name, place]
        found.append(f'{name} chunk {place % 32} {place // 32}: ' + ((_first_nbt_diff(read_nbt(a)[1], read_nbt(b)[1]) or 'raw bytes differ') if '/region/' in name else f'{a[:2]!r} and {b[:2]!r}'))
    if differ:
        found.append(f'{len(differ)} of {len(old[1])} saved chunks differ')
    return found


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('old', 'new', 'cache', 'generation_probe', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--editor', type=Path, action='append', required=True, help='JAR of a world editor, once for each')
    parser.add_argument('--radius', type=int, default=3, help='chunks around the origin that the plugin reads')
    parser.add_argument('--pause', type=float, default=1.0, help='seconds between an edit and the reading')
    parser.add_argument('--heap', default='1G')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    failed = False
    for editor in args.editor:
        runs = []
        for jar in (args.old, args.new):
            runs.append(run(jar, editor, args))
            print(f'{editor.name} on {jar.name}: {len(runs[-1][0])} states, {len(runs[-1][1])} saved chunks', flush=True)
        for step, now in runs[1][0]:
            print(f'  {step}: {now["line"]}')
        wrong = problems(*runs)
        print('\n'.join([f'FAIL {editor.name}', *wrong]) if wrong else f'PASS {editor.name}', flush=True)
        failed |= bool(wrong)
    raise SystemExit(failed)
