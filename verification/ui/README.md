# Terminal UI regressions

Run `./gradlew :app:uiRegressionTest` on Linux with Python 3.10+ and Java 25.
This separate gate builds the JVM install layout and exercises the real
application through a POSIX pseudo-terminal. It is explicitly run by Linux CI;
ordinary `check` remains independent of PTY availability.
Native command-menu helpers traverse submenus with keyboard input so CLI
`--no-mouse` overrides remain testable; mouse-specific scenarios still click
actual visible items. Source-focus checks use reversible Shift navigation and
footer positions rather than requiring a visible terminal hardware cursor.
The default scenario set requires `git-lfs` on PATH; the runner checks this
before starting the matrix.
The native runner passes the same per-session heap limit and isolated home as
the JVM runner. In particular, memory admission tests rely on the requested
64 or 128 MiB limit. Individual scenarios can be selected as positional
arguments to `verification/ui/run.py`.

Shared control selectors check labels and selected values independently of caret
size. Operation results are verified through explicitly refreshed log snapshots
and native Git state; the Source footer may truncate diagnostics.

`./gradlew :app:uiHarnessTest` validates the screen parser, delayed field
observations and process cleanup. It does not start Java. The parser observes
text/cursor geometry, understands scroll regions and ANSI S/T scroll hints,
and rejects unsupported output. Its Unicode checks cover combining marks and
double-width cells; it is not intended to emulate every xterm feature or verify
terminal colors.

The scenarios protect the following user behavior:

| Scenario | Invariant |
|---|---|
| `git-submodules` | Dirty child refusal, staged gitlink Update, actual child HEAD and unchanged parent index, ordinary Open folder and retained parent buffer/Undo. |
| `git-lfs` | Real local LFS store: pointer versus missing object, Fetch then Pull exact content, Track/Untrack and retained staged pointers. Requires git-lfs on PATH. |
| `git-signing` | Native SSH signature/trust, reviewed local defaults, missing-key failure, explicit Unsigned override, signed annotated tag and termios restoration. Requires ssh-keygen. |
| `git-rebase-merges` | Reviewed parent links, moved-onto refusal, native two-parent graph and contents after preserving rebase. |
| `git-bisect-run` | No command before Run tests, Stop without marks and terminated descendant, known first bad commit, explicit original-branch Reset. |
| `git-changed-text` | Literal add/replace/remove hits, path/range and bounds, no results, shared expanded Diff, Source Undo and HEAD/refs/index/disk preservation. |
| `git-worktrees` | Native Create, lock refusal, index.lock refusal, Unlock, Move, Repair, Remove and read-only Prune preview; branches, objects and original files remain intact. |
| `git-patches` | Exact export bytes, all three import scopes, shared expandable Diff, stale input refusal and native index/working-file oracles. |
| `git-commit-series` | Reviewed range export, exact authors/dates/messages/trees on import, native AM conflicts, restart, ignored future-path refusal, Continue and Abort. |
| `git-ignore` | Literal nested rules through ordinary Undo/Redo/Save, exact BOM/CRLF, native check-ignore and metadata-path refusal. |
| `git-bisect` | Dirty Source Cancel, manual marks against a known faulty commit, native state and original-branch Reset; no automatic test command. |
| `git-history-actions` | Commit details, tree comparison, Blame for unsaved lines and history filters through keyboard menus. |
| `git-milestone-m2` | Switch → partial Stage → Commit → message-only Amend; native Git facts preserve the remaining working hunk. |
| `git-network` | M3: Clone → Save/Stage/Commit → Push + tag → second Clone → Fetch and FF-only Pull, dirty Cancel/Undo, tracking and Fetch time. |
| `git-merge` | Keyboard-only Merge review → two block decisions with Source Undo → exact saved Result → explicit stage → ordinary two-parent Commit; parallel/stacked layouts and terminal restoration. |
| `git-merge-external` | Reopen during a native Rebase, inspect its actual state without changing stages, cancel Abort with a dirty Result, then restore the recorded original branch and file. |
| `git-rewrite` | Keyboard Cherry-pick review/cancel/apply and Revert; exact parents, index and Source bytes, terminal restoration. |
| `git-interactive-rebase` | Reorder with Alt arrows, all five actions, shared multiline message, compact resize, exact native tree/parents/messages and explicit autosquash. |
| `git-replay-resume` | Real close/reopen during Rebase, Cherry-pick and Revert; shared conflict Result/Save/Stage and edited Continue messages with native Git facts. |
| `git-rebase-pull` | Ordinary Rebase and explicit Pull Rebase against a local remote, reviewed local series and unchanged server branch. |
| `git-reset` | Soft/Mixed/Hard verify HEAD, Index, working files and live Source/Undo; dirty Hard Cancel, compact resize and untracked preservation. |
| `git-reflog` | Load older entries, Find/View/Compare a lost object and restore it as a new branch while retaining HEAD, index, Source and termios. |
| `git-push-lease` | A displayed server OID remains pinned across Fetch and rejection; only explicit Refresh permits a newly reviewed update. |
| `git-milestone-m5` | Rebase → Reset → recover a branch from Reflog → leased Push, then a foreign server update and background Fetch preserve both writers on rejection. |
| `git-stash` | Keyboard-only Create with Index/Working tree/Untracked, ignored preservation, shared Parallel Diff/Find, Restore index, Drop Cancel and exact Drop; termios restoration. |
| `git-stash-branch` | Create branch from the reviewed stash base; exact saved index/working tree, unchanged original branch and selected entry removal. |
| `git-milestone-m4` | Real Merge conflict → shared Result/Save/Stage → two-parent Commit → Create Stash → external advance → conflicting Apply and drop retains the entry → shared resolution → one-parent Commit. |
| `git-network-auth` | Trusted local smart HTTPS, sequential masked prompts, rejected credentials and cancellation, no secrets in terminal logs. |
| `git-network-ssh` (optional) | Real OpenSSH with private ssh-agent, checked host key and encrypted-key askpass through a local SSH fixture. |
| `git-fragments` | Keyboard-only hunk Stage/Unstage, selected-line Stage in Parallel and working-file hunk restore verify exact Index/disk/HEAD with system Git and preserve Source |
| `git-versions` | A local version replaces dirty Source through File actions outside Git; one Undo restores the draft, a second reaches the prior savepoint, and disk bytes stay unchanged |
| `git-refs` | Keyboard-only F8 creates, renames and deletes exact local refs, requires an explicit Force choice, sets/clears upstream and creates tracking branches without Fetch; lightweight/annotated tags, graph decoration and tag details retain dirty Source, Undo, index bytes and HEAD |
| `git-switch` | Cancel retains dirty text and Undo. A controlled checkout pauses while an open path is temporarily absent. Switch reloads the published file with auto reload disabled and retains a draft only when the target branch actually removes the file. The scenario also checks the branch, file and index. |
| `session-history` | Opt-in opening/save versions work outside Git; current/previous and marked pairs reuse Unified/Parallel; snapshots do not add Undo steps, branch provenance differs from save order, repeated equal-content Saves keep separate IDs, missing predecessors are refused, snapshots disappear on restart/disable, coexist with real Git commits, and local-to-Git comparison preserves disk/index/HEAD |
| `palette-layouts` | View selects Single/Equal/Custom; Single switches bodies while retaining other headers, Equal shares height, Custom divider moves preserve the third body, and proportions plus Single selection survive resize, mode switches and restart without editing Source |
| `git-workspace` | A standalone document retains Source focus and a hidden dock; an explicit Git command reveals five contextual palettes without empty Files/Search; View controls every Diff; parallel Select All and mouse selection plus unified keyboard selection paste exact source bytes, preserving tabs/Unicode/symbols and index/HEAD |
| `git-files-diff` | Commit files expand independently in one tab; collapsing one retains the other's Diff, resize and historical versions keep selection, and dirty Source/Undo/disk/index/HEAD remain intact |
| `git-graph` | The narrow Git tree has independent local/remote All histories and annotated tags; one graph, global sorting, Enter/return preserve selection, moved refs require Refresh, monochrome/resizing remain readable, and dirty Source/index/HEAD stay intact |
| `file-history` | A standalone active file has its own History palette; renames retain earlier commits, the two Compare modes use unsaved Source or the actual previous version, moved HEAD requires Refresh, and buffer Undo/disk/index/HEAD remain independent |
| `search-interface` | The compact picker and wide direct mode buttons preserve semantics; regex errors, empty matches and no results are visible; full result locations and explained file filters work after resizing |
| `tool-palettes` | Files and Search stay open together; collapse preserves results; a held header drag reorders, divider drags resize immediately; the keyboard menu maximizes/restores; a fresh process restores saved layout |
| `reordering` | Default Files/Search, Notes/Search and tab titles require the same stationary 500 ms hold before movement; early movement stays cancelled after returning and waiting; held drag/drop preserves expansion, the active document and exact file bytes |
| `external-file-changes` | Clean automatic reload, dirty-file instructions, confirmed overwrite/cancel, F1 → U and manual preference across launches |
| `selected-text-move` | Opt-in stationary 500 ms multiline move, visible drop cursor, one Undo, immediate ordinary selection and persisted setting |
| `reading` | Rejected edits preserve manual horizontal/vertical viewing position; actual cursor navigation resumes following |
| `focus` | Opening Find ends document selection capture; a later drag cannot steal focus |
| `field` | Copy and a menu roundtrip preserve the long field's viewport in color and monochrome |
| `resize` | Wrapped text retains its textual anchor when terminal width/height change |
| `large-wrap` | A 2 MB document with 400,000 short lines survives wrapping and repeated resizes on a 192 MiB JVM heap |
| `tabs` | Save, Copy, and returning to a tab preserve its independent viewport |
| `folder-explorer` | A CLI directory opens the left tree; Ctrl+E and Right/Enter open its child file, Ctrl+B and narrow resize preserve the expanded tree, and Escape returns to editing before Save writes the exact expected bytes |
| `project-search` | The menu and Ctrl+Shift+F search closed files and live Source buffers, respect ignore rules, include hidden files, open the exact match, and preserve query/results across Folders and sidebar toggles; only an explicit Save changes the selected file |
| `notes` | A configured CLI vault adds Notes beside Files; decoded-title and dirty-body hits navigate to full Source coordinates; live Preview Save preserves BOM, CRLF and unknown YAML; the modified date has separate Undo; exclusive Create skips an occupied filename with equal initial dates; Focus files retains the original dirty Source and Notes at the same root |
| `search-views` | Files and Notes search an initially closed Markdown file beside a separate `keep.txt`; public Preview-only/Both preferences determine the opened tabs; the current result is painted in the document, Ctrl+P restores the exact Source selection and returns its highlight, and a hidden link destination reports the limitation without highlighting the visible label; all source bytes remain unchanged |
| `regex-search` | Strict/Wildcard/Regex use the common matcher; invalid regex leaves the document intact, and a zero-width anchor navigates to an empty line |
| `picker-navigation` | After moving to the parent with `..`, single clicks select, disclosure clicks and Left/Right expand or collapse, and a label double-click or Enter makes the directory the root without editing any files |
| `history` | Undo/Redo through the real keymap preserve Unicode text and grouping |
| `grapheme-edit-caret` | Typing after replacing part of a combining cluster or joining lines continues after the complete grapheme |
| `selection-autoscroll` | A stationary drag at either viewport edge keeps scrolling; release and opening Find stop the timer |
| `long-copy-name` | Saving a read-only file with a 255-byte name generates a fitting copy name, skips an occupied candidate and preserves both existing files |
| `navigation` | Ctrl+Home/End and Shift combinations move or select the correct Unicode range, which can be replaced and undone |
| `fragmented-keys` | Split ESC/CSI/SS3 arrows preserve document bytes and search focus across delayed delivery; standalone Escape still closes search |
| `quit-confirmation` | First Ctrl+Q asks; Esc cancels, Y saves, and N or another Ctrl+Q discards without writing; N works from Source and Preview |
| `gutter-idle` | Deferred change markers appear after rapid edits and clear after Undo without another input event |
| `paste` | Terminal paste keeps literal text and Unicode content in a separate Undo step |
| `settings` | CLI overrides apply to the current session while explicit menu changes preserve saved preferences and dotfile symlinks |
| `settings-conflict` | Ordinary menu changes persist; editing the app's own settings document and changing a menu preference retains the exact document bytes through Save and normal quit, with conflict feedback, for regular settings files and dotfile symlinks |
| `recovery` | After a forced crash, safe cancellation preserves drafts across normal exits and releases them for restoration by another instance while the first remains open |
| `recovery-format5` | A v0.13.0 draft is offered, postponed and restored without rewriting its files; later autosave uses format 8, Save preserves BOM/CRLF, and ambiguous old filenames require Save As |
| `recovery-memory` | Four valid 10 MiB drafts can be offered and postponed on a 64 MiB heap; failed restoration preserves every snapshot and the explicitly opened document |
| `linux-keys` | Linux console F1–F5 open their menus and Shift+Tab moves search focus backwards without inserting terminal sequence bytes into the document |
| `enhanced-text` | Shift-only CSI-u and modifyOtherKeys enter punctuation, Cyrillic and supplementary Unicode in the document and Find; command modifiers keep their shortcut behavior |
| `long-unicode-edit` | An accepted 11 MiB Unicode line supports editing, subsequent navigation, wildcard search and undo on a 192 MiB heap |
| `save-as-workspace` | Save As preserves a file owned by another tab, keeps the draft editable and accepts a different filename |
| `settings-memory` | Growth to a 2 GiB settings file produces a conflict on exit and defaults on the next launch, preserving the config on a 64 MiB heap |
| `syntax-memory` | Dense 1 MiB / 3 MiB CSV lines on a 64 MiB heap and a 10 MiB line on a 192 MiB heap edit/undo, navigate, resize and wrap; a 5 MiB single line is safely refused on a 64 MiB heap, retaining disk bytes and usable Undo |
| `unix-path-recovery` | A non-UTF-8 Unix filename opens through the picker, saves, and retains its identity through crash recovery beside a colliding display name |
| `literal-indentation` | Enter inside a Python multiline string, Java block comment or YAML block scalar copies whitespace without syntax-based indentation or list continuation; Undo restores the exact content |
| `field-memory` | A 2 MiB document can be copied into Find, Replace and Save As and navigated on a 128 MiB heap; cancelling the fields preserves the document bytes |
| `document-caption` | Long paths and filenames retain the extension and dirty marker in the header and tabs across resizes; the visible close button closes that tab |
| `save-name-suggestion` | An unnamed draft's proposed filename skips names reserved by other tabs, existing files and dangling symlinks |
| `replacement-memory` | A replacement expanding 500,000 matches to 32 MB is rejected on a 64 MiB heap; the editor remains usable, and Undo and Save preserve the original document |
| `paste-memory` | A 1 MiB multiline paste is rejected on a 32 MiB heap before replacing the selected draft; Save and Undo remain usable |
| `recovery-lock-cleanup` | Clean launches create no entry locks, and closing the last editor reclaims locks from a real background snapshot |
| `xdg-profile` | A configuration directory outside the home holds settings and recovery without touching the default profile |
| `cli-path-identity` | Ambiguous native argv filenames are rejected before startup; ASCII file URIs open and save the distinct raw-byte and literal `�` files |
| `terminal-diagnostics` | An unknown `TERM` containing OSC, line breaks and bidi controls produces a visible escaped JLine warning, then the editor starts and exits normally |
| `terminal-attributes` | At 9600 and 38400 baud, normal exit restores every measured termios field in default and `--no-alt-screen --no-mouse` modes; external SIGINT also exits normally, restores the terminal and retains the unsaved draft for recovery |
| `startup-dependencies` | Missing `tty` or `stty` causes a bounded startup error without ANSI output or changed termios, with colored and uncolored dumb-terminal fallbacks |
| `save-as-retarget` | A retargeted opening symlink still conflicts on Save; explicitly choosing its new target requires confirmation and saves only that file |
| `legacy-encoding` | An unencodable emoji keeps CP1251 bytes intact; safe cancellation and explicit UTF-8 Save As preserve CRLF, and format Undo/Redo retain the text and saved bytes |
| `document-format` | The footer opens Format; all seven output encodings save exact BOM/content bytes, Apply waits for Save, Undo restores mixed endings, Redo returns to the savepoint, and a fresh process explicitly decodes every format |
| `autoformat-indentation` | Edit uses the predominant Bash step, preserves repeated ninth-space alignment, corrects a ragged branch, protects heredoc/BOM/CRLF, Undo/Redo and no-op history; TSV is refused. The compact status opens the short indentation list ending at 8 spaces, one blank row above Source step; mouse selection keeps the layout stable, typed Source step and the chosen preset change only indentation through one Undo and explicit Save |
| `format-errors` | An unmappable emoji leaves the document and file unchanged with an actionable error; cancelling a changed format draft also works after shrinking the terminal |
| `format-reopen` | CP866 can be re-read in the existing tab; cancelling a dirty Reopen retains edits, explicit discard resets history, and a failed strict decoder retains the previous document |
| `field-edit-caret` | Deleting an emoji separator keeps subsequent input after the newly joined grapheme in Find and Save As |
| `field-memory-growth` | Dense Unicode field growth on a 128 MiB heap refuses a whole paste before exhaustion; editing and saving the document remain usable |
| `identical-replace-budget` | A single identical replacement exceeding its wildcard budget preserves the caret, selection and document |

For an already built install layout, select scenarios directly:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" focus resize
```

To reproduce palette and tab reordering without changing Settings:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" reordering
```

The script opens two separate Sources, then repeats the gesture in ordinary
Files and an automatically configured Notes vault. First it sends press, early
movement and return in one input write, waits over 500 ms and proves that a
later move cannot reorder. A new press is positively acknowledged, held in the
same cell for 650 ms, then moved and released at the other title. Captures show
the insertion marker and final order; the manifest records the timing, exits
and unchanged file hashes. No reorder preference is written. Per-instance
`reorderable=false` behavior is covered by the widget tests.

Git status has an end-to-end scenario:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-status
```

It creates a private real repository, distinguishes index, disk and an unsaved
buffer, focuses Git Changes with Alt+G, proves Git input cannot edit the
document, and verifies refresh after Save and external staging. It also checks
escaped filename labels, repository discovery from the document after closing its folder, and an explicit missing-Git state.
Git 2.31+ must be available to create the fixture; each editor still uses its
isolated home. Backend tests cover worktrees, unborn/detached HEAD, conflicts,
submodules, cancellation and output/time limits.

`git-diff` exercises the complete palette → staged Diff → dirty Source →
Save → unstaged Diff workflow in a real terminal. It checks independent
projection input/Find, the exact saved buffer after navigation, mapped line
coordinates, stale-input refusal and closing Diff without closing Source:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-diff
```

`git-branches` exercises Alt+K → filtered branch → tips/merge-base file lists →
the shared Diff, Find and Back. It verifies that current-only files disappear in
merge-base mode, index/HEAD remain unchanged, the dirty Source saves exactly,
a moved ref refuses stale opening, Refresh rebuilds the catalog and Alt+G
returns to status:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-branches
```

`git-history` creates 104 real commits and exercises Alt+L, page loading,
Find in loaded commits, inline commit-file Diffs, current/before historical
file tabs, resize, stale HEAD refusal and Refresh. It verifies unchanged
index/HEAD during browsing, the exact dirty Source after Save and history of a
selected branch:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-history
```

`git-files-diff` opens two changed files inside a single commit view, collapses
and reopens one while retaining the other, resizes, opens a historical version
from an inline row, and checks the exact Source Undo plus unchanged Git inputs.
Cell-level integration tests cover addition/deletion colors, changed-row
backgrounds and monochrome; model tests cover bounded caches, late replies,
viewport anchors and obsolete mouse placements.
The global View layout choice also exercises aligned parallel columns, multiple expanded
files, narrow-view fallback and retained mode. `git-diff` reveals the new-side
line from Parallel into dirty Source; model/integration tests cover both-side
coordinates, Unicode cells, fixed gutters, horizontal scrolling and Find.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-files-diff
```

`git-tree` exercises saved index/disk pairs, real conflicts, deleted/renamed
ancestor summaries and untracked paths in Files. It opens a file by its badge,
checks selection after external staging/Refresh, separates a dirty buffer from
disk, verifies Save/Undo/Redo and unchanged Git inputs, and clears marks on root
close. Unit/integration tests also cover native byte names, nested/symlink roots,
monochrome, incomplete/error results, bounds and fixed size/date columns:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-tree
```

`git-menu` checks the dedicated F8 menu outside and inside a repository, explicit
discovery after `git init`, revocation on folder close, and menu/file-dialog
overlays over Git status and the focused branch filter. It verifies retained
query, Source, index and HEAD. The ordinary-folder fixture lives outside the
checkout so an enclosing repository cannot enable the menu accidentally.

`git-actions` uses F8 and keyboard navigation with mouse input disabled. It
checks captured file/branch/commit captions, compact submenus, the saved staged
Diff, rejection after an external edit with the same status, retained Source/Undo
and unchanged index/HEAD. Integration tests additionally cover index and HEAD
changes, a moved branch ref, replacement of the working root, and file history
from another repository.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-actions
```

`git-stage` exercises **Stage saved version** through F8 with mouse input disabled,
including a compact nested menu. Independent Git commands verify the selected
saved bytes in the index, unchanged HEAD and unrelated staged data. The scenario
also verifies dirty Source and Undo, refusal after a same-status external change,
and preservation of an occupied index.lock.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-stage
```

`git-operation` runs a controlled required clean filter with a large stderr and
a filesystem barrier. Without mouse input it checks persistent progress, editing
Source during the process, Find in the bounded Operation details snapshot,
compact Stop, explicit refresh, a normal Git refusal, a subsequent successful
Stage and retained Undo. Independent Git verifies index bytes, HEAD and working
files.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-operation
```

`git-foundation` checks **Settings → Git** with compact nested radio choices,
persistence and restoration, shared Find in **Capabilities**, and a visible
manual Refresh/capability failure when Git is absent from PATH. Source, Undo,
HEAD, index and disk bytes are preserved.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-foundation
```

Unsupported settings also have a focused JVM/native gate:

```sh
python3 -B verification/ui/unsupported_settings.py --java "$JAVA_HOME/bin/java"
python3 -B verification/ui/unsupported_settings.py --binary /absolute/path/to/tuink
```

It uses private homes to exercise Fix, Delete, default Later, temporary Preview
preferences, CLI overrides, external-change conflicts, whole-file defaults and
settings-before-recovery ordering. It verifies settings and document bytes and
keeps queued recovery copies through Ctrl+Q. `--output-root` selects its logs;
neither invocation uses the user's settings or desktop clipboard.

`search-views` additionally replays a forced full repaint through the existing
screen geometry oracle with a small SGR background observer. Its color evidence
must come from document cells to the right of the sidebar, so the query or a
result snippet cannot acknowledge Preview highlighting. Focused harness tests
cover fragmented SGR, inherited colors, resets, overwrites and scrolls. This
scenario checks Cyan's current-match color; it does not turn the general text
oracle into a complete terminal color emulator.

`--classpath` accepts installed JVM JARs, defaulting to
`apps/tuink/launcher/build/install/tuink/lib/*`; `--output-root` selects the log directory.
There is no hard-coded SDK or temporary path. Each run creates isolated homes,
settings, fixtures, raw output logs, final screen snapshots, and a JSON result
under `build/ui-regression/run-*`. The classpath is hashed before and after the
run to reject concurrent rebuilds. Do not rebuild the distribution while a gate
is running. Every process has a bounded startup, scenario, and exit deadline,
and cleanup reaps it on both success and failure. Successful scenarios require
a normal Ctrl+Q exit; the first recovery process instead checks its expected
SIGKILL termination after confirming the unsaved draft reached recovery storage.

The terminal-attributes scenario measures the real PTY settings before child
execution, retains a slave descriptor until after the child exits, and compares
all flags, control characters and input/output speeds. It writes the measured
values to `terminal-attributes.json` in each case directory. The test does not
substitute assumed terminal defaults or ignore baud bits.
One case supplies `-Dorg.jline.terminal.provider=jni` to verify that a JVM
property cannot bypass the application's Linux provider choice and lose baud settings.
The startup-dependencies scenario supplies an isolated child-only `PATH` with
one required command omitted, sets `COLORTERM=truecolor`, and tests both values
of `org.jline.terminal.dumb.color`. It retains the PTY through the failed startup
and requires an error exit within five seconds.

When adding a regression, assert an externally visible invariant and file bytes
where relevant. Add parser self-tests before relying on new escape sequences.
Wait for a field's labelled row and expected visible content before taking its
coordinates or checking a newly entered value. Text elsewhere on the screen can
belong to the document or an earlier control. Keep intentional timing intervals
in fragmented-key and stability checks tied to the behavior those scenarios test.

Fixtures run under a fresh `/tmp/tuink-ui-*` directory so ordinary files do not
inherit the checkout's Git context. Screenshots, terminal logs and manifests are
copied to `--output-root` (by default `build/ui-regression/run-*`). The result
records the retained fixture directory for inspecting published bytes.

`palette-scrollbars` exercises overflow dragging outside and release, Escape and
resize for all seven palettes in a combined Git/Notes workspace. It checks that
file bytes, Git index and HEAD remain unchanged. `history-views` switches the
three local branch views and both comparison modes through the shared dropdowns,
then compares a Latest item with its real, filtered-out predecessor.

M1's whole-file preparation and ordinary Commit scenarios:

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-workflow git-workflow-compact git-batch
```

`git-workflow` uses an isolated real repository and HOME. It checks Repository
Identity cancellation/Apply, edit → Save → Diff → Stage → first Commit, staged
Diff and restored session drafts, partial-file Unstage through Space, explicit
dirty choices, a rejecting hook, stale composition/Refresh and Save and stage
through the ordinary overwrite approval. Git independently checks commit OIDs,
author, messages, index bytes and preserved working files; Source Undo/Redo is
also exercised. A dirty tracked document with clean saved bytes still offers
Save and stage. `git-workflow-compact` repeats the keyboard-only path with Mono,
38-column menus and dialogs, resize, and explicit Global Identity while preserving
the local config. Each scenario writes a manifest alongside its terminal log and
text snapshots. Native smoke reuses these scenarios through Session's
`native_executable` adapter.

`git-batch` stages three saved files with a dirty Source open, searches the per-file
receipt in Operation details, and unstages them all. It checks the exact index,
unchanged HEAD/disk and retained Undo with keyboard input only.

The network scenarios use isolated repositories and HOME directories. They never
contact the owner's remotes. HTTPS uses a fixture CA verified by Git, with test
credentials supplied through the same masked UI as normal requests. Their measured
PTY termios state must be restored after normal exit.

```sh
python3 -B verification/ui/run.py --java "$JAVA_HOME/bin/java" git-network git-network-auth
python3 -B verification/ui/run.py --binary build/native-dist/glibc/tuink git-network git-network-auth
```

The optional SSH fixture needs Paramiko in the Python environment (the application
has no Paramiko dependency). For example, install it into an isolated virtualenv,
then use that interpreter for `git-network-ssh`. The client side is the installed
OpenSSH executable and a private ssh-agent; host verification stays enabled. SSH
is available by explicit scenario name and is excluded from the default suite.
Use `--binary` with this scenario to check the same path in the native image.

The four `git-rewrite`, `git-interactive-rebase`, `git-rebase-pull` and `git-replay-resume`
scenarios use isolated real repositories, assert native parents/trees/messages and
restore termios. Use `--binary build/native-dist/glibc/tuink` to check the native editor
helpers and actual restart during a pending operation.
