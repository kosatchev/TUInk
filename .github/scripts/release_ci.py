#!/usr/bin/env python3
"""Select exact TUInk sources, run checks, and report CI/release provenance."""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import subprocess
import sys

ROOT = Path(__file__).resolve().parents[2]
STABLE = re.compile(r'v(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\Z')
SOURCE = Path(os.environ.get('TUINK_SOURCE_DIRECTORY', ROOT)).resolve()


def git(root, *args):
    return subprocess.check_output(['git', '-C', str(root), *args], text=True).strip()


def validate_tag(tag, event=None, ref=None):
    if not STABLE.fullmatch(tag):
        raise ValueError('Expected a stable tag vMAJOR.MINOR.PATCH')
    if event == 'push' and ref != 'refs/tags/' + tag:
        raise ValueError('Tag input differs from the pushed release ref')
    return tag


def metadata(source, controller, *, tag=None, event=None, event_sha=None):
    version_lines = re.findall(r'^version=(.+)$', (source / 'gradle.properties').read_text(), re.M)
    if len(version_lines) != 1:
        raise ValueError('Expected one project version')
    version = version_lines[0]
    if not STABLE.fullmatch('v' + version):
        raise ValueError('Expected a stable project version')
    commit = git(source, 'rev-parse', 'HEAD')
    if git(source, 'status', '--porcelain'):
        raise ValueError('Selected source checkout has tracked or untracked changes')
    if tag:
        validate_tag(tag, event, os.environ.get('GITHUB_REF'))
        if tag != 'v' + version:
            raise ValueError('Tag and source version differ')
        if git(source, 'rev-parse', '--verify', 'refs/tags/' + tag + '^{commit}') != commit:
            raise ValueError('Tag and selected source commit differ')
        if event == 'push':
            if not event_sha or git(source, 'rev-parse', '--verify', event_sha + '^{commit}') != commit:
                raise ValueError('Selected source differs from the frozen tag-push event')
        if not (source / 'docs/releases' / (version + '.md')).is_file():
            raise ValueError('Release notes are missing')
    return dict(version=version, tag=tag or '', source_commit=commit,
                controller_commit=git(controller, 'rev-parse', 'HEAD'),
                source_date_epoch=git(source, 'show', '-s', '--format=%ct', 'HEAD'))


def describe(tag=None):
    data = metadata(SOURCE, ROOT, tag=tag, event=os.environ.get('GITHUB_EVENT_NAME'),
                    event_sha=os.environ.get('GITHUB_SHA'))
    if os.environ.get('GITHUB_OUTPUT'):
        with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
            for key, value in data.items():
                output.write(f'{key}={value}\n')
    if tag and os.environ.get('GITHUB_ENV'):
        with open(os.environ['GITHUB_ENV'], 'a') as output:
            output.write('SOURCE_DATE_EPOCH=' + data['source_date_epoch'] + '\n')
    print(json.dumps(data, indent=2))
    return data


def run(command, *, cwd, name):
    report = ROOT / 'build/ci-reports' / (name + '.log')
    report.parent.mkdir(parents=True, exist_ok=True)
    with report.open('w') as log:
        with subprocess.Popen([str(part) for part in command], cwd=cwd,
                              stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True) as process:
            for line in process.stdout:
                print(line, end='', flush=True)
                log.write(line)
            code = process.wait()
    if code:
        raise subprocess.CalledProcessError(code, command)


def checks(mode):
    # Controller tests follow the controller; packaging/app checks follow the source.
    for filename in ['test_release_notes.py', 'test_publish_release.py',
                     'test_release_dispatch.py', 'test_release_ci.py']:
        run([sys.executable, '-B', ROOT / '.github/scripts' / filename],
            cwd=ROOT, name=filename.removesuffix('.py'))
    for script in ['install.sh', 'uninstall.sh']:
        run(['bash', '-n', 'apps/tuink/packaging/archive/' + script],
            cwd=SOURCE, name=script.removesuffix('.sh') + '-shell')
    for path in ['apps/tuink/packaging/archive/test_archive_install.py',
                 'apps/tuink/packaging/debian/test_native_dependencies.py',
                 'apps/tuink/packaging/debian/test_render_docs.py',
                 'apps/tuink/packaging/test_repackage_release.py']:
        run([sys.executable, '-B', path], cwd=SOURCE, name=Path(path).stem)
    tasks = ['check', ':app:perfHarnessTest', ':app:pgoHarnessTest', ':app:uiRegressionTest']
    if mode == 'ci':
        tasks.append(':app:distZip')
    else:
        tasks.insert(0, 'clean')
    command = [SOURCE / 'gradlew', '--no-daemon', '--no-parallel', '--max-workers=1',
               '--stacktrace', '--warning-mode=fail',
               '-Dorg.gradle.jvmargs=-Xmx768m -XX:MaxMetaspaceSize=384m', '-Ppgo']
    if mode == 'release':
        command.append('-Ptarget=all')
    run(command + tasks, cwd=SOURCE, name='gradle-checks')


def asset_names(version):
    return {f'tuink-{version}.zip', f'tuink_{version}_amd64.deb', 'SHA256SUMS',
            *{f'tuink-{version}-linux-x86_64{suffix}.tar.gz'
              for suffix in ['', '-musl', '-pgo', '-musl-pgo']}}


def verify_assets(directory, version):
    if not STABLE.fullmatch('v' + version):
        raise ValueError('Expected a stable asset version')
    expected = asset_names(version)
    if {p.name for p in directory.iterdir()} != expected:
        raise ValueError('Unexpected release asset set')
    manifest_path = directory / 'SHA256SUMS'
    if not manifest_path.is_file() or manifest_path.is_symlink():
        raise ValueError('Expected a regular checksum manifest')
    rows = manifest_path.read_text().splitlines()
    seen = set()
    for row in rows:
        match = re.fullmatch(r'([0-9a-f]{64})  ([^/\\]+)', row)
        if not match or match[2] not in expected - {'SHA256SUMS'} or match[2] in seen:
            raise ValueError('Invalid checksum manifest')
        path = directory / match[2]
        if not path.is_file() or path.is_symlink():
            raise ValueError('Expected regular release files')
        if sha256(path) != match[1]:
            raise ValueError('Release asset checksum mismatch: ' + match[2])
        seen.add(match[2])
    if seen != expected - {'SHA256SUMS'}:
        raise ValueError('Incomplete checksum manifest')
    return sha256(manifest_path)


def sha256(path):
    # Ubuntu 22.04 supplies Python 3.10, before hashlib.file_digest was added.
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(chunk)
    return digest.hexdigest()


def summary(phase):
    path = os.environ.get('GITHUB_STEP_SUMMARY')
    if not path:
        return
    values = [('Version', 'RELEASE_VERSION'), ('Tag', 'RELEASE_TAG'),
              ('Source commit', 'RELEASE_SOURCE_COMMIT'),
              ('Controller commit', 'RELEASE_CONTROLLER_COMMIT')]
    lines = ['## TUInk ' + phase, '']
    for label, key in values:
        value = os.environ.get(key) or 'not selected'
        lines.append(f'- {label}: `{value}`')
    lines += ['', '| Stage | Result |', '| --- | --- |']
    for key in ['CHECKS', 'PGO', 'BUILD', 'ASSETS', 'PUBLISH', 'JOB']:
        if 'SUMMARY_' + key in os.environ:
            lines.append(f'| {key.title()} | {os.environ.get("SUMMARY_" + key) or "not run"} |')
    if phase == 'build' and os.environ.get('RELEASE_PUBLISH') == 'false':
        lines += ['', 'Build only; publication is disabled.']
    if os.environ.get('SUMMARY_PUBLISH') == 'success':
        tag = os.environ.get('RELEASE_TAG', '')
        repo = os.environ.get('GITHUB_REPOSITORY', '')
        url = os.environ.get('RELEASE_URL', '')
        if url == f'https://github.com/{repo}/releases/tag/{tag}':
            lines += ['', '[Published release](' + url + ')']
    with open(path, 'a') as output:
        output.write('\n'.join(lines) + '\n')


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    sub = parser.add_subparsers(dest='command', required=True)
    p = sub.add_parser('validate-tag'); p.add_argument('tag')
    p = sub.add_parser('describe'); p.add_argument('--tag')
    p = sub.add_parser('checks'); p.add_argument('--mode', choices=['ci', 'release'], required=True)
    p = sub.add_parser('assets'); p.add_argument('--version', required=True)
    p = sub.add_parser('summary'); p.add_argument('--phase', choices=['ci', 'build', 'publish'], required=True)
    args = parser.parse_args()
    if args.command == 'validate-tag':
        validate_tag(args.tag, os.environ.get('GITHUB_EVENT_NAME'), os.environ.get('GITHUB_REF'))
    elif args.command == 'describe':
        describe(args.tag)
    elif args.command == 'checks':
        checks(args.mode)
    elif args.command == 'assets':
        digest = verify_assets(SOURCE / 'build/releases', args.version)
        if os.environ.get('GITHUB_OUTPUT'):
            with open(os.environ['GITHUB_OUTPUT'], 'a') as output:
                output.write('manifest-sha256=' + digest + '\n')
    else:
        summary(args.phase)


if __name__ == '__main__':
    main()
