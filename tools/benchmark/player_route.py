"""One loopback protocol-777 player. Only use disposable, trusted test inputs."""
import argparse
import json
from pathlib import Path
import shutil
import socket
import struct
import sys
import tempfile
import time

try:
    import psutil
except ImportError:
    psutil = None

if __package__:
    from . import compare, block_edits_summary
else:
    import compare
    import block_edits_summary

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / 'integration-tests'))
from client import Client


def parse(lines):
    ticks = [n for line in lines if 'ROUTE_TICKS ' in line
             for n in json.loads(line.split('ROUTE_TICKS ', 1)[1])]
    done, = [line.split('ROUTE_DONE ', 1)[1] for line in lines if 'ROUTE_DONE ' in line]
    index, save, elapsed, cpu, heap = map(int, done.split())
    visits = [int(line.split('ROUTE_VISIT ', 1)[1]) for line in lines if 'ROUTE_VISIT ' in line]
    if (visits != list(range(1, 9)) or index < 1 or len(ticks) != index + 121
            or any(type(t) != int or t <= 0 for t in ticks) or not 0 < save <= ticks[index]
            or min(elapsed, cpu, heap) <= 0 or sum('Saved the game' in line for line in lines) != 1
            or any('Failed to save chunk' in line or 'Exception when flushing' in line for line in lines)):
        raise ValueError('incomplete movement or flush')
    stats = block_edits_summary.distribution
    return dict(tickNs=ticks, flushIndex=index, flushNs=save, elapsedNs=elapsed,
                cpuNs=cpu, peakHeap=heap, active=stats(ticks[:index]), post=stats(ticks[index+1:]),
                allTicks=stats(ticks), tps=len(ticks)*1e9/elapsed)


def run(jar, cache, probe, output):
    if output.exists():
        raise FileExistsError(output)
    with tempfile.TemporaryDirectory(prefix='armora-route-') as tmp:
        root = Path(tmp)
        for folder in ('plugins', 'cache'):
            (root / folder).mkdir()
        shutil.copyfile(cache, root / 'cache/mojang_26.3.jar')
        shutil.copyfile(probe, root / 'plugins/MCProbe.jar')
        shutil.copyfile(ROOT / 'deployment/mcserver.yml', root / 'mcserver.yml')
        shutil.copyfile(ROOT / 'integration-tests/server.properties', root / 'server.properties')
        (root / 'eula.txt').write_text('eula=true\n')
        (root / 'whitelist.json').write_text('[{"uuid":"deaea73f-02d3-37de-9848-1abaa24659e7","name":"MCTest"}]')
        with socket.socket() as check:
            check.bind(('127.0.0.1', 25598))
        server = compare.Server(jar, root, 'OFF', workers=1)
        client = None
        try:
            server.wait(r'Done \(', 300)
            compare.check_workers(server, 1)
            client = Client(route=True)
            server.wait('MCTest joined')
            server.command('mcroute')
            server.wait('ROUTE_READY')
            if client.teleports < 1:
                raise RuntimeError('missing initial teleport')
            process = psutil.Process(server.proc.pid) if psutil else None
            initial = process.io_counters() if process else None
            before = client.chunks
            for step in range(1, 257):
                client.send(30, struct.pack('>dddB', 512.5 + step / 2, 10, 512.5, 0))
                client.send(13)  # ServerboundClientTickEndPacket, one position per client tick
                if step % 32 == 0:
                    server.wait('ROUTE_VISIT ' + str(step // 32), 30)
                time.sleep(.05)
            server.wait('ROUTE_DONE ', 180)
            result = parse(server.all_lines)
            result.update(chunksReceived=client.chunks-before, teleports=client.teleports)
            if result['chunksReceived'] <= 0:
                raise RuntimeError('no chunk delivery')
            if process:
                io = process.io_counters()
                mem = process.memory_info()
                result.update(ioReadBytes=io.read_bytes-initial.read_bytes,
                              ioWriteBytes=io.write_bytes-initial.write_bytes, endRss=mem.rss)
            client.close()
            client = None
            server.wait('MCTest left')
        except Exception:
            print('\n'.join(server.all_lines[-15:]), file=sys.stderr)
            raise
        finally:
            try:
                if client:
                    client.close()
            finally:
                server.stop()
    result['sha256'] = {k: compare.jar_hash(p) for k, p in
                        [('server', jar), ('probe', probe), ('cache', cache)]}
    with output.open('x', encoding='utf-8') as stream:
        json.dump(result, stream)
        stream.write('\n')
    print('PASS route', result['chunksReceived'], result['allTicks'])


if __name__ == '__main__':
    parser = argparse.ArgumentParser(description=__doc__)
    for arg in ('jar', 'cache', 'probe', 'output'):
        parser.add_argument(arg, type=Path)
    parser.add_argument('--accept-eula', required=True, action='store_true',
                        help='Only if you agree to the Minecraft EULA')
    run(**{k: v for k, v in vars(parser.parse_args()).items() if k != 'accept_eula'})
