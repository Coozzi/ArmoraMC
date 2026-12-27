"""Compare the shortened path and site searches with the original ones, on a disposable loopback server without players.

The plugin builds a field of obstacles, another one at the bottom of the world, and a small village on a normal world: villagers
in boats, in cells of one block, behind a fence and free ones. For many kinds of mobs it searches every path twice in the same tick, with the original evaluator and
with the one that remembers what it saw, changes blocks in between, and compares the path and every position the search looked
at. It compares searches for sites with a list of all sites around, and checks which chunks a search far away loads.

The first server also repeats every shortened answer with the original code while the villagers live on their own. The second
one uses the results without that, shows that villagers still find jobs, beds and the bell, and measures both searches. There
villagers in boats may only take sites within reach, so they find the barrel beside them, no bed and no other barrel. That
setting is off on the first server, where they may take all of them.

Both searches are off by default. The third server has no switches and shows that nothing is shortened there."""
import argparse
import re
import shutil
import socket
import sys
import tempfile
import time
from pathlib import Path

ROOT = Path(__file__).resolve().parents[1]
sys.path.insert(0, str(ROOT / 'tools/benchmark'))
from gameplay import properties  # noqa: E402
from release_soak import PORT, bad_lines, finish, launch  # noqa: E402

IN_REACH = """world-settings:
  default:
    mobs:
      villager:
        search-radius:
          acquire-poi-only-in-reach-while-riding: true
"""
ON = ['-Darmoramc.walkSearch=true', '-Darmoramc.siteSearches=true']
FLAGS = {'verify': [*ON, '-Darmoramc.walkSearchVerify=true', '-Darmoramc.siteSearchesVerify=true'], 'plain': ON, 'off': []}
NAMES = {'verify': 'with the test modes', 'plain': 'without the test modes', 'off': 'without the switches'}
AT_ONCE = {'paths': 250, 'sites': 1000}  # in one tick
KINDS = ('boat', 'cell', 'fenced', 'open')


def fields(line):
    return {k: int(v) for k, v in re.findall(r'(\w+)=(-?\d+)', line)}


def ask(server, command, answer):
    server.command('searchprobe ' + command)
    line, _, first = server.wait(f'SEARCH_{answer} ', 300).partition(' first: ')
    return fields(line) | ({'first': first} if first else {})


def compare(server, what, searches, seed):
    """The sums of several comparisons, each in its own tick."""
    total = {}
    for part in range(0, searches, AT_ONCE[what]):
        for key, value in ask(server, f'{what} {AT_ONCE[what]} {seed + part}', what.upper()).items():
            total[key] = total.get(key, 0) + value if isinstance(value, int) else total.get(key, value)
    for key in total:
        if key.endswith('Micros'):
            total[key] = total[key] * AT_ONCE[what] // searches
    print(f'  {what}:', *(f'{k}={v}' for k, v in total.items()), flush=True)
    return total


def run(jar, cache, probe, searches, seconds, seed, flags, mode):
    with tempfile.TemporaryDirectory(prefix='armora-search-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/SearchProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        (root / 'server.properties').write_text(properties(8) + 'difficulty=normal\nspawn-monsters=false\npause-when-empty-seconds=-1\n')
        (root / 'eula.txt').write_text('eula=true\n')
        if mode == 'plain':
            (root / 'purpur.yml').write_text(IN_REACH)
        with socket.socket() as check:
            check.bind(('127.0.0.1', PORT))
        server = launch(jar, root, [*FLAGS[mode], *flags], '2G')
        out = {}
        try:
            server.wait(r'Done \(', 900)
            for row in range(-5, 10):
                ask(server, f'load {row}', 'LOADED')
            out['built'] = ask(server, 'build', 'BUILT')
            built = time.monotonic()
            # The compiler has to see calm surroundings as well before anything is measured.
            out['paths'] = compare(server, 'paths', searches, seed)
            out['sites'] = compare(server, 'sites', searches * 2, seed)
            out['loads'] = ask(server, 'loads', 'LOADS')
            print('  loads:', out['loads'], flush=True)
            if mode == 'plain':
                out['time'] = ask(server, 'time 400', 'TIME')
                print('  time:', out['time'], flush=True)
            if mode != 'off':
                time.sleep(max(0, seconds - (time.monotonic() - built)))
            out['villagers'] = ask(server, 'villagers', 'VILLAGERS')
            out['offered'] = ask(server, 'offered', 'OFFERED')
            print('  offered:', out['offered'], flush=True)
            out['status'] = ask(server, 'status', 'STATUS')
            print('  villagers:', out['villagers'], flush=True)
            print('  test modes:', out['status'], flush=True)
        except Exception:
            print('\n'.join(server.all_lines[-40:]), file=sys.stderr)
            raise
        finally:
            finish(server, None)
        out['bad'] = bad_lines(server.all_lines)
    return out


def problems(out, mode):
    """What is wrong with a run, as a list of sentences."""
    verify, off = mode == 'verify', mode == 'off'
    found = ['problem line: ' + line for line in out['bad']]
    paths, sites, loads, villagers, offered, status = (out[k] for k in ('paths', 'sites', 'loads', 'villagers', 'offered', 'status'))
    for name, result in (('paths', paths), ('site searches', sites)):
        if result['different']:
            found.append(f"{result['different']} different {name}: {result.get('first', '')}")
    if bool(paths['remembers']) == off or paths['others'] or status['on'] != (0 if off else 3):
        found.append(f'the wrong evaluators remember what they saw: {paths} {status}')
    if not 0 < paths['reached'] < paths['searches'] or paths['positions'] < 20 * paths['searches']:
        found.append(f'the paths are too easy or too hard: {paths}')
    if paths['kept']:
        found.append(f"the evaluators keep {paths['kept']} objects of their last search")
    if not 0 < sites['empty'] < sites['searches'] or not sites['asked']:
        found.append(f'the site searches are all empty or never: {sites}')
    if loads['before'] or loads['wrong'] or not loads['again'] or not loads['wanted']:
        found.append(f'a search loads other chunks: {loads}')
    if any(villagers.get(kind + 'Total') != 8 for kind in KINDS):
        found.append(f'villagers are missing: {villagers}')
    if not off and not all(villagers.get('open' + what) for what in ('Jobs', 'Homes', 'Meetings')):
        found.append(f'free villagers find nothing: {villagers}')
    if villagers.get('fencedJobs') or villagers.get('fencedHomes'):
        found.append(f'villagers find a way through a fence: {villagers}')
    out_of_reach = [villagers.get('boat' + what) for what in ('Homes', 'Meetings', 'Far')]
    if mode == 'plain' and (any(out_of_reach) or not villagers.get('boatJobs')):
        found.append(f'villagers in boats find sites out of reach, or none in reach: {villagers}')
    if verify and not any(out_of_reach):
        found.append(f'villagers in boats find nothing out of reach although the setting is off: {villagers}')
    if offered['openAble'] < 5 or offered['openOffered'] != offered['openAble'] or bool(offered['boatOffered']) != (mode != 'plain'):
        found.append(f'the wrong villagers may be left a barrel far away: {offered}')
    if not offered['boatWalking'] or offered['boatReached'] or offered['openReached']:
        found.append(f'a barrel far away counts as within reach: {offered}')
    checked = [status[k] for k in ('bodies', 'floors', 'boxes', 'empty', 'searched')]
    if verify and not all(checked) or not verify and any(checked):
        found.append(f"the test modes were {'off' if verify else 'on'}: {status}")
    if status['walkDifferences'] or status['siteDifferences']:
        found.append(f'the test modes found differences: {status}')
    return found


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--searches', type=int, default=4000, help='path searches on each server')
    parser.add_argument('--seconds', type=int, default=90, help='time for the villagers')
    parser.add_argument('--seed', type=int, default=1)
    parser.add_argument('--only', choices=tuple(FLAGS), help='run one of the three servers')
    parser.add_argument('--flag', action='append', default=[], help='extra JVM flag')
    parser.add_argument('--accept-eula', required=True, action='store_true', help='Only if you agree to the Minecraft EULA')
    args = parser.parse_args()
    wrong = []
    for mode, name in NAMES.items():
        if args.only and mode != args.only:
            continue
        print(name, flush=True)
        searches = args.searches if mode != 'off' else min(args.searches, 500)
        wrong += [f'{name}: {p}' for p in
                  problems(run(args.jar, args.cache, args.probe, searches, args.seconds, args.seed, args.flag, mode), mode)]
    print('\n'.join(['FAIL', *wrong]) if wrong else 'PASS')
    raise SystemExit(bool(wrong))
