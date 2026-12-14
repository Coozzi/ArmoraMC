"""Read metadata and class references without loading plugin code."""
import re
from pathlib import Path
from zipfile import ZipFile
import yaml

PREFIX = re.compile(rb'(?:org/bukkit|io/papermc/paper|org/purpurmc/purpur|net/minecraft)/[\w$/]+')
LP_HASH = '7434ccd9e69dd8443f6c8ff1411f54c869058ec6d049cfcec856589c57f6e0cc'


def metadata(jar):
    paper = 'paper-plugin.yml' in jar.namelist()
    member = jar.getinfo('paper-plugin.yml' if paper else 'plugin.yml')
    if member.file_size > 1024 * 1024:
        raise ValueError('plugin metadata too large')
    meta = yaml.safe_load(jar.read(member))
    for field in ('name', 'main', 'version'):
        if not str(meta.get(field, '')).strip():
            raise ValueError('missing ' + field)
    if meta['main'].replace('.', '/') + '.class' not in jar.namelist():
        raise ValueError('missing main class')
    hard, soft = set(meta.get('depend') or []), set(meta.get('softdepend') or [])
    if paper:
        for deps in (meta.get('dependencies') or {}).values():
            for name, options in deps.items():
                (hard if (options or {}).get('required', True) else soft).add(name)
    return meta, hard, soft


def api_index(root):
    api = set()
    for folder in ('libraries', 'versions'):
        for path in (root / folder).rglob('*.jar'):
            with ZipFile(path) as jar:
                api.update(n[:-6] for n in jar.namelist() if n.endswith('.class'))
    return api


def diagnose(root, digest):
    config = yaml.safe_load((root / 'mcserver.yml').read_text(encoding='utf8'))
    if config is None:
        config = {}
    if not isinstance(config, dict):
        raise ValueError('mcserver.yml must contain a mapping')
    plugins = config.get('plugins', {})
    if not isinstance(plugins, dict):
        raise ValueError('plugins must be a mapping')
    required = plugins.get('required', [])
    if not isinstance(required, list) or any(
            not isinstance(name, str) or not name.strip() for name in required):
        raise ValueError('plugins.required must be a list of non-blank plugin names')
    if any((root / 'plugins/update').glob('*.jar')):
        raise ValueError('stage plugin upgrades in a new release')
    api = api_index(root)
    errors, names, deps = [], set(), []
    if 'org/bukkit/Server' not in api:
        print('WARN no extracted server API, reference check incomplete')
    for path in sorted((root / 'plugins').glob('*.jar')):
        with ZipFile(path) as jar:
            meta, hard, soft = metadata(jar)
            name = meta['name']
            print(name, meta['version'], path.name)
            if name in names:
                errors.append('duplicate ' + name)
            names.add(name)
            if name == 'LuckPerms' and digest(path) != LP_HASH:
                errors.append('expected unmodified LuckPerms Bukkit 5.5.96 build 1683')
            deps.append((name, hard, soft))
            refs, dynamic, total = set(), False, 0
            for info in jar.infolist():
                if not info.filename.endswith('.class'):
                    dynamic |= info.filename.endswith('.jar')
                    continue
                total += info.file_size
                if total > 128 << 20 or info.file_size > 8 << 20:
                    raise ValueError('class scan limit exceeded: ' + name)
                data = jar.read(info)
                refs.update(ref.decode('ascii') for ref in PREFIX.findall(data))
                dynamic |= b'forName' in data or b'java/lang/reflect' in data
            if dynamic:
                print('WARN', name, 'nested code or reflection requires a runtime test')
            missing = sorted(refs - api)
            if missing:
                print('WARN', name, 'unresolved class candidates', len(missing), missing[:10])
            if jar.testzip() is not None:
                raise ValueError('corrupt JAR: ' + path.name)
    for name, hard, soft in deps:
        for dep in sorted(hard - names):
            errors.append(name + ' requires ' + dep)
        for dep in sorted(soft - names):
            print('WARN', name, 'optional dependency absent:', dep)
    errors.extend('required plugin missing: ' + name for name in set(required) - names)
    if errors:
        raise ValueError(', '.join(errors))
    if not required:
        print('No required plugins configured')
    print('PASS metadata (activation and reflection still require a runtime test)')
