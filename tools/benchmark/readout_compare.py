"""Compare Java readout, region flush or DEFLATE variants in one ArmoraMC JAR, with native OFF."""
import argparse
import json
from pathlib import Path

if __package__:
    from . import compare
else:
    import compare


def input_hashes(seed, jar):
    return {'server': compare.jar_hash(jar), 'probe': compare.jar_hash(seed / 'plugins/MCProbe.jar')}


def run(seed: Path, jar: Path, rounds: int, output: Path, *, flush=False, deflate=False):
    if flush and deflate:
        raise ValueError('choose one control at a time')
    if rounds < 4 or rounds % 2:
        raise ValueError('use an even number of rounds, at least four')
    if output.exists():
        raise ValueError('refusing to overwrite output: ' + str(output))
    compare.validate_seed(seed, require_native=False)
    hashes = input_hashes(seed, jar)
    if deflate:
        labels, schema = compare.DEFLATE_LABELS, 'armoramc.deflate.server.v1'
    elif flush:
        labels, schema = ('POLL', 'SIGNAL'), 'armoramc.flush.server.v1'
    else:
        labels, schema = ('GENERAL', 'SPECIALIZED'), 'armoramc.readout.server.v1'
    samples = {label: [] for label in labels}
    for index in range(rounds):
        order = labels if index % 2 == 0 else labels[::-1]
        for position, label in enumerate(order, 1):
            row = compare.trial(label, jar, seed, 'OFF', index + 1, split=True)
            row['position'] = position
            samples[label].append(row)
            print(json.dumps({'sample': row}, separators=(',', ':')), flush=True)
    if hashes != input_hashes(seed, jar):
        raise ValueError('the server or probe changed during the comparison')
    report = {'schema': schema, 'rounds': rounds,
              'sha256': hashes, 'samples': samples}
    with output.open('x', encoding='utf-8') as stream:
        json.dump(report, stream, indent=2)
        stream.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('seed', type=Path)
    parser.add_argument('jar', type=Path)
    parser.add_argument('--rounds', type=int, default=4)
    control = parser.add_mutually_exclusive_group()
    control.add_argument('--flush', action='store_true', help='compare region flush polling with completion signals')
    control.add_argument('--deflate', action='store_true', help='compare default and fast region writes on varied chunks')
    parser.add_argument('--output', type=Path, required=True)
    args = parser.parse_args()
    try:
        run(args.seed, args.jar, args.rounds, args.output, flush=args.flush, deflate=args.deflate)
    except (OSError, ValueError, RuntimeError) as exc:
        parser.error(str(exc))
