"""Stage a clean, disposable seed for the controlled benchmark."""
from __future__ import annotations

import argparse
from contextlib import contextmanager
import json
from pathlib import Path
import re
import shutil
import sys
import zipfile

REPO = Path(__file__).resolve().parents[2]
PROPERTIES = REPO / 'integration-tests' / 'server.properties'
DEPLOYMENT_CONFIG = REPO / 'deployment' / 'mcserver.yml'


def _assert_no_symlinks(root: Path) -> None:
    if root.is_symlink():
        raise ValueError('fixture root must not be a symlink')
    for path in root.rglob('*'):
        if path.is_symlink():
            raise ValueError('fixture must not contain symlinks: ' + str(path))


@contextmanager
def _session_lock(world: Path):
    lock_path = world / 'session.lock'
    if not lock_path.exists():
        yield
        return
    if lock_path.is_symlink() or not lock_path.is_file():
        raise ValueError('world session.lock must be a regular file')
    try:
        import fcntl
    except ImportError:
        yield
        return
    with lock_path.open('r+b') as stream:
        try:
            fcntl.flock(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB)
            fcntl.lockf(stream.fileno(), fcntl.LOCK_EX | fcntl.LOCK_NB, 0, 0)
        except BlockingIOError as exc:
            try:
                fcntl.flock(stream.fileno(), fcntl.LOCK_UN)
            except OSError:
                pass
            raise ValueError('fixture world is locked by a running server') from exc
        try:
            yield
        finally:
            try:
                fcntl.lockf(stream.fileno(), fcntl.LOCK_UN, 0, 0)
                fcntl.flock(stream.fileno(), fcntl.LOCK_UN)
            except OSError:
                pass


def _validate_input(source: Path, properties_template: Path) -> None:
    if not source.is_dir():
        raise ValueError('fixture must be a directory')
    _assert_no_symlinks(source)
    properties = source / 'server.properties'
    if not properties.is_file() or properties.read_bytes() != properties_template.read_bytes():
        raise ValueError('fixture server.properties must exactly match integration-tests/server.properties')
    eula = source / 'eula.txt'
    if not eula.is_file() or eula.read_text(encoding='utf8').strip() != 'eula=true':
        raise ValueError('fixture must have eula.txt containing eula=true')
    if not (source / 'server.jar').is_file():
        raise ValueError('fixture is missing server.jar')
    if not (source / 'cache' / 'mojang_26.3.jar').is_file():
        raise ValueError('fixture is missing cache/mojang_26.3.jar')
    if not (source / 'world' / 'level.dat').is_file():
        raise ValueError('fixture is missing world/level.dat')
    whitelist_path = source / 'whitelist.json'
    if not whitelist_path.is_file():
        raise ValueError('fixture is missing whitelist.json')
    try:
        whitelist = json.loads(whitelist_path.read_text(encoding='utf8'))
    except (OSError, json.JSONDecodeError) as exc:
        raise ValueError('fixture whitelist.json is invalid') from exc
    if (not isinstance(whitelist, list) or len(whitelist) != 1 or
            not isinstance(whitelist[0], dict) or whitelist[0].get('name') != 'MCTest'):
        raise ValueError('fixture whitelist must contain MCTest only')
    probe = source / 'plugins' / 'MCProbe.jar'
    if not probe.is_file():
        raise ValueError('fixture is missing plugins/MCProbe.jar')
    try:
        with zipfile.ZipFile(probe) as archive:
            plugin_yml = archive.read('plugin.yml').decode('utf8')
    except (OSError, KeyError, zipfile.BadZipFile, UnicodeDecodeError) as exc:
        raise ValueError('fixture MCProbe.jar must contain a readable plugin.yml') from exc
    if not re.search(r'(?m)^name:\s*MCProbe\s*$', plugin_yml):
        raise ValueError('plugins/MCProbe.jar is not marked as MCProbe')


def stage(source: Path, output: Path, library: Path | None,
          properties_template: Path = PROPERTIES,
          deployment_config: Path = DEPLOYMENT_CONFIG) -> Path:
    source = Path(source).absolute()
    _assert_no_symlinks(source)
    source = source.resolve(strict=True)
    output = Path(output).absolute()
    if output.is_symlink():
        raise ValueError('output must not be a symlink')
    output = output.resolve(strict=False)
    if output.exists():
        raise ValueError('refusing to overwrite output: ' + str(output))
    if output == source or source in output.parents:
        raise ValueError('output must not be the input fixture or nested inside it')
    if library is not None:
        library = library.resolve(strict=True)
        if not library.is_file():
            raise ValueError('--library must name a regular file')
    config = deployment_config.read_text(encoding='utf8')
    checks = (r'(?m)^\s*mode:\s*["\']OFF["\']\s*$',
              r'(?m)^\s*required:\s*\[\s*\]\s*$')
    if any(not re.search(pattern, config) for pattern in checks):
        raise ValueError('deployment/mcserver.yml must use mode OFF and required: []')

    with _session_lock(source / 'world'):
        _validate_input(source, properties_template)
        output.parent.mkdir(parents=True, exist_ok=True)
        output.mkdir()
        try:
            shutil.copytree(source / 'world', output / 'world')
            (output / 'cache').mkdir()
            shutil.copyfile(source / 'cache' / 'mojang_26.3.jar', output / 'cache' / 'mojang_26.3.jar')
            for name in ('eula.txt', 'server.properties', 'whitelist.json'):
                shutil.copyfile(source / name, output / name)
            (output / 'plugins').mkdir()
            shutil.copyfile(source / 'plugins' / 'MCProbe.jar', output / 'plugins' / 'MCProbe.jar')
            shutil.copyfile(deployment_config, output / 'mcserver.yml')
            if library is not None:
                shutil.copyfile(library, output / 'libmc_native.so')
        except BaseException:
            shutil.rmtree(output, ignore_errors=True)
            raise
    return output


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('stopped_test_fixture', type=Path)
    parser.add_argument('output_dir', type=Path)
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument('--library', type=Path)
    mode.add_argument('--java-only', action='store_true', help='omit the native library for readout_compare.py')
    args = parser.parse_args()
    try:
        result = stage(args.stopped_test_fixture, args.output_dir, args.library)
    except (OSError, ValueError) as exc:
        print('prepare_compare failed: ' + str(exc), file=sys.stderr)
        return 1
    print('Ready', result)
    return 0


if __name__ == '__main__':
    raise SystemExit(main())
