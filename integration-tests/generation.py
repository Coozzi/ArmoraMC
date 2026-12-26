"""Generate the same chunks with two server JARs and compare what they save, on disposable servers without players.

Each server has one worker thread and does not tick. It gets the chunks one by one in a fixed order, in four passes, and unloads
none of them in between, so both servers do the same work in the same order. The saved chunks must be equal: blocks, biomes, block
entities, scheduled ticks, height maps, positions for later updates, structures and light, also of the unfinished chunks around
the square. Only the time of saving (LastUpdate) and the random parts of entities may differ, because the world seed does not
decide them. Of entities the test compares the kind, position, passengers, loot table and seed of the loot. A smaller square is
generated in each of some rare biomes with surface rules of their own.

With --random-rules a data pack puts random surface rules before the usual ones. With --edge-rules it has one rule for each limit
that lets the generator skip blocks. With --restart each server starts a second time in the same world and generates a larger
square around the saved chunks, finished and unfinished ones."""
import argparse
import io
import json
import random
import re
import shutil
import socket
import struct
import sys
import tempfile
import zipfile
import zlib
from collections import Counter
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from release_soak import PORT, bad_lines, finish, launch, properties  # noqa: E402

RARE = ('badlands', 'eroded_badlands', 'wooded_badlands', 'frozen_ocean', 'deep_frozen_ocean', 'desert', 'mangrove_swamp', 'swamp', 'warm_ocean',
        'stony_shore', 'jagged_peaks', 'frozen_peaks', 'ice_spikes', 'old_growth_pine_taiga', 'windswept_savanna', 'mushroom_fields', 'deep_dark')
# What must be in the area, so that every changed part of the generator had something to do.
CONTENT = {'overworld': ('deepslate_iron_ore', 'granite', 'spawner', 'budding_amethyst', 'bedrock', 'lava'),
           'nether': ('nether_quartz_ore', 'ancient_debris', 'bedrock'), 'end': ('end_stone', 'chorus_plant')}


# For each dimension: the lowest and highest block, some biomes and tags.
PLACES = {'overworld': (-64, 319, ('#is_forest', '#is_ocean', '#is_mountain', '#is_river', '#is_badlands', 'plains', 'dripstone_caves', 'lush_caves')),
          'nether': (0, 127, ('#is_nether', 'nether_wastes', 'crimson_forest', 'warped_forest', 'soul_sand_valley', 'basalt_deltas')),
          'end': (0, 127, ('#is_end', 'end_highlands', 'end_midlands', 'small_end_islands', 'end_barrens'))}
NOISES = ('surface', 'patch', 'gravel', 'ice', 'calcite', 'badlands_surface', 'cave_cheese', 'nether_state_selector')
BLOCKS = ('gold_block', 'red_wool', 'glass', 'gravel', 'stone', 'netherrack', 'end_stone', 'air', 'water', 'lava', 'oak_leaves', 'glowstone')
# Two thin layers in each dimension that are always there, at heights with stone, before the random rules.
GUARANTEED = {
    'overworld': ((30, 33, 'gold_block'), (34, 36, 'red_wool')),
    'nether': ((40, 45, 'gold_block'), (46, 50, 'glass')),
    'end': ((50, 56, 'gold_block'), (56, 62, 'red_wool')),
}


# The lowest height of the layers with one rule for each limit, and the blocks that they must leave.
EDGES = {'overworld': 10, 'nether': 51}
EDGE_BLOCKS = {'overworld': ('white_concrete', 'orange_concrete', 'lime_concrete', 'magenta_concrete'),
               'nether': ('white_concrete', 'orange_concrete', 'lime_concrete', 'cyan_concrete', 'pink_concrete')}


# A small reader and writer for NBT that keeps every type, array, order of a list and the raw bytes of numbers, names and texts.
def _read_tag(buf, off, tag_type):
    if tag_type == 1:
        return (1, struct.unpack_from('>b', buf, off)[0]), off + 1
    if tag_type == 2:
        return (2, struct.unpack_from('>h', buf, off)[0]), off + 2
    if tag_type == 3:
        return (3, struct.unpack_from('>i', buf, off)[0]), off + 4
    if tag_type == 4:
        return (4, struct.unpack_from('>q', buf, off)[0]), off + 8
    if tag_type == 5:
        return (5, struct.unpack_from('>4s', buf, off)[0]), off + 4  # the bits of a float
    if tag_type == 6:
        return (6, struct.unpack_from('>8s', buf, off)[0]), off + 8  # the bits of a double
    if tag_type == 7:
        n = struct.unpack_from('>i', buf, off)[0]
        off += 4
        return (7, bytes(buf[off:off + n])), off + n
    if tag_type == 8:
        n = struct.unpack_from('>H', buf, off)[0]
        off += 2
        return (8, bytes(buf[off:off + n])), off + n  # not decoded, Java has its own kind of UTF-8
    if tag_type == 9:
        elem_type, n = struct.unpack_from('>Bi', buf, off)
        off += 5
        items = []
        for _ in range(n):
            item, off = _read_tag(buf, off, elem_type)
            items.append(item)
        return (9, (elem_type, items)), off
    if tag_type == 10:
        entries = {}
        while True:
            ct = buf[off]
            off += 1
            if ct == 0:
                break
            kn = struct.unpack_from('>H', buf, off)[0]
            off += 2
            key = bytes(buf[off:off + kn])
            off += kn
            val, off = _read_tag(buf, off, ct)
            entries[key] = val
        return (10, entries), off
    if tag_type == 11:
        n = struct.unpack_from('>i', buf, off)[0]
        off += 4
        return (11, bytes(buf[off:off + 4 * n])), off + 4 * n
    if tag_type == 12:
        n = struct.unpack_from('>i', buf, off)[0]
        off += 4
        return (12, bytes(buf[off:off + 8 * n])), off + 8 * n
    raise ValueError(f'unknown NBT tag type {tag_type}')


def read_nbt(data):
    tag_type = data[0]
    name_len = struct.unpack_from('>H', data, 1)[0]
    name = bytes(data[3:3 + name_len])
    val, end = _read_tag(data, 3 + name_len, tag_type)
    if end != len(data):
        raise ValueError(f'trailing NBT bytes: {end} != {len(data)}')
    return name, val


def _write_tag(out, tag):
    t, v = tag
    if t == 1:
        out.append(struct.pack('>b', v))
    elif t == 2:
        out.append(struct.pack('>h', v))
    elif t == 3:
        out.append(struct.pack('>i', v))
    elif t == 4:
        out.append(struct.pack('>q', v))
    elif t in (5, 6):
        out.append(v)
    elif t == 7:
        out.append(struct.pack('>i', len(v)))
        out.append(v)
    elif t == 8:
        out.append(struct.pack('>H', len(v)))
        out.append(v)
    elif t == 9:
        elem_type, items = v
        out.append(struct.pack('>Bi', elem_type, len(items)))
        for item in items:
            _write_tag(out, item)
    elif t == 10:
        for kb in sorted(v):
            val = v[kb]
            out.append(struct.pack('>BH', val[0], len(kb)))
            out.append(kb)
            _write_tag(out, val)
        out.append(b'\x00')
    elif t == 11:
        out.append(struct.pack('>i', len(v) // 4))
        out.append(v)
    elif t == 12:
        out.append(struct.pack('>i', len(v) // 8))
        out.append(v)
    else:
        raise ValueError(f'unknown NBT tag type {t}')


def write_nbt(name, root):
    out = [struct.pack('>BH', root[0], len(name)), name]
    _write_tag(out, root)
    return b''.join(out)


def _strip_entity(tag):
    """Only what the world seed decides about an entity: kind, position, loot and passengers."""
    entries = tag[1]
    keep = {}
    for key in (b'id', b'Pos', b'LootTable', b'LootTableSeed'):
        if key in entries:
            keep[key] = entries[key]
    if b'Passengers' in entries and entries[b'Passengers'][0] == 9:
        elem_type, items = entries[b'Passengers'][1]
        if elem_type == 10:
            keep[b'Passengers'] = (9, (10, [_strip_entity(p) for p in items]))
    return (10, keep)


def _entity_tuple(tag):
    fields = tag[1]
    eid = fields[b'id'][1] if b'id' in fields else None
    pos = tuple(d[1] for d in fields[b'Pos'][1][1]) if b'Pos' in fields else ()
    loot_table = fields[b'LootTable'][1] if b'LootTable' in fields else None
    loot_seed = fields[b'LootTableSeed'][1] if b'LootTableSeed' in fields else None
    passengers = ()
    if b'Passengers' in fields and fields[b'Passengers'][0] == 9:
        elem_type, items = fields[b'Passengers'][1]
        if elem_type == 10:
            passengers = tuple(_entity_tuple(p) for p in items)
    return (eid, pos, loot_table, loot_seed, passengers)


def canonical_region(raw):
    name, root = read_nbt(raw)
    entries = root[1]
    entries.pop(b'LastUpdate', None)
    if b'entities' in entries and entries[b'entities'][0] == 9:
        elem_type, items = entries[b'entities'][1]
        if elem_type == 10:
            entries[b'entities'] = (9, (10, [_strip_entity(e) for e in items]))
    return write_nbt(name, root)


def entity_summary(raw):
    _, root = read_nbt(raw)
    items = root[1].get(b'Entities', (9, (10, [])))[1][1]
    return tuple(_entity_tuple(e) for e in items)


def chunk_palette_blocks(canonical_bytes):
    """The names of all blocks in the palettes of a chunk, such as b'minecraft:gold_block'."""
    _, root = read_nbt(canonical_bytes)
    names = set()
    for _, section in root[1].get(b'sections', (9, (10, [])))[1][1]:
        states = section.get(b'block_states', (10, {}))[1]
        for kind, value in states.get(b'palette', (9, (8, [])))[1][1]:
            # A block without properties is saved as its name. Beside blocks with properties the name has a compound of its own, with an empty key.
            if kind == 10:
                kind, value = value[b'id'] if b'id' in value else value[b'']
            if kind != 8:
                raise ValueError(f'a block in the palette is saved as NBT type {kind}')
            names.add(value)
    return names


def _first_nbt_diff(a, b, path=''):
    if a[0] != b[0]:
        return f'{path or "<root>"}: tag type {a[0]} vs {b[0]}'
    t = a[0]
    if t == 10:
        da, db = a[1], b[1]
        for k in sorted(set(da) | set(db)):
            ks = k.decode('utf-8', 'replace')
            sub = f'{path}.{ks}'
            if k not in da:
                return f'{sub}: missing in first'
            if k not in db:
                return f'{sub}: missing in second'
            if da[k] != db[k]:
                return _first_nbt_diff(da[k], db[k], sub)
        return None
    if t == 9:
        ta, ia = a[1]
        tb, ib = b[1]
        if ta != tb:
            return f'{path}: list elem type {ta} vs {tb}'
        if len(ia) != len(ib):
            return f'{path}: list length {len(ia)} vs {len(ib)}'
        for idx, (xa, xb) in enumerate(zip(ia, ib)):
            if xa != xb:
                return _first_nbt_diff(xa, xb, f'{path}[{idx}]')
        return None
    if a[1] != b[1]:
        return f'{path}: {a[1]!r:.80s} vs {b[1]!r:.80s}'
    return None


def vein(density, gap):
    return {'type': 'ore_vein', 'density': density, 'richness': 1.0, 'filler_gap': gap, 'raw_ore_chance': 0.0,
            'ore_block': 'minecraft:emerald_block', 'raw_ore_block': 'minecraft:emerald_block', 'filler_block': 'minecraft:lapis_block'}


def layer(low, high, rule):
    """The rule, only from one height to below the other."""
    above, below = ({'type': 'y_above', 'anchor': {'absolute': y}, 'surface_depth_multiplier': 0, 'add_stone_depth': False} for y in (low, high))
    return {'type': 'condition', 'if_true': above, 'then_run': {'type': 'condition', 'if_true': {'type': 'not', 'invert': below}, 'then_run': rule}}


def edge_rules(where, usual):
    """The generator skips blocks that no rule can change, because a rule can tell where it ends. Here is one rule for each kind of end,
    with a block of its own. No other rule applies at the same heights, so a wrong end leaves out blocks or whole layers."""
    def when(condition, rule):
        return {'type': 'condition', 'if_true': condition, 'then_run': rule}

    def block(name):
        return {'type': 'block', 'result_state': f'minecraft:{name}'}

    def gradient(name, true_to, false_from):
        return {'type': 'vertical_gradient', 'random_name': f'armora:{name}', 'true_at_and_below': {'absolute': true_to}, 'false_at_and_above': {'absolute': false_from}}

    def above(y, depth=0, stone=False):
        return {'type': 'y_above', 'anchor': {'absolute': y}, 'surface_depth_multiplier': depth, 'add_stone_depth': stone}

    if where == 'end':
        return usual
    y = EDGES[where]
    rules = [
        layer(y, y + 4, when({'type': 'not', 'invert': gradient('edge_1', y + 1, y + 2)}, block('white_concrete'))),
        layer(y + 4, y + 9, when(gradient('edge_2', y + 4, y + 8), block('orange_concrete'))),
        when(above(y + 20, stone=True), layer(y + 9, y + 12, block('lime_concrete'))),
    ]
    if where == 'overworld':  # The first block below the surface level, which differs from column to column.
        return {'type': 'sequence', 'sequence': [*rules, layer(40, 100, when({'type': 'not', 'invert': {'type': 'above_preliminary_surface'}}, block('magenta_concrete'))), usual]}
    # Two rules whose ends differ from column to column, among caves. What the generator remembers of a column must not count for the next one.
    return {'type': 'sequence', 'sequence': [*rules, layer(72, 110, {'type': 'sequence', 'sequence': [
        when(above(70, depth=5), when(gradient('edge_3', 0, 160), block('cyan_concrete'))), when(above(72, depth=4), block('pink_concrete'))]})]}


class RandomRules:
    """Random surface rules of every kind for one dimension."""

    def __init__(self, seed, where, thin):
        self.random = random.Random(f'{seed} {where}')
        self.where = where
        self.thin = thin
        self.near = None  # The height of the thin layer that a rule is made for.
        self.low, self.high, self.biomes = PLACES[where]
        self.used = Counter()

    def anchor(self, y):
        return self.random.choice(({'absolute': y}, {'above_bottom': y - self.low}, {'below_top': self.high - y}))

    def condition(self, depth):
        r = self.random
        kind = r.choice(('biome', 'noise_threshold', 'vertical_gradient', 'vertical_gradient', 'y_above', 'y_above', 'water', 'stone_depth', 'stone_depth', 'hole',
                         'steep', 'temperature', 'above_preliminary_surface', 'bedrock', 'not', 'not', 'not') if depth else ('y_above', 'stone_depth'))
        self.used[kind] += 1
        # Mostly where the stone is, now and then outside the world.
        if self.near is not None and r.random() < 0.7:
            y = self.near + r.randint(-10, 16)
        else:
            y = r.randint(self.low, 90) if r.random() < 0.9 else r.randint(self.low - 20, self.high + 20)
        if kind == 'not':
            return {'type': 'not', 'invert': self.condition(depth - 1)}
        if kind == 'biome':
            names = [b.replace('#', '#minecraft:') if '#' in b else 'minecraft:' + b for b in self.biomes]
            return {'type': kind, 'biome_is': r.choice([n for n in names if '#' in n]) if r.random() < 0.4 else r.sample([n for n in names if '#' not in n], 2)}
        if kind == 'noise_threshold':
            low = r.uniform(-0.8, 0.6)
            return {'type': kind, 'noise': 'minecraft:' + r.choice(NOISES), 'min_threshold': low, 'max_threshold': low + r.uniform(0, 0.8), 'is_3d': r.random() < 0.5}
        if kind in ('vertical_gradient', 'bedrock'):
            limits = {'random_name': f'armora:{r.randrange(10 ** 6)}', 'true_at_and_below': self.anchor(y), 'false_at_and_above': self.anchor(y + r.choice((-3, 0, 1, 2, 5, 8, 40)))}
            return {'type': kind, **limits} if kind == 'vertical_gradient' else {'type': 'paper:optionally_flat_bedrock_material_condition', 'is_roof': r.random() < 0.5, **limits}
        if kind == 'y_above':
            return {'type': kind, 'anchor': self.anchor(y), 'surface_depth_multiplier': r.choice((0, 0, 1, -2, 20, -20)), 'add_stone_depth': r.random() < 0.4}
        if kind == 'water':
            return {'type': kind, 'offset': r.randint(-8, 2), 'surface_depth_multiplier': r.choice((0, 0, 1, -1, 5)), 'add_stone_depth': r.random() < 0.5}
        if kind == 'stone_depth':
            return {'type': kind, 'offset': r.choice((0, 0, 1, 3, 12, -1)), 'add_surface_depth': r.random() < 0.4, 'secondary_depth_range': r.choice((0, 0, 6, 30)),
                    'surface_type': r.choice(('floor', 'ceiling'))}
        return {'type': kind}

    def rule(self, depth):
        r, kind = self.random, self.random.random()
        if depth and kind < 0.3:
            return {'type': 'sequence', 'sequence': [self.rule(depth - 1) for _ in range(r.randint(1, 4))]}
        if depth and kind < 0.9:
            return {'type': 'condition', 'if_true': self.condition(2), 'then_run': self.rule(depth - 1)}
        if kind > 0.97:
            return {'type': 'bandlands'}
        if kind > 0.92:
            return 'minecraft:overworld/copper_ore_vein'
        return {'type': 'condition', 'if_true': self.condition(2), 'then_run': {'type': 'block', 'result_state': 'minecraft:' + r.choice(BLOCKS)}}

    def data(self, usual):
        """Two thin layers that are always there, some random rules for thin layers and for everywhere, then the usual rules. A rule for
        everywhere keeps the generator from skipping any block, so there are none if all layers are thin, and outside the Overworld the
        usual rules are left out as well. In the
        Overworld they come after veins that read a density at which rounding decides. A function with a cache rounds in another way
        once a whole chunk was read, and the first vein, of a biome that is never there, reads it for the whole chunk."""
        guaranteed = []
        for i, (low, high, block) in enumerate(GUARANTEED[self.where]):
            if i == 0:
                cond = {'type': 'vertical_gradient', 'random_name': f'armora:guar_{self.where}_0',
                        'true_at_and_below': {'absolute': high}, 'false_at_and_above': {'absolute': high + 1}}
            else:
                # True from low upwards: not a gradient that ends at low - 1.
                cond = {'type': 'not', 'invert': {'type': 'vertical_gradient', 'random_name': f'armora:guar_{self.where}_1',
                                                  'true_at_and_below': {'absolute': low - 2}, 'false_at_and_above': {'absolute': low - 1}}}
            guaranteed.append(layer(low, high, {'type': 'condition', 'if_true': cond,
                                                'then_run': {'type': 'block', 'result_state': f'minecraft:{block}'}}))
        limited = []
        for _ in range(14):
            y = self.random.randint(self.low, 90)
            self.near = y if self.thin else None
            rule = self.rule(4)
            limited.append(layer(y, y + self.random.randint(1, 12), rule) if self.thin or self.random.random() < 0.8
                           else {'type': 'condition', 'if_true': self.condition(1), 'then_run': rule})
        rounding = []
        for y in range(1, 8) if self.low < 0 else ():
            for step in (0.1, 0.03, 0.007):
                close = {'type': 'cache', 'input': {'type': 'interpolated', 'cell_size_xz': 4, 'cell_size_y': 8, 'input': {
                    'type': 'gradient', 'axis': 'y', 'from_coordinate': 0, 'to_coordinate': 8, 'from_value': -y * step, 'to_value': (8 - y) * step}}}
                rounding.append({'type': 'condition', 'if_true': {'type': 'biome', 'biome_is': 'minecraft:the_void'}, 'then_run': vein(close, 1.0)})
                rounding.append(layer(y, y + 1, vein(1.0 if step == 0.007 else 0.4, close)))
        return {'type': 'sequence', 'sequence': [*rounding, *guaranteed, *limited, *([usual] if self.low < 0 or not self.thin else [])]}


def usual_rules(cache):
    """The surface rules of each dimension from the server of Mojang."""
    with zipfile.ZipFile(cache) as outer:
        inner = next(name for name in outer.namelist() if name.startswith('META-INF/versions/') and name.endswith('.jar'))
        with zipfile.ZipFile(io.BytesIO(outer.read(inner))) as jar:
            return {where: json.loads(jar.read(f'data/minecraft/worldgen/material_rule/{where}.json')) for where in PLACES}


def write_rules(root, cache, seed, thin):
    """A data pack with random rules, or with the rules for each limit if there is no seed."""
    pack = root / 'world/datapacks/random'
    folder = pack / 'data/minecraft/worldgen/material_rule'
    folder.mkdir(parents=True)
    (pack / 'pack.mcmeta').write_text(json.dumps({'pack': {'description': 'random surface rules', 'min_format': 121, 'max_format': 121}}))
    used = Counter()
    for where, usual in usual_rules(cache).items():
        if seed is None:
            (folder / f'{where}.json').write_text(json.dumps(edge_rules(where, usual)))
            continue
        rules = RandomRules(seed, where, thin)
        (folder / f'{where}.json').write_text(json.dumps(rules.data(usual)))
        used += rules.used
    print(f'  random rules: {dict(used)}')


def chunks(root):
    """Every saved chunk and every saved group of entities, by file and place."""
    for file in sorted(root.rglob('r.*.mca')):
        kind, data = file.parent.name, file.read_bytes()
        if kind not in ('region', 'entities') or len(data) < 8192:
            continue
        for place, entry in enumerate(struct.unpack('>1024I', data[:4096])):
            if entry:
                at = (entry >> 8) * 4096
                size, form = struct.unpack('>IB', data[at:at + 5])
                if form != 2:
                    raise ValueError(f'{file}: compression {form}')
                yield (file.relative_to(root).as_posix(), place), zlib.decompress(data[at + 5:at + 4 + size])


def wait_generated(server, timeout):
    line = server.wait(r'GENERATED |GENERATION_FAILED ', timeout)
    if 'GENERATION_FAILED ' in line:
        raise RuntimeError(line)
    return line.split('GENERATED ')[1]


def run(jar, args):
    with tempfile.TemporaryDirectory(prefix='armora-generation-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache', 'config'):
            (root / folder).mkdir()
        shutil.copyfile(args.cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(args.probe, root / 'plugins/GenerationProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'config/paper-global.yml').write_text('chunk-system:\n  worker-threads: 1\n')
        (root / 'config/paper-world-defaults.yml').write_text(
            f'environment:\n  generate-flat-bedrock: {str(args.flat_bedrock).lower()}\n'
            'chunks:\n  auto-save-interval: 0\n  min-chunk-unload-count: 0\n  min-chunk-unload-fraction: 0.0\n'
        )
        lines = [line for line in properties(8).splitlines() if not line.startswith('level-seed=')]
        (root / 'server.properties').write_text('\n'.join([*lines, f'level-seed={args.seed}']) + '\n')
        (root / 'eula.txt').write_text('eula=true\n')
        pack = args.random_rules is not None or args.edge_rules
        if pack:
            write_rules(root, args.cache, args.random_rules, args.thin_layers)
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        bad = []
        for side in (args.side, args.side + 2 * args.restart) if args.restart else (args.side,):
            again = side != args.side
            saved = sum(1 for _ in chunks(root))
            server = launch(jar, root, args.flag, '2G')
            try:
                server.wait(r'Done \(', 900)
                if pack:
                    server.command('datapack list enabled')
                    server.wait(r'\[file/random', 60)
                server.command('gamerule minecraft:spawn_mobs false')
                for world, (x, z) in enumerate(((0, 0), (0, 0), (80, 0))):  # the outer islands of the End
                    server.command(f'generationprobe {world} {x} {z} {side}')
                    print('  ' + ('again: ' if again else '') + wait_generated(server, 1200), flush=True)
                for biome in args.biome or RARE if args.rare and not again else ():
                    server.command(f'locate biome minecraft:{biome}')
                    line = server.wait(r'The nearest \S+ is at |Could not find', 300)
                    if place := re.search(r'\[(-?\d+), [-~\d]+, (-?\d+)\]', line):
                        x, z = int(place[1]) >> 4, int(place[2]) >> 4
                        server.command(f'generationprobe 0 {x} {z} {args.rare}')
                        print(f'  {biome} at chunk {x} {z}: ' + wait_generated(server, 600), flush=True)
                    else:
                        print(f'  no {biome} nearby')
            except Exception:
                print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
                raise
            finally:
                finish(server, None)
            bad += bad_lines(server.all_lines)
            if again and sum(1 for _ in chunks(root)) <= saved:
                bad.append('the second start saved no new chunk')
        found = {}
        for (name, place), data in chunks(root):
            found[name, place] = canonical_region(data) if '/region/' in name else entity_summary(data)
        return found, bad


def dimension(name):
    return 'nether' if 'nether' in name else 'end' if 'end' in name.replace('dimensions', '') else 'overworld'


def problems(old, new, bad, random_rules, edges=False):
    """What is wrong, as a list of sentences."""
    wrong = [f'problem line: {line}' for line in bad]
    if old.keys() != new.keys():
        wrong.append(f'{len(old.keys() - new.keys())} chunks only on the first server, {len(new.keys() - old.keys())} only on the second')
    differ = [k for k in old.keys() & new.keys() if old[k] != new[k]]
    for (name, place) in sorted(differ)[:5]:
        a, b = old[name, place], new[name, place]
        if '/region/' in name:
            _, na = read_nbt(a)
            _, nb = read_nbt(b)
            detail = _first_nbt_diff(na, nb) or 'raw bytes differ'
            wrong.append(f'{name} chunk {place % 32} {place // 32}: lengths {len(a)} and {len(b)}, {detail}')
        else:
            wrong.append(f'{name} chunk {place % 32} {place // 32}: entities {len(a)} vs {len(b)}: {a[:3]!r} vs {b[:3]!r}')
    if differ:
        wrong.append(f'different: {dict(Counter(dimension(name) + (" entities" if "/entities/" in name else "") for name, _ in differ))}')
    palettes = {k: chunk_palette_blocks(data) for k, data in old.items() if '/region/' in k[0]}
    for where, blocks in CONTENT.items():
        for block in blocks:
            target = f'minecraft:{block}'.encode()
            count = sum(target in p for (name, _), p in palettes.items() if dimension(name) == where)
            print(f'  {where}: {block} in {count} chunks')
            if not count and not random_rules and not edges:
                wrong.append(f'{where}: no {block}, this proves nothing')
    if random_rules:  # The two layers must be there.
        for where, layers in GUARANTEED.items():
            for _, _, block in layers:
                target = f'minecraft:{block}'.encode()
                count = sum(target in p for (name, _), p in palettes.items() if dimension(name) == where)
                print(f'  {where}: random-rule {block} in {count} chunks')
                if not count:
                    wrong.append(f'{where}: random-rule {block} did nothing')
    for where, blocks in EDGE_BLOCKS.items() if edges else ():
        for block in blocks:
            count = sum(f'minecraft:{block}'.encode() in p for (name, _), p in palettes.items() if dimension(name) == where)
            print(f'  {where}: {block} of the edge rules in {count} chunks')
            if not count:
                wrong.append(f'{where}: the edge rule with {block} did nothing')
    return wrong


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('old', 'new', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--side', type=int, default=17, help='chunks along each side of the square, in each of the three dimensions')
    parser.add_argument('--rare', type=int, default=4, help='chunks along each side in each of the rare biomes, 0 for none')
    parser.add_argument('--biome', action='append', help='another list of rare biomes')
    parser.add_argument('--seed', type=int, default=20261224)
    parser.add_argument('--random-rules', type=int, metavar='SEED', help='add random surface rules with a data pack')
    parser.add_argument('--thin-layers', action='store_true', help='let the random rules apply in thin layers only, so that the generator can skip the blocks between them')
    parser.add_argument('--edge-rules', action='store_true', help='one rule for each limit that lets the generator skip blocks, instead of random ones')
    parser.add_argument('--flat-bedrock', action='store_true')
    parser.add_argument('--restart', type=int, default=0, metavar='CHUNKS', help='start each server again and add this many chunks on every side')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    if args.edge_rules and args.random_rules is not None:
        parser.error('--edge-rules and --random-rules exclude each other')
    results = []
    for jar in (args.old, args.new):
        print(jar.name, flush=True)
        results.append(run(jar, args))
    (old, bad), (new, more) = results
    wrong = problems(old, new, bad + more, args.random_rules is not None, args.edge_rules)
    print(f'  compared {Counter(dimension(name) + " " + name.split("/")[-2] for name, _ in old)}')
    print('\n'.join(['FAIL', *wrong]) if wrong else 'PASS')
    raise SystemExit(bool(wrong))
