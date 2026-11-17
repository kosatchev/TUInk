#!/usr/bin/env python3
"""Run a benchmark inside an existing cgroup v2 scope capped at 384 MiB.

Usage: systemd-run --user --scope -p MemoryMax=384M -p MemorySwapMax=0 \
    python3 resource_scope_probe.py NEW_OUTPUT -- BENCHMARK [ARGS...]
The comparison harness writes its matrix beneath NEW_OUTPUT/matrix. A search run
can use --output-root NEW_OUTPUT/search (case/pid.json and result.json). Membership
of every measured editor is verified; tmux's optional D-Bus scope moves are
disabled only for this private benchmark server.
The final snapshot is written before this observer exits and the scope vanishes.
"""

import json
import os
from pathlib import Path
import subprocess
import sys
import time


def pid_receipts(output):
    """Bounded discovery supports both comparison matrices and standalone search runs."""
    return sorted(set(output.glob('matrix/*/pid.json'))
                  | set(output.glob('case/pid.json')) | set(output.glob('*/case/pid.json')))


def receipt_pid(receipt):
    pid = json.loads(receipt.read_text())['pid']
    if isinstance(pid, bool) or not isinstance(pid, int) or pid <= 0:
        raise ValueError(f'invalid measured PID in {receipt}')
    return pid


def required_editor_pids(output):
    required = set()
    results = output / 'matrix/results.json'
    if results.exists():
        for case in json.loads(results.read_text()):
            required.add(receipt_pid(Path(case['directory']) / 'pid.json'))
    # The observer creates NEW_OUTPUT; new harnesses require their own absent subdirectory.
    for result in sorted(set(output.glob('result.json')) | set(output.glob('*/result.json'))):
        if json.loads(result.read_text()).get('kind') == 'native-search-resource':
            required.add(receipt_pid(result.parent / 'case/pid.json'))
    return required


def current_memberships(output, read_cgroup=None):
    if read_cgroup is None:
        read_cgroup = lambda pid: Path(f'/proc/{pid}/cgroup').read_text()
    result = {}
    for receipt in pid_receipts(output):
        try:
            pid = receipt_pid(receipt)
        except (FileNotFoundError, json.JSONDecodeError):
            continue  # A live receipt can be observed between creation and its final write.
        try:
            text = read_cgroup(pid)
        except (FileNotFoundError, ProcessLookupError):
            continue
        result[str(pid)] = next((line.split('::', 1)[1] for line in text.splitlines()
                                 if line.startswith('0::')), '')
    return result


def membership_proof(relative, inside, outside, required):
    return dict(expected_cgroup=relative, observed_inside=sorted(inside),
                observed_outside=outside, required_editors=sorted(required),
                unobserved_editors=sorted(required - inside),
                valid=bool(required) and not outside and required.issubset(inside))


def main():
    if len(sys.argv) < 4 or sys.argv[2] != '--':
        raise SystemExit('NEW_OUTPUT -- BENCHMARK [ARGS...]')
    output = Path(sys.argv[1]).resolve()
    relative = next(line.split('::', 1)[1]
                    for line in Path('/proc/self/cgroup').read_text().splitlines()
                    if line.startswith('0::'))
    group = Path('/sys/fs/cgroup') / relative.lstrip('/')

    def read(name):
        path = group / name
        return path.read_text().strip() if path.exists() else None

    if read('memory.max') != '402653184' or read('memory.swap.max') != '0':
        raise SystemExit('requires an existing 384 MiB scope with swap disabled')
    if read('memory.peak') is None:
        raise SystemExit('requires cgroup v2 memory.peak support')
    output.mkdir(parents=True, exist_ok=False)
    names = ('memory.current', 'memory.peak', 'memory.stat', 'memory.events',
             'memory.events.local', 'memory.swap.current', 'memory.swap.peak',
             'memory.swap.events', 'io.stat', 'cpu.stat', 'cgroup.events', 'cgroup.procs')
    inside, outside = set(), {}

    def memberships():
        result = current_memberships(output)
        for value, actual in result.items():
            pid = int(value)
            if actual == relative or actual.startswith(relative + '/'):
                inside.add(pid)
            else:
                outside[str(pid)] = actual
        return result

    with (output / 'cgroup.jsonl').open('x') as log:
        def snapshot(phase, returncode=None):
            record = dict(phase=phase, monotonic_ns=time.monotonic_ns(), cgroup=str(group),
                          observer_pid=os.getpid(), returncode=returncode,
                          values={name: read(name) for name in names}, memberships=memberships())
            log.write(json.dumps(record) + '\n')
            log.flush()

        snapshot('before')
        # Debian's tmux may otherwise move panes to sibling systemd scopes,
        # outside MemoryMax. The user manager used to create our scope is intact.
        environment = os.environ | {
            'DBUS_SESSION_BUS_ADDRESS': 'unix:path=' + str(output / 'unavailable-session-bus')}
        process = subprocess.Popen(sys.argv[3:], env=environment)
        while process.poll() is None:
            snapshot('live')
            time.sleep(.1)
        snapshot('after', process.returncode)
    proof = membership_proof(relative, inside, outside, required_editor_pids(output))
    (output / 'memberships.json').write_text(json.dumps(proof, indent=2) + '\n')
    if not proof['valid']:
        print('scope membership was not established; reject this measurement', file=sys.stderr)
        return 1
    return process.returncode if process.returncode >= 0 else 128 - process.returncode


if __name__ == '__main__':
    raise SystemExit(main())
