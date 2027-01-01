# TUInk

English | [Русский](README_RU.md)

> **A familiar text editor that lives in your terminal.**

TUInk is a non-modal editor for people who want to stay in the terminal
without giving up familiar controls. Open a file and start typing: use ordinary
keyboard shortcuts, the mouse, menus, tabs, search and replace, syntax
highlighting, a tree-based file picker, and a folder explorer beside the document
without learning an editor command language.

## TUInk in action

### Tabs and Markdown preview

![README, Markdown Source and Preview](docs/assets/tuink-tabs.gif)

### Project explorer and search

![Project explorer and project search](docs/assets/tuink-menus.gif)

## Why TUInk?

- **Start editing immediately.** TUInk is non-modal and uses conventional
  shortcuts for opening, saving, searching, copying, undoing, and redoing.
- **Use keyboard and mouse together.** Click, drag, Shift+Click, menus,
  scrollbars, and keyboard navigation work side by side.
- **Work with real-world Unicode.** Cursor movement and selection respect
  extended grapheme clusters, including emoji, combining characters, and wide
  CJK text.
- **Find and navigate quickly.** Work in multiple tabs, browse a folder beside the document,
  search across every tab or the working folder, and replace matches in the active tab. Case,
  whole-word options and Strict/Wildcard/Regex modes help narrow the result.
- **Edit code comfortably.** TUInk provides syntax highlighting, line and word
  wrapping, auto-indent, autopairs, automatic lists, visible whitespace,
  rainbow brackets, and line-comment toggling.
- **See what changed.** Gutter markers show unsaved edits in color and saved
  Git changes in gray.
- **Read Markdown in paired tabs.** `Ctrl+P` opens or selects Preview immediately
  to the right of Source. Read framed tables, Mermaid flowcharts and sequences,
  and two-dimensional TeX formulas as terminal text.
- **Organize Markdown notes.** The Notes menu turns a folder into a vault with
  hierarchical tags, favorites, Trash and title/body search. Properties use
  ordinary Source edits, Undo and Save. See the [Notes guide](docs/notes-en.md).
- **Protect unfinished work.** Recovery snapshots and file-aware saves retain
  detected encoding, BOM, line endings, and supported filesystem metadata.
- **Choose how to run it.** Use Java 25, a native Linux archive, or a Debian
  package.

## Try it

Start in an interactive terminal with Java 25 on `PATH` or in `JAVA_HOME`.
On Linux, `tty` and `stty` must also be on `PATH` (both come with `coreutils`).
From the root of a Git checkout, build the local launchers and open this README.

```bash
./gradlew :app:installDist
./apps/tuink/launcher/build/install/tuink/bin/tuink README.md
```

The first command builds into the project directory. Repeat it after changing
the sources. Running the launcher directly gives the editor access to your
terminal. Press `Ctrl+Q` to quit.

For an installed copy, use `tuink` with the same arguments. A directory opens
the explorer, a file opens a tab and a missing path starts a new document.

```bash
tuink .
tuink "my notes.txt"
tuink -- --notes.md
```

Everything after `--` is a filename, including names matching CLI options.
For a source archive without `.git`, add `-PdocumentationRef=<revision>`
to the build command. Use the exact release tag or full commit hash as
[the documentation revision](docs/building.md#jvm-development-build).
See the [setup guide in Russian](docs/setup-ru.md) for toolchains and transfers.
The JVM ZIP requires Java 25 or newer. Both JVM and native Linux distributions
preserve access ACLs via libc without a separate libacl installation.

Run `./gradlew buildHelp` for the complete local build command reference.

## Highlights

### Familiar editing

- multiple tabs with mouse and keyboard navigation;
- system clipboard integration, with a shared application clipboard as fallback;
- selection by keyboard, mouse drag, or Shift+Click;
- undo and redo;
- search across all tabs, with replacement in the active tab;
- menus, buttons, dialogs, text fields, trees, and scrollbars;
- configurable Cyan, Blue, and **Monochrome** themes.

**Monochrome** is a grayscale theme for both the editor and Markdown Preview. It keeps
syntax styles, bold text and underlining, with explicit neutral foregrounds
and a dark neutral document surface. Preview code blocks retain a full-width
dark-gray background. Bracket depths use gray tones; unmatched brackets use
an inverted neutral foreground/background. Syntax and Markdown Source code
highlighting remain configurable in this theme. Indexed/RGB terminals provide gray
gradations; ANSI-16 terminals use neutral fallbacks.
The theme uses `ui.theme=monochrome` in settings and `--theme=monochrome` on the CLI.

Window controls, Markdown Preview roles and syntax tokens have independent
immutable palettes. Source and code inside Preview use the same syntax palette.
Changing themes updates visual styles while retaining document text, lexical
analysis and Markdown layout. Menus, selections, search matches, notifications
and change markers also use neutral styles in the monochrome theme.

### Terminal-native behavior

- mouse input can be enabled or disabled;
- alternate-screen and monochrome modes are available;
- terminal state is restored after normal exit and handled failures;
- content is clipped safely when the terminal becomes very small;
- the native build works without a JVM on the target machine.

### Text and code

- grapheme-aware cursor movement, deletion, selection, wrapping, and hit
  testing;
- syntax highlighting for common programming, markup, data, and configuration
  formats;
- bracket matching, rainbow brackets, and visible whitespace;
- switchable line/word wrapping, auto-indent, autopairs, and automatic lists;
- line gutter markers for additions (`+`), deletions (`-`) and changes (`~`).

Document-local navigation supports Python declarations with Unicode names,
Shell functions with braced or subshell bodies, and Markdown headings and literal
links. Definition lookup retains complete names, including Shell names with dashes.
Python lookup compares NFKC-normalized names while keeping their original spelling in the symbol list.

In a Git file, colored gutter markers show edits since the last save, and gray
markers show saved text changes relative to `HEAD`. An unsaved change takes
priority on the same line. Gray markers remain after staging and reopening the
file, and disappear when the saved text matches `HEAD`. Gray Git markers use
the same Histogram text alignment as Git Diff. They show replacements as
`~` and disappear if the precise comparison exceeds its work limit. Renamed
files use their original path in `HEAD`. New saved files listed by Git use the
empty tree as their baseline. For other files, gray markers show changes since
opening. **View → Text appearance → Gutter diff** controls the comparison
method for editor changes and can disable the markers. Reading a committed
version uses the Git Diff input limit.

Extremely long combining sequences are displayed as replacement glyphs while
the original text remains available for editing, copying, and saving.

Markdown list continuation and termination respect indented code blocks and
code fences, including fences nested in list items.
List markers accept spaces or tabs; continuation preserves their padding and
resets task checkboxes for `-`, `*`, `+`, and numbered lists.

For heavily changed buffers, markers for edits since the last save or opening
can use a broader changed range to keep editing responsive.
Choose **Exact gutter** in the **Gutter diff** menu to calculate these markers
with Histogram on a background worker after a 250 ms pause in editing. If the
comparison reaches its work limit, that layer omits the approximate marks.

**View → Text appearance → Visible tabs/spaces** offers separate markers
for tabs and spaces, a simplified vertical bar per tab or structural indentation
step, and Off. Alignment spaces and protected literal data do not add structural
guides where the language analysis can distinguish them.
These choices cover indentation and trailing whitespace. **TAB** in the
Source status bar shows the detected indentation style. Click it to open the
indentation field in **Document format**.
For example, **TAB:4Sp** means a detected four-space step; **?Sp** means spaces
with an unknown step, **Tabs** means tabs, and **Mix** means mixed indentation.

**View → Text appearance → UI symbols** selects Unicode or ASCII decorations.
Use `--ascii` to start a session with ASCII decorations. Tree rows use small
disclosure marks and palette headers and controls use large arrows. The
ASCII profile also covers Markdown table borders, diagrams and common math
symbols. Source text and names retain their original characters.

Encoding, line endings and indentation each default to **Keep existing**.
In **Document format**, choose **Tabs**, **2 spaces**, **4 spaces** or **8 spaces**.
The **Source step** input sits one blank row below the compact indentation list.
Its empty value shows the detected
step, such as **4 (auto)**, or **Unknown**; enter a number to override detection.
Structural conversion and autoformat correct misplaced prefixes. Extra alignment
is preserved when a token or a group of peer lines supports it. Literal data stays protected.
Multiline Shell command substitutions outside a recognized heredoc are refused
before changing indentation; single-line substitutions remain supported.
Plain text supports column-preserving Tabs/Spaces conversion without assuming blocks.
Python uses semantic tab stops of eight columns independently of the display width.
YAML and Markdown conversions require complete bounded structure analysis and
validate the full candidate before applying it. A 2,000,000-unit document,
65,536-unit line, 100,000-line/node or 96-level analysis limit gives a safe refusal.
Markdown checks a conservative node estimate before allocating its syntax tree.
YAML preserves collection relationships, tags, aliases and scalar values; Markdown
preserves block nesting, link targets and literal content. Protected text still
advances syntax state through closing quotes, comments and brackets.
Python f-string replacement fields retain nested string and format-spec boundaries.
Interpolation grammars without a boundary parser (Kotlin/Groovy `${...}`, Dart
`${...}` and C# interpolated strings) give an explicit refusal before conversion.

Document format leaves one blank row between its fields and the current-format
description. Modal dialogs place their primary action and Cancel/Close at the
right end of the lower frame border, with secondary actions on the left. Narrow
windows wrap secondary actions first. Errors stay in the dialog or panel that
owns the operation; without a visible owner they use an editor notification.
Closing a dialog does not repeat an error already shown there.

**Edit → Autoformat indentation** uses the file's predominant indentation style
and step. It runs in the background, supports cancellation with Esc, and adds one
Undo step. Save writes the result to disk. Unsupported or ambiguous contexts give
a reason before applying any changes. See the [indentation model and format
policies](docs/indentation-model-plan.md) for supported operations and limits.
Braced control bodies retain their owning header across multiline conditions.
Shell keywords are recognized as complete words in command position, including
continued commands and separate `then`/`do` lines. C-style switch labels support
explicit braced bodies and Java arrow arms. Property names and ordinary calls
use the current language's grammar. Before applying autoformat, the editor
checks that block depths and owners still match the captured source.

### Markdown preview

Use `Ctrl+P` or **View → Markdown → Preview** to create or select the linked
Preview tab immediately to the right of Source. Both participate in normal tab
navigation; the selected tab fills the document area. Each `Ctrl+P` transfers the
current caret through the accepted Markdown source map in either direction.
**Replace tab on Ctrl+P**, available in **Settings → Markdown** and **Notes → Markdown opening**,
switches the current slot between Source and Preview instead of adding a tab.
It retains the document, edits, Undo and each view's position. When a linked
Preview remains after its Source tab closes, the document remains live there.
A snapshot-only Preview opened without a live editor reads the linked file when
returning to Source. An unsaved frozen Preview or one with external Undo/Redo history stays in
its own tab; Source opens independently so that retained text and history remain
available. An ordinary unchanged snapshot rejoins the Source/Preview pair.
Empty or unfinished previews open Source without moving its
cursor.

Preview is available for Markdown filenames (`.md`, `.markdown`, `.mdown`,
`.mkd` and `.mkdn`, case-insensitively). Save an unnamed draft with a Markdown
filename before opening Preview.

Two independent **Settings → Markdown** options control future Markdown file opens:
**Open both tabs** creates the adjacent pair; **Open in Preview**
selects Preview. With only the second enabled, Preview opens on its own and
`Ctrl+P` reads the file into a fresh Source tab on the left. Both options default
to off and leave existing documents and recovery drafts intact.

Live Preview follows the current source buffer, including unsaved edits, with
its own position, selection and search. Tables and wide diagrams scroll
horizontally; math and Mermaid use Unicode cells without terminal image
protocols. `Ctrl+F` searches preview text, `Ctrl+A` selects all, and `Ctrl+C`
copies the selection or the whole preview. **Edit → Copy special** also provides **Block source** and **Table as TSV**. Esc leaves Find or cancels a dialog while
keeping Preview selected.

While Source follows a log, linked Preview renders the last fully prepared
Markdown document. `Ctrl+P` switches between the two existing tabs, keeping
each position independent. Open Preview before enabling Log to use this pair.
`Preview (updating)` means new data is still being processed.
Copy uses the displayed text. After rotation Preview waits for the new version.
If the log exceeds the editing limit, a complete preview is unavailable.
Closing Source while keeping Preview verifies the log in the background.
If the file disappeared, Preview keeps the last complete text as an unsaved
draft. If the latest observed data is incomplete, Source stays open.
If the writer stopped midway through a character, retry closing Source or
saving from Preview once the remaining bytes arrive.
Pressing a key during verification cancels the pending close and keeps Source
in Log mode. The same applies to Save and Save As from Preview.

**Settings → Markdown → Copy as displayed** makes ordinary Preview copy use rendered
characters: formula layouts, diagram lines and arrows, table frames and quote
markers. It is off by default and remembered between launches. `Ctrl+C` and
optional right-click copy share this policy; explicit **Block source** and
**Table as TSV** keep their formats. Source tabs and text fields keep
their normal copy behavior.

Displayed copy includes selected content outside the visible viewport. It
preserves hard line breaks, code rows and the spaces needed to align multiline
formulas and diagrams. Automatic wrapping of ordinary paragraphs is joined
back into logical lines so pasted text can wrap to its destination's width.
Copy uses the accepted Markdown layout and contains plain text without terminal
escape sequences or interface chrome.
Control characters and unsupported grapheme clusters use the same visible
replacements as the screen.

Preview uses the same mouse scrollbars as Source, including both thumb drags
and track clicks. Its mode, position, search summary and `Ctrl+P` hint
appear in the bottom status row. Only an active Find input uses a separate row.

`Ctrl+W` closes the selected presentation. While another linked Source or Preview
remains open, edits and Undo stay with the document and there is no save prompt.
Closing the last presentation uses the usual Save / Discard / Cancel decision.
An unchanged standalone snapshot has no dirty prompt. Undo of a later external Update can leave
unsaved frozen text; that draft participates in close/quit confirmation and recovery.
Preview layout and its session history are not restored at startup. During publication the snapshot
stays open while TUInk waits for the result; an unconfirmed outcome keeps the app
and snapshot open for verification.

Save and Save As remain available in Preview. A live Preview saves the
latest shared buffer even when it is the only remaining view. When Source is
following a log, either command first leaves Log mode and verifies the latest
complete text. If preparation fails, nothing is saved. Snapshot-only
previews save the captured raw Markdown
and its encoding, BOM and line endings through the ordinary version and
publication checks. Confirmed Save As updates the linked filename and reopen
target without opening an editor. An unavailable resource reports a save error;
explicit Save As can export the retained snapshot. Reopening reads disk contents,
using the decoder of the last read or confirmed save. Unsaved output-format
changes do not change that decoder. Snapshot reopening does not restore a retired
editing buffer or its history. Background results are applied only to their matching
presentation and generation.

Two English demonstration documents are included in `apps/tuink/samples/`:

- `demo_markdown_preview.md` covers formulas, diagrams, code highlighting and quotes.
- `demo_mermaid_complex.md` covers 18 supported diagrams and two expected diagnostics.

Open either document and press `Ctrl+P`. For example, from the repository root:

```bash
./gradlew :app:installDist
./apps/tuink/launcher/build/install/tuink/bin/tuink apps/tuink/samples/demo_markdown_preview.md
```

JVM and native archives include the same documents under `samples/`; Debian
packages install them under `/usr/share/doc/tuink/examples/`.

See the [Markdown preview guide](docs/markdown-preview-en.md) for controls,
supported Mermaid/TeX subsets, snapshot behavior and resource limits.

### Project search

Use **Edit → Find in project...** or a distinct `Ctrl+Shift+F` to search the working
folder, including files without open tabs. The sidebar's **Files / Search**
[tool palettes](docs/tool-palettes.md) can stay open together and retain independent state.
`Ctrl+E` expands Files; `Ctrl+B` hides or restores the whole dock. In Explorer, **Find in this folder** limits the
search to the selected directory.

Search reads unsaved Source buffers in preference to their files on disk.
Results arrive in file groups with emphasized names and highlighted source fragments. Enter or
double-click opens a match with a checked selection. Editing a captured buffer
marks results outdated; Refresh updates them. Collapsing palettes or hiding the sidebar
keeps the search running; Stop cancels it.

Filters provide include/exclude masks, nested `.gitignore`, hidden files and
encoding. **Settings → Search...** edits defaults and limits. Search
uses the same Strict/Wildcard/Regex matcher and independent whole-word option as local Find; skipped files and
limited results are explicit. See the [project search guide](docs/project-search.md).

The global mode selector shows explanations and becomes three direct buttons in
a wide palette. **Include files / Exclude files** display mask examples and the
Filters header counts active restrictions. One action changes between
**Search / Stop / Refresh**. Error, pending, empty and outdated states have
separate messages; selecting a result shows its full path and exact position in
the window status. Match highlighting and zero-width markers also work without color.

### Text display options

**View** has nested **Matching bracket**, **Auto highlight selection**,
**Highlight cursor column**, **Highlight current line number**, and **Show line
numbers** menus. Each contains independent Editor, Markdown and Diff checkboxes,
saved between launches. Editor enables all five except the column by default;
Markdown disables all five; Diff enables its column, line numbers and current
line-number highlight. Disable the highlight before hiding numbers; enable
numbers before enabling their highlight. Unavailable choices are gray.

The text caret inverts only its own cell. Selected text keeps the editor's accent
colors, while the bracket partner and search matches use bright highlighting.
Column emphasis preserves the containing text background; Parallel Diff applies
it at the same visual column on both sides. Markdown numbers refer to source
lines; display continuations do not introduce new numbers.

Double-click a word in Source, Markdown Preview, Diff or an input field to select
it. Drag from the second press to extend the selection by whole words in either
direction. Markdown copies its semantic text and keeps formulas atomic; Diff
copies only the chosen version's text, excluding gutters. Double-clicking a
navigation entry still opens or expands that entry.

### Git status, branches and history

The **Git** menu (`F8`) and Git palettes become available after background
repository detection for the opened folder or active saved file's directory,
including directories nested inside a repository. Opening a folder separately
is unnecessary. **Git Changes**, **Git Branches & Tags**, and **History** have
independent headers and state. They coexist with Files, File Search, Notes and
Note Search when the directory contains both a repository and a Notes vault.
Git Changes retains its selected group header when a status refresh moves rows.
Discovery keeps document focus and the saved dock visibility. With a working
folder, Git and Notes remain attached to that folder when external documents
are selected; without one they follow the active file. Closing a folder hides
the dock but keeps
Git available if the active document still belongs to a repository.

**Git → Actions for selection** captures the selected file,
branch or commit before the menu takes input. The submenu shows its target
and repository, and opens the existing Diff, commit changes or branch comparison.
It also works from Files, Source and the active file's History; file History
uses its own repository even with another working folder open. Changed targets
and saved inputs revoke old actions and require reopening after refresh.
Saved-file inputs are prepared and revalidated on a worker, including a branch
switch to the same commit. A Diff already on screen retains its original inputs.
All actions are reachable with F8 and keyboard navigation, including compact
submenus; right-click support is unnecessary.

**Git → Branch and tag actions** requires Git 2.36+ and operates on the
selected branch, tag or
commit; from Source it uses the current HEAD. Create a branch at that exact
commit, optionally switch after creation, rename an unoccupied local branch,
or delete one merged into HEAD. Unmerged deletion requires the separate
**Force delete local branch** choice. Checked-out branches must first be
released by their worktree. Remote-tracking refs support creating a local
tracking branch; local branches support Set/Clear upstream. These actions use
the locally known refs without an implicit Fetch or server deletion.

**Git → Remote** provides Fetch, Fetch all, ordinary Push, selected Push tags,
explicit Delete remote branch/tag, **Pull (Fast-forward only)** and **Pull (Merge)**. Review shows
remote/direction, exact before/after object IDs, commits and affected files before
an action runs. Push sends committed objects; staged and unsaved text stay local.
Pull uses the explicitly selected strategy, offers the shared Save/Save copy/Cancel decision for
affected dirty documents, and refreshes open Source, Preview and Notes after success.
It never chooses Merge, Rebase or autostash implicitly.

**Git → Merge & conflicts** starts a Merge from a reviewed ref/commit and opens
the repository's unresolved paths. Text conflicts show read-only Current/Incoming
inputs above the ordinary editable Source Result; Base opens separately with
Find/Copy. Side by side, Stacked and Auto layouts work with narrow terminals.
Use current/incoming/both applies one block through the ordinary editor Undo.
Save Result writes the file; **Mark saved Result resolved** explicitly stages
those saved bytes. Binary, missing-side and other file conflicts offer explicit
current/incoming/delete decisions. A changed conflict requires a fresh review.

**Git → Current operation** reads actual Git metadata, including operations
started outside TUInk. Inspect, Continue/Skip/Abort are available for the recorded
operation; an unresolved Stash application has no invented continuation command.
A true Merge stops before Commit and finishes through the ordinary Commit form
with its recorded parents. Abort and file replacement use Save/Save copy/Cancel
for affected unsaved documents. Cherry-pick, Revert and Rebase use the same operation and conflict owners.

**Git → Replay history** provides Cherry-pick, Revert, ordinary Rebase and
Interactive rebase. A merge source needs an explicit mainline parent. Rebase
shows upstream/onto and the exact execution series; merge flattening requires
an explicit choice. The interactive dialog uses Pick/Reword/Squash/Fixup/Drop,
Move up/down (Alt+↑/↓), multiline messages and explicit Autosquash. Review
pins the source commits, refs, index and saved files before Start. Current
operation Continue edits the pending message and reuses the common conflict
Result. Native operations and prepared Reword/Squash input survive an application
restart. Pull (Rebase) first fetches and reviews the local replay series.

**Git → Recover history → Reflog...** opens a captured ref/HEAD history with
native event times and immutable commit OIDs. Enter views a commit; selection
actions compare it to HEAD or create a branch at that object. Load older entries
at the end of the list expands the bounded snapshot by 200 entries, up to 5000.
Find and Copy use the common readonly text surface.

**Reset HEAD...** reviews the exact target and offers Soft (HEAD), Mixed
(HEAD and Index), or Hard (HEAD, Index and saved working files). Unsaved Source
uses the shared Save / Save copy / Cancel decision for Hard. Untracked or ignored
paths that would obstruct checkout are refused, including directory contents;
other untracked files remain. This check covers the complete physical index/tree,
including paths hidden by `assume-unchanged` or `skip-worktree`; hidden saved bytes
and index-flag changes participate in Review validation. Changed refs, index or saved inputs require a new
Review. Reset during an active operation and unsupported nested-repository or
directory/symlink transitions are refused before writing.

**Git → Remote → Push with lease...** is a separate advanced action. Review
captures the exact server ref and OID directly from the server; background Fetch
and a rejected attempt keep that expectation. Explicit Refresh prepares a new
review. Git receives the fully specified `--force-with-lease=ref:OID`; ordinary
Push remains non-force. The preview includes outgoing commits and server commits
removed from the selected branch.

**Git → Worktrees → List / Open...** shows the native path, branch, full HEAD,
lock reason and missing/prunable state in the main text area. Enter opens the
selected folder through the ordinary Files/Notes workspace. The submenu and F8
selection actions offer Create, Move, Lock/Unlock, Remove, Repair and Prune
preview. Move/Remove require a clean inactive linked worktree, including ignored
and untracked files; open Source/Preview bindings and active Git locks are refused.
Remove keeps the branch and shared objects. Prune shows missing unlocked records
before confirmation; Repair takes the actual relocated linked folder.

**Git → Patches** exports exact native patch bytes or a linear commit mailbox.
Import chooses Working tree, Index or Both, then Review checks applicability and
pins the input. Preview Diff uses the existing expandable Unified/Parallel view
with Find and source-text Copy; F8 applies or exports that reviewed plan. For
export, Working tree compares Index to saved files, Index compares HEAD to Index,
and Both compares HEAD to saved files. Unsaved editor text is kept separate. Export
creates a new file without replacing an existing destination. Commit series keep
authors, dates, messages and order; conflicts, Continue/Skip/Abort and reopening
use Current operation and the shared Result editor. Remaining messages and their
destinations are checked again before continuation, including ignored paths.

**Git → Add to .gitignore...** reviews a literal escaped path and the chosen
ancestor rules file. Edit document inserts the rule into the ordinary Source as
one Undo step; Save remains explicit. An already open dirty rules document keeps
its edits and file format. Ignoring a tracked path does not untrack it.

**Git → Bisect** offers manual Start with good/bad revisions, Status, Good, Bad,
Skip and Reset. Review shows the current candidate and return point; saved tracked
changes must be committed or stashed, while unsaved documents use the common
Save / Save copy / Cancel decision. Reset returns to the original branch or
recorded detached revision. Tests are run manually in this mode.

**Git → Submodules → List / Open...** shows each staged gitlink's target OID,
actual child HEAD, initialization and dirty/conflict state. Enter opens its
ordinary Files folder. Initialize registers the selected URL; Update checks out
the reviewed gitlink, with the existing authentication and Stop controls.
Dirty children, conflicting gitlinks and checkout obstructions require an
explicit resolution. Updating a child neither stages the parent gitlink nor
creates a parent commit.

**Git → Git LFS** shows extension availability, tracking patterns, pointer versus
content and local object availability. Track/Untrack edits the root
`.gitattributes`; it does not migrate existing commits. Fetch downloads objects
from the selected configured remote without hydrating files. Pull hydrates
reviewed, unchanged pointers. The real Git LFS extension must be installed;
missing objects and authentication failures remain visible. Object checks use
streaming hashes, including objects larger than the editor's text limit.

**Settings → Git → Signing...** reviews repository overrides for OpenPGP, SSH or
X.509, a key identifier, and independent commit/tag policies. Inherit Git keeps
normal Git configuration precedence. Commit and annotated Tag also offer an
explicit Inherit Git / Sign / Unsigned choice without changing defaults.
**Git → Inspect history → Verify signature...** shows unsigned, valid, invalid
or unverified together with the native signer's identity, fingerprint and trust.
A valid cryptographic signature does not imply a universal trust decision.
Keys, agents and pinentry remain managed by Git's configured external provider;
TUInk does not store secret key material.

**Git → Replay history → Rebase preserving merges...** reviews upstream/onto
and the original parent links. Native rebase retains supported two-parent merge
structure; conflict resolution and Continue/Skip/Abort use Current operation.
Octopus merges, cousins and merge parents outside the reviewed series require
an explicitly different external workflow. Moved refs invalidate Review.
The completed ordered parent graph is checked before reporting success.

**Git → Bisect → Run tests...** works after explicit good/bad Start. Review
shows a shell command, a physical folder inside the worktree, per-test timeout
(1–600 seconds) and maximum steps (1–256). Only Run tests executes the command.
Exit 0 marks good, 1–127 marks bad except 125 (skip); infrastructure exits pause
without a mark. Stop/timeouts terminate the owned process group. Tracked writes
and checkout obstructions pause instead of replacing data. Details and Status
show progress and native Bisect history. Reset remains a separate explicit action.

**Git → Inspect history → Search changed text...** searches literal added or
removed text, separately from searching commit messages or the current file.
Choose an excluded start, included end and optional repository-relative path.
The scan examines at most 2000 commits and returns at most 500 results; reached
limits are labelled. Enter opens the same expandable Unified/Parallel Diff with
Find and Copy. The query accepts one line, up to 1024 characters.

**Git → Stash** lists saved entries in the main area and in the collapsible
**Stashes** group of Git Changes. Enter opens separate Index, Working tree and
Untracked sections in the ordinary expandable Unified/Parallel Diff, with
Find/Copy. The list shows the message, creation time, original branch and OID.
The workspace palette retains its repository while Stash tabs retain their own.

Create offers a message, All saved changes / Selected file,
Include untracked and Keep index. Selected file captures only that file’s index
and working versions; unrelated prepared index entries are excluded. Candidate
Index, Working tree and Untracked trees are verified before publication and
working-file cleanup. A selected rename reviews both endpoints. Other working
files and index entries stay in place. Unsaved documents use the
shared Save / Save copy / Cancel decision. A new saved copy stays outside the
pending Stash scope; unsaved Buffer text is never silently treated as saved data.
Git captures canonical file modes and blobs through an owned temporary index,
including raw symlink targets and `core.symlinks` / `core.filemode` behavior.
Read-only capture uses a separate temporary object store and leaves the real
index, objects and worktree unchanged. Raw file fingerprints are separate from
Git's clean conversions. Intent-to-add entries require staging or external Git
because Stash cannot restore their index flags exactly.
Review also captures `skip-worktree` / `assume-unchanged` flags and the saved
bytes they hide from status. Changes outside the selected scope must remain intact.

Apply retains the entry; Restore index additionally restores the prepared state.
Apply and drop removes the reviewed entry only after successful application.
Native Git prepares the result in a separate gitdir/worktree. A shared executor
publishes those artifacts and compares complete raw file, index and ref state
before permitting a drop. Each mutation retains a durable local recovery record.
External filters and custom merge drivers require external Git; hooks invoked by
the reviewed operation disable automatic stash removal. Unrelated hooks do not
block it; explicit Drop publishes only the prepared stash metadata without hooks.
See [prepared Git changes](docs/prepared-git-changes.md)
for scope, admission limits and recovery instructions.
Switch, Reset, Merge, replay/AM, Pull, Bisect, submodule checkout and LFS writes
also compute working files in a protected checkout and publish with exclusive
creation. A late file is retained and an incomplete native publication requires
recovery before another write or a successful result check. Clone/Init and
worktree creation use owned directory artifacts; worktree removal retains the
entire physical directory. A cancelled clone retains its partial download in the
reported recovery folder without publishing the requested destination.
Unexpected file/index changes or an inconclusive check retain the recovery entry.
Conflicts retain the entry and use the shared Merge Result. Create branch from
stash reviews the recorded base and new name, restores the saved index and
working tree, and then drops the selected entry after success. Drop changes only
the selected stash record. Changed lists, files or index require a fresh review.
Stash checkout refuses untracked or ignored local paths that would be overwritten;
the local files and stash entry are kept. This protection is checked again before
dispatch, including when creating a branch from an older stash base.

**Remotes...** opens a searchable list in the main area with Fetch/Push URLs,
configuration scope and the last known Fetch result/time. Add/Edit/Remove affect
only the selected repository-local remote configuration. Inherited rows are read
only; server branches and local refs are kept when removing a remote. Multiple
Push URLs require separate remotes. Failed or interrupted transfers expose the
observed per-ref result; an unconfirmed write blocks further writes until
**Check result** establishes the server state. A new Review revalidates inputs.

Git's `insteadOf` and `pushInsteadOf` URL rules remain active. HTTPS, SSH and Git
URLs may use bracketed IPv6 addresses.

Existing Git credential helpers and SSH agent remain in use. Supported Git/SSH
askpass requests open **Git authentication** with masked input; responses are kept
only for the active operation. **System prompt** opens a separate system terminal
for a configured interactive helper/pinentry or hidden response. Closing or
cancelling ends its pending request. Unsupported mechanisms need an externally
configured helper/agent. Use clean remote URLs and configure credentials through
Git helpers; URLs containing HTTP passwords/tokens are refused in Add/Edit/Clone.
TUInk does not save authentication responses in settings or operation logs.

**File → Clone repository... / Create repository...** work outside Git too. Choose
the directory, optional Clone branch or initial branch, and **Open after**. A
successful operation opens the folder through the ordinary workspace flow and
keeps document focus. Clone refuses nonempty destinations; failed/interrupted
clones keep their partial directory and report its observed state.

**Commit details** in **Actions for selection** opens the complete message,
author and committer, dates, parent OIDs, refs and signature presence in the
main text area, with ordinary Find, selection and Copy. A signature is labelled
as unverified; opening details does not run a signature verifier. File History
also offers **Version details** for local checkpoints, with their own identities.

**Git → Inspect history → Compare trees...** compares two commit OIDs or local
ref names. **Use as comparison A** and **Compare A to this commit...** also pick
the sides from history. The resulting file list expands into the usual Unified
or Parallel Diff. The sides are committed trees, including reverse comparisons.

**Amend HEAD...** shows the replaced OID and offers **Message only** or
**Message and staged changes**. Message only preserves the staged composition.
**Create fixup commit...** uses the selected target and actual index; autosquash
is a separate operation. Changed inputs and hook failures keep the message draft.

**Blame column** in **Inspect history** toggles authorship beside the Source
text. Working and unsaved changed lines are marked **Uncommitted**. **Show line
commit** opens metadata; **Open previous revision** opens the immutable file,
with a comparison to HEAD available through Actions. Authorship stays outside
text selection and Copy. Blame supports bounded UTF-8 text (12,000 lines and
1 MiB characters); shallow boundaries are marked explicitly.

**History filters...** applies text/hash, author, author-date range and literal
repository path to the active repository or file history. A summary and **Clear
history filters** show and reset the query. Sorting and scope remain separate;
local checkpoints stay visible. A limited scan is reported explicitly.

**Switch branch** first resolves unsaved documents through **Save / Save
copy... / Cancel**. Save copy uses the ordinary Save As flow and rebinds the
document to its copy. Native Git preserves saved local changes and refuses
conflicting changes; no forced checkout or implicit stash is used. Source,
live/frozen Preview, Files, Notes discovery and histories reconcile with the
actual result; Undo remains available. Enter on a branch still expands its
graph. Create lightweight or annotated local tags, inspect annotations through
**Actions for selection → Tag details**, and delete only the selected local
tag. Annotated tags offer Inherit Git / Sign / Unsigned; lightweight tags remain
unsigned. Rename preserves the branch configuration and a reflog up to 4 MiB;
larger reflogs require external Git. Switch, Rename and source-ref tag leases
currently require Git's files ref storage.

**Git → Actions for selection** offers **Stage file...**, **Stage saved version**,
and **Unstage file** for the applicable saved-file target. In Git Changes, Space
stages an unstaged/untracked file or unstages a staged file. Both index rows of a
partially staged file remain distinct. Unstage restores the HEAD version in the
index and preserves the working file, unsaved editor text and Undo. New
repositories, additions, deletions, renames, executable modes and native clean
filters are supported. Stage and Unstage refuse to replace an indexed file with
a directory or vice versa when doing so would remove another path. Resolve
these replacements in Git after reviewing all affected paths. Changed saved
inputs and occupied index locks produce an explicit refusal. Writes from windows
and linked worktrees of the same repository are serialized within the application.

In a complete saved-file Diff, **Actions for selection** and **Prepare changes**
offer **Stage/Unstage current hunk** and **Stage/Unstage selected lines**. The hunk
follows the text caret; selected-line actions use whole lines from one file and
one side. A Unified range containing both removed and added lines is ambiguous;
select one side or use Parallel. Confirmation checks the exact original bytes,
HEAD, Index and saved working file before enabling Continue, and checks again
before writing. Partial operations preserve unselected changes and file modes.
They require bounded UTF-8 text without Git text/encoding filters or automatic
EOL conversion; use whole-file actions for unsupported conversions.

**Restore current hunk/selected lines...** explicitly changes the working file
on disk while preserving the Index. **Restore working file from Index/HEAD...**
and historical-version restore show their source and target before writing.
On POSIX systems, changing the working file's execute permissions after review
stops a whole-file restore. Review the file again before restoring the source mode.
Unsaved live or retained documents require Save, Save copy or Cancel.
**Use version in editor**, available for Git and session-history versions through
selection actions or **File → History version actions**, changes only Source.
Text, BOM and line endings form one Undo action; saving remains explicit.

**Stage file...** offers **Save and stage / Stage saved version / Cancel** when
the document is dirty, including a tracked file with no changes on disk. Save and
stage uses the ordinary Save workflow, including overwrite approval, and stages
only the exact successfully saved bytes. Esc cancels preparation after Save;
closing or rebinding the document revokes that pending Stage. **Stage saved version** explicitly
leaves the buffer unchanged. Index and saved-file admission are bounded at
32 MiB; Diff has its own smaller budget. Conflicts, symlinks, submodules and
unsupported index flags require a suitable Git workflow outside this step.
`post-index-change` runs against the published real index.

**Settings → Git → Auto-stage on save** is off by default and applies to the
current repository, including its linked worktrees. After a successful Save
(`Ctrl+S`), only the saved tracked file is staged and the status reads
**Saved · Staged**. Repeat saves update a fully staged file. The index keeps
manually selected changes when the file is partially staged.

Git Changes groups collapse with Enter; **Unsaved** lists open dirty documents
separately, including documents whose saved files are clean. Enter on an Unsaved
row focuses its Source. **Git → Prepare changes** offers **Stage all saved
changes...** and **Unstage all...** with a repository/branch and file-count
confirmation. Batch writes retain per-file results in Operation details; they
never implicitly save documents. Unsupported preparations refuse before writing.
Stage all checks for conflicting parent files even when Git status hides them.
Unstage all stops before confirmation if a selected entry has `skip-worktree`
or `assume-unchanged` set, or restoring it would require a symbolic link from
HEAD. A change after review can still block an individual file.

**Git → Commit...** shows the repository, branch, staged files, Summary and a
multiline Description. Tab and Shift+Tab move between controls; Enter in
Description inserts a newline. Enter on a staged file opens its usual Diff;
reopening Commit restores the same draft. Drafts belong to their individual
worktrees and last for the application session. A changed HEAD/index disables
Commit until Refresh accepts a newly reviewed composition. Failures keep the
message. A successful ordinary commit uses the actual index, native Git hooks
and configured signing, then reads the created OID and actual composition.
Changes made by hooks are reported and refreshed. Merge/rebase/sequence
continuations are reserved for their respective later workflows.

**Settings → Git → Identity...** reads Git's author name/email, offers an explicit
**Repository / Global** scope, and writes only on Apply. Cancel leaves config
unchanged; Global honors `GIT_CONFIG_GLOBAL`, resolving relative overrides from
the repository's working directory. The effective inherited identity is displayed separately. TUInk does
not install an implicit author or disable configured signing.

**Git → Current operation** shows **Operation details**, **Stop**, and **Check
result**. A running operation has a persistent progress notification. Stop is
available while waiting or preparing, and disabled while publishing or checking
the result. An interrupted process is followed by a fresh status/index read;
Stop does not imply rollback. An unknown outcome blocks another write in that
context until **Check result** establishes it. Current operation remains available
if its repository temporarily becomes unavailable.

Operation details uses the shared read-only text view with Find and Copy. Its
bounded output snapshot stays stable while reading; `Alt+R` captures the latest
log. Diagnostics continue draining after retention limits. Closing a window
requests Stop and waits for its receipt; replies from an old working-folder
context cannot open a view or replace the new context's notification.

**Settings → Git** is available even without a repository. **Refresh** offers
**Refresh now** and local status polling: Manual only, 10/30 seconds, or 1/2
minutes (default 30 seconds). This performs no Fetch. Manual mode still discovers
new document/folder contexts and refreshes after the application's own writes.
**Limits** controls status/file lists (default 5000 entries), history (5000
commits), Diff inputs (1024 KiB per side), and operation output retention
(16 KiB per stream). New budgets apply to subsequent reads; running operations
keep their journal budget and already loaded snapshots retain their text.
**Capabilities...** reports the local Git version, detected LFS installation,
implemented actions and present restrictions in a searchable, copyable tab.
A missing Git executable produces a visible message here and on manual Refresh.

After index writes and Commit, Git Changes and Files refresh automatically. The selected path
follows its new status group and stays visible. Existing saved-file Diffs keep
their captured text and are marked stale; reopen from Git Changes for fresh
inputs. Index writes and Commit preserve Source's saved/open baselines and Undo; Save and stage advances the baseline through its ordinary Save receipt. Git palette
scrollbar capture ends before resize, hiding or repository removal changes
its scope.

Use **Git → Changes** or `Alt+G` to focus **Git Changes**. It shows saved
status groups; **Files** is the single file browser and already displays Git
colors and index/worktree badges. **Git → Open repository in Files** opens the
repository root there, including when starting from one file or a subfolder.
Opening files uses the ordinary Source admission workflow. **Git → Branches & Tags**
or `Alt+K` focuses **Git Branches & Tags**. `Alt+R` or **Git → Refresh** refreshes
repository state. Arrows and Page Up/Down navigate; Escape returns to the document.
Enter or a double-click on a status file opens its saved-data comparison.

Deleted tracked files remain in **Files** at their original paths, with a red,
struck-through name and a deletion badge. Enter or a double-click opens the last
saved version read only, preferring the index and falling back to HEAD.
**Explorer → Deleted file** offers the saved version, deletion Diff and Restore.

The deleted-file view has a persistent yellow footer with **Restore**; **File →
Restore deleted file** provides the keyboard action. Restoration writes only the
working file and leaves the index unchanged. It preserves Git checkout filters,
line endings and executable mode, and refuses to overwrite a file that appeared
again. On success the restored file opens for ordinary editing and replaces the
deleted-version view. Files above the existing text-preview limits still offer
restoration, streamed with a 256 MiB output limit.

Git 2.31 or newer must be installed for repository features. The palette shows
the repository root, branch or detached/unborn HEAD, locally known upstream
counts, and separate staged, unstaged, untracked and conflict groups. A path
can appear in both staged and unstaged. Submodule changes are marked explicitly.
Unsaved editor buffers are reported separately from saved working-tree data.
Saving refreshes status; visible Git palettes also refresh every 30 seconds.
Missing Git, query failures and incomplete results have explicit states.

Diff is an independent, read-only tab: staged rows compare **HEAD → Index**,
unstaged rows compare **Index → Working tree**, and untracked files compare
an empty index side with their saved contents. A renamed staged file retains
its old path. Every comparison uses the same file list with inline unified
hunks and both line numbers. A single-file comparison opens with its file
expanded. Enter on a file header or a click on its disclosure arrow expands
or collapses that file; several files can remain open in one shared viewport.
Right/Left expand/collapse a selected header and scroll horizontally on other
rows. Arrows and Page Up/Down navigate rows, `Alt+Up/Down` move between loaded
changes, and `Ctrl+F` opens Find. Enter in Find selects the next matching row;
Escape closes Find. Select code text with a mouse drag or Shift plus arrows,
Home/End or Page Up/Down, then use `Ctrl+C`. `Ctrl+A` selects the displayed code
of the active expanded file. Copy preserves source tabs, Unicode and literal
symbols, omitting line numbers, change markers, headers and separators. Without
a range, `Ctrl+C` copies the current code line; headers and an empty parallel
side leave the clipboard unchanged. Unified copies the selected displayed code
rows; Parallel copies only the side where selection began, within one file.
Omitted unchanged sections are not read or inserted into copied text. Escape
clears a text selection before collapsing its file.

**View → Diff layout → Unified / Parallel** sets the layout for every comparison,
including new tabs. The preference is saved on exit; Unified is the default.
Parallel shows the old version on the left and the new one on the right.
Replacements align by position within each changed block; an unmatched side
stays blank. Both sides share scrolling, with fixed line-number gutters and a
central divider. Find searches both sides, including horizontally hidden text;
clicking a side chooses its Source coordinates.
Below 41 content columns Parallel temporarily displays Unified with an
explanation; widening the view restores Parallel.

Diff Find uses the editor's case, whole-word, Strict, Wildcard and Regex options.
Next/Prev visit each occurrence and reveal horizontally hidden matches. Search
includes raw text from expanded files, with both sides of Parallel, and file names
for navigation. A file-name result selects its file header, including collapsed
entries. Line numbers, markers and other headings are excluded; collapsed file
contents are not loaded for Find.
The result counter marks the 10,000-match limit; an invalid expression or exceeded
work budget reports an error without changing the comparison. Tabs use the
editor's tab width. Selection and Copy preserve the original text without gutters;
dragging beyond the viewport continues scrolling until release.

File headers show status and, once read, added/removed line counts. The summary
labels partial totals while some files are unread. Additions are green, removals
red and modified file markers yellow; changed rows have a subtle background,
with muted line numbers and separators. Signs and emphasis remain readable in
monochrome. Diffs load on expansion without changing focus or the selected row.
The view retains at most 16 loaded files, 40,000 rows and 8 Mi characters;
collapsed files may be evicted. If open files reach the limit, collapse some
and press `R` on the refused file to retry.

Enter on a mapped row or **View → Markdown → Open source** opens the corresponding Source
line. The transition rechecks HEAD, index and disk versions and preserves an
open buffer and its Undo history. An unchanged line can be found after an
unsaved insertion; an ambiguous or changed location keeps Diff open with an
explanation. Reopen Diff after refreshing Git status when its saved inputs change.

Text comparisons accept UTF-8, at most 1 MiB per input, 12,000 lines and 65,536
characters per line. Binary/non-UTF-8 files show an explicit summary; oversized
inputs, unresolved conflicts and submodules have explicit refusal states.
Work-limited comparisons can coalesce changes and say so.

**Git → Branches** or `Alt+K` opens a narrow tree with **Local**, **Remote** and
**Tags** categories. Local and Remote each have an **All** entry, a separator,
and their branch names at the same level. Local/All traverses local branch tips;
Remote/All traverses known remote-tracking tips. Their histories can overlap.
Remote-tracking data is already stored locally; this view does not contact remotes.
Tags include lightweight and annotated commit tags, including nested annotations.
Non-commit tags are omitted with an explicit count.

Enter, Right or a disclosure arrow expands a category or history. Only one graph
is expanded at a time; switching sources remembers its selection and viewport.
Left or Escape collapses the graph. A star identifies the current branch;
detached/unborn HEAD is shown as a separate local entry.
Type to find a branch, tag or loaded commit; `Ctrl+F` focuses the field.
**Order** or `S` switches topological/date order for all histories. Date order uses
commit time while keeping parents after their children. Changing order retains
the selected commit. Each commit uses two rows: subject and available tag labels,
then author and a short hash. The full identity appears in the status row.

`C` compares current HEAD with the selected branch tip; `B` compares its merge
base with that tip. Enter on a changed file opens the whole comparison in Diff
with that file expanded; other files can then be expanded in the same tab.
Escape in the palette returns to the tree, retaining its selection and search.
`Alt+G` opens working-tree status;
`Alt+R` refreshes branches, tags, history and status.

Branch comparisons read pinned commit trees, independent of index, disk and
unsaved buffers. A moved/deleted ref or changed HEAD requires Refresh. Unrelated
histories and multiple merge bases have explicit refusal states in merge-base
mode; Between tips remains available. These Diff tabs show saved revisions and
do not offer a Source-line transition. Binary/non-UTF-8 and non-blob entries have
summaries, and branch/file list limits are shown explicitly.

**Git → History** or `Alt+L` expands the selected history in the same palette,
using current HEAD on first opening. Enter on a commit opens its changed files
in the document area, independently of Source and its unsaved text.
History loads 100 commits at a time through **More commits**, up to 5,000 commits.
`Ctrl+Home/End` jump to the first/last tree row.

The graph grows left into the commit indentation first. One, two and three lanes
share the normal text column; the fourth moves the entire commit text column two
cells right. Settings, category names and branch names retain their indentation.
The same text column is used for every commit and metadata row of the expanded
graph. Refresh captures new tips and labels; changed branches or tags refuse stale
pagination and commit actions until refreshed.

Graph connectors scroll with the commits. Arrow navigation skips connector and
metadata rows; both rows of the selected commit are highlighted. The graph remains
readable without color. `◇` marks a shallow boundary. History is bounded to 5,000
commits, 512 captured branch/tag refs and 12 simultaneous graph lanes; limits are
labelled explicitly. Recent history pages share a bounded cache; an evicted view
reloads pages to restore its remembered selection and viewport.

Enter on a changed file expands its Diff directly in the commit's file list.
Expanding another file keeps the first open and creates no extra tab.
**Version** or `V` opens the selected file's
historical contents in a separate read-only tab; **Before** or `B` opens the
parent's version. For a deleted file, Version opens the parent version.
These actions also work from rows inside that file's expanded Diff.
The tab shows commit, path and blob identity, with its own Find, Copy and
viewport. Historical files support the same precise text selection and Find as
Diff; copying preserves their original line endings. `Ctrl+A`, `Ctrl+C` copy the historical text; Save, Undo and Source
navigation are unavailable. Existing Source buffers and their Undo remain intact.
Escape first collapses the selected file, then returns from commit files to
the selected history row. **Refresh** or
`Alt+R` refreshes an active history tab and pins the new tip.

Root commits compare against an empty tree; merge commits explicitly compare
against their first parent. Shallow history is labelled, and missing parent
objects have an explicit refusal state. Changed HEAD/ref or history boundaries
require Refresh. Historical files use the same text limits as Diff; binary,
non-UTF-8 and non-blob entries have summaries. Symlinks show their stored target.

**View → History**, **Git → File history** or `Alt+Shift+L` opens a separate
**History** palette for the active file. It also works for a file opened without
a working folder, and follows the active tab into another repository. The
palette uses the active file's repository independently of the working folder.
With local history disabled, an untitled file or a file outside Git has no History palette. Files with no
committed history show an empty state. Git's file history follows committed renames, loading 100 commits per
page up to 5,000. Each commit shows its subject, author and short hash.
History has two selectors. **View** offers **Current branch**, **All local
branches**, and **Latest per branch**. The first is the default; the latter two
use local branches only, excluding remote-tracking refs and tags. Latest shows
the last file-changing commit in each branch, combines branch labels for the
same commit, and keeps different commits with identical bytes separate. Branches
without file history are listed explicitly. Rename following uses Git's rename
detection in each branch. All local branches streams the ordering graph and retains
only the bounded file-history results; unrelated commits do not consume its output buffer.
Comparisons remain available for versions outside the
current branch. A moved, created or removed local ref revokes the captured view
until refresh. Local session snapshots remain separate and independent of View.
The second selector, **Compare**, retains **Diff to current** and **Diff to
previous**; Previous uses the actual preceding file version even when hidden by
Latest. Both controls use the shared keyboard/mouse dropdown.

The compact graph draws direct parent links between loaded file commits;
`⋮` marks ancestry omitted because it does not change this file or is not loaded.

The **Compare** selector has two values:

- **Diff to current** compares the selected commit's file with a captured copy
  of the active Source buffer, including unsaved changes and its line endings.
- **Diff to previous** compares the file before and after the selected commit.
  This uses the actual first parent for merges, an empty file for an addition,
  and the old name for a rename. Missing shallow parents are refused explicitly.

Open a dropdown to choose its value, or press `M` in the list to switch Compare.
Tab and Shift+Tab reach both controls, the commit list and the palette header.
Enter or a double-click opens a read-only Diff. `R` or `Alt+R` refreshes file
history. Changing files, HEAD or history boundaries revokes late results.
Comparisons capture at most 1 MiB of text, 12,000 lines and 65,536 characters per
line. They preserve the live buffer, its Undo, disk, index and HEAD.

**Settings → Documents → Local history (session)** enables optional intermediate versions;
it is **off by default**. Each document gets an opening snapshot (or its current
text when enabling the option) and a new snapshot after every successful Save,
including Save As. Failed or cancelled saves add nothing. The same **History**
palette shows these above Git commits as amber `◆ [LOCAL] Opened/Saved` rows,
with an `L…` identifier and time. It also works outside Git and for untitled
documents. Source and its linked Preview share one document history; independent
documents have separate histories. A retained Preview carries those versions
with it and a successful Save captures its exact shown text.

Both Compare modes apply to local snapshots: compare with a captured current
buffer, or compare the preceding checkpoint with the selected one. An absent,
pruned or failed predecessor is reported as unavailable; it is never replaced
with an empty file. To choose an arbitrary pair, select a version and
press **A**, select another and press **B**. Pairs may contain local snapshots,
Git commits, or one of each. Unified/Parallel, Find, and copying original text
work through the same read-only Diff viewer.

Local save order and provenance are separate. After saving L1 and L2, Undo to
L1 followed by an edit and Save creates L3: its previous checkpoint is L2, while
its known source is L1. A dotted local stem shows save order; `↰ L1` identifies
such a branch, and the status shows previous/source identifiers. Unknown sources
remain unknown, including an old state whose provenance is no longer retained.
Local versions are never attached to HEAD merely because that commit is current.

Confirmed saves reuse the SHA-256 already computed while writing exact file
bytes. Identical bytes can share retained text while keeping separate save
events and format metadata. These fingerprints include BOM and line endings;
they are distinct from Git object IDs. Capturing the current buffer when enabling
history does not borrow the digest of older disk contents.

History uses one version model, cancellable comparison worker and text Diff
result for both providers. The local provider retains editor text roots; the
Git provider reads and revalidates immutable blobs. Git file-history comparisons
use the document decoder, detecting UTF-8/BOMs and using the active document's
explicit legacy decoder when automatic detection is ambiguous. This preserves
encoding and mixed endings without serializing local versions through Git.

Snapshots retain the editor's immutable text roots and share unchanged blocks;
they do not read the whole file, create Undo steps, or change savepoints. Undo
trimming and a discarded Redo branch do not discard saved versions. Each
document keeps at most 128 snapshots, pruning the oldest when estimated
additional old text/structure exceeds 32 MiB; the latest shared baseline is
excluded from that estimate. These are retention limits, not a process heap cap.
Local comparison skips shared text ranges and retains the same bounded Diff
limits above. Local versions live only in memory until the document closes or
the option is disabled; only the preference survives a restart. No local
history journal or Git commit is written.

Inside a repository, Files shows saved status badges: **`[XY]`**, where X is
the index and Y is disk; a dot means unchanged on that side. `A/M/D/R/C/T` mean
added, modified, deleted, renamed, copied and type changed. `[??]` marks an
untracked file and `[!!]` a conflict. A star means multiple statuses on one side.
Folder badges summarize descendant changes, including deleted paths and both
ends of a rename. Missing files remain accessible through the Git palette.
With Files focused, the status row explains the selected badge.

Unsaved buffer edits keep their own tab marker and do not become saved Git
changes. Badges refresh after Save, `Alt+R`, and every 30 seconds while Files or
Git is visible. Loading, refresh, unavailable Git and incomplete results are
labelled in the Files header; `…` marks a partial folder summary. Folder changes
and closing the working root revoke old marks. Notes and file pickers retain
their own presentation. Text badges remain readable without color.

[G1 repository browsing](docs/03-git-support-plan.md) includes the bounded history
graph. Whole-file Stage/Unstage and ordinary Commit are implemented; the remaining
Git operations follow the [workflow plan](docs/git-workflow-and-interface-plan.md).
All palette order, sizes, expansion, hints and maximization are saved on exit.
Git and Notes stay attached to the working folder while external files are
selected; without a working folder they follow the active file's directory.
Background discovery keeps document focus and respects a hidden dock.

### File safety

Resident decoding uses a 64 MiB threshold that can decrease with available heap.
TUInk accepts up to 10 GiB of input for editing. Large files use a private,
immutable disk copy and a bounded cache of decoded text. Allow space for the
temporary copy. Search and Preview have their own limits.
Use **Cancel** on the progress line to stop opening a file, even before the
first preview appears. A failed or cancelled open leaves other tabs intact.

To browse a local log larger than 10 GiB, set **Settings → Log mode options →
Auto above** to a threshold below the file size before opening it. Use
`Ctrl+L` for a zero-based byte offset or a percentage such as `50%`,
`Ctrl+T` for a forward, case-sensitive literal scan and `Esc` to cancel.
`Ctrl+F` searches the available text or the selected window. `Ctrl+End`
resumes following. Byte navigation and streaming search need no full copy.
A scan to the end of a large file can take substantial time and I/O.

- Save As validation and overwrite confirmation;
- explicit handling of read-only files and dirty tabs;
- recovery snapshots for unfinished edits;
- preservation of detected charset, BOM, line-separator layout, and final-EOL
  state;
- explicit document encoding and line-ending conversion with Undo;
- preservation of existing POSIX permissions, owner/group, user-defined extended
  attributes, Linux POSIX access ACLs, and ACLs exposed by the filesystem provider;
- safe saving through symbolic links without replacing the link itself.

If an edit leaves an empty line between bare CR and LF endings, that empty
line's ending becomes CRLF so saving and reopening retain both line breaks.

Normal saves compare the destination with the bytes last loaded or saved.
An external conflict retains your edits and requires explicit confirmation
before replacing the inspected disk version. Use File → Update from disk to
reload instead, or Save As with a different name to keep both versions. These
checks also apply to recovered documents. Locks coordinate
TUInk instances of the same user across configuration profiles. Other editors
do not use these locks: a change after the final check can still be overwritten.
Save As checks existing destinations with streaming reads. Longer checks and
save preparation show their progress and can be cancelled with Esc, retaining
the original file and your draft.
Before assigning a new filename, Save As checks open documents. A target belonging
to another tab must be saved from that tab or replaced with a different name. This
includes physical file aliases and filenames reserved by unsaved named documents.
Generated copy and numbered names fit a 255-byte filename budget, shortening the
base name before checking availability. Names entered manually remain exact.

If an edit cannot be encoded in the original charset, saving offers **Save as
UTF-8** with Cancel selected initially. The explicit conversion writes UTF-8
without a BOM and preserves existing line endings. In an open Source it becomes
a separate undo step after a successful save; earlier edits remain in that history.

Use **File → Format…** to choose UTF-8, UTF-8 with BOM, UTF-16LE or UTF-16BE
with BOM, Windows-1251, CP866 or KOI8-R. Encoding and line endings can be changed
independently. **Keep** retains each existing line ending, including a mixed
layout; **LF**, **CRLF** and **CR** convert every line ending and set the ending
used by Enter. Conversion preserves the presence or absence of a final newline.
The footer includes BOM information and shows **Mixed** for differing endings.
Click ENC or EOL to open the panel at that field. Tab moves between the lists
and buttons; the arrow keys choose a value.

Applying a format changes the document in memory and creates one Undo step.
Use Save to write the result. Cancel leaves the document unchanged, and an
unrepresentable character produces an error instead of replacement bytes.
Converting the output encoding does not repair text decoded with the wrong
encoding. Use **Reopen with encoding…** to read the original bytes again;
discarding unsaved edits requires confirmation. A failed reopen retains the
current document.

Automatic detection uses BOMs, strict UTF-8 and the existing Windows-1251
fallback. Use **File → Open with encoding…** or **Reopen with encoding…** for
CP866 or KOI8-R, or pass `--open-as=cp866` / `--open-as=koi8-r`.
Explicit UTF-8 also recognizes
its optional BOM. Explicit UTF-16LE and UTF-16BE require the corresponding BOM.
UTF-16LE files starting with NUL can share the exact bytes of UTF-32LE files;
`--open-as=utf-16le` (also `--open-as-utf16le`) resolves this ambiguity. UTF-32
editing is not supported.

Existing-file saves copy supported filesystem attributes to the staged file
before replacing the original. If those attributes cannot be preserved, saving
fails and the original is retained. Atomic replacement creates a new inode;
other hard links keep their previous contents.

Where the filesystem exposes Unix mode bits, saves also preserve `setuid`,
`setgid`, and `sticky`, including after content edits. The staged mode is
verified before replacement; a filesystem that clears a required bit causes
the save to fail while retaining the original.

Linux access ACLs are copied with their named entries and exact mask. If the
original has no extended access ACL, any ACL inherited by the staged file is
removed. The ACL and mode are verified before replacement; a failure reports
an error and retains the original file.
Saving and recovery retain the original bytes of Unix filenames, including
names which cannot be represented as UTF-8 text.
To open those names, use the file picker or pass an ASCII percent-encoded URI,
such as `tuink --file-uri='file:///path/legacy-%FF.txt'`. Ordinary command-line
paths containing `�` are rejected because the JVM may have already replaced
undecodable filename bytes with that character. This also applies to a literal
`�` in a filename; the file picker and encoded URI keep its identity exact.
The picker, tab titles and file confirmations use an escaped `file:` label when
native filename bytes or nonprinting characters cannot be displayed literally.
For example, `file:a%FF.txt` and `file:a%FE.txt` identify different native names;
an ordinary filename `a%FF.txt` remains literal. These short labels are for display;
Save As uses the complete absolute file URI. Encoded names must fit in an overwrite
confirmation before its action is available; enlarge the window when requested.

Syntax highlighting uses bounded scanning and output budgets. Long lines or
unavailable lexical context may be displayed as plain text so that highlighting
does not prevent opening and navigating the document.
Lexical nesting, continuation state and returned ranges also have fixed limits.
Exceeding a limit leaves the unknown region plain and suppresses uncertain bracket
errors rather than treating an incomplete scan as a complete document.
Resumable lexical context is completed in subsequent frames, including while
the editor is idle, when another bounded scan can retain useful progress.

Local edits share unchanged text blocks and Unicode indices instead of copying
an entire long line. Visible text is read by range. Initial indexing still reads
the line; word wrapping with tabs and some Unicode boundary changes can require
a long rescan. These cases do not have a constant-time responsiveness guarantee.

## Controls

| Input | Action |
|---|---|
| `Ctrl+O` | Open the tree-based file picker |
| `Ctrl+B` | Show / hide the palette dock |
| `Ctrl+E` | Show and focus the folder explorer |
| `Alt+G` | Show and focus Git status |
| `Alt+K` | Show and focus Git branches |
| `Alt+L` | Open current or selected-branch Git history |
| `Alt+Shift+L` | Open History for the active file |
| `Alt+R` | Refresh Git status |
| `Ctrl+Shift+F` | Show project search and focus Find, when the terminal sends a distinct sequence |
| `Ctrl+S` | Save the current file |
| `Ctrl+K` / `Ctrl+Shift+S` / `Ctrl+Shift+F4` | Save As |
| `Ctrl+X` / `Ctrl+C` / `Ctrl+V` | Cut / copy / paste using the system clipboard when available |
| `Ctrl+A` | Select all text in the focused document or text field |
| `Ctrl+Z` / `Ctrl+Y` | Undo / redo in the focused document, field, or sidebar explorer |
| `Ctrl+N` | Open a new tab |
| `Ctrl+Tab` / `Super+Tab` / `Ctrl+PageDown` | Select the next tab |
| `Ctrl+Shift+Tab` / `Ctrl+PageUp` | Select the previous tab |
| `Ctrl+W` | Close the current tab |
| `Ctrl+F` | Open search and replace |
| `Ctrl+P` | Create/select paired Preview; from Preview select or reopen Source at the preview position |
| `Ctrl+/` | Toggle line comments |
| `Ctrl+Q` | Quit, with confirmation for unsaved work |
| `F1` / `Alt+I` | Open the File menu |
| `F2` / `Alt+E` | Open the Edit menu |
| `F3` / `Alt+V` | Open the View menu |
| `F4` / `Alt+T` | Open the Tab menu |
| `F5` / `Alt+S` | Open the Settings menu |
| `F6` / `Alt+H` | Open the Help menu |
| `F7` | Open the Explorer menu |
| `F8` | Open the Git menu when a repository is available |
| Arrows / Page Up / Page Down / Home / End | Navigate the document |
| `Shift` + Arrow keys | Extend the selection |
| `Shift+Home` / `Shift+End` | Select to the line start / end, respecting Smart Home/End |
| `Ctrl+Home` / `Ctrl+End` | Move to the document start / end |
| `Ctrl+Shift+Home` / `Ctrl+Shift+End` | Select to the document start / end |
| `Ctrl+Left` / `Alt+B` | Move to the previous word |
| `Ctrl+Right` / `Alt+F` | Move to the next word |
| `Enter` / `Tab` | Insert a newline / tab |
| `Backspace` / `Delete` | Delete backward / forward |

Modified shortcuts work when the terminal sends distinct key sequences and the
desktop passes them through. For example, some terminals cannot distinguish
`Ctrl+Shift+S` from `Ctrl+S`, or `Ctrl+Tab` from `Tab`. Use another listed
shortcut when a combination is unavailable.

TUIFrame probes for Kitty or xterm extended input at startup. In the default
`TUIFRAME_KEYBOARD=auto` mode it leaves an existing or unreported xterm keyboard
mode intact. Use `legacy` to skip negotiation, or `kitty` or `xterm` to force a
mode on a compatible terminal. Forced xterm mode sends a reset on exit.

In tmux the outer terminal must pass the shortcut through. On versions such as
tmux 3.4 that cannot report the pane's mode, Ctrl+Tab works if extended keys are
already enabled (for example with `set -s extended-keys always` in tmux).
If Ctrl+Tab arrives as Tab, use Ctrl+PageUp and Ctrl+PageDown. For a pane with
extended keys initially off, `TUIFRAME_KEYBOARD=xterm tuink` explicitly requests them.

**View** groups document modes (including Reading mode), wrapping, appearance
and Markdown navigation. **Settings** groups close confirmation, mouse behavior,
editing preferences and Markdown preferences; **Tab width** sits beside Tab insert mode.

Kitty's distinct Escape code acts immediately. For an ambiguous standalone
`Esc` byte TUInk waits up to 500 ms for the rest of a key or paste sequence,
both locally and over SSH. Complete sequences are processed immediately.
`TUIFRAME_ESCAPE_MS` (1–500) can shorten the wait on a reliable terminal.
If the next byte arrives after the deadline, part of an arrow or paste marker
may appear as text. tmux adds its own `escape-time`.

Mouse controls include click-to-position, drag selection, Shift+Click
selection from the previous cursor position, wheel scrolling, tab and menu
activation, scrollbar interaction, and file-picker navigation.
**Settings → Mouse → Drag selected text** is off by default. When enabled, hold the left
mouse button inside an existing selection without moving for 500 ms, then drag to an insertion
cursor and release. Multiline moves preserve line endings and use one Undo step;
a drop inside the selection changes nothing. If a move leaves an empty line
between CR and LF endings, the LF becomes CRLF so that reopening preserves the
empty line. Moving before the hold expires
starts ordinary selection immediately. Both this preference and automatic
reload are saved between launches.

Holding a dragged pointer at an editor edge continues scrolling the selection
until the button is released or the gesture is cancelled.

Saving and copying preserve a manually scrolled document viewport. Each tab
remembers its own viewing position; navigation and editing resume following
the text cursor. Resizing wrapped text preserves the text position at the top
of the viewport. Editing commands rejected in reading mode leave the viewing
position unchanged. Keyboard input ends an active mouse drag before handling
the key.

Each tab also retains its search text, replacement, options, dialogs, and control
focus. Tab shortcuts and tab-bar clicks remain available while search, Save As,
the file picker, help, or a document confirmation is open. Return to the tab to
resume its controls. Quit confirmation and startup recovery apply to the whole
application.
Tab titles and the Tab menu show `?` for a pending dialog, `/` for open search,
`#` for search matches, and `*` for unsaved changes, including on inactive tabs.

To reorder tabs, drag a tab to the insertion line and release. **Settings →
Reorder tabs** enables or disables this behavior independently of palette
movement; both preferences are saved and enabled by default.
The strip scrolls while the dragged pointer
stays at its left or right edge, and the ◀ / ▶ controls scroll tabs when clicked.
Esc, other keyboard input and resizing cancel the drag; releasing outside the
strip leaves the order unchanged. Source and Preview tabs move independently,
preserving their document, edits and pairing.

With line wrapping enabled, Up/Down and Page Up/Page Down navigate displayed
rows; Shift+Up/Down extend the selection by displayed rows. A fully filled
final wrap segment has an extra empty row for the cursor after the text.

Without a selection, `Ctrl+C` copies the current line and `Ctrl+X` cuts it.
On an empty final line both operations do nothing and preserve the clipboard;
empty lines with a line ending are still copied or cut.

Copy and cut publish successful operations to the system clipboard; paste reads
its current text. The same integration serves the editor, Markdown Preview,
search fields, Save As, and the file picker's location field. Preview content
remains read only. A failed copy or an operation without anything to copy
preserves the previous clipboard. Terminal bracketed paste inserts the received
text directly.

On a local Linux desktop, install either `wl-clipboard` for Wayland or `xclip`
or `xsel` for X11. TUInk detects available helpers automatically; on macOS it
uses `pbcopy` and `pbpaste`. Helpers run outside the UI thread, with bounded
execution time and a 16 MiB UTF-8 transfer limit. Input typed after Ctrl+V keeps
its order while the clipboard is being read. Clipboard text is sent through
standard input, never shell commands or command-line arguments.

Without a supported helper or desktop session, TUInk uses its shared internal
clipboard. If a system read fails, TUInk warns and pastes the internal text.
If a system write fails, Ctrl+V keeps using the internal copy until a later
copy or cut succeeds in writing to the system clipboard. During that time,
use the terminal's paste shortcut to insert text from other applications.
SSH sessions also use the internal clipboard.

**Settings → Mouse → Right-click: copy/paste** enables an optional mouse shortcut;
it is off by default and remembered between launches. In a text area or field,
an unmodified right press copies the selection and collapses it at its current
caret. Without a selection it pastes at that caret, without moving it to the
pointer. Markdown Preview content allows only copying; its Find field remains
editable. The gesture uses the same clipboard and commands as `Ctrl+C/V`.
Buttons, menus, gutters and scrollbars retain their normal input behavior.
Mouse mode must be enabled and supported by the terminal.

Close a tab with `Ctrl+W` or Tab > Close Tab. Menu hints reflect the active key bindings.

With the search panel focused, use `Ctrl+F` for the next match, `Ctrl+G` for the previous
match and `Ctrl+R` to replace. Activate the `Replace all` button to replace all matches
in the active tab. After inserting text at a zero-width regex match such as
`$`, the next Replace or Find Next skips the boundary just processed.
During a local search, a `#` on a Log tab indicates a match in a small,
complete copy already in memory. This includes UTF-8, UTF-16LE and UTF-16BE
logs with a BOM. Use `All tabs` for logs that need disk reads or show only a fragment.
The `All tabs` option extends matching and next/previous navigation to all open tabs.
For a Log tab the query captures the same available ranges as Ctrl+F in that tab.
The count is marked `partial` when a range is missing. A fixed search keeps
its scope across appends. Change the query or toggle All tabs to refresh it.
If a live log read fails, `partial · log unavailable` means its previous text
is excluded from counts and navigation until reading succeeds again.
After Ctrl+L or Ctrl+T, `partial · window` means the search covers only the
displayed byte window. If the file rotates while that window is paused,
`partial · old window` identifies the retained snapshot. In a narrow pane,
the count keeps the shorter label `window` or `old window`.
Ctrl+End in the Log returns to the live tail. Rotation and encoding changes invalidate results
from the live reader. A match in a Log
opens its read-only Find at the matched row with the same query and options.
Use Ctrl+T in the Log for a sequential search through unread data.
`Replace` and `Replace all` change the active tab.
A result in another editable tab carries a copy of the current query, replacement, and
options into that tab. The original tab keeps its search; later edits to either
tab's controls are independent. Ordinary tab switching leaves each search unchanged.
`Enter` advances to the next match from a text field. Enter or Space activates
the focused button, including option toggles. `Tab` and
`Shift+Tab` cycle through fields, options, buttons, and the document; `Esc`
closes search. Clicking a search control or the document also moves focus.
With the document focused, ordinary editing and `Ctrl+Z` / `Ctrl+Y` work
while search stays open; `Tab` continues to move focus. Undo and redo are
ignored throughout the search panel. `Ctrl+F` returns focus to Find.
After `Replace all`, close search with `Esc` before using `Ctrl+Z` to undo it.
Single and bulk replacements check the proposed result against available memory before
changing text or history. If the result is too large, the editor reports an error;
reduce the number of matches or shorten the replacement and try again.
Pasting uses the same admission policy and preserves the selection, text, and
undo history when there is insufficient memory.
Keyboard edits, including typing assists and cutting, also prepare their text,
line-ending metadata and undo records before publishing a change. A rejected
edit reports an error and preserves the draft, clipboard and viewing position.

Large terminal pastes are read in bounded portions so that rendering, resizing
and stop requests can still be handled. The complete paste is inserted as one
undo step; oversized pastes are drained and rejected without inserting a prefix.

With Find or Replace focused, Left/Right and Home/End move within the field;
`Ctrl+Left/Right` or `Alt+B/F` move by word. Hold Shift to select text, or use
`Ctrl+A` to select the entire field. `Ctrl+C` copies the selection and `Ctrl+X`
cuts it; without a selection both leave the field and clipboard unchanged.
Dragging the mouse selects field text; Shift+Click extends the selection.
Typing and `Ctrl+V` replace selected text, joining pasted lines with spaces.
Pasting into Find, Replace, or Save As preserves tabs.
Field edits prepare their value and layout before applying the change. Input
that exceeds available memory is refused with a message, preserving the field.
After a rejected edit, commands that use the field wait until you edit it
or reopen the dialog. This applies to Save As, Find, Replace, Explorer file
operations, Git, Notes, Search defaults and the Source step in Document format.
In Notes and Search defaults, trying to apply changes returns focus to the
first field that still needs correction. Editing a different field or moving
focus leaves the previous value blocked. For Move and Copy you can also
select a folder in the tree.
For a Unix filename that cannot be represented as UTF-8, Save As shows an ASCII
`file:` URI with percent escapes. Leaving that value unchanged retains the
original path; ordinary filenames continue to use normal path text.
`Ctrl+Backspace/Delete` delete by word. Up/Down stay in the single-line field;
use `Tab` / `Shift+Tab` or a click to move focus. Page Up/Page Down and the mouse
wheel scroll the document while preserving its caret, selection, and field focus.
These field shortcuts leave the document text unchanged.
`Ctrl+C` / `Ctrl+X` / `Ctrl+V` are ignored when a button or search option is focused.
Terminal paste cannot activate a focused button or toggle a search option,
even when the paste exceeds the terminal input limit.
In narrow terminals, search controls wrap onto additional rows to keep options and actions accessible.
Replacement commands are unavailable while either field is hidden or clipped.

Save As includes the document in its `Tab` / `Shift+Tab` focus cycle.
Confirmations cycle their action buttons; click the document to inspect it.
`Ctrl+S` saves in save confirmations, `Esc` cancels, and Enter activates the
focused action (initially Cancel). Narrow confirmations wrap the full question
and actions rather than hiding file identity. While either prompt is open, the document allows navigation,
selection, copying, and scrolling. Attempts to edit, cut, paste, undo, or redo
the document briefly highlight the dialog and focus its first available
control; the rejected input is discarded. Save As keeps its field editable
and uses the same field clipboard behavior as Find and Replace.
Its focus order is filename, Save, Cancel, then document. `Enter` in the filename
field saves; `Enter` or Space activates a focused button. Cancel closes the prompt
without saving, just like `Esc`. Buttons are hidden in narrow terminals when there
is not enough room to retain an editable filename field. Saving requires room for
a filename glyph and its caret; enlarge the terminal when prompted. `Esc` still cancels.
A failed save keeps the prompt open and returns focus to the filename. Its error
stays visible until the filename changes or the prompt closes. Submitting an empty
filename shows an error and preserves any pending quit or close-tab operation.

Help and the file picker keep focus inside the dialog and block input to that
tab's document, including selection, copying, and scrolling. `Tab` / `Shift+Tab` cycle
only through their controls. Input aimed at the document briefly highlights
the dialog, focuses its first available control, and is discarded.

In the file picker, `Alt+.` or `Ctrl+H` toggles hidden files; the Hidden button
is also reachable with Tab. `Ctrl+L` focuses a path field with normal text editing
and clipboard shortcuts. Enter opens the file or navigates to the directory.
Relative paths are resolved from the displayed directory. With the tree focused,
`Backspace` moves its root to the parent directory, Left/Right collapse or
expand folders, and `Shift+Left` / `Shift+Right` scroll long names horizontally.
`Enter` or a double-click on an entry's name opens a file or makes a directory
the root. A single click selects an entry; clicking a directory's arrow only
expands or collapses it. `Tab`
and `Shift+Tab` move between the tree, OK, and Cancel; `Esc` closes the picker.
Enter or Space activates the focused button, including Hidden.
In terminals where Backspace sends `^H`, use `Alt+.` or the Hidden button.
Legacy `Ctrl+H` is interpreted as
Backspace because the two keys send the same byte.

The picker is read-only: browsing never creates, renames, moves or deletes entries.
The picker bounds the complete expanded tree to 20,000 entries and a memory
budget. A directory that exceeds the remaining budget is omitted with a visible
error; its contents are not presented as a complete listing. Directory item
counts may end in `+` when their counting budget is reached.

**Explorer → Open folder...** opens a directory chooser. Navigate into the desired
directory or select it in the tree, then activate **Open folder**. Selection
updates the Path field; a manually entered path can also be confirmed directly.
The chosen directory becomes the explorer root. Enter on a directory navigates
inside the chooser. You can also
start with `tuink .` or `tuink path/to/folder`.

The **Files** tool palette stays on the left while Source or Markdown Preview occupies the
right. It shares a resizable dock with Search. It belongs to the window and keeps its selected entry, expanded folders
and scroll position while you switch tabs. Opening another root or choosing
**Explorer → Close folder** leaves open documents and unsaved edits intact.
**Ctrl+B** toggles the palette dock; **Ctrl+E** expands Files and moves focus into it.
Use the header arrow to collapse, drag its title to reorder, or open **⋮** for
Maximize/Restore and keyboard-accessible size and move operations. The preferred
layout is saved on exit; see [Tool palettes](docs/tool-palettes.md).
**View → Palette layout** selects **Single** (one expanded body, other headers
available), **Equal** (equal heights), or **Custom** (saved proportions, the
default). Switching modes retains queries and custom sizes. Custom divider
adjustments keep the other palettes in place and scale with terminal height.
Files and File Search are available only with a working folder. Without one,
Ctrl+E or Ctrl+Shift+F first opens the folder chooser. A standalone document
still exposes its applicable Git and Notes tools through their commands;
discovery itself does not reveal the dock. Branches and History commands
expand their palettes without automatically maximizing them. With the tree focused:

- Up/Down, Page Up/Page Down and Home/End move the selection.
- Right expands a folder or enters its first child; Left collapses it or selects its parent.
- Enter toggles a folder or opens a file and returns focus to the document.
- A single click selects an entry; double-click opens a file or toggles a folder.
- **Esc** returns focus to the document. Tab in the document keeps inserting indentation.
- **Alt+.** or a distinct **Ctrl+H** toggles hidden files; **Shift+Left/Right** scrolls long names.
- **Delete** opens Move to Trash; **Shift+Delete** opens Delete permanently. Both use
  the same confirmation and document handling as their Explorer menu commands.

File trees inherit their containing surface. The sidebar uses the editor's
background; unselected directory names are bold, including the selectable root
row. Selected directories use the same row style as search groups. Floating
file-action windows share the light Help/Open popup surface and button styles.
Their input fields use a dark background with light text, with distinct focus,
selection and disabled states. The divider uses the active theme's border color
without adding bold when the explorer has focus. Selection, disclosure marks
and scrollbars inherit their container.

On 256-color and true-color terminals, TUIframe requests the default foreground
and ANSI palette through read-only terminal color queries. Reported foregrounds
are rendered explicitly so bold retains the same text color; 256-color output
uses the nearest extended-palette shade. Responses are decoded separately from
keyboard input and pasted text, without delaying startup or changing the terminal
palette. Terminals without color-query support retain their native color and bold
behavior, as do ANSI-16 and `--no-color` output.

The Explorer menu creates files and folders inside the selected folder, or
beside a selected file. **Rename...** selects the current name for replacement
without overwriting another entry. **Move...** and **Copy...** open a separate
destination folder tree; Ctrl+L edits its path, Enter navigates, and **Move here**
or **Copy here** confirms the destination. The tree initially uses the open folder
as its root and displays relative paths, like the sidebar. **Use full path** is
off by default; enable it to browse outside the open folder. Entering an outside
path enables it automatically. Switching the view preserves the chosen destination.
Copy retains the source and copies
the on-disk file or directory; unsaved editor changes remain in their open document.
Existing names are never overwritten. **Move to Trash...** uses the Linux system
Trash when available; failure never falls back to permanent deletion.
**Delete permanently...** separately removes the selected entry and any directory
contents after confirmation. The open root cannot be renamed, moved or deleted;
it can be copied to a folder outside its own tree.
Open document text, unsaved edits and
text undo history survive renames and moves.
An open log follows a file renamed or moved in Explorer, including moves of a
parent directory and their Undo and Redo. External rotation still follows the
original name. Before removing an open log, Explorer reads the complete file
for a Save As draft. If that fails or the log exceeds the editing limit, close
the log first to remove it without a draft.

**View → Document Path** shows a path below the document tabs (or below the menu
when the tabs are hidden). It is enabled by default and saved in preferences.
Files opened from the explorer show paths relative to the open folder; files
opened from the command line or the file picker show full paths. Hiding the
sidebar keeps relative paths; closing the folder, changing to an unrelated root,
or saving outside it shows the full path. Source and Preview share this policy.
Long paths collapse middle directories to `…` before shortening the filename,
preserving its extension where space permits. Deleted drafts retain their original
path with a **(Draft)** suffix; unnamed documents show **Untitled**. Very short
windows temporarily hide the path row to leave room for document content.

To move with the mouse, hold an entry without moving for 500 ms and drag it onto a folder.
A label follows the pointer and the destination is highlighted. Hover over a
collapsed folder to expand it; the tree scrolls near its upper and lower edges.
Only releasing over a valid destination starts one move. Escape cancels the
gesture. The file pickers in popups allow browsing without file operations or
file dragging.

**Explorer → Undo / Redo** reverses moves, renames, copies and creation in the current
explorer session. **Ctrl+Z / Ctrl+Y** targets file history only while the sidebar
has focus; document and input-field history remain separate. Undoing creation
requires the same empty file or empty directory: it refuses to remove saved
content, a populated directory or a replaced entry. Undoing a copy requires its
complete tree to remain unchanged; Redo refuses a source changed since copying.
Copies larger than 10,000 entries still complete, but show an Undo-unavailable
warning and clear earlier file history to keep memory use bounded.
File history checks identities
and never overwrites an occupied destination. Permanent deletion and Trash cannot
be undone in TUInk and clear its earlier file history. Restore trashed entries
through the system Trash. Successful file Undo/Redo briefly shows a yellow notice
at the bottom of the sidebar; **Settings → Documents → File Undo/Redo notifications** disables
these success notices while retaining errors.

Deleting an open file keeps its text as an unnamed dirty draft requiring Save As.
A yellow banner beneath its document or Preview reports the removal and remains
until a successful file save or **Dismiss**. Editing, changing tabs, a failed or
cancelled save, and recovery checkpoints do not dismiss it.

TUInk checks the active document's file in the background, including while idle.
It checks metadata about once a second and rechecks content roughly every five
seconds when metadata stays unchanged, using bounded reads. Tab activation and
**Explorer → Refresh explorer** request a fresh check. These are periodic reads,
without an OS filesystem watcher; inactive documents are checked when activated.

**Settings → Documents → Auto reload unmodified files** is enabled by default. A file without
local edits reloads automatically, keeping the cursor and scroll within the new
text. Dirty documents keep their text and show a persistent yellow warning.
Turning the setting off makes all external updates manual.

If a symbolic link changes to a file already open in another editor, both
automatic and manual updates keep the original text, binding and Undo history.
Use **Go to tab** to visit the existing editor. **Cancel** dismisses the offer
and keeps the external change warning. Close the other editor and choose
**Update from disk** to accept the new target, or use **Save As** for a copy.

The usual warning explains **Update: File → Update from disk
(F1 → U)** and **Keep current text: File → Save (Ctrl+S)**. Saving the current
text over external changes requires explicit confirmation that those changes
will be destroyed. Cancelling, editing, or returning the disk to its earlier
bytes does not dismiss the warning; successful reload or explicit save does.
A further disk change after confirmation refuses the write and preserves the
draft. **Update from disk** remains available without a warning.

Update accepts disk text and format as one Undo step and marks that version
clean. Earlier local Undo history and historical gutter markers remain
available. Undo restores text and format while retaining the accepted disk
baseline. Live Preview follows its Source; a frozen Preview has its own
external Undo/Redo and supports the same update and confirmed-save commands.
Local drafts in retained Preview are protected from automatic reload. Successful
TUInk saves update the baseline without producing a false external warning.
Read/decoding failures and intervening edits retain the current text.

Explorer follows File in the top menu; F1–F7 retain their existing command
assignments. Search, Save As, document confirmations, notifications and status
are laid out inside the document pane. Opening these controls does not shorten
the neighbouring tree. Quit confirmation spans the full window.

Drag the divider to resize the panel. When the terminal is too narrow for both
regions, the explorer temporarily disappears; enlarging the terminal restores
it with the preferred width. **Explorer → Width** cycles 24, 30 and 40 columns.
**Settings → Auto refresh explorer** is enabled by default. The explorer and file
pickers collect filesystem notifications for their root and expanded folders,
checking for changes at most once per second. External creations, deletions and
renames reload affected branches in the background, preserving selection and
expanded folders. Collapsed branches load fresh contents when expanded.
Only the active file or folder picker watches its listing. Returning to a
picker on another tab refreshes the listing and preserves the selection.
With auto-refresh off, trees start without registering filesystem watches.
**Explorer → Show hidden files and folders** controls hidden entries in the Files
sidebar. It is off by default and saved across launches. The file picker's hidden
entry control remains independent.

**Explorer → Show compact sizes** adds compact file sizes to the sidebar and is
saved across launches. Folder contents are not counted for this column.

**Explorer → Refresh explorer** reloads contents manually, including when automatic
refresh is disabled or filesystem notifications are unavailable. Re-enabling the
setting also reloads changes missed while it was off. There is one root, and
explorer state lasts for the current run. Loading uses the same background scanning
and bounded tree model as the file picker. File actions refresh affected directories
immediately.

Document reads and writes run in the background. A regular `Ctrl+S` writes the
version at the time of the command. You can keep editing. Later edits remain
marked as unsaved, and Undo can take you back to the version on disk.
Save again after the write finishes to include those edits.
Save As, encoding conversion, overwrite confirmation and saves during close
or quit keep the document locked for editing. Navigation, copying and other
tabs remain available. Esc cancels
file verification and preparation of the saved copy. Quit also cancels those
steps and abandons a pending open before checking unsaved work. Once the final
file update starts, quit waits up to five seconds for its outcome. A timeout
reports an unconfirmed save and attempts to retain the draft for recovery;
verify the target file before retrying. The timeout does not interrupt publication.
One document read or write runs at a time; keeping dialogs open in several tabs
does not start concurrent file operations. If you switch tabs during an operation,
its completion messages and prompts stay with the tab that started it.

In confirmation prompts, `Tab` / `Shift+Tab` cycle through the action buttons.
A click on the document permits inspection; Tab returns to the buttons. With a button focused, Left/Right move between buttons, and `Enter`
or Space activates the focused button. With the prompt focused, `Y` confirms
overwriting, saves edits in quit/close-tab confirmation, and restores
recovery snapshots. `N` chooses Discard in quit and close-tab confirmations,
without saving the affected documents. It cancels overwrite and encoding
confirmation; in recovery it chooses Later and keeps the offered snapshots for
the next launch.
The recovery prompt starts with Later focused. Only explicitly activating Delete
removes the offered snapshots; `D` activates it directly. Its hint is
`Y=Restore  D=Delete  N/Esc=Later  Ctrl+Q=Quit`. Restore opens the drafts in tabs;
Delete removes their recovery copies and leaves the original files unchanged.
Ctrl+Q keeps the offered recovery copies and starts normal application exit.
If current documents have unsaved edits, the usual Save/Discard/Cancel
confirmation appears; cancelling that exit preserves the edits and the offered
recovery copies.

`Ctrl+Q` has the following context-specific actions:

| Prompt | `Ctrl+Q` action |
|---|---|
| Save As | Cancel Save As |
| Overwrite confirmation | Cancel the save |
| Close-tab confirmation | Cancel closing the tab |
| Quit confirmation | Discard unsaved edits in all documents and quit |
| Recovery confirmation | Keep the offered snapshots and request normal application exit |

The first `Ctrl+Q` requests exit and shows the quit confirmation when needed.
Another delivered `Ctrl+Q` or `N` in that visible confirmation chooses **Discard**
or **Discard All**, without saving the files. Terminal key repeats count as
delivered keys too. If the complete question and action are unavailable, neither
shortcut can discard; `Esc` still cancels. The quit hint is
`Y/Ctrl+S=Save  N/Ctrl+Q=Discard  Esc=Cancel`, with the actual action labels for
multiple documents or Save As. The initial button remains Cancel; Tab, arrows
and Enter keep their normal button navigation and activation behavior.

`Esc` cancels Save As and overwrite, close-tab, or quit confirmation. In the
recovery prompt, `Esc` chooses Later and keeps the offered snapshots, including
when the terminal is too small to show the question and buttons. They remain
available after a normal quit and are offered again on the next launch.
Choosing Later also releases their ownership immediately, so another editor
instance can offer them while the current instance remains open.

Open Help > Keyboard hints for the complete in-app reference. Use Up/Down,
Page Up/Page Down, Home/End, or the mouse wheel over the dialog to scroll help.
Long lines wrap to the available width when the window is resized.
`Esc`, `Enter`, or Space closes the help window.

## Install a packaged release

Download matching files from [GitHub Releases](https://github.com/kosatchev/TUInk/releases)
and verify them against `SHA256SUMS`. Use the same installation method when updating;
avoid mixing a Debian installation and an archive installation under one `tuink` command.
The musl archives are fully static; PGO variants use profile-guided optimization.
The GitHub Debian package uses glibc PGO.

### Debian package

The native Debian package requires glibc 2.34 or newer and zlib 1.2.2 or newer.
It does not require a JVM.

```bash
sudo apt install ./tuink_<version>_<deb-arch>.deb
tuink README.md
```

### Native Linux archive

```bash
tar -xzf tuink-<version>-linux-<arch>.tar.gz
cd tuink-<version>-linux-<arch>
./tuink README.md
```

The archive also includes `install.sh` and `uninstall.sh`. They manage only the
marked TUInk installation under `/opt/tuink` and its
`/usr/local/bin/tuink` link, and refuse to replace unrelated files.
The scripts require Bash, `sudo`, and GNU coreutils. Uninstall refuses unexpected
top-level entries and leaves the installation intact. Foreign files and directories
under `licenses/` are preserved while the managed installation files are removed.

### JVM ZIP

The portable ZIP requires Java 25 or newer.

```bash
unzip tuink-<version>.zip
cd tuink-<version>
./bin/tuink README.md
```

The launchers request an 8 MiB initial heap (`-Xms8m`). Java chooses the
maximum heap size. To override the initial size for one launch, run
`TUINK_OPTS="-Xms32m" ./bin/tuink README.md`. A low `-Xmx` limit can prevent
TUInk from opening files with very long lines.

## Options and configuration

```text
Usage: tuink [options] [--] [file|directory]

  --no-mouse       Disable mouse tracking and mouse interactions
  --no-alt-screen  Do not use the alternate screen buffer
  --no-color       Render without ANSI colors
  --ascii          Use ASCII interface symbols for this session
  --theme=<name>   Select blue, cyan (default), or monochrome
  --read           Start in reading mode
  --open-as=<encoding>
                   Choose auto, UTF-8, UTF-16LE/BE, Windows-1251, CP866 or KOI8-R
  --open-as-utf16le Interpret the selected BOM-marked file as UTF-16LE
  --profile        Log render timings
  --profile-file=<path>
                   Write render timings to a new file
  --file-uri=<uri> Open an ASCII percent-encoded absolute file URI
  --help, -h       Show command-line help
  --version        Show the application version
```

`--open-as` accepts `auto`, `utf-8`, `utf-16le`, `utf-16be`, `windows-1251`,
`cp866` and `koi8-r`; the separated form `--open-as cp866 file.txt` is also supported.
Without this option the editor detects the input encoding automatically.
The specific decoders require an existing file; `auto` keeps the ordinary open
behavior, including creation of a missing filename.

Help and version queries exit with status `0` without opening the terminal or
reading settings and recovery data. Invalid command-line arguments exit with
status `2` and write diagnostics to standard error.
Fatal startup or runtime failures exit with status `1` after terminal cleanup.
Diagnostics display terminal controls, embedded line breaks and bidi controls as
visible escapes, including in filenames and exception traces. This presentation
does not change the argument or filesystem path used by the editor.

UI settings are stored in `$XDG_CONFIG_HOME/tuink/tuink.properties`, defaulting
to `~/.config/tuink/tuink.properties` when the variable is unset, empty, or
relative. The selected profile also holds recovery data; TUInk does not read
another profile as a fallback. If the selected `XDG_CONFIG_HOME` or fallback
`user.home` contains `U+FFFD`, startup stops with a diagnostic: Java may have lost
the original Unix filename bytes. This also conservatively rejects a literal
`U+FFFD` in that directory name. Set `XDG_CONFIG_HOME` to an unambiguous absolute
directory to start; no other profile is selected automatically. The `--read`,
`--no-mouse`, and `--theme` options apply only to the current session. Explicit
changes through the menus or their key bindings are saved as preferences.
Project-search defaults use optional `search.*` properties in this same file;
their values and limits are documented in the [project search guide](docs/project-search.md#defaults-and-limits).
Readable unsupported settings open a **Fix / Delete / Later** confirmation,
initially focused on **Later**. **Fix** keeps valid fields of the current
format and replaces invalid or missing values with defaults; an unsupported
whole format or malformed properties file is replaced with defaults. **Delete**
removes the selected profile entry and uses defaults. Neither action converts
old formats or accepts old names. **N/Esc** or the default button leaves the
file unchanged and makes preference changes temporary for this session.
**Ctrl+Q** requests normal application exit while keeping the file and any
offered recovery copies. Recovery is offered after the settings response.
If the settings file changed externally, Fix and Delete preserve the changed
file and keep the confirmation open with an error.
If the settings file changes during the session, including edits saved from
TUInk itself, the changed file is kept and the application warns on exit that
this session's menu preferences were not saved.
Concurrent TUInk instances coordinate document and settings writes with persistent
locks in `~/.local/state/tuink/save-locks-v1`, independently of configuration profiles.
The lock covers the physical directory entry, including symbolic-link aliases,
and the final baseline check and replacement. A busy or unavailable lock leaves
the draft unsaved and preserves the target. Lock files stay in place to retain
one shared lock inode; they are not created inside edited projects.
This coordination applies to cooperating TUInk processes for the same user on
one host. Other editors do not acquire these locks and can still race a save.
If the settings file is a symbolic link, saving updates its existing regular-file
target and preserves the link.
Recovery data is stored in the selected profile's `tuink/recovery` directory
(`~/.config/tuink/recovery` by default); on POSIX systems the directory uses
`0700` permissions and snapshot files use `0600`.
Active recovery snapshots are isolated between editor instances. If input ends
or the editor is interrupted, its snapshots remain available for recovery on
the next start.
Recovery retains current text, file format and the accepted disk baseline,
including unsaved frozen Preview text after external changes. Undo/Redo history
and the original text used for historical gutter markers belong to the current
session and are not stored in recovery.
Autosave writes run serially in the background with at most one snapshot in
flight. The UI captures immutable text blocks; the worker assembles and writes
the snapshot. Shutdown waits for that write before final recovery saves or cleanup.
Startup lists snapshots before reading their text. Restore preserves files already
opened in the session; a snapshot that exceeds available memory stays on disk and
can be postponed or explicitly deleted.

Postponed recovery is available through **File > Recover drafts…** without
restarting. Discovery skips checkpoints owned by this session and other running
editors; incompatible snapshots remain untouched.

<details>
<summary>Supported syntax-highlighting formats</summary>

TUInk detects syntax by extension for Java, C/C++ headers/sources, Arduino, Python, Markdown,
JavaScript, TypeScript, Gradle, shell scripts, SQL, Go, Rust, PHP, Ruby, Perl,
Kotlin, Protocol Buffers, HTML, CSS/SCSS, diff/patch, CSV, JSON, YAML, TOML,
INI/properties, and XML.

It also recognizes `Dockerfile`, `.env`, `.gitignore`, `Makefile`,
`.editorconfig`, Docker Compose files, and Git commit-message files by name.

</details>

## Build and release

Run the full JVM test and build suite:

```bash
./gradlew clean check build
```

The main distribution commands are:

| Command | Output |
|---|---|
| `./gradlew :app:dist` | JVM directory with launchers, libraries, README, documentation and licenses |
| `./gradlew :app:distZip` | The same JVM distribution in a ZIP |
| `./gradlew :app:nativeDist` | A bare glibc executable in `build/native-dist/glibc/tuink` |
| `./gradlew :app:nativeDistTarGz` | A native archive with README, documentation, licenses and install scripts |

Both native commands accept `-Pmusl` for static musl and `-Ppgo` for a
profile-optimized build; combine them for musl PGO. Without either flag, they
build ordinary glibc. The bare binary omits accompanying files; use the archive
to distribute the complete package.

Native releases use the pinned Oracle GraalVM toolchain. Follow the
[native toolchain instructions](docs/building.md#native-toolchain), then run:

```bash
export GRAALVM_HOME=/absolute/path/to/graalvm-jdk-25.0.4+7.1
export JAVA_HOME="$GRAALVM_HOME"
export PATH="$JAVA_HOME/bin:$PATH"
./gradlew clean :app:release
```

The release task builds the tested JVM ZIP, glibc archive, Debian package, and
SHA-256 manifest under `build/releases/`. It runs a short render benchmark
for each shipped native variant. The task does not install or publish anything.

Optional [PGO training](docs/building.md#pgo) specifically requires **Oracle
GraalVM 25.0.4+7.1 with Native Image**; Oracle JDK alone is insufficient.
After training both libc profiles,
`./gradlew :app:distributionArchives -Ptarget=all -Ppgo` packages
all five variants: JVM ZIP, native glibc, native musl, glibc PGO, and musl PGO.
The default release uses ordinary Oracle O3 binaries; add `-Ppgo` to include
the selected PGO archives and use PGO in the Debian package. `nativeDeb -Ppgo`
also builds that package separately; its name and version match the ordinary
package, so the two replace each other. Musl-only releases omit Debian packaging.
Packaging requires existing profiles and never starts training automatically.

`perfSmoke` and `perfCheck` accept the same `-Pmusl` and `-Ppgo` flags to measure
the selected native variants. See the [build reference](docs/building.md) for
training, checksums and advanced settings.

Starting with 0.25, GitHub Release selects a source tag while using the current
`main` controller. Checks run before PGO; summaries record both commits and
reports remain available on failure. Manual runs can build without publication:
see [Publishing on GitHub](docs/packaging.md#publishing-on-github).

## Project family

| Project | Purpose | Status |
|---|---|---|
| **TUInk** | Non-modal terminal text editor | Functional application |
| **TUIframe** | Reusable terminal UI runtime and widgets | Internal, incubating API |

TUIframe is split into `tuiframe-core`, `tuiframe-jline`, `tuiframe-widgets` and
`tuiframe-explorer`. The explorer module owns filesystem browsing, drag gestures,
tree presentation and its scanning lifetime. Neutral guarded file operations,
history and the Trash provider live in `file-operations-jvm`; a TUInk window
shares that service between Files and Notes. Pickers retain read-only access.
TUInk retains document bindings, editor commands and application policy.
Reusable [controls](docs/controls.md) include inverse text fields, check buttons,
typed dropdowns and tool palettes; their behavior and default styles live in TUIframe.

## Repository layout

Applications own their frontend code, packaging templates, and sample documents.
Shared editor libraries and the general terminal toolkit live separately:

```text
apps/
  tuink/
    launcher/               # :app — CLI entrypoint and distribution assembly
    terminal-ui/            # :tui — editor windows, commands, and dialogs
    workbench/              # :workbench — shared application workflows and frontend ports, Java 17
    workbench-jvm/          # :workbench-jvm — file, recovery, Notes/Search, Git and desktop providers
    terminal-rendering/     # :render — editor text layout and rendering plans
    packaging/              # TUInk installers, package templates, and checks
    samples/                # documents for demonstrating the editor
libs/
  editor/
    api/                    # :editor-contract
    engine/                 # :core
    search-text/            # :editor-search-text — shared matcher and budgets
    session/                # :editor-session
    storage-jvm/            # :editor-storage-jvm
    diff-jgit/              # :editor-diff-jgit
    languages/              # :language-modules — language policies, syntax and local navigation
    structure/              # :language-structure — bounded semantic parsers and edit validation
    highlight-regex/        # :highlight-regex — compatibility export
  project/
    search/                 # :project-search — portable search over text sources
    search-jvm/             # :project-search-jvm — filesystem and ignore adapter
    git/                    # :project-git — Java 17 repository contracts and byte path identities
    git-jvm/                # :project-git-jvm — bounded system Git adapter
  notes/
    model/                  # :notes — Java 17 metadata, grouping and search
    jvm/                    # :notes-jvm — configuration, inventory and publication
  files/
    attributes-jvm/         # :file-attributes-jvm — access policies and Linux ACL provider
    operations-jvm/         # :file-operations-jvm — guarded operations and history
  markdown/
    preview/                # :markdown-preview — portable models and contracts
    commonmark/             # :markdown-commonmark — Markdown parser adapter
    math/                   # :markdown-math — bounded TeX subset
    mermaid/                # :markdown-mermaid — bounded diagram subset
  tuiframe/
    core/                   # :tuiframe-core
    jline/                  # :tuiframe-jline
    widgets/                # :tuiframe-widgets
    explorer/               # :tuiframe-explorer — filesystem scanning and tree UI
  unicode-text/             # :unicode-text
verification/
  ui/                       # whole-application terminal scenarios
  performance/              # rendering benchmarks and PGO training
  compatibility/            # external JVM and Android toolchain consumers
  fixtures/                 # shared test implementations
docs/                       # guides, architecture decisions, and published media
licenses/                   # third-party notice bundles for distributions
gradle/                     # wrapper, dependency verification, and build scripts
```

The comments identify the Gradle project paths, which remain independent of
physical directories through `settings.gradle`. Existing commands such as
`./gradlew :app:installDist` and `./gradlew :core:test` are unchanged. Module tests stay
in their module's `src/test`; `verification/` holds checks shared across modules
or exercising an application as a whole. See [Contributing](CONTRIBUTING.md#architecture)
for placement and dependency rules.

Generated output stays in root or module `build/` directories. `.gradle/` is a
local cache; ignored `.local/` holds working notes, toolchains, profiles, and
diagnostic material. These local directories are outside the source layout.

## Development and documentation

- [Documentation index and implementation order](docs/README.md)
- [Перенос на другой компьютер, сборка и запуск (русский)](docs/setup-ru.md)
- [Build, test, and native targets](docs/building.md)
- [Release archives and Debian packaging](docs/packaging.md)
- [README GIF recording instructions](docs/gif-recording.md)
- [TUInk 0.28.0 release notes](docs/releases/0.28.0.md)
- [TUInk 0.27.0 release notes](docs/releases/0.27.0.md)
- [TUInk 0.26.0 release notes](docs/releases/0.26.0.md)
- [TUInk 0.25.0 release notes](docs/releases/0.25.0.md)
- [TUInk 0.24.0 release notes](docs/releases/0.24.0.md)
- [TUInk 0.23.0 release notes](docs/releases/0.23.0.md)
- [TUInk 0.22.0 release notes](docs/releases/0.22.0.md)
- [TUInk 0.21.0 release notes](docs/releases/0.21.0.md)
- [TUInk 0.20.0 release notes](docs/releases/0.20.0.md)
- [TUInk 0.19.0 release notes](docs/releases/0.19.0.md)
- [TUInk 0.18.0 release notes](docs/releases/0.18.0.md)
- [Opening large files and resource modes](docs/large-file-opening-en.md)
- [Log mode](docs/log-mode-en.md)
- [Markdown Preview](docs/markdown-preview-en.md)
- [Notes](docs/notes-en.md)
- [Project search](docs/project-search.md)
- [Tool palettes](docs/tool-palettes.md)
- [Architecture](docs/00-architecture.md)
- [Architecture decisions](docs/adr/)
- [Compatibility policy](docs/compatibility.md)
- [Render-loop profiling](docs/profiling.md)
- [Render benchmarks](verification/performance/README.md)
- [Security policy](SECURITY.md)
- [Contributing](CONTRIBUTING.md)

Report bugs and suggestions through [Issues](https://github.com/kosatchev/TUInk/issues).

## License

TUInk's source code is licensed under the Apache License 2.0; see
[LICENSE](LICENSE). Native distributions also contain Oracle GraalVM runtime
components subject to Oracle's GFTC and separate third-party terms. See the
[Oracle runtime notices](licenses/oracle-graalvm-25.0.4/README.md) and
[THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md).
