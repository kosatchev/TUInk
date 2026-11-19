#!/usr/bin/env python3
"""Repackage a complete existing release through Gradle without recompiling it.

Compiler receipts, input hashes, unchanged application sources and the previous
six packages must agree before any compiler task is excluded. Archives are
created by the ordinary repository packaging tasks, never edited in place.
"""
import argparse
from datetime import datetime, timezone
import fnmatch
import hashlib
import io
import json
import os
from pathlib import Path
import re
import shutil
import subprocess
import tarfile
import zipfile

NATIVE = {
    'glibc': ('', 'nativeCompile', 'tuink'),
    'musl': ('-musl', 'nativeMuslCompile', 'tuink-musl'),
    'glibc-pgo': ('-pgo', 'nativePgoOptimizedCompile', 'tuink-pgo'),
    'musl-pgo': ('-musl-pgo', 'nativeMuslPgoOptimizedCompile', 'tuink-musl-pgo'),
}
METADATA_PATHS = ['README.md', 'CONTRIBUTING.md', 'THIRD_PARTY_NOTICES.md', 'SECURITY.md',
                  'docs/*', 'licenses/*', '.github/*', 'apps/tuink/packaging/*',
                  'gradle/scripts/debian.gradle', 'gradle/scripts/distribution-documentation.gradle']


def sha(path):
    with Path(path).open('rb') as stream:
        return hashlib.file_digest(stream, 'sha256').hexdigest()


def git(root, *args):
    return subprocess.check_output(['git', '-c', 'safe.directory=' + str(root), *args],
                                   cwd=root, text=True, env=dict(os.environ, GIT_OPTIONAL_LOCKS='0')).strip()


def metadata_changes(root, compiled, head):
    paths = git(root, 'diff', '--name-only', compiled, head, '--').splitlines()
    forbidden = [p for p in paths if not any(fnmatch.fnmatchcase(p, pattern) for pattern in METADATA_PATHS)]
    if forbidden:
        raise ValueError('Application/build inputs changed; compile a new release: ' + ', '.join(forbidden))
    return paths


def native_payload(path):
    with tarfile.open(path) as archive:
        candidates = [m for m in archive if m.isfile() and m.name.endswith('/tuink')]
        if len(candidates) != 1:
            raise ValueError('Expected one executable in ' + str(path))
        return archive.extractfile(candidates[0]).read()


def jar_hashes(path):
    with zipfile.ZipFile(path) as archive:
        if archive.testzip() is not None:
            raise ValueError('Damaged JVM ZIP')
        return {Path(n).name: hashlib.sha256(archive.read(n)).hexdigest()
                for n in archive.namelist() if '/lib/' in n and n.endswith('.jar')}


def manifest(directory, expected):
    entries = {}
    for line in (directory / 'SHA256SUMS').read_text().splitlines():
        digest, name = line.split('  ', 1)
        if Path(name).name != name or name in entries or not re.fullmatch('[0-9a-f]{64}', digest):
            raise ValueError('Invalid checksum manifest entry')
        entries[name] = digest
    if set(entries) != expected:
        raise ValueError('A complete six-package release is required')
    for name, digest in entries.items():
        if sha(directory / name) != digest:
            raise ValueError('Package checksum mismatch: ' + name)
    return entries


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--audit-dir', type=Path, required=True, help='New directory for receipts, old packages and logs')
    parser.add_argument('--dry-run', action='store_true', help='Validate reuse and inspect the Gradle task graph only')
    args = parser.parse_args()
    root = Path(__file__).resolve().parents[3]
    if git(root, 'status', '--porcelain'):
        raise ValueError('Commit the intended metadata changes before repackaging')
    version = next(line.split('=', 1)[1] for line in (root / 'gradle.properties').read_text().splitlines()
                   if line.startswith('version='))
    head = git(root, 'rev-parse', 'HEAD')
    app = root / 'apps/tuink/launcher/build'
    directory = root / 'build/releases'
    expected = {f'tuink-{version}.zip', f'tuink_{version}_amd64.deb'}
    expected |= {f'tuink-{version}-linux-x86_64{suffix}.tar.gz' for suffix, _, _ in NATIVE.values()}
    before = manifest(directory, expected)
    jars = jar_hashes(directory / f'tuink-{version}.zip')
    if not jars:
        raise ValueError('JVM runtime JARs are missing')
    receipts, inputs, native = {}, {}, {}
    compiled = set()
    for variant, (suffix, task, binary_name) in NATIVE.items():
        receipt_path = app / f'native/{task}/{binary_name}.build.json'
        receipt = json.loads(receipt_path.read_text())
        source = receipt['inputs']['source']
        if source['dirty'] is not False or not re.fullmatch('[0-9a-f]{40}', source['commit'] or ''):
            raise ValueError('A clean Git compilation receipt is required: ' + variant)
        compiled.add(source['commit'])
        binary = receipt_path.with_name(binary_name)
        digest = sha(binary)
        archive = directory / f'tuink-{version}-linux-x86_64{suffix}.tar.gz'
        if digest != receipt['binary_sha256'] or digest != hashlib.sha256(native_payload(archive)).hexdigest():
            raise ValueError('Compiler output/receipt/package mismatch: ' + variant)
        for path, expected_hash in receipt['inputs']['classpath'].items():
            if sha(path) != expected_hash:
                raise ValueError('Compiled classpath input changed: ' + path)
            inputs[path] = expected_hash
        receipts[str(receipt_path)] = sha(receipt_path)
        native[variant] = digest
    if len(compiled) != 1:
        raise ValueError('Native variants must share the same compilation commit')
    compiled = compiled.pop()
    changes = metadata_changes(root, compiled, head)
    if git(root, 'show', compiled + ':gradle.properties') != (root / 'gradle.properties').read_text().strip():
        raise ValueError('Version/build properties changed')
    # Every JAR selected by the ordinary distribution must retain the tested bytes.
    known = {Path(path).name: value for path, value in inputs.items() if path.endswith('.jar')}
    for name, value in jars.items():
        if known.get(name) != value:
            raise ValueError('JVM JAR is absent from the verified compiler graph: ' + name)
    audit = args.audit_dir.resolve()
    if audit.exists():
        raise ValueError('Use a new audit directory: ' + str(audit))
    audit.mkdir(parents=True)
    modules = re.findall(r"'(:[^']+)'\s*:\s*'([^']+)'", (root / 'settings.gradle').read_text())
    exclude = [':app:' + task for _, task, _ in NATIVE.values()] + [':unsignedJgitJar']
    for module, _ in modules:
        exclude += [module + ':' + name for name in ['jar', 'compileJava', 'processResources']]
    command = [str(root / 'gradlew'), '--offline', '--no-daemon', '--max-workers=1',
               '-Dorg.gradle.jvmargs=-Xms32m -Xmx384m -XX:MaxMetaspaceSize=256m -XX:+UseSerialGC -XX:ActiveProcessorCount=2',
               ':app:distributionArchives', ':app:nativeDeb', ':app:releaseManifest',
               '-Ptarget=all', '-Ppgo']
    for task in exclude:
        command += ['-x', task]
    if args.dry_run:
        command += ['--dry-run']
    record = dict(schema=1, kind='tuink-gradle-verified-repackage', release=version,
                  release_commit=head, actual_compilation_commit=compiled, metadata_changes=changes,
                  original_compiler_receipts_preserved=True, receipt_sha256=receipts,
                  native_binary_sha256=native, jvm_jar_sha256=jars, before_artifacts=before,
                  gradle_command=command, dry_run=args.dry_run,
                  started_at_utc=datetime.now(timezone.utc).isoformat())
    (audit / 'reuse-inputs.json').write_text(json.dumps(record, indent=2) + '\n')
    if not args.dry_run:
        shutil.copytree(directory, audit / 'previous-release')
    environment = dict(os.environ, SOURCE_DATE_EPOCH=git(root, 'show', '-s', '--format=%ct', head),
                       GIT_CONFIG_COUNT='1', GIT_CONFIG_KEY_0='safe.directory', GIT_CONFIG_VALUE_0=str(root))
    with (audit / 'gradle.log').open('w') as log:
        subprocess.run(command, cwd=root, env=environment, stdout=log, stderr=subprocess.STDOUT, check=True)
    if args.dry_run:
        print('Reuse verified; Gradle task graph recorded in ' + str(audit))
        return
    after = manifest(directory, expected)
    if jar_hashes(directory / f'tuink-{version}.zip') != jars:
        raise ValueError('Repackaging changed JVM JARs')
    for variant, (suffix, task, binary_name) in NATIVE.items():
        archive = directory / f'tuink-{version}-linux-x86_64{suffix}.tar.gz'
        if hashlib.sha256(native_payload(archive)).hexdigest() != native[variant]:
            raise ValueError('Repackaging changed a native executable: ' + variant)
    for path, digest in receipts.items():
        if sha(path) != digest:
            raise ValueError('Compiler receipt was modified')
    if git(root, 'rev-parse', 'HEAD') != head or git(root, 'status', '--porcelain'):
        raise ValueError('Source state changed during packaging')
    record.update(status='verified', artifacts=[dict(name=name, sha256=digest) for name, digest in sorted(after.items())],
                  finished_at_utc=datetime.now(timezone.utc).isoformat(), full_compilation_and_tests_repeated=False)
    (audit / 'release-provenance.json').write_text(json.dumps(record, indent=2) + '\n')
    print('Verified Gradle packages; original native binaries, JVM JARs and compiler receipts retained.')


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, KeyError, subprocess.CalledProcessError) as error:
        raise SystemExit(str(error))
