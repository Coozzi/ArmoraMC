"""Summarize independent JVMs on identical MCProbe DEFLATE input."""
import argparse
import json
import re
from pathlib import Path
from statistics import median


def summarize(reports):
    modes = ('DEFAULT', 'RESET', 'FAST', 'FAST_RESET')
    if len(reports) < 3:
        raise ValueError('provide at least three independent JVM results')
    baseline = None
    timings = {mode: [] for mode in modes}
    for report in reports:
        if (report['schema'] != 'armoramc.deflate.v1' or set(report['modes']) != set(modes)
                or not re.fullmatch('[a-f0-9]{64}', report['inputSha256'])
                or type(report['inputBytes']) is not int or report['inputBytes'] <= 0
                or report['chunks'] != 16 or report['repeats'] != 16):
            raise ValueError('invalid benchmark data')
        sizes = {}
        for mode in modes:
            data = report['modes'][mode]
            sizes[mode] = (data['bytes'], data['sectors'])
            if (any(type(v) is not int or v <= 0 for v in sizes[mode])
                    or data['sectors'] < 16 or len(data['ns']) != 8
                    or any(type(t) is not int or t <= 0 for t in data['ns'])):
                raise ValueError('invalid size or timing')
            timings[mode].append(median(data['ns']) / report['repeats'] / 1e6)
        if sizes['DEFAULT'] != sizes['RESET'] or sizes['FAST'] != sizes['FAST_RESET']:
            raise ValueError('reuse changed compressed size')
        key = (report['inputSha256'], report['inputBytes'], sizes)
        if baseline is not None and key != baseline:
            raise ValueError('inputs or compressed outputs differ across runs')
        baseline = key
    result = {}
    for mode in modes:
        ratios = [value / base for value, base in zip(timings[mode], timings['DEFAULT'])]
        result[mode] = dict(msPer16Chunks=median(timings[mode]), timeChangePercent=100 * (median(ratios) - 1),
                            compressedBytes=sizes[mode][0], sectors=sizes[mode][1],
                            sizeChangePercent=100 * (sizes[mode][0] / sizes['DEFAULT'][0] - 1))
    return result


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('reports', type=Path, nargs='+')
    args = parser.parse_args()
    reports = [json.loads(path.read_text(encoding='utf-8')) for path in args.reports]
    print(json.dumps(summarize(reports), indent=2))
