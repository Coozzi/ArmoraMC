"""Run one integration smoke phase against the Android server over ADB."""
from pathlib import Path
from queue import Queue, Empty
import argparse
import hashlib
import json
import re
import subprocess
import sys
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
from client import Client

PHONE_DIR = '/data/local/tmp/mcserver-a23-1214'
PORT = 25598
SERVER_COMMAND = (
    'cd ' + PHONE_DIR + ' && '
    'export JAVA_HOME=$PWD/android/lib/jvm/java-25-openjdk HOME=$PWD TMPDIR=$PWD && '
    'export LD_LIBRARY_PATH=$JAVA_HOME/lib/server:$JAVA_HOME/lib:$PWD/android/lib && '
    'exec "$JAVA_HOME/bin/java" -Djava.io.tmpdir=$PWD -Duser.home=$PWD '
    '-XX:-UsePerfData -XX:-UseContainerSupport -XX:ActiveProcessorCount=3 '
    '-XX:+UseSerialGC -Xms64m -Xmx768m -Duser.language=en -Duser.country=US '
    '-Djava.awt.headless=true --enable-native-access=ALL-UNNAMED '
    '-Dterminal.jline=false -Dterminal.ansi=false -jar server.jar --nogui'
)


def adb(*args, **kwargs):
    check = kwargs.pop('check', True)
    return subprocess.run(['adb'] + list(args), check=check, **kwargs)


def preflight():
    expected = Path(__file__).resolve().parents[1].joinpath('server.properties').read_bytes()
    remote_hash = adb('shell', 'sha256sum', PHONE_DIR + '/server.properties',
                      stdout=subprocess.PIPE).stdout.decode('ascii', 'replace').split()[0]
    if remote_hash != hashlib.sha256(expected).hexdigest():
        raise SystemExit('Phone server.properties must exactly match the supplied loopback-only fixture')
    whitelist = adb('shell', 'cat', PHONE_DIR + '/whitelist.json',
                    stdout=subprocess.PIPE).stdout.decode('utf8', 'replace').strip()
    try:
        entries = json.loads(whitelist)
    except ValueError:
        entries = []
    if not isinstance(entries, list) or not any(
            isinstance(entry, dict) and entry.get('name') == 'MCTest' for entry in entries):
        raise SystemExit('Phone whitelist.json must contain the MCTest fixture entry')
    plugins = adb('shell', 'ls', PHONE_DIR + '/plugins', stdout=subprocess.PIPE).stdout
    if b'LuckPerms.jar' not in plugins:
        raise SystemExit('Phone plugins/LuckPerms.jar required')


def run(stage):
    proc = None
    client = None
    forwarded = False
    lines = Queue()
    try:
        adb('forward', '--no-rebind', 'tcp:%d' % PORT, 'tcp:%d' % PORT)
        forwarded = True
        proc = subprocess.Popen(['adb', 'shell', '-T', SERVER_COMMAND], stdin=subprocess.PIPE,
                                stdout=subprocess.PIPE, stderr=subprocess.STDOUT,
                                universal_newlines=True, errors='replace', bufsize=1)

        def log():
            for line in proc.stdout:
                line = re.sub(r'\x1b\[[0-9;?]*[a-zA-Z]', '', line)
                print(line.rstrip(), flush=True)
                lines.put(line)
            lines.put(None)

        threading.Thread(target=log, daemon=True).start()

        def wait(pattern, timeout=120):
            end = time.monotonic() + timeout
            while time.monotonic() < end:
                if proc.poll() is not None and lines.empty():
                    raise RuntimeError('phone server exited before ' + pattern)
                try:
                    line = lines.get(timeout=min(1, max(.1, end - time.monotonic())))
                except Empty:
                    continue
                if line is None:
                    raise RuntimeError('phone server exited before ' + pattern)
                if re.search(pattern, line):
                    return line
            raise TimeoutError(pattern)

        def console(command):
            proc.stdin.write(command + '\n')
            proc.stdin.flush()

        def probe(allowed, hits):
            client.command('mcprobe')
            line = wait('PROBE allowed=')
            expected = 'allowed=%s op=false hits=%s' % (str(allowed).lower(), hits)
            if expected not in line:
                raise AssertionError((line, expected))

        def lp(command):
            console('lp ' + command)
            wait(r'(?i)\[LP\].*(?:set|added|removed|already|inherits|unset|now has|created|permission|no longer|cleared|now inherits)', 120)

        wait(r'Enabling LuckPerms v5\.5\.96\b', 300)
        wait(r'Done \(', 300)
        console('lp info')
        wait(r'\[LP\].*LuckPerms')
        client = Client()
        wait('MCTest joined')
        console('mcserver permission trace MCTest')
        wait('Tracing MCTest')

        if stage == 0:
            probe(False, 0)
            console('mcserver permission trace MCTest')
            line = wait(r'mcserver.test.use result=')
            if 'mcserver.test.use result=false' not in line or 'LuckPermsPermissible' not in line or 'ns=' not in line:
                raise AssertionError(line)
            console('mcserver permission trace stop')
            wait(r'(?i)trac\w*.{0,40}stop\w*|stop\w*.{0,40}trac\w*')
            lp('creategroup mctestgroup')
            lp('group mctestgroup permission set mcserver.test.use true')
            lp('user MCTest parent add mctestgroup')
            probe(True, 1)
            client.command('mcprobe cancel')
            wait('PROBE cancelled')
            lp('user MCTest permission set mcserver.test.use false')
            probe(False, 1)
            lp('user MCTest permission unset mcserver.test.use')
            probe(True, 2)
            client.close()
            client = None
            wait('MCTest left')
            time.sleep(5)
            client = Client()
            wait('MCTest joined')
            probe(True, 3)
            console('mcprobe write')
            wait('PROBE marker=EMERALD_BLOCK hits=3')
            console('save-all flush')
            wait('Saved the game', 120)
        else:
            probe(stage == 1, int(stage == 1))
            console('mcserver permission trace MCTest')
            line = wait(r'mcserver.test.use result=')
            expected = 'result=' + str(stage == 1).lower()
            if expected not in line or 'LuckPermsPermissible' not in line or 'ns=' not in line:
                raise AssertionError(line)
            console('mcserver permission trace stop')
            wait(r'(?i)trac\w*.{0,40}stop\w*|stop\w*.{0,40}trac\w*')
            console('mcprobe')
            wait('PROBE marker=EMERALD_BLOCK')
            if stage == 1:
                lp('user MCTest parent remove mctestgroup')
                probe(False, 1)

        console('mcserver native status')
        status = wait('mode=.*eligible=')
        if ('mismatch=0' not in status or 'fallback=0' not in status
                or 'mode=SHADOW' not in status or 'kernel=neon' not in status):
            raise AssertionError(status)
        if stage == 0 and (not re.search(r'eligible=[1-9]', status)
                           or not re.search(r'calls=[1-9]', status)):
            raise AssertionError('repack path not exercised: ' + status)
        client.close()
        client = None
        wait('MCTest left')
        console('stop')
        try:
            proc.wait(timeout=120)
        except subprocess.TimeoutExpired:
            proc.terminate()
            raise
        if proc.returncode:
            raise RuntimeError('adb shell/server exited with status %s' % proc.returncode)
        print('PASS stage', stage, flush=True)
    finally:
        if client is not None:
            try:
                client.close()
            except (OSError, AttributeError):
                pass
        if proc is not None and proc.poll() is None:
            try:
                proc.stdin.write('stop\n')
                proc.stdin.flush()
                proc.wait(timeout=120)
            except Exception:
                proc.terminate()
        if forwarded:
            adb('forward', '--remove', 'tcp:%d' % PORT, check=False)


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument('--stage', type=int, choices=(0, 1, 2), required=True)
    args = parser.parse_args()
    preflight()
    run(args.stage)
    print('PASS Android integration stage', args.stage, flush=True)


if __name__ == '__main__':
    main()
