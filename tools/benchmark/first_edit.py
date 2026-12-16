"""Sample the first block edits in a separate disposable JVM, outside all timing runs."""
import argparse
from collections import Counter
import json
import os
from pathlib import Path
import shutil
import tempfile

if __package__:
    from . import compare, worker_matrix
else:
    import compare, worker_matrix


def diagnose(seed, server_jar, agent, output):
    compare.validate_seed(seed, require_native=False)
    if output.exists() or not agent.is_file() or '"' in str(agent):
        raise ValueError('expected diagnostic agent and fresh report path')
    hashes = worker_matrix.input_hashes(seed, server_jar)
    hashes['agent'] = compare.jar_hash(agent)
    with tempfile.TemporaryDirectory() as tmp:
        dest = Path(tmp) / 'fixture'
        shutil.copytree(seed, dest)
        options = os.environ.get('JAVA_TOOL_OPTIONS', '') + f' "-javaagent:{agent.resolve()}"'
        server = compare.Server(server_jar, dest, 'OFF', workers=1,
                                env=dict(os.environ, JAVA_TOOL_OPTIONS=options))
        try:
            server.wait(r'Done \(')
            compare.check_workers(server, 1)
            server.command('mcprobe measure')
            server.wait('MIX_READY')
            (dest / 'sample.start').touch(exist_ok=False)
            for _ in range(10):
                server.wait('Saved the game', 60)
        finally:
            server.stop()
        lines = (dest / 'edit-stacks.txt').read_text().splitlines()
    if not lines:
        raise ValueError('no edit samples')
    frames = [line.split() for line in lines]
    callers = Counter(row[-2] for row in frames)
    methods = Counter(method for row in frames for method in set(row[1:]))
    report = dict(sha256=hashes, samples=len(lines), firstNs=int(frames[0][0]),
                  lastNs=int(frames[-1][0]), callers=callers, methods=methods.most_common(30))
    with output.open('x') as f:
        json.dump(report, f, indent=2)
        f.write('\n')


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for field in ('seed', 'server_jar', 'agent', 'output'):
        parser.add_argument(field, type=Path)
    diagnose(**vars(parser.parse_args()))
