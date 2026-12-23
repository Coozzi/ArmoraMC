"""Run inside a fresh disposable test directory containing server.jar and plugins."""
from pathlib import Path
from queue import Queue, Empty
import re
import subprocess
import sys
import threading
import time
from client import Client

baseline = '--baseline' in sys.argv
mode = sys.argv[sys.argv.index('--mode') + 1] if '--mode' in sys.argv else 'OFF'
if mode not in ('OFF', 'NATIVE', 'SHADOW'):
    raise SystemExit('Unknown mode')
props = Path('server.properties')
if props.read_bytes() != Path(__file__).with_name('server.properties').read_bytes():
    raise SystemExit('Use the supplied loopback-only server.properties in a fresh directory')
original = props.read_bytes()
if Path('world').exists() and '--repeat' not in sys.argv:
    raise SystemExit('Refusing to use an existing world')
if not Path('plugins/LuckPerms.jar').is_file():
    raise SystemExit('LuckPerms.jar required')
if not Path('whitelist.json').exists() or Path('whitelist.json').read_text().strip() == '[]':
    Path('whitelist.json').write_text('[{"uuid":"deaea73f-02d3-37de-9848-1abaa24659e7","name":"MCTest"}]')


def run(stage):
    props.write_bytes(original)
    args = ['java', '-Duser.language=en', '-Duser.country=US', '-Dterminal.jline=false',
            '-Dterminal.ansi=false', '-Xms512M', '-Xmx2150M', '-XX:ActiveProcessorCount=4',
            '--enable-native-access=ALL-UNNAMED', '-jar', 'server.jar', '--nogui']
    if mode == 'NATIVE':
        # This flag is only for offline fixtures, never the operator service.
        args.insert(1, '-Dmcserver.approved=true')
    proc = subprocess.Popen(args, stdin=subprocess.PIPE, stdout=subprocess.PIPE,
                            stderr=subprocess.STDOUT, encoding='utf8', errors='replace')
    lines = Queue()

    def log():
        for line in proc.stdout:
            line = re.sub(r'\x1b\[[0-9;?]*[a-zA-Z]', '', line)
            print(line.rstrip(), flush=True)
            lines.put(line)
        lines.put(None)

    threading.Thread(target=log, daemon=True).start()

    def wait(pattern, timeout=25):
        end = time.monotonic() + timeout
        while time.monotonic() < end:
            try:
                line = lines.get(timeout=max(.1, end - time.monotonic()))
            except Empty:
                break
            if line is None:
                raise RuntimeError('server exited before ' + pattern)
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

    def start_trace():
        # Joining sends the command tree. Its permission checks arrive in bulk and could
        # push the probe out of the short trace in older builds, so begin only once no checks are arriving.
        for _ in range(30):
            console('mcserver permission trace MCTest')
            wait('Tracing MCTest')
            time.sleep(1)
            console('mcserver permission trace MCTest')
            if 'No permission checks yet' in wait('No permission checks yet|result='):
                return
            console('mcserver permission trace stop')
            wait('Permission trace stopped')
        raise AssertionError('permission checks never settled')

    def lp(cmd):
        console('lp ' + cmd)
        wait(r'(?i)\[LP\].*(?:set|added|removed|already|inherits|unset|now has|created|permission|no longer|cleared|now inherits)', 12)

    try:
        wait(r'Enabling LuckPerms v5\.5\.96\b', 300)
        wait(r'Done \(', 180)
        if not baseline and '--replay' not in sys.argv:
            console('armoramc native status')
            alias_status = wait('mode=.*eligible=')
            if ('mode=' + mode) not in alias_status:
                raise AssertionError(alias_status)
        console('lp info')
        wait(r'\[LP\].*LuckPerms')
        if '--replay' in sys.argv:
            console('mcprobe replay')
            sample = wait('REPLAY saveNs=', 150)
            console('mcserver native status')
            status = wait('mode=.*eligible=')
            if ('mode=' + mode) not in status or 'mismatch=0' not in status or 'fallback=0' not in status:
                raise AssertionError(status)
            if mode != 'OFF' and not re.search(r'calls=[1-9]', status):
                raise AssertionError(status)
            print('MEASUREMENT', sample.strip(), status.strip(), flush=True)
        else:
            client = Client()
            wait('MCTest joined')
            if not baseline:
                start_trace()
        if stage == 0:
            if '--replay' not in sys.argv:
                probe(False, 0)
                if not baseline:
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
                wait('MCTest left')
                time.sleep(5)
                client = Client()
                wait('MCTest joined')
                probe(True, 3)
                console('mcprobe write')
                wait('PROBE marker=EMERALD_BLOCK hits=3')
                console('save-all flush')
                wait('Saved the game', 60)
        else:
            if '--replay' not in sys.argv:
                probe(stage == 1, int(stage == 1))
                if not baseline:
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
        if not baseline:
            console('mcserver native status')
            status = wait('mode=.*eligible=')
            if 'mismatch=0' not in status or 'fallback=0' not in status or ('mode=' + mode) not in status:
                raise AssertionError(status)
            if stage == 0 and (not re.search(r'eligible=[1-9]', status)
                               or (mode != 'OFF' and not re.search(r'calls=[1-9]', status))):
                raise AssertionError('repack path not exercised: ' + status)
        if '--replay' not in sys.argv:
            client.close()
            wait('MCTest left')
    finally:
        if proc.poll() is None:
            console('stop')
            try:
                proc.wait(timeout=120)
            except subprocess.TimeoutExpired:
                proc.terminate()
                raise
        props.write_bytes(original)
    if proc.returncode:
        raise RuntimeError(proc.returncode)
    print('PASS stage', stage, flush=True)


for stage in range(1 if '--replay' in sys.argv else 3):
    run(stage)
print('PASS integration')
