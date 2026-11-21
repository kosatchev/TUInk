#!/usr/bin/env python3
"""Exercise actual Markdown preview frames in a JVM or native PTY session."""
import argparse
from pathlib import Path
import re
import subprocess
import tempfile
from terminal import Session

CTRL_TAB = b'\x1b[27;5;9~'
CTRL_SHIFT_TAB = b'\x1b[27;6;9~'


EDITING_CLASSES = (
    'dev.tuink.core.EditorEngine',
    'dev.tuink.tui.TuiDocumentSession',
    'dev.tuink.editor.session.document.EditorDocumentSession',
    'dev.tuink.core.EditorState',
)


def editing_instance_counts(histogram):
    """Read exact editing-class instance counts, including optional module annotations."""
    counts = dict.fromkeys(EDITING_CLASSES, 0)
    names = '|'.join(map(re.escape, EDITING_CLASSES))
    pattern = rf'^\s*\d+:\s+(\d+)\s+\d+\s+({names})(?:\s+\([^()\r\n]+\))?\s*$'
    for match in re.finditer(pattern, histogram, re.MULTILINE):
        counts[match.group(2)] += int(match.group(1))
    return counts


def expect_editing_instances(session, jcmd, stage, expected):
    if jcmd is None:
        return
    result = subprocess.run([str(jcmd), str(session.pid), 'GC.class_histogram'],
                            capture_output=True, text=True, check=True, timeout=10)
    (session.root / f'{stage}.histogram.txt').write_text(result.stdout, encoding='utf-8')
    if result.stderr:
        (session.root / f'{stage}.jcmd-stderr.txt').write_text(result.stderr, encoding='utf-8')
    counts = editing_instance_counts(result.stdout)
    if any(count != expected for count in counts.values()):
        raise AssertionError(f'{stage}: expected {expected} live instances of each editing class; got {counts}')


def paired_captions_present(text):
    """Only the tab strip acknowledges two adjacent physical presentations."""
    lines = text.splitlines()
    if len(lines) < 2:
        return False
    tabs = lines[1]
    return (tabs.count('· Source') == 1 and tabs.count('· Preview') == 1
            and tabs.index('· Source') < tabs.index('· Preview'))


def preview_selected(text, mode='live'):
    lines = text.splitlines()
    return (bool(lines) and (f'Preview ({mode})' in lines[-1] or f'MD:{mode}' in lines[-1])
            and 'Ctrl+P' in lines[-1] and 'updating' not in lines[-1])


def source_selected(text):
    lines = text.splitlines()
    return (bool(lines) and not any(marker in lines[-1] for marker in ('Preview (', 'MD:live', 'MD:snapshot'))
            and ('Ln ' in lines[-1] or re.search(r'(?:^|\s)(?:INS|READ)\s*$', lines[-1]) is not None))


def preview_position(session):
    match = re.search(r'Row (\d+)/\d+ Col (\d+)', session.screen.lines[-1])
    if match is None:
        raise AssertionError('Preview position is missing from the status row: ' + session.screen.lines[-1])
    return tuple(map(int, match.groups()))


def expect_preview(session, description, mode='live'):
    session.expect(lambda: preview_selected(session.screen.text, mode), description, timeout=10)


def settings_item(session, label):
    """Reveal the actual lower Settings rows, independent of popup viewport height."""
    session.send(b'\x1b[15~')  # F5: the established Settings binding.
    session.expect(lambda: 'Confirm on close' in session.screen.text, 'Settings popup before scrolling')
    session.send(b'\x1b[A')  # Up wraps from the first item and reveals the bottom Markdown group.
    session.expect(lambda: label in session.screen.text, label + ' Settings item')
    row, line = next((row, line) for row, line in enumerate(session.screen.lines) if label in line)
    return row, line.index(label) + 1, '[x]' in line


def set_checked_setting(session, label, enabled):
    row, column, checked = settings_item(session, label)
    if checked != enabled:
        session.mouse(0, row, column)
        session.mouse(0, row, column, True)
        session.expect(lambda: not any(marker + label in session.screen.text for marker in ('[x] ', '[ ] ')),
                       'Settings command completed and closed its popup')
        _, _, checked = settings_item(session, label)
        if checked != enabled:
            raise AssertionError('Settings did not retain the explicit choice: ' + label)
    session.send(b'\x1b[27u')
    session.expect(lambda: not any(marker + label in session.screen.text for marker in ('[x] ', '[ ] ')),
                   'Settings popup dismissed after checking ' + label)


def preview_only_home(args, case):
    """Create a real profile through public Settings/quit, then reuse it at startup."""
    home = case / 'preview-only-home'
    with Session(case / 'profile-setup', args.java, args.classpath, home=home,
                 native_executable=args.binary, options=(), timeout=40) as session:
        session.resize(36, 120)
        set_checked_setting(session, 'Open both Markdown tabs', False)
        set_checked_setting(session, 'Open Markdown in Preview', True)
        set_checked_setting(session, 'Replace Markdown tab on Ctrl+P', False)
        session.snapshot('public-preview-only-preferences')
        session.finish()
    profile = home / '.config/tuink/tuink.properties'
    values = dict(line.split('=', 1) for line in profile.read_text(encoding='ascii').splitlines()
                  if line and not line.startswith(('#', '!')))
    for key, expected in (('ui.markdownOpenBothTabs', 'false'), ('ui.markdownOpenInPreview', 'true'),
                          ('ui.markdownReplaceTabOnToggle', 'false')):
        if values.get(key) != expected:
            raise AssertionError('Public profile did not save ' + key + '=' + expected)
    return home


def single_presentation(text):
    lines = text.splitlines()
    return bool(lines) and re.search(r'\bTab 1/1\b', lines[-1]) is not None and not paired_captions_present(text)


def source_position(session):
    match = re.search(r'Ln (\d+)/\d+, Col (\d+)', session.screen.lines[-1])
    if match is None:
        raise AssertionError('Source position is missing from the footer: ' + session.screen.lines[-1])
    return tuple(map(int, match.groups()))


def fill_snapshot_filename(session, filename):
    session.send(b'\x0b')
    session.expect(lambda: 'Save As: ' in session.screen.text, 'explicit snapshot Save As')
    session.send(b'\x01\x1b[200~' + filename.encode('utf-8') + b'\x1b[201~\r')


def rendered_preview_present(text):
    """A source fence with matching labels must not acknowledge a rendered frame."""
    return (preview_selected(text)
            and 'Editor' in text and 'Preview' in text
            and '┌' in text and '┐' in text and '→' in text
            and ('⌠' in text or '∫' in text)
            and '\\frac' not in text
            and 'flowchart' not in text
            and chr(96) * 3 + 'mermaid' not in text
            and '[Mermaid:' not in text)


def preview_eligibility(args, output):
    """Use actual keyboard/menu input and a completed Save As to admit Markdown only."""
    text = '# Eligibility probe\n\nMarkdown-looking **content** and $x^2$.\n'
    label = 'MD Preview'

    def source_only(session, description):
        session.expect(lambda: source_selected(session.screen.text)
                       and not paired_captions_present(session.screen.text)
                       and not any('· Preview' in line for line in session.screen.lines[:2]), description)

    def click_preview_item(session):
        session.send(b'\x1bOR')  # F3 opens View, including its unavailable items.
        session.expect(lambda: label in session.screen.text, 'View contains the Preview command')
        for row, line in enumerate(session.screen.lines):
            if label in line:
                column = line.index(label) + 2
                session.mouse(0, row, column)
                session.mouse(0, row, column, True)
                return
        raise AssertionError('Missing Preview menu item')

    for suffix in ('txt', 'md'):
        document = output / ('eligibility.' + suffix)
        document.write_text(text, encoding='utf-8')
        with Session(output / ('eligibility-' + suffix), args.java, args.classpath, document,
                     native_executable=args.binary, timeout=45) as session:
            source_only(session, 'a single source before attempting Preview')
            session.send(b'\x10')
            if suffix == 'txt':
                session.expect(lambda: 'Preview is available for Markdown files' in session.screen.text,
                               'Ctrl+P refuses Markdown-looking plain text')
                source_only(session, 'Ctrl+P leaves the plain-text source alone')
                if 'Ctrl+P' in session.screen.lines[-1]:
                    raise AssertionError('Plain text advertises an unavailable Preview shortcut')
                click_preview_item(session)
                session.expect(lambda: label in session.screen.text, 'clicking the disabled item keeps View open')
                source_only(session, 'the disabled menu item creates no Preview')
                session.snapshot('disabled-preview-menu')
                session.send(b'\x1b', 0.7)
                source_only(session, 'plain text remains the only tab after dismissing View')
            else:
                expect_preview(session, 'Ctrl+P admits the same content bound to Markdown')
                session.send(b'\x17')  # Close only Preview before testing its menu entry.
                source_only(session, 'closing Preview restores the single Markdown source')
                click_preview_item(session)
                expect_preview(session, 'the enabled View item creates the Markdown Preview')
                if not paired_captions_present(session.screen.text):
                    raise AssertionError('Markdown menu activation did not create the adjacent pair')
                session.snapshot('enabled-preview-menu')
            session.finish()
        if document.read_text(encoding='utf-8') != text:
            raise AssertionError('Preview eligibility changed the ' + suffix + ' document')

    with Session(output / 'eligibility-unnamed', args.java, args.classpath,
                 native_executable=args.binary, timeout=45) as session:
        session.send(b'\x1b[200~' + text.encode('utf-8') + b'\x1b[201~')
        session.expect(lambda: '*' in session.screen.lines[0] and 'Eligibility probe' in session.screen.text,
                       'an unnamed Markdown-looking draft')
        session.send(b'\x10')
        session.expect(lambda: 'Preview is available for Markdown files' in session.screen.text,
                       'Ctrl+P refuses an unnamed draft')
        source_only(session, 'the unnamed draft has no Preview')
        target = session.root / 'saved-draft.md'
        fill_snapshot_filename(session, target.name)
        session.expect_saved(target, text, 'Save As binds the unnamed draft to Markdown', timeout=5)
        session.expect(lambda: 'Ctrl+P: Preview' in session.screen.lines[-1],
                       'the completed Markdown save enables the shortcut')
        session.send(b'\x10')
        expect_preview(session, 'Ctrl+P admits the saved Markdown draft')
        if not paired_captions_present(session.screen.text):
            raise AssertionError('The saved Markdown draft did not acquire its adjacent Preview')
        session.snapshot('saved-markdown-preview')
        session.finish()
    print(f'PASS: Markdown-only keyboard/menu eligibility and unnamed Save As: {output}', flush=True)


def scrollbar_controls(args, output):
    """Exercise real SGR track/thumb input, including capture outside the viewport."""
    document = output / 'scrollbar-controls.md'
    original = ('# Scrollbar smoke\n\n```text\n'
                + '\n'.join(f'row-{row:03d} ' + '中😀\t' * 50 + ' RIGHT-END' for row in range(100))
                + '\n```\n')
    document.write_text(original, encoding='utf-8')
    with Session(output / 'scrollbar-session', args.java, args.classpath, document,
                 native_executable=args.binary, timeout=60) as session:
        session.send(b'\x10')
        expect_preview(session, 'headerless preview with both scrollbars')
        session.expect(lambda: any(line.startswith('Scrollbar smoke') for line in session.screen.lines),
                       'preview content below the shared window chrome')
        content_top = next(row for row, line in enumerate(session.screen.lines) if line.startswith('Scrollbar smoke'))

        def mouse(button, x, y, down=True):
            session.send(f'\x1b[<{button};{x + 1};{y + 1}{"M" if down else "m"}'.encode())

        def vertical_thumb():
            cells = [y for y in range(content_top, len(session.screen.lines) - 2)
                     if session.screen.lines[y][-1] == '█']
            if len(cells) < 2:
                raise AssertionError('Preview must paint a proportional editor-style vertical thumb')
            return cells[len(cells) // 2]

        right = len(session.screen.lines[0]) - 1
        before = preview_position(session)
        encoding_column = session.screen.lines[-1].index('ENC:')
        grab = vertical_thumb()
        mouse(0, right, grab)
        mouse(32, right, grab)
        if preview_position(session) != before:
            raise AssertionError('Stationary thumb drag changed the viewport')
        mouse(32, right, grab + 6)
        session.expect(lambda: preview_position(session)[0] > before[0], 'vertical thumb drag scrolls')
        mouse(0, right, grab + 6, False)
        mouse(0, right, vertical_thumb())
        mouse(32, right, 0)
        session.expect(lambda: preview_position(session)[0] == 1, 'captured drag above the track reaches the start')
        mouse(0, right, 0, False)
        mouse(0, right, len(session.screen.lines) - 4)
        session.expect(lambda: preview_position(session)[0] > 1, 'vertical track click pages')
        mouse(0, right, len(session.screen.lines) - 4, False)

        track = len(session.screen.lines) - 2
        cells = [x for x, cell in enumerate(session.screen.lines[track][:-1]) if cell == '█']
        if len(cells) < 2:
            raise AssertionError('Preview must paint a proportional editor-style horizontal thumb')
        mouse(0, cells[len(cells) // 2], track)
        mouse(32, right - 2, track)
        session.expect(lambda: preview_position(session)[1] > 1 and 'RIGHT-END' in session.screen.text,
                       'horizontal thumb drag reaches the wide content end')
        mouse(0, right - 2, track, False)
        row, column = preview_position(session)
        footer = session.screen.lines[-1]
        if 'Tab 2/2' not in footer or 'Ctrl+P' not in footer:
            raise AssertionError('Wide preview coordinates hid the tab count or switch shortcut: ' + footer)
        if footer.index('ENC:') != encoding_column:
            raise AssertionError('Preview metadata moved when reading coordinates changed: ' + footer)
        mouse(65, 10, 10)
        session.expect(lambda: preview_position(session)[0] > row, 'wheel remains available after releasing a thumb')
        mouse(66, 10, 10)
        session.expect(lambda: preview_position(session)[1] < column, 'horizontal wheel shares the viewport')
        session.snapshot('mouse-scrollbars')
        session.finish()
    if document.read_text(encoding='utf-8') != original:
        raise AssertionError('Scrollbar input modified Markdown source bytes')
    print(f'PASS: common Preview mouse scrollbars: {output}', flush=True)


SAMPLE_HEADINGS = (
    'Mermaid flowchart',
    'Mermaid sequence diagram',
    'Gaussian integral',
    'Roots of a quadratic equation',
    'Power tower',
    'Nested radicals',
    'Exponential series',
    'Matrix inverse',
    'Heat equation',
    'Continued fraction',
    'Formula in a math block',
)


def sample_sweep(args, output):
    """Visit the real demo's rendered sections without its intentional raw-code examples."""
    sample = args.sample.read_text(encoding='utf-8')
    text = sample.split('## Plain text and code', 1)[0]
    if any(heading not in text for heading in SAMPLE_HEADINGS):
        raise AssertionError(f'Sample is missing a required demonstration section: {args.sample}')
    document = output / 'full-sample.md'
    document.write_text(text, encoding='utf-8')
    frames = []
    with Session(output / 'sample-session', args.java, args.classpath, document,
                 native_executable=args.binary, timeout=90) as session:
        session.send(b'\x10')
        session.expect(lambda: preview_selected(session.screen.text)
                       and 'Mermaid diagrams and mathematical formulas' in session.screen.text
                       and 'updating' not in session.screen.text,
                       'complete real-sample preview', timeout=10)
        if not paired_captions_present(session.screen.text):
            raise AssertionError('The complete sample must open in adjacent Source/Preview tabs')
        previous = None
        repeats = 0
        for page in range(24):
            frame = session.screen.text
            frames.append(frame)
            session.snapshot(f'sample-page-{page:02d}')
            for forbidden in ('Preview unavailable:', '[Mermaid:', 'Formula exceeds',
                              'Unsupported TeX command', '\\frac', '\\sqrt', '\\cfrac',
                              '\\begin', 'flowchart LR', 'sequenceDiagram'):
                if forbidden in frame:
                    raise AssertionError(f'Sample section fell back to source or failed ({forbidden}):\n{frame}')
            repeats = repeats + 1 if frame == previous else 0
            # Overlapping viewport pages cover every row of atomic math/diagram
            # boxes independently of the semantic caret's navigation policy.
            if repeats >= 3:
                break
            previous = frame
            session.send(b'\x1b[<65;10;10M' * 6, wait=0.18)
        combined = '\n'.join(frames)
        missing = [heading for heading in SAMPLE_HEADINGS if heading not in combined]
        if missing:
            raise AssertionError(f'Preview sweep did not reach these sections: {missing}')
        required_glyphs = {
            'integral': ('⌠', '∫'),
            'radical': ('╲╱', '√'),
            'sum': ('⎲', '∑'),
            'partial derivative': ('∂',),
            'matrix': ('⎡',),
            'sequence reply': ('╌',),
            'directed connection': ('→',),
        }
        for description, alternatives in required_glyphs.items():
            if not any(glyph in combined for glyph in alternatives):
                raise AssertionError(f'Real sample lacks rendered {description}: {alternatives}')
        if '512' not in combined or '1.96157' not in combined:
            raise AssertionError('Nested powers or roots were not reached in the real sample')
        session.finish()
    if document.read_text(encoding='utf-8') != text:
        raise AssertionError('Preview sweep changed the demonstration source')
    print(f'PASS: complete Mermaid/math sample ({len(frames)} pages): {output}', flush=True)


def flowchart_scroll(args, output):
    """Observe both ends of the real wide flowchart in its own viewport."""
    sample = args.sample.read_text(encoding='utf-8')
    body = sample.split('```mermaid', 1)[1].split('```', 1)[0]
    document = output / 'wide-flowchart.md'
    document.write_text('```mermaid' + body + '```\n', encoding='utf-8')
    with Session(output / 'flowchart-session', args.java, args.classpath, document,
                 native_executable=args.binary, timeout=45) as session:
        session.send(b'\x10')
        session.expect(lambda: preview_selected(session.screen.text)
                       and 'Open Markdown' in session.screen.text and '┌' in session.screen.text,
                       'left side of rendered wide flowchart', timeout=10)
        session.snapshot('flowchart-left')
        left_frame = session.screen.text
        session.send(b'\x1b[<67;10;10M' * 16)
        session.expect(lambda: 'Save' in session.screen.text and '┌' in session.screen.text,
                       'right join target after horizontal scroll', timeout=10)
        session.snapshot('flowchart-right')
        if '[Mermaid:' in session.screen.text or 'flowchart LR' in session.screen.text:
            raise AssertionError('Wide flowchart fell back to source')
        session.send(b'\x1b[1;3D' * 16)
        session.expect(lambda: session.screen.text == left_frame,
                       'keyboard pan restores the original left viewport', timeout=10)
        session.send(b'\x1b[1;3C' * 16)
        session.expect(lambda: 'Save' in session.screen.text,
                       'keyboard pan reveals the same right join', timeout=10)
        session.snapshot('flowchart-keyboard-right')
        session.finish()
    print(f'PASS: wide Mermaid horizontal scroll: {output}', flush=True)


def paired_lifecycle(args, output):
    """Source close retains the live draft/Undo until the last Markdown view closes."""
    document = output / 'pair.md'
    original = '# Original\n\nRaw $x_i^2$.\n'
    document.write_text(original, encoding='utf-8')
    with Session(output / 'pair-session', args.java, args.classpath, document,
                 native_executable=args.binary, timeout=60) as session:
        # Keep complete document names visible beside the full menu bar.
        session.resize(24, 100)
        session.send(b'draft ')
        session.expect(lambda: '*' in session.screen.lines[0], 'dirty paired source')
        session.send(b'\x10')
        expect_preview(session, 'the live paired preview')
        if not paired_captions_present(session.screen.text):
            raise AssertionError('Source must immediately precede its Preview tab')
        session.snapshot('paired-live')
        expect_editing_instances(session, args.jcmd, 'paired-live', 1)
        session.send(b'\x10')
        session.expect(lambda: source_selected(session.screen.text), 'the paired Source before closing only its presentation')
        session.send(b'\x17')
        session.expect(lambda: preview_selected(session.screen.text) and single_presentation(session.screen.text)
                       and '*' in session.screen.lines[0], 'Source close retains one dirty live Preview without a Save question')
        if '[Discard]' in session.screen.text:
            raise AssertionError('Closing Source asked before the last Markdown representation closed')
        expect_editing_instances(session, args.jcmd, 'source-closed-live-owner', 1)
        if document.read_text(encoding='utf-8') != original:
            raise AssertionError('Closing Source saved the retained live draft')
        session.snapshot('source-closed-live-owner')

        set_checked_setting(session, 'Replace Markdown tab on Ctrl+P', True)
        session.send(b'\x1b[1;5H' + b'\x1b[C' * 5)
        session.expect(lambda: preview_selected(session.screen.text) and preview_position(session) == (1, 6),
                       'an exact literal-text position before continuous Ctrl+P')
        preview_caret = preview_position(session)
        source_caret = None
        for round_trip in range(2):
            session.send(b'\x10')
            session.expect(lambda: source_selected(session.screen.text) and single_presentation(session.screen.text)
                           and 'draft # Original' in session.screen.text and '*' in session.screen.lines[0],
                           'Ctrl+P restores the same dirty Source without another tab')
            current = source_position(session)
            if source_caret is not None and current != source_caret:
                raise AssertionError('Continuous Ctrl+P moved the Source insertion caret')
            source_caret = (current[0], current[1] + 1)
            session.send(b'\x1b[C')
            session.expect(lambda: source_position(session) == source_caret,
                           'a new Source caret position before returning to the existing Preview')
            preview_caret = (preview_caret[0], preview_caret[1] + 1)
            session.send(b'\x10')
            session.expect(lambda: preview_selected(session.screen.text) and single_presentation(session.screen.text)
                           and preview_position(session) == preview_caret,
                           'Ctrl+P returns to the same single-slot live Preview')
            if preview_position(session) != preview_caret:
                raise AssertionError('Continuous Ctrl+P moved the Preview caret')
            session.snapshot(f'continuous-caret-roundtrip-{round_trip + 1}')
        expect_editing_instances(session, args.jcmd, 'same-owner-after-roundtrips', 1)
        session.send(b'\x10\x1a')
        session.expect(lambda: source_selected(session.screen.text) and '# Original' in session.screen.text
                       and 'draft # Original' not in session.screen.text and '*' not in session.screen.lines[0],
                       'Undo after Source close still restores the original draft history')
        session.send(b'\x19')
        session.expect(lambda: 'draft # Original' in session.screen.text and '*' in session.screen.lines[0],
                       'Redo after Source close restores the retained unsaved edit')
        if document.read_text(encoding='utf-8') != original:
            raise AssertionError('Retained-owner Undo/Redo wrote the source')
        session.send(b'\x10')
        expect_preview(session, 'the last remaining live Markdown representation')
        session.send(b'\x17')
        session.expect(lambda: '[Discard]' in session.screen.text, 'only last-close asks about the dirty document')
        session.send(b'\x1b[27u')
        session.expect(lambda: preview_selected(session.screen.text) and single_presentation(session.screen.text)
                       and '*' in session.screen.lines[0] and '[Discard]' not in session.screen.text,
                       'last-close Cancel keeps the live draft and presentation')
        session.send(b'\x17')
        session.expect(lambda: '[Discard]' in session.screen.text, 'the cancelled last-close can be requested again')
        session.send(b'\x1b[H\x1b[C\r')
        session.expect(lambda: source_selected(session.screen.text) and '--no name--' in session.screen.lines[0]
                       and session.screen.lines[1].startswith('Untitled')
                       and not paired_captions_present(session.screen.text) and '*' not in session.screen.lines[0],
                       'last-close Discard retires the old owner and leaves a new clean document')
        session.snapshot('last-view-discarded')
        session.finish()
    if document.read_text(encoding='utf-8') != original:
        raise AssertionError('Closing representations or declining Save changed the source document')
    print(f'PASS: retained live Markdown owner, continuous caret, Undo and last-view close: {output}', flush=True)


def snapshot_save_as(args, output):
    """A frozen snapshot saves explicitly and reopens the confirmed new resource."""
    document = output / 'snapshot.md'
    original = '# Snapshot source\n\n```math\n\\frac{a}{b}\n```\n'
    frozen = 'draft ' + original
    external = '# Saved target reloaded\n\nfrom disk\n'
    document.write_text(frozen, encoding='utf-8')
    home = preview_only_home(args, output / 'snapshot-profile')
    with Session(output / 'snapshot-session', args.java, args.classpath, document, home=home,
                 native_executable=args.binary, timeout=45) as session:
        # Keep complete document names visible beside the full menu bar.
        session.resize(24, 100)
        expect_preview(session, 'actual startup Preview-only frozen snapshot', mode='snapshot')
        expect_editing_instances(session, args.jcmd, 'preview-only-save-no-editing-owner', 0)
        session.send(b'\x0b')
        session.expect(lambda: 'Save As: ' in session.screen.text, 'snapshot Save As before cancel')
        session.send(b'\x01abandoned.md\x1b')
        session.expect(lambda: preview_selected(session.screen.text, 'snapshot')
                       and 'Save As: ' not in session.screen.text,
                       'cancel keeps the same frozen preview')
        if (session.root / 'abandoned.md').exists():
            raise AssertionError('Cancelling snapshot Save As created a file')
        document.unlink()
        session.send(b'\x13')
        session.expect(lambda: 'Save failed:' in session.screen.text
                       and preview_selected(session.screen.text, 'snapshot')
                       and 'Save As: ' not in session.screen.text,
                       'missing snapshot resource reports an ordinary save error', timeout=5)
        saved = session.root / 'saved.md'
        fill_snapshot_filename(session, 'saved.md')
        session.expect_saved(saved, frozen, 'raw frozen Markdown saved explicitly', timeout=5)
        session.expect(lambda: 'saved.md' in session.screen.lines[0]
                       and preview_selected(session.screen.text, 'snapshot'),
                       'the snapshot adopts the confirmed new filename')
        session.snapshot('snapshot-saved-as')
        saved.write_text(external, encoding='utf-8')
        session.send(b'\x10')
        session.expect(lambda: source_selected(session.screen.text)
                       and 'Saved target reloaded' in session.screen.text
                       and 'saved.md' in session.screen.lines[0]
                       and paired_captions_present(session.screen.text),
                       'Ctrl+P rereads the new Save As target into the source tab', timeout=10)
        session.snapshot('snapshot-saveas-reread')
        session.finish()
    if saved.read_text(encoding='utf-8') != external:
        raise AssertionError('Reopening the snapshot target replaced external disk content')
    print(f'PASS: frozen Save As, cancel, missing target and disk reopen: {output}', flush=True)


def code_highlighting(args, output):
    """Observe Source/Preview SGR colors and the persisted block-only preference."""
    def expect_color(payload, color, token, stage):
        if not re.search(rb'\x1b\[' + str(color).encode() + rb';[0-9;]*m' + re.escape(token), payload):
            raise AssertionError(f'{stage} did not emit syntax color {color} for {token!r}')

    def toggle_source_code(session):
        row, column, _ = settings_item(session, 'MD code syntax')
        session.mouse(0, row, column)
        session.mouse(0, row, column, True)

    def repaint_source(session, rows):
        before = len(session.log)
        session.resize(rows, 86)
        session.expect(lambda: source_selected(session.screen.text)
                       and 'preview-string' in session.screen.text, 'repainted Source code block')
        return bytes(session.log[before:])

    document = output / 'code-highlighting.md'
    text = ('# Code highlighting\n\n```python\n'
            'def preview_value():\n'
            '    text = "preview-string"\n'
            '    # preview-comment\n'
            '    return 731\n```\n')
    document.write_text(text, encoding='utf-8')
    with Session(output / 'code-highlighting', args.java, args.classpath, document,
                 native_executable=args.binary) as session:
        expect_color(repaint_source(session, 25), 33, b'def', 'Default Source code')
        toggle_source_code(session)
        expect_color(repaint_source(session, 26), 94, b'def', 'Enabled Source code')
        session.send(b'\x10')
        expect_preview(session, 'code block Preview')
        before = len(session.log)
        session.resize(25, 86)
        session.expect(lambda: preview_selected(session.screen.text)
                       and 'preview-string' in session.screen.text, 'repainted code block')
        repaint = bytes(session.log[before:])
        for color, token in ((94, b'def'), (92, b'"preview-string"'),
                             (90, b'# preview-comment'), (96, b'731')):
            expect_color(repaint, color, token, 'Preview')
        session.snapshot('highlighted-code')
        session.finish()
        home = session.home
    profile = home / '.config/tuink/tuink.properties'
    if 'ui.markdownCodeHighlighting=true' not in profile.read_text(encoding='utf-8'):
        raise AssertionError('Enabled MD code syntax preference was not saved')
    with Session(output / 'code-highlighting-restart', args.java, args.classpath, document, home=home,
                 native_executable=args.binary) as session:
        expect_color(repaint_source(session, 25), 94, b'def', 'Restarted Source code')
        toggle_source_code(session)
        expect_color(repaint_source(session, 26), 33, b'def', 'Disabled Source code')
        session.finish()
    if 'ui.markdownCodeHighlighting=' in profile.read_text(encoding='utf-8'):
        raise AssertionError('Default MD code syntax setting should be omitted from the profile')
    if document.read_text(encoding='utf-8') != text:
        raise AssertionError('Code highlighting modified the source')
    print(f'PASS: Source/Preview code colors and persisted MD code syntax setting: {output}', flush=True)


def preview_menu_pointer(args, output):
    """Mouse menu commands must not become clicks in the Preview underneath."""
    def open_item(session, key, label):
        if key == b'\x1b[15~':
            return settings_item(session, label)
        session.send(key)
        session.expect(lambda: label in session.screen.text, label + ' menu item')
        for row, line in enumerate(session.screen.lines):
            if label in line:
                return row, line.index(label) + 2, '[x]' in line
        raise AssertionError('Missing menu item: ' + label)

    for mode in ('live', 'snapshot'):
        document = output / f'menu-pointer-{mode}.md'
        text = '# Menu pointer\n\n```text\n' + '\n'.join(f'row-{row:03d} menu pointer probe' for row in range(50)) + '\n```\n'
        document.write_text(text, encoding='utf-8')
        home = preview_only_home(args, output / f'menu-pointer-{mode}-profile') if mode == 'snapshot' else None
        with Session(output / f'menu-pointer-{mode}', args.java, args.classpath, document, home=home,
                     native_executable=args.binary, timeout=60) as session:
            if mode == 'live': session.send(b'\x10')
            expect_preview(session, 'menu pointer admitted ' + mode + ' Preview', mode=mode)
            for key, label in ((b'\x1bOR', 'Syntax highlighting'),
                               (b'\x1bOR', 'Reading mode'),
                               (b'\x1b[15~', 'MD code syntax')):
                position = preview_position(session)
                row, column, checked = open_item(session, key, label)
                session.mouse(0, row, column)
                session.mouse(0, row, column, True)
                expect_preview(session, 'Preview after ' + label, mode=mode)
                if preview_position(session) != position:
                    raise AssertionError('Menu action moved the Preview caret: ' + label)
                _, _, after = open_item(session, key, label)
                if after == checked:
                    raise AssertionError('Preview mouse menu action did not toggle ' + label)
                session.send(b'\x1b', 0.7)
            position = preview_position(session)
            row, column, _ = open_item(session, b'\x1bOP', 'Open...')
            session.mouse(0, row, column)
            session.mouse(0, row, column, True)
            session.expect(lambda: 'Open File' in session.screen.text, 'mouse menu opens the file picker')
            session.send(b'\x1b', 0.7)
            expect_preview(session, 'Preview after dismissing the file picker', mode=mode)
            if preview_position(session) != position:
                raise AssertionError('Opening a file picker moved the Preview caret')
            session.snapshot('menu-actions')
            session.finish()
        if document.read_text(encoding='utf-8') != text:
            raise AssertionError('Preview menu commands modified the source')
    print(f'PASS: mouse menu commands in live and snapshot Preview: {output}', flush=True)


def window_dialog_pointer(args, output):
    """Follow actual dialog controls through to opening a resource, for all presentations."""
    def item(session, label):
        for row, line in enumerate(session.screen.lines):
            if label in line:
                return row, line.index(label) + 2
        raise AssertionError('Missing control: ' + label + '\n' + session.screen.text)

    def click(session, label):
        row, column = item(session, label)
        session.mouse(0, row, column)
        session.mouse(0, row, column, True)

    def menu(session, heading, label):
        column = session.screen.lines[0].index(heading) + 1
        session.mouse(0, 0, column)
        session.mouse(0, 0, column, True)
        session.expect(lambda: label in session.screen.text, heading + ' menu contains ' + label)
        click(session, label)

    for mode in ('source', 'live', 'snapshot'):
        case = output / ('window-dialog-' + mode)
        case.mkdir()
        document = case / 'document.md'
        document.write_text('# Dialog ownership\n\n```text\n' + '\n'.join(
            f'row-{row:03d} document body' for row in range(50)) + '\n```\n', encoding='utf-8')
        target = case / 'zz-mouse-target.txt'
        target.write_text('OPENED_BY_MOUSE\n', encoding='utf-8')
        home = preview_only_home(args, case / 'preview-only-profile') if mode == 'snapshot' else None
        with Session(case / 'session', args.java, args.classpath, document, home=home,
                     native_executable=args.binary, timeout=60) as session:
            if mode == 'live': session.send(b'\x10')
            if mode != 'source': expect_preview(session, 'dialog admitted ' + mode + ' Preview', mode=mode)

            def owner_visible():
                return source_selected(session.screen.text) if mode == 'source' else preview_selected(session.screen.text, mode)

            menu(session, 'File', 'Open...')
            session.expect(lambda: 'Open File' in session.screen.text and target.name in session.screen.text,
                           'file picker has the target')
            row, column = item(session, target.name)
            press = f'\x1b[<0;{column + 1};{row + 1}M'.encode('ascii')
            release = f'\x1b[<0;{column + 1};{row + 1}m'.encode('ascii')
            session.send((press + release) * 2)
            session.expect(lambda: 'OPENED_BY_MOUSE' in session.screen.text and 'Open File' not in session.screen.text,
                           'double-click opens the selected file')
            session.send(b'\x17')
            session.expect(owner_visible, 'closing the target restores the originating presentation')

            menu(session, 'File', 'Open...')
            session.expect(lambda: 'Open File' in session.screen.text, 'picker reopened')
            click(session, 'Cancel')
            session.expect(lambda: 'Open File' not in session.screen.text and owner_visible(),
                           'mouse Cancel closes the picker')

            menu(session, 'File', 'Open with encoding')
            session.expect(lambda: 'Choose file' in session.screen.text, 'encoding dialog is ready')
            click(session, 'Choose file')
            session.expect(lambda: 'Open File' in session.screen.text and 'Choose file' not in session.screen.text,
                           'mouse Choose file opens the picker')
            click(session, 'Cancel')
            session.expect(lambda: 'Open File' not in session.screen.text and owner_visible(),
                           'encoding picker cancellation restores the origin')
            session.snapshot('dialogs-complete')
            session.finish()
        print(f'PASS: actual file-dialog mouse workflow ({mode}): {case}', flush=True)


def preview_find_workflow(args, output):
    """Exercise query viewport, real focus and Find commands in live/frozen Preview."""
    def find_row(session):
        return next(index for index, line in enumerate(session.screen.lines) if line.startswith('Find:'))

    def click_body(session):
        rows = [(index, line.index('row-')) for index, line in enumerate(session.screen.lines)
                if re.search(r'row-\d{3} Alpha', line)]
        if not rows:
            raise AssertionError('A rendered Markdown body row is missing:\n' + session.screen.text)
        row, column = rows[min(3, len(rows) - 1)]
        session.mouse(0, row, column + 12)
        session.mouse(0, row, column + 12, True)

    def click_control(session, label):
        first = find_row(session)
        for row in range(first, len(session.screen.lines) - 1):
            line = session.screen.lines[row]
            if label in line:
                column = line.index(label) + 1
                session.mouse(0, row, column)
                session.mouse(0, row, column, True)
                return
        raise AssertionError('Missing search control ' + label + '\n' + session.screen.text)

    for mode in ('live', 'snapshot'):
        case = output / ('find-workflow-' + mode)
        case.mkdir()
        document = case / 'document.md'
        original = '# Find workflow\n\n```text\n' + '\n'.join(
            f'row-{row:03d} Alpha searchable text' for row in range(50)) + '\n```\n'
        document.write_text(original, encoding='utf-8')
        home = preview_only_home(args, case / 'preview-only-profile') if mode == 'snapshot' else None
        with Session(case / 'session', args.java, args.classpath, document, home=home,
                     native_executable=args.binary, timeout=60) as session:
            # The match-count field is optional at narrow terminal widths.
            session.resize(24, 120)
            if mode == 'live': session.send(b'\x10')
            expect_preview(session, 'Find admitted ' + mode + ' Preview', mode=mode)
            session.send(b'\x06')
            query = 'PREFIX_' + 'x' * 160 + '_SUFFIX'
            session.send(query.encode('ascii'))
            session.expect(lambda: any(line.startswith('Find:') and '_SUFFIX' in line for line in session.screen.lines),
                           'complete long query', timeout=8)
            row = find_row(session)
            if row < session.screen.rows - 3:
                raise AssertionError('Preview Find must occupy the document footer')
            visible = session.screen.lines[row]
            click_body(session)
            session.expect(lambda: preview_position(session)[0] > 1, 'body owns the caret after a click')
            if session.screen.lines[row] != visible:
                raise AssertionError('Leaving the query changed its visible horizontal slice')
            session.send(b'\x1b', 0.8)
            session.expect(lambda: not any(line.startswith('Find:') for line in session.screen.lines),
                           'Escape closes Find from the body')
            session.send(b'\x1b[1;5H')
            session.send(b'\x06')
            session.send(b'alpha')
            session.expect(lambda: 'Find 0/50' in session.screen.lines[-1], 'default case-insensitive semantic matches')
            session.send(b'\r')
            session.expect(lambda: 'Find 1/50' in session.screen.lines[-1], 'Enter selects the first match')
            session.send(b'\x06')
            session.expect(lambda: 'Find 2/50' in session.screen.lines[-1], 'repeated Find selects the next match')
            session.send(b'\t' * 6)  # Find, Case, Word, mode, Next, Prev, then body.
            session.expect(lambda: session.screen.row < find_row(session), 'the full toolbar traversal reaches the body caret')
            session.send(b'\r')
            session.expect(lambda: 'Find 3/50' in session.screen.lines[-1], 'Enter advances Find from the body')
            session.send(b'\x07')
            session.expect(lambda: 'Find 2/50' in session.screen.lines[-1], 'Ctrl+G selects the preceding match')
            session.resize(24, 24)
            session.expect(lambda: any(re.search(r'row-\d{3} Alpha', line) for line in session.screen.lines)
                           and any(line.startswith('Find:') for line in session.screen.lines)
                           and all(label in session.screen.text for label in ('Aa', 'Word', '[Strict ▾]', '[Next]', '[Prev]')),
                           'narrow Find retains its field and every supported action')
            if 'Replace' in session.screen.text or 'All tabs' in session.screen.text:
                raise AssertionError('Readonly Preview exposed document-changing search controls')
            click_control(session, 'Prev')
            session.resize(24, 120)
            session.expect(lambda: 'Find 1/50' in session.screen.lines[-1], 'narrow Prev button searches backward')
            # Clicking Prev retains its focus through resize; Enter must remain
            # Previous rather than being rewritten to Find Next.
            session.send(b'\r')
            session.expect(lambda: 'Find 50/50' in session.screen.lines[-1], 'Enter activates the focused Prev button')
            session.send(b'\x1b[Z\r')
            session.expect(lambda: 'Find 1/50' in session.screen.lines[-1], 'Enter activates the focused Next button')
            session.send(b'\x1b', 0.8)
            session.expect(lambda: not any(line.startswith('Find:') for line in session.screen.lines),
                           'Find closes without leaving Preview')
            expect_preview(session, 'Preview remains selected after Find', mode=mode)
            session.snapshot('find-complete')
            session.finish()
        if document.read_text(encoding='utf-8') != original:
            raise AssertionError('Readonly Find changed the source document')
        print(f'PASS: actual Preview Find workflow ({mode}): {case}', flush=True)


def main():
    root = Path(__file__).resolve().parents[2]
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--scenario', choices=('all', 'eligibility'), default='all',
                        help='Run the full suite or only Markdown file eligibility')
    parser.add_argument('--java', default='java')
    parser.add_argument('--classpath', default=str(root / 'apps/tuink/launcher/build/install/tuink/lib/*'))
    parser.add_argument('--binary', type=Path)
    parser.add_argument('--jcmd', type=Path,
                        help='Use this JVM jcmd to verify retained live owners and engine-free Preview-only admissions')
    parser.add_argument('--sample', type=Path,
                        default=root / 'apps/tuink/samples/demo_markdown_preview.md')
    parser.add_argument('--output-root', type=Path, default=root / 'build/markdown-preview-pty')
    args = parser.parse_args()
    if args.binary and args.jcmd:
        parser.error('--jcmd is available only for JVM sessions')
    args.output_root.mkdir(parents=True, exist_ok=True)
    output = Path(tempfile.mkdtemp(prefix='native-' if args.binary else 'jvm-', dir=args.output_root))
    preview_eligibility(args, output)
    if args.scenario == 'eligibility':
        return
    document = output / 'preview.md'
    text = ('# Preview smoke\n\n'
            '$$\n\\int_0^{\\infty} e^{-x^2}\\,dx = \\frac{\\sqrt{\\pi}}{2}\n$$\n\n'
            '```mermaid\nflowchart LR\n A[Editor] --> B[Preview]\n```\n')
    document.write_text(text, encoding='utf-8')
    with Session(output / 'session', args.java, args.classpath, document,
                 native_executable=args.binary, timeout=45) as session:
        session.expect(lambda: 'Tab 1/1  Ctrl+P: Preview' in session.screen.lines[-1],
                       'Markdown Source advertises Preview immediately after its single-tab count')
        session.send(b' ')
        session.expect(lambda: '*' in session.screen.lines[0], 'unsaved source edit')
        text = ' ' + text
        session.send(b'\x10')
        session.expect(lambda: rendered_preview_present(session.screen.text),
                       'rendered integral and Mermaid flowchart', timeout=10)
        session.snapshot('preview')
        if not paired_captions_present(session.screen.text):
            raise AssertionError('Ctrl+P did not create adjacent physical Source/Preview tabs')
        session.send(b'\x10')
        session.expect(lambda: source_selected(session.screen.text)
                       and paired_captions_present(session.screen.text), 'Ctrl+P selects the source but keeps both tabs')
        if 'Tab 1/2  Ctrl+P: Preview' not in session.screen.lines[-1]:
            raise AssertionError('Source switch shortcut does not follow the presentation count: '
                                 + session.screen.lines[-1])
        session.send(CTRL_TAB)
        expect_preview(session, 'Ctrl+Tab visits the physical preview tab')
        session.send(CTRL_SHIFT_TAB)
        session.expect(lambda: source_selected(session.screen.text), 'Ctrl+Shift+Tab returns to Source')
        session.send(b'\x10')
        expect_preview(session, 'Ctrl+P reuses the same existing preview')
        session.send(b'NEVER INSERT THIS')
        session.send(b'\x1a')
        session.send(b'\x13')
        session.expect_saved(document, text, 'unchanged source saved from preview', timeout=5)
        expect_preview(session, 'the accepted preview after live save')
        session.send(b'\x01\x03')
        session.expect(lambda: 'Copied Markdown preview text' in session.screen.text, 'semantic preview clipboard copy')
        session.send(b'\x0e\x16')
        session.expect(lambda: source_selected(session.screen.text) and 'flowchart' in session.screen.text,
                       'semantic clipboard pasted into a new source tab')
        copied = session.root / 'semantic.md'
        semantic = ('Preview smoke\n'
                    '\\int_0^{\\infty} e^{-x^2}\\,dx = \\frac{\\sqrt{\\pi}}{2}\n'
                    'flowchart LR\n A[Editor] --> B[Preview]\n')
        fill_snapshot_filename(session, 'semantic.md')
        session.expect_saved(copied, semantic, 'semantic copy retains raw TeX/Mermaid without boxes', timeout=5)
        session.send(b'\x17')
        session.expect(lambda: not any('semantic.md' in line for line in session.screen.lines[:2]),
                       'the clean clipboard copy tab has closed')
        if not preview_selected(session.screen.text):
            session.send(b'\x10')
        expect_preview(session, 'the original paired preview after closing the copy')
        session.resize(18, 45)
        session.expect(lambda: preview_selected(session.screen.text), 'resized preview')
        if 'Tab 2/2' not in session.screen.lines[-1] or 'Ctrl+P' not in session.screen.lines[-1]:
            raise AssertionError('Narrow preview hides its tab count or switch shortcut: ' + session.screen.lines[-1])
        session.expect(lambda: 'Preview' in session.screen.lines[1], 'active Preview caption survives the narrow width')
        session.snapshot('preview-resized')
        session.send(b'\x10')
        session.expect(lambda: source_selected(session.screen.text), 'source mode')
        session.finish()
    if document.read_text(encoding='utf-8') != text:
        raise AssertionError('Preview modified the source document')
    code_highlighting(args, output)
    preview_menu_pointer(args, output)
    window_dialog_pointer(args, output)
    preview_find_workflow(args, output)
    sample_sweep(args, output)
    scrollbar_controls(args, output)
    flowchart_scroll(args, output)
    paired_lifecycle(args, output)
    snapshot_save_as(args, output)
    print(f'PASS: Markdown preview PTY ({"native" if args.binary else "JVM"}): {output}', flush=True)


if __name__ == '__main__':
    main()
